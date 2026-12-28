package org.bwongo.openmrs.sync.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/connectors")
public class ConnectorRegistryController {
    private final ConnectorRegistryService registry;
    public ConnectorRegistryController(ConnectorRegistryService registry) { this.registry = registry; }

    public record CreateRequest(@NotBlank @Pattern(regexp="[a-z0-9][a-z0-9._-]{0,63}") String connectorId,
        @NotBlank @Pattern(regexp="OPENMRS_OMOD|MYSQL_CDC|ATOMFEED|REST_FHIR|CUSTOM") String connectorType,
        @NotBlank @Size(max=128) String displayName) {}
    public record EnabledRequest(boolean enabled) {}

    @GetMapping
    public List<ConnectorRegistryService.ConnectorStatus> list() { return registry.list(); }

    @PostMapping
    public ResponseEntity<?> register(@Valid @RequestBody CreateRequest request) {
        try {
            var created = registry.register(request.connectorId(), request.connectorType(), request.displayName());
            return ResponseEntity.status(HttpStatus.CREATED).body(created);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error","connector already exists"));
        }
    }

    @PatchMapping("/{connectorId}")
    public ResponseEntity<?> enabled(@PathVariable String connectorId, @Valid @RequestBody EnabledRequest request) {
        try { registry.setEnabled(connectorId, request.enabled()); return ResponseEntity.noContent().build(); }
        catch (NoSuchElementException e) { return ResponseEntity.notFound().build(); }
    }
}