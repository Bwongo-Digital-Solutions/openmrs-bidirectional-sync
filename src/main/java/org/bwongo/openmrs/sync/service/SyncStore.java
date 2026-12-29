package org.bwongo.openmrs.sync.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.bwongo.openmrs.sync.persistence.repository.SyncPeerRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.time.Instant;
import java.sql.Timestamp;

@Service
public class SyncStore {
    private static final Logger log = LoggerFactory.getLogger(SyncStore.class);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SyncProperties props;
    private final SyncPeerRepository peerRepository;

    public SyncStore(JdbcTemplate db, ObjectMapper json, SyncProperties props, SyncPeerRepository peerRepository) {
        this.db = db; this.json = json; this.props = props; this.peerRepository = peerRepository;
    }

    private String enc(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException(e); }
    }

    public void addPeer(String id, String url, String token, boolean enabled) {
        SyncPeerEntity peer = peerRepository.findById(id).orElseGet(() -> new SyncPeerEntity(id, url, token, enabled));
        peer.update(url, token, enabled);
        peerRepository.saveAndFlush(peer);
        log.info("Registered peer {} (enabled={})", id, enabled);
    }

    /**
     * Explicitly schedules a bounded historical delivery batch for one configured peer.
     * Registering a peer never calls this method: new peers receive future events only.
     * Repeated requests are safe because (event_id, peer_site_id) is the delivery key.
     */
    @Transactional
    public int scheduleHistoricalCatchUp(String peerSiteId, Instant from, Instant until,
                                         int limit, int offset, String reason) {
        if (peerSiteId == null || peerSiteId.isBlank() || peerSiteId.equals(props.getSiteId())) {
            throw new IllegalArgumentException("A distinct configured peer site is required");
        }
        if (from == null || until == null || !from.isBefore(until)) {
            throw new IllegalArgumentException("Catch-up start must be before end");
        }
        if (limit < 1 || limit > 5000 || offset < 0 || offset > 1000000) {
            throw new IllegalArgumentException("Catch-up limit must be 1..5000 and offset 0..1000000");
        }
        String safeReason = reason == null ? "" : reason.trim();
        if (safeReason.isBlank() || safeReason.length() > 500) {
            throw new IllegalArgumentException("An operator reason of 1 to 500 characters is required");
        }
        if (!peerRepository.existsById(peerSiteId)) {
            throw new NoSuchElementException("Peer is not registered: " + peerSiteId);
        }

        Timestamp start = Timestamp.from(from);
        Timestamp end = Timestamp.from(until);
        int created = db.update("""
                INSERT IGNORE INTO sync_delivery(event_id, peer_site_id)
                SELECT o.event_id, ?
                FROM sync_outbox o
                WHERE o.origin_site_id=?
                  AND o.created_at >= ? AND o.created_at < ?
                ORDER BY o.created_at, o.event_id
                LIMIT ? OFFSET ?
                """, peerSiteId, props.getSiteId(), start, end, limit, offset);

        db.update("""
                INSERT INTO sync_historical_catchup_audit
                    (peer_site_id, requested_from, requested_until, requested_limit, requested_offset,
                     deliveries_created, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, peerSiteId, start, end, limit, offset, created, safeReason);

        db.update("""
                UPDATE sync_outbox o
                SET status = CASE
                    WHEN NOT EXISTS (SELECT 1 FROM sync_delivery d WHERE d.event_id=o.event_id) THEN 'NO_DESTINATION'
                    WHEN EXISTS (SELECT 1 FROM sync_delivery d WHERE d.event_id=o.event_id
                                 AND d.status NOT IN ('DELIVERED','DEAD')) THEN 'PENDING'
                    WHEN EXISTS (SELECT 1 FROM sync_delivery d WHERE d.event_id=o.event_id
                                 AND d.status='DEAD') THEN 'DEAD'
                    ELSE 'DELIVERED'
                END
                WHERE o.origin_site_id=? AND o.created_at >= ? AND o.created_at < ?
                  AND EXISTS (SELECT 1 FROM sync_delivery d
                              WHERE d.event_id=o.event_id AND d.peer_site_id=?)
                """, props.getSiteId(), start, end, peerSiteId);
        return created;
    }

    public List<Map<String,Object>> peers() {
        return peerRepository.findAllByOrderBySiteIdAsc().stream().map(p -> {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("site_id", p.getSiteId()); row.put("base_url", p.getBaseUrl()); row.put("enabled", p.isEnabled());
            row.put("created_at", p.getCreatedAt()); row.put("updated_at", p.getUpdatedAt()); return row;
        }).toList();
    }

    @Transactional
    public boolean enqueue(SyncEvent e) {
        try {
            db.update("INSERT INTO sync_outbox(event_id,origin_site_id,resource_type,resource_uuid,operation,base_version,payload,visited_sites) VALUES (?,?,?,?,?,?,CAST(? AS JSON),CAST(? AS JSON))",
                    e.eventId().toString(), e.originSiteId(), e.resourceType(), e.resourceUuid(), e.operation(),
                    e.baseVersion(), enc(e.payload()), enc(e.visitedSites()));
        } catch (DuplicateKeyException duplicate) { return false; }
        int deliveries = db.update("INSERT INTO sync_delivery(event_id,peer_site_id) SELECT ?,site_id FROM sync_peer WHERE site_id<>?",
                e.eventId().toString(), props.getSiteId());
        if (deliveries == 0) db.update("UPDATE sync_outbox SET status='NO_DESTINATION' WHERE event_id=?", e.eventId().toString());
        log.info("Enqueued event {} with {} outbound peer delivery row(s)", e.eventId(), deliveries);
        return true;
    }

    @Transactional
    public boolean receive(SyncEvent e) {
        if (e.originSiteId().equals(props.getSiteId()) || e.visitedSites().contains(props.getSiteId())) return false;
        try {
            db.update("INSERT INTO sync_inbox(event_id,origin_site_id,resource_type,resource_uuid,operation,base_version,payload) VALUES (?,?,?,?,?,?,CAST(? AS JSON))",
                    e.eventId().toString(), e.originSiteId(), e.resourceType(), e.resourceUuid(), e.operation(),
                    e.baseVersion(), enc(e.payload()));
        } catch (DuplicateKeyException duplicate) { return false; }
        Integer n = db.queryForObject("SELECT COUNT(*) FROM sync_outbox WHERE resource_type=? AND resource_uuid=? AND origin_site_id=? AND created_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 30 DAY)",
                Integer.class, e.resourceType(), e.resourceUuid(), props.getSiteId());
        if (n != null && n > 0) {
            db.update("INSERT INTO sync_conflict(conflict_id,event_id,origin_site_id,resource_type,resource_uuid,base_version,reason) VALUES (?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), e.eventId().toString(), e.originSiteId(), e.resourceType(), e.resourceUuid(),
                    e.baseVersion(), "Potential concurrent edit detected; manual review required.");
            db.update("UPDATE sync_inbox SET processing_status='CONFLICT' WHERE event_id=?", e.eventId().toString());
        }
        return true;
    }

    /** Claims one inbox event in a short DB transaction; network I/O is performed after this method returns. */
    @Transactional
    public Optional<InboxWorkItem> claimInboxWork() {
        List<Map<String,Object>> rows = db.queryForList(
                "SELECT event_id,origin_site_id,resource_type,resource_uuid,operation,base_version,payload,attempt_count " +
                "FROM sync_inbox WHERE next_attempt_at<=CURRENT_TIMESTAMP(6) AND " +
                "(processing_status IN ('RECEIVED','RETRY') OR (processing_status='APPLYING' AND processing_updated_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 5 MINUTE))) " +
                "ORDER BY received_at LIMIT 1 FOR UPDATE SKIP LOCKED");
        if (rows.isEmpty()) return Optional.empty();
        Map<String,Object> row = rows.get(0);
        String eventId = row.get("event_id").toString();
        int attempts = ((Number) row.get("attempt_count")).intValue() + 1;
        db.update("UPDATE sync_inbox SET processing_status='APPLYING',attempt_count=?,processing_updated_at=CURRENT_TIMESTAMP(6),last_error=NULL WHERE event_id=?",
                attempts, eventId);
        try {
            Map<String,Object> payload = json.readValue(row.get("payload").toString(), new TypeReference<Map<String,Object>>() {});
            return Optional.of(new InboxWorkItem(eventId, row.get("origin_site_id").toString(),
                    row.get("resource_type").toString(), row.get("resource_uuid").toString(),
                    row.get("operation").toString(), (String) row.get("base_version"), payload, attempts));
        } catch (Exception e) {
            db.update("UPDATE sync_inbox SET processing_status='DEAD',last_error=? WHERE event_id=?", "Stored payload could not be decoded: " + e.getMessage(), eventId);
            return Optional.empty();
        }
    }

    @Transactional
    public void markInboxApplied(String eventId) {
        db.update("UPDATE sync_inbox SET processing_status='APPLIED',processing_updated_at=CURRENT_TIMESTAMP(6),last_error=NULL WHERE event_id=? AND processing_status='APPLYING'", eventId);
    }

    @Transactional
    public void markInboxFailed(InboxWorkItem item, String error) {
        boolean dead = item.attempts() >= props.getMaxAttempts();
        long delaySeconds = Math.min(3600L, 5L * (1L << Math.min(10, Math.max(0, item.attempts() - 1))));
        db.update("UPDATE sync_inbox SET processing_status=?,next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL ? SECOND)," +
                        "processing_updated_at=CURRENT_TIMESTAMP(6),last_error=? WHERE event_id=? AND processing_status='APPLYING'",
                dead ? "DEAD" : "RETRY", delaySeconds, error == null ? "Unknown destination apply error" : error.substring(0, Math.min(4000, error.length())), item.eventId());
    }

    /**
     * Re-queues only terminal DEAD inbox records. The event payload and identity are preserved;
     * attempt_count is reset for the new operator-authorized replay cycle and replay history remains.
     */
    @Transactional
    public boolean replayDeadInbox(String eventId) {
        return db.update("UPDATE sync_inbox SET processing_status='RECEIVED',attempt_count=0," +
                        "next_attempt_at=CURRENT_TIMESTAMP(6),processing_updated_at=CURRENT_TIMESTAMP(6)," +
                        "last_error=NULL,replay_count=replay_count+1,last_replayed_at=CURRENT_TIMESTAMP(6) " +
                        "WHERE event_id=? AND processing_status='DEAD'", eventId) == 1;
    }

    public Optional<String> inboxStatus(String eventId) {
        List<String> statuses = db.query("SELECT processing_status FROM sync_inbox WHERE event_id=?",
                (rs, rowNum) -> rs.getString(1), eventId);
        return statuses.stream().findFirst();
    }

    public List<Map<String,Object>> conflicts() {
        return db.queryForList("SELECT * FROM sync_conflict WHERE status='OPEN' ORDER BY created_at");
    }

    public List<Map<String,Object>> inbox(int limit) {
        return db.queryForList("SELECT event_id,origin_site_id,resource_type,resource_uuid,operation,received_at,processing_status,attempt_count,last_error FROM sync_inbox ORDER BY received_at DESC LIMIT ?",
                Math.max(1, Math.min(limit, 500)));
    }

    public Map<String,Object> counts() {
        return db.queryForMap("SELECT (SELECT COUNT(*) FROM sync_outbox WHERE status='PENDING') AS pending_outbox," +
                "(SELECT COUNT(*) FROM sync_outbox WHERE status='NO_DESTINATION') AS no_destination_outbox," +
                "(SELECT COUNT(*) FROM sync_outbox WHERE status='DEAD') AS dead_outbox," +
                "(SELECT COUNT(*) FROM sync_outbox WHERE status='DELIVERED') AS delivered_outbox," +
                "(SELECT COUNT(*) FROM sync_inbox) AS inbox_count," +
                "(SELECT COUNT(*) FROM sync_inbox WHERE processing_status IN ('RECEIVED','RETRY','APPLYING')) AS pending_inbox," +
                "(SELECT COUNT(*) FROM sync_inbox WHERE processing_status='DEAD') AS dead_inbox," +
                "(SELECT COUNT(*) FROM sync_conflict WHERE status='OPEN') AS open_conflicts");
    }

    public record InboxWorkItem(String eventId, String originSiteId, String resourceType, String resourceUuid,
                                String operation, String baseVersion, Map<String,Object> payload, int attempts) {}
}