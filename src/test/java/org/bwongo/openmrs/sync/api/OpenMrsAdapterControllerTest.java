package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OpenMrsAdapterControllerTest {
    private SyncStore store;
    private SyncProperties properties;
    private OpenMrsAdapterController controller;

    @BeforeEach
    void setUp() {
        store = mock(SyncStore.class);
        properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setAdapterToken("adapter-secret-with-at-least-32-characters");
        controller = new OpenMrsAdapterController(store, properties);
    }

    private SyncEvent event(String origin) {
        return new SyncEvent(UUID.randomUUID(), origin, "Patient",
                "patient-uuid", "UPSERT", null, Map.of("uuid", "patient-uuid"), java.util.List.of());
    }

    @Test
    void acceptsAuthenticatedLocalEvent() {
        when(store.enqueue(any(SyncEvent.class))).thenReturn(true);

        var response = controller.accept("Bearer adapter-secret-with-at-least-32-characters",
                event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        verify(store).enqueue(any(SyncEvent.class));
    }

    @Test
    void rejectsInvalidAdapterToken() {
        var response = controller.accept("Bearer wrong-token", event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(store);
    }

    @Test
    void rejectsEventFromAnotherOriginSite() {
        var response = controller.accept("Bearer adapter-secret-with-at-least-32-characters",
                event("clinic-b"));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(store);
    }

    @Test
    void acknowledgesDuplicateWithoutCreatingAnotherOutboxEntry() {
        when(store.enqueue(any(SyncEvent.class))).thenReturn(false);

        var response = controller.accept("Bearer adapter-secret-with-at-least-32-characters",
                event("clinic-a"));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(store).enqueue(any(SyncEvent.class));
    }
}
