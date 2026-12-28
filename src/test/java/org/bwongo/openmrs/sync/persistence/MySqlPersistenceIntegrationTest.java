package org.bwongo.openmrs.sync.persistence;

import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.bwongo.openmrs.sync.persistence.repository.SyncPeerRepository;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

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
    @Autowired SyncProperties properties;
    @Autowired JdbcTemplate db;

    @Test
    void flywaySchemaValidatesAgainstHibernateAndPersistsPeer() {
        SyncPeerEntity peer = new SyncPeerEntity(
                "integration-peer",
                "https://peer.example.org",
                "integration-test-shared-token-that-is-long-enough",
                true
        );
        peers.saveAndFlush(peer);
        SyncPeerEntity stored = peers.findById("integration-peer").orElseThrow();
        assertThat(stored.getBaseUrl()).isEqualTo("https://peer.example.org");
        assertThat(stored.isEnabled()).isTrue();
    }
}
