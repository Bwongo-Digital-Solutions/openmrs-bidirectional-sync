package org.bwongo.openmrs.sync.api;

import jakarta.validation.Valid;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1/connectors")
public class ConnectorIngestionController {
    private static final Pattern CONNECTOR_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private final SyncStore store;
    private final SyncProperties properties;
    private final ConnectorRegistryService registry;

    public ConnectorIngestionController(SyncStore store, SyncProperties properties,
                                        ConnectorRegistryService registry) {
        this.store = store; this.properties = properties; this.registry = registry;
    }

    @PostMapping("/{connectorId}/events")
    public ResponseEntity<Map<String,Object>> accept(
            @PathVariable String connectorId,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String authorization,
            @RequestHeader(value="X-Source-Cursor", required=false) String sourceCursor,
            @Valid @RequestBody SyncEvent event) {
        if (!CONNECTOR_ID.matcher(connectorId).matches())
            return ResponseEntity.badRequest().body(Map.of("error","invalid connectorId"));
        if (authorization == null || !authorization.startsWith("Bearer ")
                || !registry.authenticate(connectorId, authorization.substring(7)))
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error","invalid or disabled connector credentials"));
        if (!properties.getSiteId().equals(event.originSiteId()))
            return ResponseEntity.badRequest().body(Map.of("error","originSiteId must match this sync agent's site"));
        if (sourceCursor != null && sourceCursor.length() > 4096)
            return ResponseEntity.badRequest().body(Map.of("error","source cursor exceeds 4096 characters"));
        boolean accepted = registry.accept(connectorId,event,sourceCursor,store);
        return ResponseEntity.status(accepted?HttpStatus.ACCEPTED:HttpStatus.OK)
                .body(Map.of("accepted",accepted,"eventId",event.eventId(),"connectorId",connectorId));
    }
}