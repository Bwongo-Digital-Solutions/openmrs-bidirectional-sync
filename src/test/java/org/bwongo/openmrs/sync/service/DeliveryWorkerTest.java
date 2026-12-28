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
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DeliveryWorkerTest {
    private DeliveryQueue queue;
    private SyncProperties properties;
    private MockRestServiceServer server;
    private DeliveryWorker worker;

    @BeforeEach
    void setUp() {
        queue = mock(DeliveryQueue.class);
        properties = new SyncProperties();
        properties.setMaxAttempts(12);

        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        worker = new DeliveryWorker(queue, builder, new ObjectMapper(), properties);
    }

    @Test
    void postsEventToPeerWithPeerBearerTokenAndMarksDeliveryComplete() {
        DeliveryQueue.DeliveryTask task = task();
        when(queue.claimBatch(50)).thenReturn(List.of(task));

        server.expect(requestTo("https://site-b.example.org/api/v1/peers/site-a/events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer peer-shared-secret"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "eventId": "%s",
                          "originSiteId": "site-a",
                          "resourceType": "Patient",
                          "resourceUuid": "patient-123",
                          "operation": "UPSERT",
                          "baseVersion": "4",
                          "payload": {"uuid":"patient-123"},
                          "visitedSites": ["site-a"]
                        }
                        """.formatted(task.eventId())))
                .andRespond(withSuccess("{\"stored\":true}", MediaType.APPLICATION_JSON));

        worker.deliverPendingEvents();

        server.verify();
        verify(queue).delivered(task);
        verify(queue, never()).failed(any(), anyString(), anyInt());
    }

    @Test
    void treatsDuplicateAcknowledgementAsSuccessfulAndRetriesOnNetworkFailure() {
        DeliveryQueue.DeliveryTask duplicate = task();
        when(queue.claimBatch(50)).thenReturn(List.of(duplicate));
        server.expect(requestTo("https://site-b.example.org/api/v1/peers/site-a/events"))
                .andRespond(withSuccess("{\"stored\":false}", MediaType.APPLICATION_JSON));

        worker.deliverPendingEvents();

        server.verify();
        verify(queue).delivered(duplicate);

        reset(queue);
        MockRestServiceServer failingServer = MockRestServiceServer.bindTo(RestClient.builder()).build();
        RestClient.Builder failingBuilder = RestClient.builder();
        failingServer = MockRestServiceServer.bindTo(failingBuilder).build();
        DeliveryWorker failingWorker = new DeliveryWorker(queue, failingBuilder, new ObjectMapper(), properties);
        when(queue.claimBatch(50)).thenReturn(List.of(duplicate));
        failingServer.expect(requestTo("https://site-b.example.org/api/v1/peers/site-a/events"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));

        failingWorker.deliverPendingEvents();

        failingServer.verify();
        verify(queue).failed(eq(duplicate), contains("ServiceUnavailable"), eq(12));
        verify(queue, never()).delivered(duplicate);
    }

    private DeliveryQueue.DeliveryTask task() {
        return new DeliveryQueue.DeliveryTask(
                UUID.randomUUID().toString(), "site-a", "Patient", "patient-123",
                "UPSERT", "4", "{\"uuid\":\"patient-123\"}", "[\"site-a\"]",
                "site-b", "https://site-b.example.org/", "peer-shared-secret", 1);
    }
}
