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

    public record PeerRequest(String siteId, String baseUrl, String sharedToken, Boolean enabled) {}

    @PostMapping("/peers")
    public ResponseEntity<Void> peer(@RequestBody PeerRequest peer) {
        if (peer.siteId() == null || peer.baseUrl() == null || peer.sharedToken() == null
                || peer.sharedToken().length() < 32) return ResponseEntity.badRequest().build();
        store.addPeer(peer.siteId(), peer.baseUrl(), peer.sharedToken(),
                peer.enabled() == null || peer.enabled());
        return ResponseEntity.noContent().build();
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
