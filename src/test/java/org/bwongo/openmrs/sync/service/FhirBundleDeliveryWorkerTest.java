package org.bwongo.openmrs.sync.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class FhirBundleDeliveryWorkerTest {
    private FhirBundleDeliveryQueue queue;
    private SyncProperties properties;
    private MockRestServiceServer server;
    private FhirBundleDeliveryWorker worker;

    @BeforeEach
    void setUp() {
        queue = mock(FhirBundleDeliveryQueue.class);
        properties = new SyncProperties();
        properties.setSiteId("relay-site");
        properties.setMaxAttempts(12);
        properties.setOpenmrsFhirBundleTransferEnabled(true);

        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        worker = new FhirBundleDeliveryWorker(queue, builder, new ObjectMapper(), properties);
    }

    @Test
    void doesNotClaimOrSendBundlesWhenTransportIsDisabled() {
        properties.setOpenmrsFhirBundleTransferEnabled(false);

        worker.deliverPendingBundles();

        verifyNoInteractions(queue);
        server.verify();
    }

    @Test
    void postsOriginalBundleBytesToImmediatePeerWithOriginAndRouteMetadata() {
        byte[] payload = new byte[] { 0x7b, 0x22, (byte) 0xff, 0x00, 0x7d };
        var task = new FhirBundleDeliveryQueue.BundleDeliveryTask(
                UUID.randomUUID().toString(), "origin-site", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", 2, payload,
                "a".repeat(64), "[\"origin-site\",\"relay-site\"]",
                "destination-site", "https://destination.example.org/", "peer-shared-secret", 1);
        when(queue.claimBatch(50)).thenReturn(List.of(task));

        server.expect(requestTo("https://destination.example.org/api/v1/peers/relay-site/bundles"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer peer-shared-secret"))
                .andExpect(header("X-Sync-Bundle-Id", task.bundleId()))
                .andExpect(header("X-Sync-Origin-Site-Id", "origin-site"))
                .andExpect(header("X-Sync-Connector-Id", "openmrs-fhir"))
                .andExpect(header("X-Sync-Resource-Type", "Patient"))
                .andExpect(header("X-Sync-Page-Sequence", "2"))
                .andExpect(header("X-Sync-Visited-Sites", "origin-site,relay-site"))
                .andExpect(header("X-Content-SHA256", "a".repeat(64)))
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("application/fhir+json")))
                .andExpect(content().bytes(payload))
                .andRespond(withStatus(org.springframework.http.HttpStatus.ACCEPTED));

        worker.deliverPendingBundles();

        server.verify();
        verify(queue).delivered(task);
        verify(queue, never()).failed(any(), anyString(), anyInt());
    }

    @Test
    void retriesBundleDeliveryWhenPeerIsUnavailable() {
        byte[] payload = new byte[] { 0x7b, 0x7d };
        var task = new FhirBundleDeliveryQueue.BundleDeliveryTask(
                UUID.randomUUID().toString(), "origin-site", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", 1, payload,
                "b".repeat(64), "[\"origin-site\"]",
                "destination-site", "https://destination.example.org", "peer-shared-secret", 1);
        when(queue.claimBatch(50)).thenReturn(List.of(task));
        server.expect(requestTo("https://destination.example.org/api/v1/peers/relay-site/bundles"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));

        worker.deliverPendingBundles();

        server.verify();
        verify(queue).failed(eq(task), contains("ServiceUnavailable"), eq(12));
        verify(queue, never()).delivered(task);
    }
}
