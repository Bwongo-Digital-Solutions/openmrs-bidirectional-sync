package org.bwongo.openmrs.sync.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.List;

/** Sends Bundle payload bytes unchanged to each configured peer independently. */
@Component
public class FhirBundleDeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(FhirBundleDeliveryWorker.class);

    private final FhirBundleDeliveryQueue queue;
    private final RestClient http;
    private final ObjectMapper json;
    private final SyncProperties properties;

    public FhirBundleDeliveryWorker(FhirBundleDeliveryQueue queue, RestClient.Builder builder,
                                    ObjectMapper json, SyncProperties properties) {
        this.queue = queue;
        this.http = builder.build();
        this.json = json;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${sync.delivery-interval-ms:5000}")
    public void deliverPendingBundles() {
        if (!properties.isOpenmrsFhirBundleTransferEnabled()) return;
        List<FhirBundleDeliveryQueue.BundleDeliveryTask> tasks = queue.claimBatch(50);
        if (!tasks.isEmpty()) log.info("Claimed {} outbound FHIR Bundle delivery task(s)", tasks.size());
        for (FhirBundleDeliveryQueue.BundleDeliveryTask task : tasks) {
            try {
                List<String> visited = json.readValue(task.visitedSitesJson(),
                        new TypeReference<List<String>>() {});
                String baseUrl = task.baseUrl().replaceAll("/+$", "");
                URI target = URI.create(baseUrl + "/api/v1/peers/"
                        + properties.getSiteId() + "/bundles");

                http.post().uri(target)
                        .contentType(MediaType.parseMediaType("application/fhir+json"))
                        .accept(MediaType.APPLICATION_JSON)
                        .headers(headers -> {
                            headers.setBearerAuth(task.sharedToken());
                            headers.set("X-Sync-Bundle-Id", task.bundleId());
                            headers.set("X-Sync-Origin-Site-Id", task.originSiteId());
                            headers.set("X-Sync-Connector-Id", task.connectorId());
                            headers.set("X-Sync-Resource-Type", task.resourceType());
                            headers.set("X-Sync-Patient-UUID", task.patientUuid());
                            headers.set("X-Sync-Page-Sequence", Integer.toString(task.pageSequence()));
                            headers.set("X-Sync-Visited-Sites", String.join(",", visited));
                            headers.set("X-Content-SHA256", task.sha256());
                        })
                        .body(task.payload())
                        .retrieve()
                        .toBodilessEntity();

                queue.delivered(task);
                log.info("Delivered FHIR Bundle {} to peer {}", task.bundleId(), task.peerSiteId());
            } catch (Exception ex) {
                log.warn("FHIR Bundle delivery {} to peer {} failed: {}",
                        task.bundleId(), task.peerSiteId(), ex.toString());
                queue.failed(task, ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                        properties.getMaxAttempts());
            }
        }
    }
}
