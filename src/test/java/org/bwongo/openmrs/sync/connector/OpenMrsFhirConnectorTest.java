package org.bwongo.openmrs.sync.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.FhirSourceCheckpointService;
import org.bwongo.openmrs.sync.service.FhirBundleStore;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenMrsFhirConnectorTest {
    private SyncProperties properties() {
        SyncProperties p = new SyncProperties();
        p.setSiteId("site-a");
        p.setOpenmrsFhirConnectorId("openmrs-fhir");
        p.setOpenmrsFhirBaseUrl("https://emr.example.org/openmrs/ws/fhir2/R4");
        p.setOpenmrsFhirUsername("admin");
        p.setOpenmrsFhirPassword("test-password");
        p.setOpenmrsFhirPageSize(100);
        p.setOpenmrsFhirPatientUuids("11111111-1111-4111-8111-111111111111");
        return p;
    }

    private OpenMrsFhirConnector connector(SyncProperties properties, ConnectorRegistryService registry,
            FhirSourceCheckpointService checkpoints, SyncStore store, RestClient.Builder builder) {
        return connector(properties, registry, checkpoints, store, mock(FhirBundleStore.class), builder);
    }

    private OpenMrsFhirConnector connector(SyncProperties properties, ConnectorRegistryService registry,
            FhirSourceCheckpointService checkpoints, SyncStore store, FhirBundleStore bundleStore,
            RestClient.Builder builder) {
        return new OpenMrsFhirConnector(properties, registry, checkpoints, store, bundleStore,
                builder, new ObjectMapper());
    }

    private MockRestServiceServer server(RestClient.Builder builder, String response) {
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/openmrs/ws/fhir2/R4/Patient?")))
                .andRespond(withSuccess(response, MediaType.parseMediaType("application/fhir+json")));
        return server;
    }

    private String patientBundle(String entries) {
        return """
            {"resourceType":"Bundle","type":"searchset","entry":[%s]}
            """.formatted(entries);
    }

    private String patientEntry() {
        return """
            {"resource":{"resourceType":"Patient","id":"11111111-1111-4111-8111-111111111111",
              "meta":{"versionId":"7","lastUpdated":"2026-12-29T10:00:00Z"},"active":true}}
            """;
    }

    @Test
    void extractsFhirResourceAndAdvancesOnlyItsResourceCheckpointAfterCompleteBundle() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        when(checkpoints.get("openmrs-fhir", "Patient")).thenReturn(Instant.parse("2026-12-28T00:00:00Z"));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = server(builder, patientBundle(patientEntry()));

        connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        var captor = org.mockito.ArgumentCaptor.forClass(org.bwongo.openmrs.sync.model.SyncEvent.class);
        verify(store).enqueue(captor.capture());
        assertThat(captor.getValue().originSiteId()).isEqualTo("site-a");
        assertThat(captor.getValue().resourceType()).isEqualTo("Patient");
        assertThat(captor.getValue().resourceUuid()).isEqualTo("11111111-1111-4111-8111-111111111111");
        assertThat(captor.getValue().baseVersion()).isEqualTo("7");
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Encounter"), any(Instant.class));
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Observation"), any(Instant.class));
    }

    @Test
    void ignoresIncludedResourcesInsteadOfEnqueuingThemAsSearchMatches() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        String includedObservation = """
            {"search":{"mode":"include"},"resource":{"resourceType":"Observation","id":"obs-1",
              "meta":{"lastUpdated":"2026-12-29T10:00:00Z"}}}
            """;
        MockRestServiceServer server = server(builder, patientBundle(includedObservation));

        connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verifyNoInteractions(store);
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

    @Test
    void rejectsWrongResourceTypeWithoutAdvancingCheckpoint() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        String wrongType = """
            {"resource":{"resourceType":"Observation","id":"obs-1",
              "meta":{"lastUpdated":"2026-12-29T10:00:00Z"}}}
            """;
        MockRestServiceServer server = server(builder, patientBundle(wrongType));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("search returned resourceType Observation");

        server.verify();
        verifyNoInteractions(store);
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

    @Test
    void rejectsMalformedBundleEntryInsteadOfSilentlySkippingIt() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = server(builder, patientBundle("\"not-an-entry\""));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("malformed entry");

        server.verify();
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

    @Test
    void doesNotAdvanceCheckpointWhenDurableEnqueueFails() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        doThrow(new IllegalStateException("database unavailable")).when(store).enqueue(any());
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = server(builder, patientBundle(patientEntry()));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("database unavailable");

        server.verify();
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

    @Test
    void advancesCheckpointForAlreadyDurableDuplicateEvent() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        when(store.enqueue(any())).thenReturn(false);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = server(builder, patientBundle(patientEntry()));

        connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verify(store).enqueue(any());
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

    @Test
    void rejectsPaginationLinkOutsideConfiguredFhirEndpointWithoutAdvancingCheckpoint() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        when(checkpoints.get("openmrs-fhir", "Patient")).thenReturn(null);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/openmrs/ws/fhir2/R4/Patient?")))
                .andRespond(withSuccess("""
                    {"resourceType":"Bundle","type":"searchset","entry":[],
                     "link":[{"relation":"next","url":"https://attacker.example/steal"}]}
                    """, MediaType.parseMediaType("application/fhir+json")));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configured OpenMRS FHIR endpoint");

        server.verify();
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
        verifyNoInteractions(store);
    }

    @Test
    void scheduledPollRequiresARegisteredRestFhirConnectorType() {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirEnabled(true);
        properties.setOpenmrsFhirConnectorToken("connector-token");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        when(registry.authenticate("openmrs-fhir", "connector-token", "REST_FHIR")).thenReturn(false);

        connector(properties, registry, checkpoints, store, RestClient.builder()).pollOnce();

        verify(registry).authenticate("openmrs-fhir", "connector-token", "REST_FHIR");
        verifyNoInteractions(checkpoints, store);
    }
    @Test
    void scheduledPollExtractsAllConfiguredClinicalResourceTypes() {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirEnabled(true);
        properties.setOpenmrsFhirConnectorToken("connector-token");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        when(registry.authenticate("openmrs-fhir", "connector-token", "REST_FHIR")).thenReturn(true);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        for (int i = 0; i < 3; i++) {
            server.expect(requestTo(org.hamcrest.Matchers.containsString("/openmrs/ws/fhir2/R4/")))
                    .andRespond(withSuccess("{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                            MediaType.parseMediaType("application/fhir+json")));
        }

        connector(properties, registry, checkpoints, store, builder).pollOnce();

        server.verify();
        for (String resourceType : java.util.List.of("Patient", "Encounter", "Observation")) {
            verify(checkpoints).get("openmrs-fhir", resourceType);
            verify(checkpoints).advance(eq("openmrs-fhir"), eq(resourceType), any(Instant.class));
        }
        verifyNoInteractions(store);
    }

    @Test
    void allowsDirectPollingOfEncounterAndObservationWithIndependentCheckpoints() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        for (String resourceType : java.util.List.of("Encounter", "Observation")) {
            server.expect(requestTo(org.hamcrest.Matchers.containsString(
                    "/openmrs/ws/fhir2/R4/" + resourceType + "?")))
                    .andRespond(withSuccess("{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                            MediaType.parseMediaType("application/fhir+json")));
        }

        var connector = connector(properties, registry, checkpoints, store, builder);
        connector.pollResource("Encounter", URI.create(properties.getOpenmrsFhirBaseUrl()));
        connector.pollResource("Observation", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Encounter"), any(Instant.class));
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Observation"), any(Instant.class));
    }

    @Test
    void rejectsMalformedPaginationLinkInsteadOfAdvancingPatientCheckpoint() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/openmrs/ws/fhir2/R4/Patient?")))
                .andRespond(withSuccess("""
                    {"resourceType":"Bundle","type":"searchset","entry":[],"link":["malformed"]}
                    """, MediaType.parseMediaType("application/fhir+json")));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("malformed link");

        server.verify();
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
        verifyNoInteractions(store);
    }


    @Test
    void refusesToPollWhenPatientUuidAllowlistIsEmpty() {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirPatientUuids("");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, RestClient.builder())
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refusing unrestricted FHIR extraction");
        verifyNoInteractions(checkpoints, store);
    }

    @Test
    void refusesUnsupportedResourceTypesUnderPatientAllowlist() {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirResources("Condition");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, RestClient.builder())
                .pollResource("Condition", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("supports only Patient, Encounter and Observation");
        verifyNoInteractions(checkpoints, store);
    }

    @Test
    void queriesEncounterAndObservationByAllowlistedPatientUuid() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String uuid = "11111111-1111-4111-8111-111111111111";
        for (String resource : java.util.List.of("Encounter", "Observation")) {
            server.expect(requestTo(org.hamcrest.Matchers.allOf(
                    org.hamcrest.Matchers.containsString("/" + resource + "?"),
                    org.hamcrest.Matchers.containsString("patient=" + uuid))))
                    .andRespond(withSuccess("{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                            MediaType.parseMediaType("application/fhir+json")));
        }

        var connector = connector(properties, registry, checkpoints, store, builder);
        connector.pollResource("Encounter", URI.create(properties.getOpenmrsFhirBaseUrl()));
        connector.pollResource("Observation", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
    }

    @Test
    void rejectsEncounterOutsideConfiguredPatientEvenIfServerReturnsIt() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/Encounter?")))
                .andRespond(withSuccess("""
                    {"resourceType":"Bundle","type":"searchset","entry":[
                      {"resource":{"resourceType":"Encounter","id":"enc-1",
                       "meta":{"lastUpdated":"2026-12-29T10:00:00Z"},
                       "subject":{"reference":"Patient/22222222-2222-4222-8222-222222222222"}}}]}
                    """, MediaType.parseMediaType("application/fhir+json")));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, builder)
                .pollResource("Encounter", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside configured patient UUID allowlist");
        server.verify();
        verifyNoInteractions(store);
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Encounter"), any(Instant.class));
    }

    @Test
    void rejectsInvalidPatientUuidBeforeAnyFhirRequest() {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirPatientUuids("not-a-uuid");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, RestClient.builder())
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid OpenMRS patient UUID");
        verifyNoInteractions(checkpoints, store);
    }


    @Test
    void queriesPatientByExactAllowlistedUuid() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.allOf(
                org.hamcrest.Matchers.containsString("/Patient?"),
                org.hamcrest.Matchers.containsString("_id=11111111-1111-4111-8111-111111111111"))))
                .andRespond(withSuccess(patientBundle(patientEntry()),
                        MediaType.parseMediaType("application/fhir+json")));

        connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verify(store).enqueue(any());
    }

    @Test
    void checkpointWaitsUntilEveryAllowlistedPatientQueryCompletes() throws Exception {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirPatientUuids(
                "11111111-1111-4111-8111-111111111111,22222222-2222-4222-8222-222222222222");
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("_id=11111111-1111-4111-8111-111111111111")))
                .andRespond(withSuccess("{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                        MediaType.parseMediaType("application/fhir+json")));
        server.expect(requestTo(org.hamcrest.Matchers.containsString("_id=22222222-2222-4222-8222-222222222222")))
                .andRespond(withSuccess("{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                        MediaType.parseMediaType("application/fhir+json")));

        connector(properties, registry, checkpoints, store, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }



    @Test
    void optionallyStoresExactOriginalBundleResponseBytesWithoutChangingEventPipeline() throws Exception {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirBundleTransferEnabled(true);
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        FhirBundleStore bundleStore = mock(FhirBundleStore.class);
        RestClient.Builder builder = RestClient.builder();
        String response = patientBundle(patientEntry());
        MockRestServiceServer server = server(builder, response);

        connector(properties, registry, checkpoints, store, bundleStore, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        verify(bundleStore).enqueue(eq("openmrs-fhir"), eq("Patient"),
                eq("11111111-1111-4111-8111-111111111111"), eq(1),
                argThat(bytes -> java.util.Arrays.equals(bytes,
                        response.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        verify(store).enqueue(any());
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }



    @Test
    void doesNotAdvanceCheckpointWhenRawBundlePageCannotBePersisted() throws Exception {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirBundleTransferEnabled(true);
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        FhirBundleStore bundleStore = mock(FhirBundleStore.class);
        when(bundleStore.enqueue(anyString(), anyString(), anyString(), anyInt(), any(byte[].class)))
                .thenThrow(new IllegalStateException("bundle database unavailable"));
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = server(builder, patientBundle(patientEntry()));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, bundleStore, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bundle database unavailable");

        server.verify();
        verify(store).enqueue(any());
        verify(bundleStore).enqueue(eq("openmrs-fhir"), eq("Patient"),
                eq("11111111-1111-4111-8111-111111111111"), eq(1), any(byte[].class));
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }



    @Test
    void persistsEachPaginationPageSeparatelyAndWaitsForTheLastPageBeforeCheckpoint() throws Exception {
        SyncProperties properties = properties();
        properties.setOpenmrsFhirBundleTransferEnabled(true);
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        FhirBundleStore bundleStore = mock(FhirBundleStore.class);
        when(bundleStore.enqueue(anyString(), anyString(), anyString(), anyInt(), any(byte[].class)))
                .thenReturn(new FhirBundleStore.BundleReceipt("first-page", "a".repeat(64), true, 1))
                .thenThrow(new IllegalStateException("second page persistence failed"));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/Patient?")))
                .andRespond(withSuccess("""
                        {"resourceType":"Bundle","type":"searchset","entry":[],
                         "link":[{"relation":"next","url":"https://emr.example.org/openmrs/ws/fhir2/R4/Patient?_page=2"}]}
                        """, MediaType.parseMediaType("application/fhir+json")));
        server.expect(requestTo("https://emr.example.org/openmrs/ws/fhir2/R4/Patient?_page=2"))
                .andRespond(withSuccess(
                        "{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[]}",
                        MediaType.parseMediaType("application/fhir+json")));

        assertThatThrownBy(() -> connector(properties, registry, checkpoints, store, bundleStore, builder)
                .pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("second page persistence failed");

        server.verify();
        var sequenceCaptor = org.mockito.ArgumentCaptor.forClass(Integer.class);
        verify(bundleStore, times(2)).enqueue(eq("openmrs-fhir"), eq("Patient"),
                eq("11111111-1111-4111-8111-111111111111"), sequenceCaptor.capture(), any(byte[].class));
        assertThat(sequenceCaptor.getAllValues()).containsExactly(1, 2);
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
    }

}