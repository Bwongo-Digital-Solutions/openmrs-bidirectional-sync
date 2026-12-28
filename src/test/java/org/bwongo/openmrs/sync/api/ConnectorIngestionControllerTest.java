package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ConnectorIngestionControllerTest {
    private static final String TOKEN="connector-secret-with-at-least-32-characters";
    private SyncStore store;
    private ConnectorRegistryService registry;
    private ConnectorIngestionController controller;
    private SyncEvent event(String origin) {
        return new SyncEvent(UUID.randomUUID(),origin,"Patient","patient-uuid","UPSERT",null,Map.of("uuid","patient-uuid"),List.of());
    }
    @BeforeEach void setUp() {
        store=mock(SyncStore.class); registry=mock(ConnectorRegistryService.class);
        SyncProperties properties=new SyncProperties(); properties.setSiteId("clinic-a");
        controller=new ConnectorIngestionController(store,properties,registry);
        when(registry.authenticate("debezium-mysql",TOKEN)).thenReturn(true);
    }
    @Test void acceptsRegisteredConnectorAndPassesCursorForAtomicCommit() {
        SyncEvent event=event("clinic-a"); when(registry.accept("debezium-mysql",event,"binlog.00001:123",store)).thenReturn(true);
        var response=controller.accept("debezium-mysql","Bearer "+TOKEN,"binlog.00001:123",event);
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        verify(registry).accept("debezium-mysql",event,"binlog.00001:123",store);
    }
    @Test void rejectsUnknownOrDisabledConnectorCredentials() {
        when(registry.authenticate("atomfeed",TOKEN)).thenReturn(false);
        var response=controller.accept("atomfeed","Bearer "+TOKEN,null,event("clinic-a"));
        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verify(registry,never()).accept(anyString(),any(),any(),any());
    }
    @Test void rejectsOriginMismatch() {
        var response=controller.accept("debezium-mysql","Bearer "+TOKEN,null,event("clinic-b"));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verify(registry,never()).accept(anyString(),any(),any(),any());
    }
    @Test void rejectsMalformedConnectorId() {
        var response=controller.accept("../openmrs","Bearer "+TOKEN,null,event("clinic-a"));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }
    @Test void acknowledgesDuplicateWithoutCheckpointAdvance() {
        SyncEvent event=event("clinic-a"); when(registry.accept("debezium-mysql",event,null,store)).thenReturn(false);
        var response=controller.accept("debezium-mysql","Bearer "+TOKEN,null,event);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
    }
}