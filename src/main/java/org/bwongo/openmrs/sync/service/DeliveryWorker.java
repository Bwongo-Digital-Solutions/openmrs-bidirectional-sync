package org.bwongo.openmrs.sync.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class DeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    private final DeliveryQueue queue;
    private final RestClient http;
    private final ObjectMapper json;
    private final SyncProperties properties;

    public DeliveryWorker(DeliveryQueue queue, RestClient.Builder builder,
                          ObjectMapper json, SyncProperties properties) {
        this.queue = queue;
        this.http = builder.build();
        this.json = json;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${sync.delivery-interval-ms:5000}")
    public void deliverPendingEvents() {
        List<DeliveryQueue.DeliveryTask> tasks = queue.claimBatch(50);
        if (!tasks.isEmpty()) log.info("Claimed {} outbound delivery task(s)", tasks.size());
        for (DeliveryQueue.DeliveryTask task : tasks) {
            try {
                Map<String, Object> payload = json.readValue(task.payload(),
                        new TypeReference<Map<String, Object>>() {});
                List<String> visited = json.readValue(task.visitedSites(),
                        new TypeReference<List<String>>() {});
                SyncEvent event = new SyncEvent(UUID.fromString(task.eventId()),
                        task.originSiteId(), task.resourceType(), task.resourceUuid(),
                        task.operation(), task.baseVersion(), payload, visited);
                String baseUrl = task.baseUrl().replaceAll("/+$", "");
                URI target = URI.create(baseUrl + "/api/v1/peers/"
                        + task.originSiteId() + "/events");
                http.post().uri(target)
                        .headers(headers -> headers.setBearerAuth(task.sharedToken()))
                        .body(event)
                        .retrieve()
                        .toBodilessEntity();
                queue.delivered(task);
                log.info("Delivered sync event {} to peer {}", task.eventId(), task.peerSiteId());
            } catch (Exception ex) {
                log.warn("Delivery of sync event {} to peer {} failed: {}", task.eventId(), task.peerSiteId(), ex.toString());
                queue.failed(task, ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                        properties.getMaxAttempts());
            }
        }
    }
}
