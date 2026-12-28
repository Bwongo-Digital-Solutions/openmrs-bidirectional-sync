package org.bwongo.openmrs.sync.connector;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.SyncStore.InboxWorkItem;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.assertj.core.api.Assertions.*;

class OpenMrsRestDestinationConnectorTest {
    private SyncProperties properties() {
        SyncProperties p = new SyncProperties();
        p.setOpenmrsRestBaseUrl("https://target.example.org/openmrs/ws/rest/v1");
        p.setOpenmrsRestUsername("sync-user");
        p.setOpenmrsRestPassword("sync-password");
        p.setOpenmrsRestResourceAllowlist("Patient,Person,Encounter,Obs");
        return p;
    }

    @Test
    void createsMissingPatientThroughRestApiAndPreservesUuid() {
        SyncProperties p = properties();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://target.example.org/openmrs/ws/rest/v1/patient/patient-uuid"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND));
        server.expect(requestTo("https://target.example.org/openmrs/ws/rest/v1/patient"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(content().json("{\"uuid\":\"patient-uuid\",\"gender\":\"F\"}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new OpenMrsRestDestinationConnector(p, builder).apply(new InboxWorkItem("event-1", "site-a",
                "Patient", "patient-uuid", "UPSERT", null, Map.of("uuid", "patient-uuid", "gender", "F", "display", "ignored"), 1));
        server.verify();
    }

    @Test
    void updatesExistingObservationUsingOpenMrsPartialUpdatePost() {
        SyncProperties p = properties();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://target.example.org/openmrs/ws/rest/v1/obs/obs-uuid"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://target.example.org/openmrs/ws/rest/v1/obs/obs-uuid"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(content().json("{\"value\":37.2}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new OpenMrsRestDestinationConnector(p, builder).apply(new InboxWorkItem("event-2", "site-a",
                "Obs", "obs-uuid", "UPSERT", null, Map.of("uuid", "obs-uuid", "value", 37.2, "display", "ignored"), 1));
        server.verify();
    }

    @Test
    void rejectsUnallowlistedTypesAndDisablesUnvalidatedDeleteAndVoidOperations() {
        SyncProperties p = properties();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var connector = new OpenMrsRestDestinationConnector(p, builder);
        assertThatThrownBy(() -> connector.apply(new InboxWorkItem("event-3", "site-a",
                "User", "user-uuid", "UPSERT", null, Map.of("uuid", "user-uuid"), 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not enabled");
        assertThatThrownBy(() -> connector.apply(new InboxWorkItem("event-4", "site-a",
                "Patient", "patient-uuid", "VOID", null, Map.of("voidReason", "test"), 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("DELETE/VOID is disabled");
        assertThatThrownBy(() -> connector.apply(new InboxWorkItem("event-5", "site-a",
                "Patient", "patient-uuid", "DELETE", null, Map.of(), 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("DELETE/VOID is disabled");
        server.verify();
    }
}