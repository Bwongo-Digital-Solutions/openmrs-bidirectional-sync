package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.service.SyncStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reports whether configured peers expose a healthy sync-agent endpoint.
 * Reachability is intentionally not described as successful clinical synchronization.
 */
@RestController
@RequestMapping("/api/v1/ops")
public class PeerStatusController {
    private final SyncStore store;
    private final RestClient http;

    public PeerStatusController(SyncStore store, RestClient.Builder builder) {
        this.store = store;
        this.http = builder.build();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        List<Map<String, Object>> peers = new ArrayList<>();
        for (Map<String, Object> peer : store.peers()) {
            String siteId = String.valueOf(peer.get("site_id"));
            String baseUrl = String.valueOf(peer.get("base_url"));
            boolean enabled = Boolean.TRUE.equals(peer.get("enabled"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("siteId", siteId);
            row.put("baseUrl", baseUrl);
            row.put("enabled", enabled);
            row.put("checkedAt", Instant.now().toString());
            if (!enabled) {
                row.put("status", "DISABLED");
                row.put("latencyMs", null);
            } else {
                long started = System.nanoTime();
                try {
                    ResponseEntity<String> response = http.get()
                            .uri(baseUrl.replaceAll("/+$", "") + "/actuator/health")
                            .retrieve()
                            .toEntity(String.class);
                    long latency = (System.nanoTime() - started) / 1_000_000;
                    boolean healthy = response.getStatusCode().is2xxSuccessful()
                            && response.getBody() != null
                            && response.getBody().contains("\"status\"")
                            && response.getBody().contains("\"UP\"");
                    row.put("status", healthy ? "ONLINE" : "UNHEALTHY");
                    row.put("latencyMs", latency);
                } catch (Exception ex) {
                    row.put("status", "OFFLINE");
                    row.put("latencyMs", (System.nanoTime() - started) / 1_000_000);
                    row.put("error", ex.getClass().getSimpleName());
                }
            }
            peers.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", Instant.now().toString());
        result.put("peers", peers);
        return result;
    }
}
