package org.bwongo.openmrs.sync;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.web.client.RestClient;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TwoAgentMySqlEndToEndTest {
    private static final String PEER_TOKEN = UUID.randomUUID() + UUID.randomUUID().toString();
    private static final String ADMIN_A = UUID.randomUUID().toString();
    private static final String ADMIN_B = UUID.randomUUID().toString();

    private ConfigurableApplicationContext siteA;
    private ConfigurableApplicationContext siteB;
    private RestClient clientA;
    private RestClient clientB;
    private String urlA;
    private String urlB;
    private String jdbcB;

    @BeforeAll void startAgents() {
        String jdbcA = System.getenv("MYSQL_TEST_URL");
        jdbcB = System.getenv("MYSQL_E2E_URL_B");
        assumeTrue(jdbcA != null && jdbcB != null,
                "Two MySQL service URLs are required; see the CI workflow for the E2E database setup");
        siteA = startAgent("site-a", ADMIN_A, jdbcA,
                System.getenv().getOrDefault("MYSQL_TEST_USERNAME", "sync"),
                System.getenv().getOrDefault("MYSQL_TEST_PASSWORD", "sync-test-password"));
        siteB = startAgent("site-b", ADMIN_B, jdbcB,
                System.getenv().getOrDefault("MYSQL_E2E_USERNAME_B", "sync"),
                System.getenv().getOrDefault("MYSQL_E2E_PASSWORD_B", "sync-e2e-password"));
        urlA = baseUrl(siteA);
        urlB = baseUrl(siteB);
        clientA = RestClient.builder().baseUrl(urlA).build();
        clientB = RestClient.builder().baseUrl(urlB).build();
        registerPeer(clientA, ADMIN_A, "site-b", urlB);
        registerPeer(clientB, ADMIN_B, "site-a", urlA);
    }

    @AfterAll void stopAgents() {
        if (siteA != null) siteA.close();
        if (siteB != null) siteB.close();
    }

    @Test void exchangesEventsInBothDirectionsAndDeduplicates() throws Exception {
        UUID fromA = UUID.randomUUID();
        Map<String,Object> eventA = event(fromA, "site-a", "synthetic-a");
        postEvent(clientA, ADMIN_A, eventA);
        await(() -> inboxCount(siteB, ADMIN_B, fromA) == 1, Duration.ofSeconds(25),
                "Site B did not receive Site A event; Site A outbound state: " + outboundState(siteA, fromA));

        JsonNode duplicate = clientB.post().uri("/api/v1/peers/site-a/events")
                .headers(h -> h.setBearerAuth(PEER_TOKEN)).body(eventA)
                .retrieve().body(JsonNode.class);
        assertNotNull(duplicate);
        assertFalse(duplicate.path("stored").asBoolean());
        assertEquals(1, inboxCount(siteB, ADMIN_B, fromA));

        UUID fromB = UUID.randomUUID();
        postEvent(clientB, ADMIN_B, event(fromB, "site-b", "synthetic-b"));
        await(() -> inboxCount(siteA, ADMIN_A, fromB) == 1, Duration.ofSeconds(25),
                "Site A did not receive Site B event");
        assertEquals(1, inboxCount(siteA, ADMIN_A, fromB));

        // Simulate a site outage. The sender must retain the delivery for retry.
        ((WebServerApplicationContext) siteB).getWebServer().stop();
        UUID duringOutage = UUID.randomUUID();
        postEvent(clientA, ADMIN_A, event(duringOutage, "site-a", "synthetic-during-outage"));
        TimeUnit.SECONDS.sleep(2);

        // Restart the destination process against the same independent MySQL database.
        siteB.close();
        siteB = startAgent("site-b", ADMIN_B, jdbcB,
                System.getenv().getOrDefault("MYSQL_E2E_USERNAME_B", "sync"),
                System.getenv().getOrDefault("MYSQL_E2E_PASSWORD_B", "sync-e2e-password"));
        urlB = baseUrl(siteB);
        clientB = RestClient.builder().baseUrl(urlB).build();
        registerPeer(clientA, ADMIN_A, "site-b", urlB);

        await(() -> inboxCount(siteB, ADMIN_B, duringOutage) == 1, Duration.ofSeconds(35),
                "Queued event was not delivered after destination restart");
        assertEquals(1, inboxCount(siteB, ADMIN_B, fromA),
                "Previously accepted inbox event must survive destination restart");
        assertEquals(1, inboxCount(siteB, ADMIN_B, duringOutage));
    }

    private static ConfigurableApplicationContext startAgent(String site, String admin,
                                                               String jdbcUrl, String username, String password) {
        return new SpringApplicationBuilder(SyncApplication.class).web(WebApplicationType.SERVLET)
                .run("--server.port=0",
                        "--spring.datasource.url=" + jdbcUrl,
                        "--spring.datasource.username=" + username,
                        "--spring.datasource.password=" + password,
                        "--spring.jpa.hibernate.ddl-auto=validate",
                        "--spring.flyway.enabled=true",
                        "--sync.site-id=" + site, "--sync.admin-token=" + admin,
                        "--sync.max-attempts=100", "--sync.delivery-interval-ms=100");
    }

    private static String baseUrl(ConfigurableApplicationContext context) {
        return "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port");
    }

    private static void registerPeer(RestClient client, String admin, String id, String url) {
        client.post().uri("/api/v1/peers").headers(h -> h.setBearerAuth(admin))
                .body(Map.of("siteId", id, "baseUrl", url, "sharedToken", PEER_TOKEN, "enabled", true))
                .retrieve().toBodilessEntity();
    }

    private static Map<String,Object> event(UUID id, String origin, String uuid) {
        return Map.of("eventId", id.toString(), "originSiteId", origin, "resourceType", "Patient",
                "resourceUuid", uuid, "operation", "UPSERT", "baseVersion", "1",
                "payload", Map.of("uuid", uuid, "display", "Synthetic E2E Patient"),
                "visitedSites", List.of(origin));
    }

    private static void postEvent(RestClient client, String admin, Map<String,Object> event) {
        client.post().uri("/api/v1/events").headers(h -> h.setBearerAuth(admin))
                .body(event).retrieve().toBodilessEntity();
    }

    private static String outboundState(ConfigurableApplicationContext context, UUID eventId) {
        JdbcTemplate db = context.getBean(JdbcTemplate.class);
        List<Map<String,Object>> rows = db.queryForList("""
                SELECT o.status AS outbox_status, d.status AS delivery_status,
                       d.attempts, d.last_error, p.enabled, p.base_url
                FROM sync_outbox o
                LEFT JOIN sync_delivery d ON d.event_id=o.event_id
                LEFT JOIN sync_peer p ON p.site_id=d.peer_site_id
                WHERE o.event_id=?
                """, eventId.toString());
        return rows.toString();
    }

    private static int inboxCount(ConfigurableApplicationContext context, String admin, UUID eventId) {
        JsonNode rows = RestClient.builder().baseUrl(baseUrl(context)).build().get()
                .uri("/api/v1/inbox?limit=500").headers(h -> h.setBearerAuth(admin))
                .retrieve().body(JsonNode.class);
        if (rows == null || !rows.isArray()) return 0;
        int count = 0;
        for (JsonNode row : rows) if (eventId.toString().equals(row.path("event_id").asText())) count++;
        return count;
    }

    private static void await(BooleanSupplier condition, Duration timeout, String message) throws Exception {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            TimeUnit.MILLISECONDS.sleep(100);
        }
        fail(message);
    }
}
