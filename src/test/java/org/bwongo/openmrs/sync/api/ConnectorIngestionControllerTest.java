package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ConnectorIngestionControllerTest {
    private static final String TOKEN = "connector-secret-with-at-least-32-characters";
    private SyncStore store;
    private SyncProperties properties;
    private ConnectorIngestionController controller;

    @BeforeEach
    void setUp() {
        store = mock(SyncStore.class);
        properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setConnectorToken(TOKEN);
        controller = new ConnectorIngestionController(store, properties);
    }

    private SyncEvent event(String origin) {
        return new SyncEvent(UUID.randomUUID(), origin, "Patient", "patient-uuid",
                "UPSERT", null, Map.of("uuid", "patient-uuid"), List.of());
    }

    @Test
    void acceptsEventFromAnyConnectorUsingCommonContract() {
        when(store.enqueue(any(SyncEvent.class))).thenReturn(true);

        var response = controller.accept("debezium-mysql", "Bearer " + TOKEN, event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getBody()).containsEntry("connectorId", "debezium-mysql");
        verify(store).enqueue(any(SyncEvent.class));
    }

    @Test
    void acceptsLegacyOpenMrsTokenWhenConnectorTokenIsNotConfigured() {
        properties.setConnectorToken(null);
        properties.setAdapterToken(TOKEN);
        when(store.enqueue(any(SyncEvent.class))).thenReturn(true);

        var response = controller.accept("openmrs-omod", "Bearer " + TOKEN, event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        verify(store).enqueue(any(SyncEvent.class));
    }

    @Test
    void rejectsInvalidConnectorCredentials() {
        var response = controller.accept("atomfeed", "Bearer wrong", event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(store);
    }

    @Test
    void rejectsOriginThatDoesNotMatchLocalSite() {
        var response = controller.accept("rest-fhir", "Bearer " + TOKEN, event("clinic-b"));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(store);
    }

    @Test
    void rejectsMalformedConnectorId() {
        var response = controller.accept("../openmrs", "Bearer " + TOKEN, event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(store);
    }

    @Test
    void acknowledgesDuplicateEventIdempotently() {
        when(store.enqueue(any(SyncEvent.class))).thenReturn(false);

        var response = controller.accept("openmrs-omod", "Bearer " + TOKEN, event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(store).enqueue(any(SyncEvent.class));
    }
}
