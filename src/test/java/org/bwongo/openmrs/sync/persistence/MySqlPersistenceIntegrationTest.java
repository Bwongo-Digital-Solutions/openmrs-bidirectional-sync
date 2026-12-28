package org.bwongo.openmrs.sync.persistence;

import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.bwongo.openmrs.sync.persistence.repository.SyncPeerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest
class MySqlPersistenceIntegrationTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("sync")
            .withUsername("sync")
            .withPassword("sync-test-password");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired
    SyncPeerRepository peers;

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
