package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.FhirBundleStore;
import org.bwongo.openmrs.sync.service.PeerAuthenticationService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Receives opaque FHIR Bundle pages from an authenticated immediate peer.
 * Metadata is carried in headers so the request body remains the original
 * FHIR response bytes rather than a JSON envelope.
 */
@RestController
@RequestMapping("/api/v1/peers")
public class FhirBundleController {
    private final FhirBundleStore bundles;
    private final PeerAuthenticationService peerAuthentication;
    private final SyncProperties properties;

    public FhirBundleController(FhirBundleStore bundles, PeerAuthenticationService peerAuthentication,
                                SyncProperties properties) {
        this.bundles = bundles;
        this.peerAuthentication = peerAuthentication;
        this.properties = properties;
    }

    @PostMapping(
            path = "/{senderSiteId}/bundles",
            consumes = {"application/fhir+json", "application/json"})
    public ResponseEntity<Map<String, Object>> receive(
            @PathVariable String senderSiteId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader("X-Sync-Bundle-Id") String bundleId,
            @RequestHeader("X-Sync-Origin-Site-Id") String originSiteId,
            @RequestHeader("X-Sync-Connector-Id") String connectorId,
            @RequestHeader("X-Sync-Resource-Type") String resourceType,
            @RequestHeader("X-Sync-Patient-UUID") String patientUuid,
            @RequestHeader("X-Sync-Page-Sequence") String pageSequence,
            @RequestHeader("X-Sync-Visited-Sites") String visitedSites,
            @RequestHeader("X-Content-SHA256") String checksum,
            @RequestBody byte[] payload) {

        if (!properties.isOpenmrsFhirBundleTransferEnabled()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "FHIR Bundle transport is disabled on this site"));
        }
        if (!peerAuthentication.authenticate(senderSiteId, authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid or disabled immediate peer credentials"));
        }

        final int sequence;
        try {
            sequence = Integer.parseInt(pageSequence);
        } catch (NumberFormatException invalidSequence) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid Bundle page sequence"));
        }
        if (visitedSites.length() > 8192) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bundle route metadata is too large"));
        }
        List<String> route = Arrays.stream(visitedSites.split(",", -1))
                .map(String::trim).toList();

        try {
            FhirBundleStore.BundleMetadata metadata = new FhirBundleStore.BundleMetadata(
                    bundleId, originSiteId, connectorId, resourceType, patientUuid,
                    sequence, checksum, route);
            FhirBundleStore.BundleReceipt receipt = bundles.receive(senderSiteId, metadata, payload);
            return ResponseEntity.status(receipt.accepted() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                    .body(Map.of(
                            "accepted", receipt.accepted(),
                            "bundleId", receipt.bundleId(),
                            "sha256", receipt.sha256(),
                            "deliveriesCreated", receipt.deliveriesCreated()));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", invalid.getMessage()));
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", conflict.getMessage()));
        }
    }
}
