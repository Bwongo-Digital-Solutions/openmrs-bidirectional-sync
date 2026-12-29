package org.bwongo.openmrs.sync.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenMrsAtomFeedConnectorTest {
    @Test
    void readsAtomEntryFetchesRestResourceAndSubmitsStableEventAndCursor() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setOpenmrsAtomfeedEnabled(true);
        properties.setOpenmrsAtomfeedConnectorId("openmrs-atomfeed");
        properties.setOpenmrsAtomfeedConnectorToken("connector-token");
        properties.setOpenmrsAtomfeedFeedUrl("https://emr.example.org/openmrs/ws/atomfeed/patient/recent");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        SyncStore store = mock(SyncStore.class);
        when(registry.sourceCursor("openmrs-atomfeed")).thenReturn(null);
        when(registry.authenticate("openmrs-atomfeed", "connector-token")).thenReturn(true);
        when(registry.accept(eq("openmrs-atomfeed"), any(), eq("entry-1"), same(store))).thenReturn(true);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String feed = """
                <?xml version="1.0" encoding="UTF-8"?>
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry>
                    <id>entry-1</id><updated>2026-12-28T10:00:00Z</updated>
                    <category term="patient"/>
                    <content type="application/vnd.openmrs+json"><![CDATA[/openmrs/ws/rest/v1/patient/patient-uuid?v=full]]></content>
                  </entry>
                </feed>
                """;
        server.expect(requestTo("https://emr.example.org/openmrs/ws/atomfeed/patient/recent"))
                .andRespond(withSuccess(feed, MediaType.APPLICATION_XML));
        server.expect(requestTo("https://emr.example.org/openmrs/ws/rest/v1/patient/patient-uuid?v=full"))
                .andRespond(withSuccess("{\"uuid\":\"patient-uuid\",\"display\":\"Test Patient\"}", MediaType.APPLICATION_JSON));

        OpenMrsAtomFeedConnector connector = new OpenMrsAtomFeedConnector(
                properties, registry, store, builder, new ObjectMapper());
        connector.processFeed(properties.getOpenmrsAtomfeedFeedUrl());

        server.verify();
        var captor = org.mockito.ArgumentCaptor.forClass(org.bwongo.openmrs.sync.model.SyncEvent.class);
        verify(registry).accept(eq("openmrs-atomfeed"), captor.capture(), eq("entry-1"), same(store));
        assertThat(captor.getValue().originSiteId()).isEqualTo("clinic-a");
        assertThat(captor.getValue().resourceType()).isEqualTo("Patient");
        assertThat(captor.getValue().resourceUuid()).isEqualTo("patient-uuid");
        assertThat(captor.getValue().payload()).containsEntry("uuid", "patient-uuid");
        assertThat(captor.getValue().eventId()).isEqualTo(UUID.nameUUIDFromBytes("openmrs-atomfeed:entry-1".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsResourceLinksThatEscapeConfiguredOpenMrsOrigin() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setOpenmrsAtomfeedConnectorId("openmrs-atomfeed");
        properties.setOpenmrsAtomfeedFeedUrl("https://emr.example.org/openmrs/ws/atomfeed/patient/recent");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        when(registry.sourceCursor("openmrs-atomfeed")).thenReturn(null);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String feed = """
                <feed xmlns="http://www.w3.org/2005/Atom"><entry><id>entry-2</id>
                <category term="patient"/><content>https://attacker.example/steal</content></entry></feed>
                """;
        server.expect(requestTo("https://emr.example.org/openmrs/ws/atomfeed/patient/recent"))
                .andRespond(withSuccess(feed, MediaType.APPLICATION_XML));
        OpenMrsAtomFeedConnector connector = new OpenMrsAtomFeedConnector(properties, registry,
                mock(SyncStore.class), builder, new ObjectMapper());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> connector.processFeed(properties.getOpenmrsAtomfeedFeedUrl()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configured OpenMRS origin");
        server.verify();
    }
    @Test
    void selectsResourceCategoryWhenActionCategoryAppearsFirst() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setOpenmrsAtomfeedConnectorId("openmrs-atomfeed");
        properties.setOpenmrsAtomfeedFeedUrl("https://emr.example.org/openmrs/ws/atomfeed/patient/recent");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        SyncStore store = mock(SyncStore.class);
        when(registry.sourceCursor("openmrs-atomfeed")).thenReturn(null);
        when(registry.accept(eq("openmrs-atomfeed"), any(), eq("entry-created"), same(store))).thenReturn(true);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String feed = """
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry>
                    <id>entry-created</id><updated>2026-12-28T10:00:00Z</updated>
                    <category term="CREATED"/><category term="patient"/>
                    <content><![CDATA[/openmrs/ws/rest/v1/patient/patient-uuid?v=full]]></content>
                  </entry>
                </feed>
                """;
        server.expect(requestTo("https://emr.example.org/openmrs/ws/atomfeed/patient/recent"))
                .andRespond(withSuccess(feed, MediaType.APPLICATION_XML));
        server.expect(requestTo("https://emr.example.org/openmrs/ws/rest/v1/patient/patient-uuid?v=full"))
                .andRespond(withSuccess("{\"uuid\":\"patient-uuid\"}", MediaType.APPLICATION_JSON));

        OpenMrsAtomFeedConnector connector = new OpenMrsAtomFeedConnector(
                properties, registry, store, builder, new ObjectMapper());
        connector.processFeed(properties.getOpenmrsAtomfeedFeedUrl());

        var captor = org.mockito.ArgumentCaptor.forClass(org.bwongo.openmrs.sync.model.SyncEvent.class);
        verify(registry).accept(eq("openmrs-atomfeed"), captor.capture(), eq("entry-created"), same(store));
        assertThat(captor.getValue().resourceType()).isEqualTo("Patient");
        server.verify();
    }

    @Test
    void refusesVoidAndDeleteActionsWithoutAdvancingCheckpoint() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setSiteId("clinic-a");
        properties.setOpenmrsAtomfeedConnectorId("openmrs-atomfeed");
        properties.setOpenmrsAtomfeedFeedUrl("https://emr.example.org/openmrs/ws/atomfeed/patient/recent");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        SyncStore store = mock(SyncStore.class);
        when(registry.sourceCursor("openmrs-atomfeed")).thenReturn(null);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String feed = """
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry><id>entry-voided</id><category term="patient"/>
                    <category term="VOIDED"/>
                    <content><![CDATA[/openmrs/ws/rest/v1/patient/patient-uuid?v=full]]></content>
                  </entry>
                </feed>
                """;
        server.expect(requestTo("https://emr.example.org/openmrs/ws/atomfeed/patient/recent"))
                .andRespond(withSuccess(feed, MediaType.APPLICATION_XML));

        OpenMrsAtomFeedConnector connector = new OpenMrsAtomFeedConnector(
                properties, registry, store, builder, new ObjectMapper());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> connector.processFeed(properties.getOpenmrsAtomfeedFeedUrl()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("checkpoint was not advanced");
        verify(registry, never()).accept(anyString(), any(), anyString(), any());
        server.verify();
    }

}
