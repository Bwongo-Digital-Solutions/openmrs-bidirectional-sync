package org.bwongo.openmrs.sync.persistence;

import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.bwongo.openmrs.sync.persistence.repository.SyncPeerRepository;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.DeliveryQueue;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "MYSQL_TEST_URL", matches = ".+")
class MySqlPersistenceIntegrationTest {
    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("MYSQL_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("MYSQL_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("MYSQL_TEST_PASSWORD"));
    }

    @Autowired SyncPeerRepository peers;
    @Autowired ConnectorRegistryService connectors;
    @Autowired SyncStore store;
    @Autowired DeliveryQueue deliveryQueue;
    @Autowired SyncProperties properties;
    @Autowired JdbcTemplate db;
    @Autowired org.bwongo.openmrs.sync.service.FhirBundleStore bundleStore;
    @Autowired org.bwongo.openmrs.sync.service.FhirBundleDeliveryQueue bundleDeliveryQueue;

    @Test
    void flywaySchemaValidatesAgainstHibernateAndPersistsPeer() {
        SyncPeerEntity peer = new SyncPeerEntity(
                "integration-peer",
                "https://peer.example.org",
                "integration-test-shared-token-that-is-long-enough",
                false
        );
        peers.saveAndFlush(peer);
        SyncPeerEntity stored = peers.findById("integration-peer").orElseThrow();
        assertThat(stored.getBaseUrl()).isEqualTo("https://peer.example.org");
        assertThat(stored.isEnabled()).isFalse();
    }

    @Test
    void connectorRegistryStoresOnlyTokenHashAndDisablesAuthentication() {
        String connectorId = "it-mysql-cdc-" + UUID.randomUUID();
        var registration = connectors.register(connectorId, "MYSQL_CDC", "Integration CDC");
        assertThat(registration.token()).isNotBlank();
        assertThat(connectors.authenticate(connectorId, registration.token())).isTrue();
        Map<String,Object> row = db.queryForMap("SELECT token_salt,token_hash FROM sync_connector WHERE connector_id=?", connectorId);
        assertThat(row.get("token_hash")).isNotEqualTo(registration.token());
        assertThat(connectors.list()).anySatisfy(c -> assertThat(c.connectorId()).isEqualTo(connectorId));
        connectors.setEnabled(connectorId, false);
        assertThat(connectors.authenticate(connectorId, registration.token())).isFalse();
    }

    @Test
    void deadLetterCanBeReplayedWithAnAuditedFreshRetryCycle() {
        int originalMaxAttempts = properties.getMaxAttempts();
        properties.setMaxAttempts(1);
        try {
            UUID id = UUID.randomUUID();
            SyncEvent event = new SyncEvent(id, "remote-site-" + id, "Patient",
                    "patient-" + id, "UPSERT", null, Map.of("uuid", "patient-" + id), List.of());

            assertThat(store.receive(event)).isTrue();
            // The shared integration database may contain pending rows from other tests.
            // Make this test's row the oldest so claimInboxWork deterministically claims it.
            db.update("UPDATE sync_inbox SET received_at=DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 1 DAY) WHERE event_id=?",
                    id.toString());
            var claimed = store.claimInboxWork().orElseThrow();
            assertThat(claimed.eventId()).isEqualTo(id.toString());
            assertThat(claimed.attempts()).isEqualTo(1);

            store.markInboxFailed(claimed, "Destination temporarily unavailable");
            assertThat(store.inboxStatus(id.toString())).contains("DEAD");
            assertThat(store.replayDeadInbox(id.toString())).isTrue();
            assertThat(store.inboxStatus(id.toString())).contains("RECEIVED");

            Map<String,Object> audit = db.queryForMap(
                    "SELECT attempt_count,replay_count,last_replayed_at,last_error FROM sync_inbox WHERE event_id=?",
                    id.toString());
            assertThat(((Number) audit.get("attempt_count")).intValue()).isZero();
            assertThat(((Number) audit.get("replay_count")).intValue()).isEqualTo(1);
            assertThat(audit.get("last_replayed_at")).isNotNull();
            assertThat(audit.get("last_error")).isNull();

            var replayed = store.claimInboxWork().orElseThrow();
            assertThat(replayed.eventId()).isEqualTo(id.toString());
            assertThat(replayed.attempts()).isEqualTo(1);
            store.markInboxApplied(id.toString());
            assertThat(store.inboxStatus(id.toString())).contains("APPLIED");
            assertThat(store.replayDeadInbox(id.toString())).isFalse();
        } finally {
            properties.setMaxAttempts(originalMaxAttempts);
        }
    }

    @Test
    void peerRegistrationIsFutureOnlyAndHistoricalCatchUpIsExplicitAndIdempotent() {
        UUID id = UUID.randomUUID();
        Instant from = Instant.now().minusSeconds(10);
        Instant until = Instant.now().plusSeconds(60);
        SyncEvent historical = new SyncEvent(id, properties.getSiteId(), "Patient",
                "patient-" + id, "UPSERT", null, Map.of("uuid", "patient-" + id), List.of());

        assertThat(store.enqueue(historical)).isTrue();
        String catchUpPeer = "catch-up-peer-" + id;
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sync_delivery WHERE event_id=? AND peer_site_id=?",
                Integer.class, id.toString(), catchUpPeer)).isZero();

        store.addPeer(catchUpPeer, "http://10.200.0.9:8090",
                "catch-up-shared-token-that-is-long-enough-123", false);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sync_delivery WHERE event_id=? AND peer_site_id=?",
                Integer.class, id.toString(), catchUpPeer)).isZero();

        int created = store.scheduleHistoricalCatchUp("catch-up-peer-" + id, from, until,
                100, 0, "Approved integration test history transfer");
        assertThat(created).isGreaterThanOrEqualTo(1);
        assertThat(store.scheduleHistoricalCatchUp("catch-up-peer-" + id, from, until,
                100, 0, "Repeat idempotency test")).isZero();
        assertThat(db.queryForObject("SELECT status FROM sync_outbox WHERE event_id=?",
                String.class, id.toString())).isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sync_historical_catchup_audit WHERE peer_site_id=?",
                Integer.class, "catch-up-peer-" + id)).isEqualTo(2);

        UUID futureId = UUID.randomUUID();
        SyncEvent future = new SyncEvent(futureId, properties.getSiteId(), "Patient",
                "patient-" + futureId, "UPSERT", null, Map.of("uuid", "patient-" + futureId), List.of());
        assertThat(store.enqueue(future)).isTrue();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sync_delivery WHERE event_id=? AND peer_site_id=?",
                Integer.class, futureId.toString(), "catch-up-peer-" + id)).isEqualTo(1);
    }

    @Test
    void aggregateOutboxStatusWaitsForEveryPeerAndDoesNotHidePendingDelivery() {
        UUID id = UUID.randomUUID();
        String peerA = "aggregate-a-" + id;
        String peerB = "aggregate-b-" + id;
        store.addPeer(peerA, "http://10.200.0.10:8090", "aggregate-peer-token-a-1234567890", false);
        store.addPeer(peerB, "http://10.200.0.11:8090", "aggregate-peer-token-b-1234567890", false);
        SyncEvent event = new SyncEvent(id, properties.getSiteId(), "Patient",
                "patient-" + id, "UPSERT", null, Map.of("uuid", "patient-" + id), List.of());

        assertThat(store.enqueue(event)).isTrue();
        db.update("UPDATE sync_delivery SET status='DELIVERED' WHERE event_id=? AND peer_site_id NOT IN (?,?)",
                id.toString(), peerA, peerB);
        DeliveryQueue.DeliveryTask failedPeer = new DeliveryQueue.DeliveryTask(
                id.toString(), properties.getSiteId(), "Patient", "patient-" + id,
                "UPSERT", null, "{}", "[]",
                peerA, "http://10.200.0.10:8090", "aggregate-peer-token-a-1234567890", 12);
        DeliveryQueue.DeliveryTask pendingPeer = new DeliveryQueue.DeliveryTask(
                id.toString(), properties.getSiteId(), "Patient", "patient-" + id,
                "UPSERT", null, "{}", "[]",
                peerB, "http://10.200.0.11:8090", "aggregate-peer-token-b-1234567890", 1);

        deliveryQueue.failed(failedPeer, "peer A unreachable", 12);
        assertThat(db.queryForObject("SELECT status FROM sync_delivery WHERE event_id=? AND peer_site_id=?",
                String.class, id.toString(), peerA)).isEqualTo("DEAD");
        assertThat(db.queryForObject("SELECT status FROM sync_outbox WHERE event_id=?",
                String.class, id.toString())).isEqualTo("PENDING");

        deliveryQueue.delivered(pendingPeer);
        assertThat(db.queryForObject("SELECT status FROM sync_outbox WHERE event_id=?",
                String.class, id.toString())).isEqualTo("DEAD");
    }

    @Test
    void checkpointAdvancesOnlyWithNewDurableEventAcceptance() {
        String connectorId = "it-checkpoint-" + UUID.randomUUID();
        connectors.register(connectorId, "CUSTOM", "Checkpoint test");
        SyncEvent event = new SyncEvent(UUID.randomUUID(), properties.getSiteId(), "Patient",
                "patient-checkpoint", "UPSERT", null, Map.of("uuid","patient-checkpoint"), List.of());
        assertThat(connectors.accept(connectorId, event, "binlog.000001:100", store)).isTrue();
        assertThat(connectors.accept(connectorId, event, "binlog.000001:200", store)).isFalse();
        // The event already exists durably, so the duplicate is safe to checkpoint.
        Map<String,Object> checkpoint = db.queryForMap(
                "SELECT source_cursor,last_event_id,accepted_events FROM sync_connector_checkpoint WHERE connector_id=?",
                connectorId);
        assertThat(checkpoint.get("source_cursor")).isEqualTo("binlog.000001:200");
        assertThat(checkpoint.get("last_event_id")).isEqualTo(event.eventId().toString());
        assertThat(((Number)checkpoint.get("accepted_events")).longValue()).isEqualTo(2L);
    }


    @Test
    void rawBundleStoragePreservesBytesAndTracksEachPeerSeparately() throws Exception {
        UUID bundleId = UUID.randomUUID();
        String suffix = bundleId.toString();
        String peerA = "bundle-peer-a-" + suffix;
        String peerB = "bundle-peer-b-" + suffix;
        String peerC = "bundle-peer-c-" + suffix;
        String connectorId = "it-fhir-" + suffix;
        String patientUuid = UUID.randomUUID().toString();
        store.addPeer(peerA, "https://bundle-a.example.org",
                "bundle-peer-a-shared-token-that-is-long-enough", false);
        store.addPeer(peerB, "https://bundle-b.example.org",
                "bundle-peer-b-shared-token-that-is-long-enough", false);
        store.addPeer(peerC, "https://bundle-c.example.org",
                "bundle-peer-c-shared-token-that-is-long-enough", false);

        // Deliberately include bytes that are not valid UTF-8: storage must not
        // decode, normalize, or re-encode the original HTTP response body.
        byte[] payload = new byte[] { 0x7b, 0x22, (byte) 0xff, 0x00, 0x7d };
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload));

        db.update("""
                INSERT INTO sync_bundle_outbox
                    (bundle_id, origin_site_id, connector_id, resource_type, patient_uuid,
                     page_sequence, payload, payload_sha256, visited_sites)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                """,
                bundleId.toString(), properties.getSiteId(), connectorId, "Patient",
                patientUuid, 1, payload, checksum,
                "[\"" + properties.getSiteId() + "\"]");

        db.update("""
                INSERT INTO sync_bundle_delivery (bundle_id, peer_site_id)
                SELECT ?, site_id FROM sync_peer WHERE site_id IN (?, ?, ?)
                """, bundleId.toString(), peerA, peerB, peerC);

        byte[] storedPayload = db.queryForObject(
                "SELECT payload FROM sync_bundle_outbox WHERE bundle_id=?",
                byte[].class, bundleId.toString());
        assertThat(storedPayload).containsExactly(payload);
        assertThat(db.queryForObject(
                "SELECT payload_sha256 FROM sync_bundle_outbox WHERE bundle_id=?",
                String.class, bundleId.toString())).isEqualTo(checksum);
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_delivery WHERE bundle_id=?",
                Integer.class, bundleId.toString())).isEqualTo(3);

        db.update("UPDATE sync_bundle_delivery SET status='DELIVERED', delivered_at=CURRENT_TIMESTAMP(6) " +
                "WHERE bundle_id=? AND peer_site_id=?", bundleId.toString(), peerA);
        db.update("UPDATE sync_bundle_delivery SET status='DEAD' WHERE bundle_id=? AND peer_site_id=?",
                bundleId.toString(), peerB);
        assertThat(db.queryForObject(
                "SELECT status FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id=?",
                String.class, bundleId.toString(), peerA)).isEqualTo("DELIVERED");
        assertThat(db.queryForObject(
                "SELECT status FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id=?",
                String.class, bundleId.toString(), peerB)).isEqualTo("DEAD");
        assertThat(db.queryForObject(
                "SELECT status FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id=?",
                String.class, bundleId.toString(), peerC)).isEqualTo("PENDING");

        String senderSite = "bundle-relay-" + suffix;
        db.update("""
                INSERT INTO sync_bundle_inbox
                    (bundle_id, origin_site_id, sender_site_id, connector_id, resource_type,
                     patient_uuid, page_sequence, payload, payload_sha256, visited_sites)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                """,
                bundleId.toString(), "original-source-" + suffix, senderSite, "it-fhir",
                "Patient", "11111111-1111-4111-8111-111111111111", 1, payload, checksum,
                "[\"" + senderSite + "\"]");

        Map<String, Object> received = db.queryForMap(
                "SELECT origin_site_id, sender_site_id, payload FROM sync_bundle_inbox WHERE bundle_id=?",
                bundleId.toString());
        assertThat(received.get("origin_site_id")).isEqualTo("original-source-" + suffix);
        assertThat(received.get("sender_site_id")).isEqualTo(senderSite);
        assertThat((byte[]) received.get("payload")).containsExactly(payload);
    }



    @Test
    void bundleStoreIsByteExactIdempotentAndCreatesDeliveryForEveryPeer() throws Exception {
        UUID id = UUID.randomUUID();
        String suffix = id.toString();
        String peerA = "bundle-store-a-" + suffix;
        String peerB = "bundle-store-b-" + suffix;
        String peerC = "bundle-store-c-" + suffix;
        store.addPeer(peerA, "https://bundle-store-a.example.org",
                "bundle-store-peer-a-token-is-long-enough", false);
        store.addPeer(peerB, "https://bundle-store-b.example.org",
                "bundle-store-peer-b-token-is-long-enough", false);
        store.addPeer(peerC, "https://bundle-store-c.example.org",
                "bundle-store-peer-c-token-is-long-enough", false);

        byte[] payload = new byte[] { 0x7b, 0x22, (byte) 0xff, 0x00, 0x7d };
        String patientUuid = UUID.randomUUID().toString();
        int expectedPeerCount = db.queryForObject(
                "SELECT COUNT(*) FROM sync_peer WHERE site_id<>?",
                Integer.class, properties.getSiteId());
        var first = bundleStore.enqueue("it-fhir-" + suffix, "Patient", patientUuid, 1, payload);
        assertThat(first.accepted()).isTrue();
        assertThat(first.deliveriesCreated()).isEqualTo(expectedPeerCount);

        byte[] stored = db.queryForObject(
                "SELECT payload FROM sync_bundle_outbox WHERE bundle_id=?",
                byte[].class, first.bundleId());
        assertThat(stored).containsExactly(payload);
        assertThat(db.queryForObject(
                "SELECT payload_sha256 FROM sync_bundle_outbox WHERE bundle_id=?",
                String.class, first.bundleId())).isEqualTo(first.sha256());

        var duplicate = bundleStore.enqueue("it-fhir-" + suffix, "Patient", patientUuid, 2, payload);
        assertThat(duplicate.accepted()).isFalse();
        assertThat(duplicate.bundleId()).isEqualTo(first.bundleId());
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_delivery WHERE bundle_id=?",
                Integer.class, first.bundleId())).isEqualTo(expectedPeerCount);
        assertThat(db.queryForObject(
                "SELECT page_sequence FROM sync_bundle_outbox WHERE bundle_id=?",
                Integer.class, first.bundleId())).isEqualTo(1);
    }



    @Test
    void receivedBundlePreservesOriginAndSenderAndForwardsWithoutRoutingLoops() throws Exception {
        UUID id = UUID.randomUUID();
        String suffix = id.toString();
        String origin = "bundle-origin-" + suffix;
        String sender = "bundle-sender-" + suffix;
        String destination = "bundle-destination-" + suffix;
        store.addPeer(origin, "https://bundle-origin.example.org",
                "bundle-origin-shared-token-is-long-enough", false);
        store.addPeer(sender, "https://bundle-sender.example.org",
                "bundle-sender-shared-token-is-long-enough", false);
        store.addPeer(destination, "https://bundle-destination.example.org",
                "bundle-destination-shared-token-is-long-enough", false);

        byte[] payload = """
                { "resourceType" : "Bundle", "type" : "searchset" }
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        var metadata = new org.bwongo.openmrs.sync.service.FhirBundleStore.BundleMetadata(
                id.toString(), origin, "it-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", 1, checksum,
                List.of(origin, sender));

        var accepted = bundleStore.receive(sender, metadata, payload);
        assertThat(accepted.accepted()).isTrue();
        assertThat(accepted.deliveriesCreated()).isGreaterThanOrEqualTo(1);

        Map<String, Object> inboxRow = db.queryForMap(
                "SELECT origin_site_id, sender_site_id, payload FROM sync_bundle_inbox WHERE bundle_id=?",
                id.toString());
        assertThat(inboxRow.get("origin_site_id")).isEqualTo(origin);
        assertThat(inboxRow.get("sender_site_id")).isEqualTo(sender);
        assertThat((byte[]) inboxRow.get("payload")).containsExactly(payload);

        Map<String, Object> outboxRow = db.queryForMap(
                "SELECT origin_site_id, visited_sites, payload FROM sync_bundle_outbox WHERE bundle_id=?",
                id.toString());
        assertThat(outboxRow.get("origin_site_id")).isEqualTo(origin);
        assertThat(outboxRow.get("visited_sites").toString()).contains(origin, sender, properties.getSiteId());
        assertThat((byte[]) outboxRow.get("payload")).containsExactly(payload);
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id=?",
                Integer.class, id.toString(), destination)).isEqualTo(1);
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id IN (?, ?)",
                Integer.class, id.toString(), origin, sender)).isZero();

        var duplicate = bundleStore.receive(sender, metadata, payload);
        assertThat(duplicate.accepted()).isFalse();
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_delivery WHERE bundle_id=?",
                Integer.class, id.toString())).isEqualTo(accepted.deliveriesCreated());
    }



    @Test
    void bundleDeliveryQueueTracksEachPeerIndependently() throws Exception {
        UUID id = UUID.randomUUID();
        String suffix = id.toString();
        String peerA = "bundle-queue-a-" + suffix;
        String peerB = "bundle-queue-b-" + suffix;
        store.addPeer(peerA, "https://bundle-queue-a.example.org",
                "bundle-queue-a-shared-token-is-long-enough", true);
        store.addPeer(peerB, "https://bundle-queue-b.example.org",
                "bundle-queue-b-shared-token-is-long-enough", true);

        byte[] payload = """
                { "resourceType" : "Bundle", "type" : "searchset" }
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        String connectorId = "it-fhir-queue-" + suffix;
        String patientUuid = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO sync_bundle_outbox
                    (bundle_id, origin_site_id, connector_id, resource_type, patient_uuid,
                     page_sequence, payload, payload_sha256, visited_sites)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                """,
                id.toString(), properties.getSiteId(), connectorId, "Patient",
                patientUuid, 1, payload, checksum,
                "[\"" + properties.getSiteId() + "\"]");
        db.update("""
                INSERT INTO sync_bundle_delivery (bundle_id, peer_site_id) VALUES (?, ?), (?, ?)
                """, id.toString(), peerA, id.toString(), peerB);

        var claimed = bundleDeliveryQueue.claimBatch(100).stream()
                .filter(task -> task.bundleId().equals(id.toString())).toList();
        assertThat(claimed).extracting(
                org.bwongo.openmrs.sync.service.FhirBundleDeliveryQueue.BundleDeliveryTask::peerSiteId)
                .containsExactlyInAnyOrder(peerA, peerB);
        assertThat(claimed).allSatisfy(task -> assertThat(task.payload()).containsExactly(payload));

        var delivered = claimed.stream().filter(task -> task.peerSiteId().equals(peerA)).findFirst().orElseThrow();
        var failed = claimed.stream().filter(task -> task.peerSiteId().equals(peerB)).findFirst().orElseThrow();
        bundleDeliveryQueue.delivered(delivered);
        bundleDeliveryQueue.failed(failed, "peer B unavailable", 1);

        assertThat(bundleDeliveryQueue.deliveryStatus(id.toString(), peerA)).contains("DELIVERED");
        assertThat(bundleDeliveryQueue.deliveryStatus(id.toString(), peerB)).contains("DEAD");
    }



    @Test
    void rejectsBundleChecksumMismatchAndAlreadyVisitedLocalSite() throws Exception {
        UUID id = UUID.randomUUID();
        String suffix = id.toString();
        String origin = "bundle-integrity-origin-" + suffix;
        String sender = "bundle-integrity-sender-" + suffix;
        store.addPeer(sender, "https://bundle-integrity-sender.example.org",
                "bundle-integrity-sender-token-is-long-enough", false);

        byte[] payload = """
                { "resourceType" : "Bundle", "type" : "searchset" }
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        var wrongChecksum = new org.bwongo.openmrs.sync.service.FhirBundleStore.BundleMetadata(
                id.toString(), origin, "it-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", 1, "0".repeat(64),
                List.of(origin, sender));

        assertThatThrownBy(() -> bundleStore.receive(sender, wrongChecksum, payload))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("checksum mismatch");
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_inbox WHERE bundle_id=?",
                Integer.class, id.toString())).isZero();

        var loopingRoute = new org.bwongo.openmrs.sync.service.FhirBundleStore.BundleMetadata(
                id.toString(), origin, "it-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", 1, checksum,
                List.of(origin, sender, properties.getSiteId()));
        assertThatThrownBy(() -> bundleStore.receive(sender, loopingRoute, payload))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("looping");
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM sync_bundle_inbox WHERE bundle_id=?",
                Integer.class, id.toString())).isZero();
    }

}