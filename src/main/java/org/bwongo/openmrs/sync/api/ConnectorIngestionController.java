package org.bwongo.openmrs.sync.api;

import jakarta.validation.Valid;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Connector-neutral event ingestion boundary. Connectors are identified independently
 * from their implementation (OMOD, CDC, Atomfeed, REST/FHIR, or another source).
 */
@RestController
@RequestMapping("/api/v1/connectors")
public class ConnectorIngestionController {
    private static final Pattern CONNECTOR_ID =
            Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    private final SyncStore store;
    private final SyncProperties properties;

    public ConnectorIngestionController(SyncStore store, SyncProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    @PostMapping("/{connectorId}/events")
    public ResponseEntity<Map<String, Object>> accept(
            @PathVariable String connectorId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody SyncEvent event) {
        if (!CONNECTOR_ID.matcher(connectorId).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid connectorId"));
        }
        if (!validConnectorToken(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid connector credentials"));
        }
        if (!properties.getSiteId().equals(event.originSiteId())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "originSiteId must match this sync agent's site"));
        }

        boolean accepted = store.enqueue(event);
        return ResponseEntity.status(accepted ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(Map.of("accepted", accepted, "eventId", event.eventId(),
                        "connectorId", connectorId));
    }

    private boolean validConnectorToken(String authorization) {
        String expected = properties.getConnectorToken();
        if (expected == null || expected.isBlank() || authorization == null
                || !authorization.startsWith("Bearer ")) {
            return false;
        }
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] suppliedBytes = authorization.substring(7).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, suppliedBytes);
    }
}
