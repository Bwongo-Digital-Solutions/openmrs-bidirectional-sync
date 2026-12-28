package org.bwongo.openmrs.sync.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class DeliveryQueue {
    public record DeliveryTask(String eventId, String originSiteId, String resourceType,
            String resourceUuid, String operation, String baseVersion, String payload,
            String visitedSites, String peerSiteId, String baseUrl, String sharedToken,
            int attempts) {}

    private final JdbcTemplate db;

    public DeliveryQueue(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public List<DeliveryTask> claimBatch(int limit) {
        db.update("""
                UPDATE sync_delivery SET status='PENDING'
                WHERE status='SENDING' AND updated_at < DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
                """);
        List<DeliveryTask> tasks = db.query("""
                SELECT o.event_id, o.origin_site_id, o.resource_type, o.resource_uuid,
                       o.operation, o.base_version, CAST(o.payload AS CHAR) AS payload,
                       CAST(o.visited_sites AS CHAR) AS visited_sites,
                       d.peer_site_id, p.base_url, p.shared_token, d.attempts
                FROM sync_delivery d
                JOIN sync_outbox o ON o.event_id = d.event_id
                JOIN sync_peer p ON p.site_id = d.peer_site_id
                WHERE d.status = 'PENDING'
                  AND d.next_attempt_at <= CURRENT_TIMESTAMP(6)
                  AND p.enabled = TRUE
                ORDER BY d.next_attempt_at, o.created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new DeliveryTask(
                rs.getString("event_id"), rs.getString("origin_site_id"),
                rs.getString("resource_type"), rs.getString("resource_uuid"),
                rs.getString("operation"), rs.getString("base_version"),
                rs.getString("payload"), rs.getString("visited_sites"),
                rs.getString("peer_site_id"), rs.getString("base_url"),
                rs.getString("shared_token"), rs.getInt("attempts") + 1
        ), Math.max(1, Math.min(limit, 100)));

        for (DeliveryTask task : tasks) {
            db.update("""
                    UPDATE sync_delivery
                    SET status='SENDING', attempts=attempts+1, last_error=NULL
                    WHERE event_id=? AND peer_site_id=? AND status='PENDING'
                    """, task.eventId(), task.peerSiteId());
        }
        return tasks;
    }

    @Transactional
    public void delivered(DeliveryTask task) {
        db.update("""
                UPDATE sync_delivery SET status='DELIVERED', last_error=NULL
                WHERE event_id=? AND peer_site_id=?
                """, task.eventId(), task.peerSiteId());
        db.update("""
                UPDATE sync_outbox SET status='DELIVERED'
                WHERE event_id=? AND NOT EXISTS (
                    SELECT 1 FROM sync_delivery WHERE event_id=? AND status<>'DELIVERED'
                )
                """, task.eventId(), task.eventId());
    }

    @Transactional
    public void failed(DeliveryTask task, String error, int maxAttempts) {
        String safeError = error == null ? "Unknown delivery failure"
                : error.substring(0, Math.min(error.length(), 4000));
        if (task.attempts() >= maxAttempts) {
            db.update("""
                    UPDATE sync_delivery SET status='DEAD', last_error=?
                    WHERE event_id=? AND peer_site_id=?
                    """, safeError, task.eventId(), task.peerSiteId());
            db.update("""
                    UPDATE sync_outbox SET status='DEAD'
                    WHERE event_id=? AND EXISTS (
                        SELECT 1 FROM sync_delivery WHERE event_id=? AND status='DEAD'
                    )
                    """, task.eventId(), task.eventId());
        } else {
            long delaySeconds = Math.min(3600L, 5L << Math.min(task.attempts(), 9));
            db.update("""
                    UPDATE sync_delivery
                    SET status='PENDING', last_error=?,
                        next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL ? SECOND)
                    WHERE event_id=? AND peer_site_id=?
                    """, safeError, delaySeconds, task.eventId(), task.peerSiteId());
        }
    }
}
