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

@RestController
@RequestMapping("/api/v1/adapters/openmrs")
public class OpenMrsAdapterController {
    private final SyncStore store;
    private final SyncProperties properties;

    public OpenMrsAdapterController(SyncStore store, SyncProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    @PostMapping("/events")
    public ResponseEntity<Map<String, Object>> accept(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody SyncEvent event) {
        if (!validAdapterToken(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid OpenMRS adapter credentials"));
        }
        if (!properties.getSiteId().equals(event.originSiteId())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "originSiteId must match this sync agent's site"));
        }
        boolean accepted = store.enqueue(event);
        return ResponseEntity.status(accepted ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(Map.of("accepted", accepted, "eventId", event.eventId()));
    }

    private boolean validAdapterToken(String authorization) {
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
