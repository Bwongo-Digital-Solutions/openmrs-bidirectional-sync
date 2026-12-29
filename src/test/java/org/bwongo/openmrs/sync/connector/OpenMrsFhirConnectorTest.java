package org.bwongo.openmrs.sync.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.FhirSourceCheckpointService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Instant;
import java.util.Map;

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
        return p;
    }

    @Test
    void extractsFhirResourceAndAdvancesOnlyItsResourceCheckpointAfterCompleteBundle() throws Exception {
        SyncProperties properties = properties();
        ConnectorRegistryService registry = mock(ConnectorRegistryService.class);
        FhirSourceCheckpointService checkpoints = mock(FhirSourceCheckpointService.class);
        SyncStore store = mock(SyncStore.class);
        when(checkpoints.get("openmrs-fhir", "Patient")).thenReturn(Instant.parse("2026-12-28T00:00:00Z"));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.containsString("/openmrs/ws/fhir2/R4/Patient?")))
                .andRespond(withSuccess("""
                    {
                      "resourceType":"Bundle",
                      "type":"searchset",
                      "total":1,
                      "entry":[{
                        "resource":{
                          "resourceType":"Patient",
                          "id":"patient-uuid",
                          "meta":{"versionId":"7","lastUpdated":"2026-12-29T10:00:00Z"},
                          "active":true
                        }
                      }]
                    }
                    """, MediaType.parseMediaType("application/fhir+json")));

        OpenMrsFhirConnector connector = new OpenMrsFhirConnector(properties, registry, checkpoints,
                store, builder, new ObjectMapper());
        connector.pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl()));

        server.verify();
        var captor = org.mockito.ArgumentCaptor.forClass(org.bwongo.openmrs.sync.model.SyncEvent.class);
        verify(store).enqueue(captor.capture());
        assertThat(captor.getValue().originSiteId()).isEqualTo("site-a");
        assertThat(captor.getValue().resourceType()).isEqualTo("Patient");
        assertThat(captor.getValue().resourceUuid()).isEqualTo("patient-uuid");
        assertThat(captor.getValue().baseVersion()).isEqualTo("7");
        verify(checkpoints).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Encounter"), any(Instant.class));
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Observation"), any(Instant.class));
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
                    {
                      "resourceType":"Bundle","type":"searchset","entry":[],
                      "link":[{"relation":"next","url":"https://attacker.example/steal"}]
                    }
                    """, MediaType.parseMediaType("application/fhir+json")));

        OpenMrsFhirConnector connector = new OpenMrsFhirConnector(properties, registry, checkpoints,
                store, builder, new ObjectMapper());
        assertThatThrownBy(() -> connector.pollResource("Patient", URI.create(properties.getOpenmrsFhirBaseUrl())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configured OpenMRS FHIR endpoint");

        server.verify();
        verify(checkpoints, never()).advance(eq("openmrs-fhir"), eq("Patient"), any(Instant.class));
        verifyNoInteractions(store);
    }
}
