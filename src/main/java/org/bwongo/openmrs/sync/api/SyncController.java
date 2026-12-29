package org.bwongo.openmrs.sync.api;

import jakarta.validation.Valid;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.PeerAuthenticationService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.bwongo.openmrs.sync.service.DeliveryQueue;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import java.net.URI;
import java.time.Instant;
import jakarta.validation.constraints.*;

@RestController
@RequestMapping("/api/v1")
public class SyncController {
    private final SyncStore store;
    private final DeliveryQueue deliveryQueue;
    private final SyncProperties props;
    private final PeerAuthenticationService peerAuthentication;

    public SyncController(SyncStore store, DeliveryQueue deliveryQueue, SyncProperties props,
                          PeerAuthenticationService peerAuthentication) {
        this.store = store;
        this.deliveryQueue = deliveryQueue;
        this.props = props;
        this.peerAuthentication = peerAuthentication;
    }

    @GetMapping("/site")
    public Map<String, String> site() {
        return Map.of("siteId", props.getSiteId());
    }

    @GetMapping("/peers")
    public List<Map<String, Object>> peers() {
        return store.peers();
    }

    public record PeerRequest(
            @NotBlank @Pattern(regexp="[a-z0-9][a-z0-9._-]{0,127}") String siteId,
            @NotBlank @Size(max=2048) String baseUrl,
            @NotBlank @Size(min=32, max=512) String sharedToken,
            Boolean enabled) {}

    @PostMapping("/peers")
    public ResponseEntity<?> peer(@Valid @RequestBody PeerRequest peer) {
        if (props.getSiteId().equals(peer.siteId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "A site cannot register itself as a peer"));
        }
        try {
            URI uri = URI.create(peer.baseUrl());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null) {
                return ResponseEntity.badRequest().body(Map.of("error", "Peer URL must be an absolute HTTP(S) URL without credentials, query, or fragment"));
            }
        } catch (IllegalArgumentException invalidUrl) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid peer URL"));
        }
        store.addPeer(peer.siteId(), peer.baseUrl(), peer.sharedToken(),
                peer.enabled() == null || peer.enabled());
        return ResponseEntity.noContent().build();
    }

    public record HistoricalCatchUpRequest(
            @NotNull Instant from,
            @NotNull Instant until,
            @Min(1) @Max(5000) int limit,
            @Min(0) @Max(1000000) int offset,
            @NotBlank @Size(max=500) String reason) {}

    @PostMapping("/peers/{peerSiteId}/catch-up")
    public ResponseEntity<?> historicalCatchUp(@PathVariable String peerSiteId,
            @Valid @RequestBody HistoricalCatchUpRequest request) {
        if (peerSiteId.equals(props.getSiteId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Cannot schedule catch-up to this site"));
        }
        if (!request.from().isBefore(request.until())) {
            return ResponseEntity.badRequest().body(Map.of("error", "from must be earlier than until"));
        }
        try {
            int created = store.scheduleHistoricalCatchUp(peerSiteId, request.from(),
                    request.until(), request.limit(), request.offset(), request.reason());
            return ResponseEntity.accepted().body(Map.of(
                    "peerSiteId", peerSiteId,
                    "from", request.from().toString(),
                    "until", request.until().toString(),
                    "requestedLimit", request.limit(),
                    "requestedOffset", request.offset(),
                    "deliveriesCreated", created,
                    "mode", "EXPLICIT_HISTORICAL_CATCH_UP"));
        } catch (NoSuchElementException missingPeer) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException invalidRequest) {
            return ResponseEntity.badRequest().body(Map.of("error", invalidRequest.getMessage()));
        }
    }

    @PostMapping("/events")
    public ResponseEntity<Map<String, Object>> enqueue(@Valid @RequestBody SyncEvent event) {
        if (!props.getSiteId().equals(event.originSiteId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "originSiteId must match this site"));
        }
        boolean accepted = store.enqueue(event);
        return ResponseEntity.status(accepted ? 202 : 200)
                .body(Map.of("accepted", accepted, "eventId", event.eventId()));
    }

    @PostMapping("/peers/{siteId}/events")
    public ResponseEntity<Map<String, Object>> receive(@PathVariable String siteId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody SyncEvent event) {
        if (!siteId.equals(event.originSiteId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "peer path does not match origin"));
        }
        if (!peerAuthentication.authenticate(siteId, authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "invalid or disabled peer credentials"));
        }
        boolean stored = store.receive(event);
        return ResponseEntity.status(stored ? 202 : 200)
                .body(Map.of("stored", stored, "eventId", event.eventId()));
    }

    @GetMapping("/inbox")
    public List<Map<String, Object>> inbox(@RequestParam(defaultValue = "100") int limit) {
        return store.inbox(limit);
    }

    @PostMapping("/inbox/{eventId}/replay")
    public ResponseEntity<Map<String, Object>> replayDeadLetter(@PathVariable String eventId) {
        if (store.replayDeadInbox(eventId)) {
            return ResponseEntity.accepted().body(Map.of(
                    "eventId", eventId, "status", "RECEIVED", "message", "Dead-letter event queued for replay"));
        }
        Optional<String> status = store.inboxStatus(eventId);
        if (status.isEmpty()) return ResponseEntity.notFound().build();
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "eventId", eventId, "status", status.get(),
                "error", "Only events in DEAD state can be replayed"));
    }


    public record DeliveryReplayRequest(String reason) {}

    @PostMapping("/outbox/{eventId}/deliveries/{peerSiteId}/replay")
    public ResponseEntity<Map<String, Object>> replayDeadDelivery(
            @PathVariable String eventId, @PathVariable String peerSiteId,
            @RequestBody(required = false) DeliveryReplayRequest request) {
        String reason = request == null ? null : request.reason();
        if (deliveryQueue.replayDeadDelivery(eventId, peerSiteId, reason)) {
            return ResponseEntity.accepted().body(Map.of(
                    "eventId", eventId, "peerSiteId", peerSiteId, "status", "PENDING",
                    "message", "Dead outbound delivery queued for replay"));
        }
        Optional<String> status = deliveryQueue.deliveryStatus(eventId, peerSiteId);
        if (status.isEmpty()) return ResponseEntity.notFound().build();
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "eventId", eventId, "peerSiteId", peerSiteId, "status", status.get(),
                "error", "Only DEAD outbound deliveries can be replayed"));
    }

    @GetMapping("/conflicts")
    public List<Map<String, Object>> conflicts() {
        return store.conflicts();
    }

    @GetMapping("/metrics/summary")
    public Map<String, Object> metrics() {
        return store.counts();
    }
}
