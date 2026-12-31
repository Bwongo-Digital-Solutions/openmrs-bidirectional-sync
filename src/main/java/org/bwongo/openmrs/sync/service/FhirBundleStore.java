package org.bwongo.openmrs.sync.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Durable raw-byte outbox for FHIR searchset Bundle pages.
 *
 * This service is intentionally independent of SyncStore: FHIR Bundles are
 * opaque transport payloads and must never pass through the JSON event path.
 */
@Service
public class FhirBundleStore {
    private static final Logger log = LoggerFactory.getLogger(FhirBundleStore.class);
    private static final Set<String> SUPPORTED_RESOURCE_TYPES =
            Set.of("Patient", "Encounter", "Observation");

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SyncProperties properties;

    public FhirBundleStore(JdbcTemplate db, ObjectMapper json, SyncProperties properties) {
        this.db = db;
        this.json = json;
        this.properties = properties;
    }

    /**
     * Stores one original HTTP response body and creates one delivery row for
     * every currently registered peer. Duplicate pages are idempotent.
     */
    @Transactional
    public BundleReceipt enqueue(String connectorId, String resourceType, String patientUuid,
                                 int pageSequence, byte[] payload) {
        validate(connectorId, resourceType, patientUuid, pageSequence, payload);

        String originSiteId = properties.getSiteId();
        String checksum = sha256(payload);
        String identity = originSiteId + "|" + connectorId + "|" + resourceType + "|"
                + patientUuid + "|" + checksum;
        UUID bundleId = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));

        final String visitedSites;
        try {
            visitedSites = json.writeValueAsString(List.of(originSiteId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to encode FHIR Bundle routing metadata", e);
        }

        try {
            db.update("""
                    INSERT INTO sync_bundle_outbox
                        (bundle_id, origin_site_id, connector_id, resource_type, patient_uuid,
                         page_sequence, payload, payload_sha256, visited_sites)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                    """,
                    bundleId.toString(), originSiteId, connectorId, resourceType, patientUuid,
                    pageSequence, payload, checksum, visitedSites);
        } catch (DuplicateKeyException duplicate) {
            Integer existing = db.queryForObject(
                    "SELECT COUNT(*) FROM sync_bundle_outbox WHERE bundle_id=?",
                    Integer.class, bundleId.toString());
            if (existing == null || existing != 1) {
                throw duplicate;
            }
            return new BundleReceipt(bundleId.toString(), checksum, false, 0);
        }

        int deliveries = db.update("""
                INSERT INTO sync_bundle_delivery (bundle_id, peer_site_id)
                SELECT ?, site_id FROM sync_peer WHERE site_id<>?
                """, bundleId.toString(), originSiteId);
        if (deliveries == 0) {
            db.update("UPDATE sync_bundle_outbox SET status='NO_DESTINATION' WHERE bundle_id=?",
                    bundleId.toString());
        }

        log.info("Persisted FHIR Bundle {} with {} peer delivery row(s)", bundleId, deliveries);
        return new BundleReceipt(bundleId.toString(), checksum, true, deliveries);
    }

    private void validate(String connectorId, String resourceType, String patientUuid,
                          int pageSequence, byte[] payload) {
        if (connectorId == null || connectorId.isBlank() || connectorId.length() > 128) {
            throw new IllegalArgumentException("FHIR Bundle connector ID must contain 1 to 128 characters");
        }
        if (!SUPPORTED_RESOURCE_TYPES.contains(resourceType)) {
            throw new IllegalArgumentException("Unsupported FHIR Bundle resource type");
        }
        if (patientUuid == null || !patientUuid.matches(
                "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("FHIR Bundle patient scope must be a UUID");
        }
        if (pageSequence < 1) {
            throw new IllegalArgumentException("FHIR Bundle page sequence must be positive");
        }
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException("FHIR Bundle payload must not be empty");
        }
        if (properties.getSiteId() == null || properties.getSiteId().isBlank()) {
            throw new IllegalStateException("SYNC_SITE_ID must be configured before storing FHIR Bundles");
        }
    }

    private String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record BundleReceipt(String bundleId, String sha256, boolean accepted, int deliveriesCreated) {}
}
