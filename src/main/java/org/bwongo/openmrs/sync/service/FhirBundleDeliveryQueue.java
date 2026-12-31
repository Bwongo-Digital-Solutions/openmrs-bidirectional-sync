package org.bwongo.openmrs.sync.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Per-peer queue for opaque raw FHIR Bundle pages. */
@Service
public class FhirBundleDeliveryQueue {
    public record BundleDeliveryTask(
            String bundleId, String originSiteId, String connectorId, String resourceType,
            String patientUuid, int pageSequence, byte[] payload, String sha256,
            String visitedSitesJson, String peerSiteId, String baseUrl, String sharedToken,
            int attempts) {
        public BundleDeliveryTask {
            payload = payload.clone();
        }
        @Override public byte[] payload() { return payload.clone(); }
    }

    private final JdbcTemplate db;

    public FhirBundleDeliveryQueue(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public List<BundleDeliveryTask> claimBatch(int limit) {
        db.update("""
                UPDATE sync_bundle_delivery
                SET status='PENDING'
                WHERE status='SENDING'
                  AND updated_at < DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
                """);

        List<BundleDeliveryTask> tasks = db.query("""
                SELECT o.bundle_id, o.origin_site_id, o.connector_id, o.resource_type,
                       o.patient_uuid, o.page_sequence, o.payload, o.payload_sha256,
                       CAST(o.visited_sites AS CHAR) AS visited_sites,
                       d.peer_site_id, p.base_url, p.shared_token, d.attempts
                FROM sync_bundle_delivery d
                JOIN sync_bundle_outbox o ON o.bundle_id=d.bundle_id
                JOIN sync_peer p ON p.site_id=d.peer_site_id
                WHERE d.status='PENDING'
                  AND d.next_attempt_at<=CURRENT_TIMESTAMP(6)
                  AND p.enabled=TRUE
                ORDER BY d.next_attempt_at, o.created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, (rs, rowNum) -> new BundleDeliveryTask(
                rs.getString("bundle_id"), rs.getString("origin_site_id"),
                rs.getString("connector_id"), rs.getString("resource_type"),
                rs.getString("patient_uuid"), rs.getInt("page_sequence"),
                rs.getBytes("payload"), rs.getString("payload_sha256"),
                rs.getString("visited_sites"), rs.getString("peer_site_id"),
                rs.getString("base_url"), rs.getString("shared_token"),
                rs.getInt("attempts") + 1
        ), Math.max(1, Math.min(limit, 100)));

        for (BundleDeliveryTask task : tasks) {
            db.update("""
                    UPDATE sync_bundle_delivery
                    SET status='SENDING', attempts=attempts+1, last_error=NULL
                    WHERE bundle_id=? AND peer_site_id=? AND status='PENDING'
                    """, task.bundleId(), task.peerSiteId());
        }
        return tasks;
    }

    @Transactional
    public void delivered(BundleDeliveryTask task) {
        db.update("""
                UPDATE sync_bundle_delivery
                SET status='DELIVERED', delivered_at=CURRENT_TIMESTAMP(6), last_error=NULL
                WHERE bundle_id=? AND peer_site_id=?
                """, task.bundleId(), task.peerSiteId());
        refreshOutboxStatus(task.bundleId());
    }

    @Transactional
    public void failed(BundleDeliveryTask task, String error, int maxAttempts) {
        String safeError = error == null ? "Unknown Bundle delivery failure"
                : error.substring(0, Math.min(error.length(), 4000));
        if (task.attempts() >= maxAttempts) {
            db.update("""
                    UPDATE sync_bundle_delivery SET status='DEAD', last_error=?
                    WHERE bundle_id=? AND peer_site_id=?
                    """, safeError, task.bundleId(), task.peerSiteId());
        } else {
            long delaySeconds = Math.min(3600L, 5L << Math.min(task.attempts(), 9));
            db.update("""
                    UPDATE sync_bundle_delivery
                    SET status='PENDING', last_error=?,
                        next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL ? SECOND)
                    WHERE bundle_id=? AND peer_site_id=?
                    """, safeError, delaySeconds, task.bundleId(), task.peerSiteId());
        }
        refreshOutboxStatus(task.bundleId());
    }

    private void refreshOutboxStatus(String bundleId) {
        db.update("""
                UPDATE sync_bundle_outbox
                SET status = CASE
                    WHEN NOT EXISTS (SELECT 1 FROM sync_bundle_delivery WHERE bundle_id=?) THEN 'NO_DESTINATION'
                    WHEN EXISTS (SELECT 1 FROM sync_bundle_delivery
                                 WHERE bundle_id=? AND status NOT IN ('DELIVERED','DEAD')) THEN 'PENDING'
                    WHEN EXISTS (SELECT 1 FROM sync_bundle_delivery
                                 WHERE bundle_id=? AND status='DEAD') THEN 'DEAD'
                    ELSE 'DELIVERED'
                END
                WHERE bundle_id=?
                """, bundleId, bundleId, bundleId, bundleId);
    }

    public Optional<String> deliveryStatus(String bundleId, String peerSiteId) {
        List<String> statuses = db.query("""
                SELECT status FROM sync_bundle_delivery WHERE bundle_id=? AND peer_site_id=?
                """, (rs, rowNum) -> rs.getString(1), bundleId, peerSiteId);
        return statuses.stream().findFirst();
    }

    @Transactional
    public boolean replayDeadDelivery(String bundleId, String peerSiteId) {
        int changed = db.update("""
                UPDATE sync_bundle_delivery
                SET status='PENDING', attempts=0, last_error=NULL,
                    next_attempt_at=CURRENT_TIMESTAMP(6)
                WHERE bundle_id=? AND peer_site_id=? AND status='DEAD'
                """, bundleId, peerSiteId);
        if (changed == 1) refreshOutboxStatus(bundleId);
        return changed == 1;
    }
}
