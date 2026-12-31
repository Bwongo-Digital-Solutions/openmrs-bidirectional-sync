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
import java.util.ArrayList;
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
        if (originSiteId == null || !originSiteId.matches("[a-z0-9][a-z0-9._-]{0,127}")) {
            throw new IllegalStateException("SYNC_SITE_ID must be a valid site identifier");
        }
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

    /**
     * Accepts a raw Bundle from an authenticated immediate peer. The original
     * origin remains unchanged; this site is added to the visited route before
     * the Bundle is placed in this site's forwarding outbox.
     */
    @Transactional
    public BundleReceipt receive(String senderSiteId, BundleMetadata metadata, byte[] payload) {
        if (senderSiteId == null || !senderSiteId.matches("[a-z0-9][a-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("Invalid immediate sender site ID");
        }
        if (metadata == null) throw new IllegalArgumentException("Bundle metadata is required");
        validate(metadata.connectorId(), metadata.resourceType(), metadata.patientUuid(),
                metadata.pageSequence(), payload);
        if (metadata.bundleId() == null || !metadata.bundleId().matches(
                "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Invalid FHIR Bundle ID");
        }
        try {
            UUID.fromString(metadata.bundleId());
        } catch (IllegalArgumentException invalidId) {
            throw new IllegalArgumentException("Invalid FHIR Bundle ID", invalidId);
        }
        if (metadata.originSiteId() == null
                || !metadata.originSiteId().matches("[a-z0-9][a-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("Invalid original origin site ID");
        }
        String localSiteId = properties.getSiteId();
        if (localSiteId.equals(senderSiteId) || localSiteId.equals(metadata.originSiteId())) {
            throw new IllegalArgumentException("A site cannot receive its own originated Bundle");
        }
        List<String> visited = metadata.visitedSites();
        if (visited == null || visited.isEmpty() || visited.size() > 128
                || visited.stream().anyMatch(site -> site == null
                    || !site.matches("[a-z0-9][a-z0-9._-]{0,127}"))
                || visited.stream().distinct().count() != visited.size()
                || !visited.contains(metadata.originSiteId())
                || !visited.contains(senderSiteId)
                || visited.contains(localSiteId)) {
            throw new IllegalArgumentException("Invalid or looping FHIR Bundle route metadata");
        }

        String actualChecksum = sha256(payload);
        if (metadata.sha256() == null || !metadata.sha256().matches("(?i)[0-9a-f]{64}")
                || !MessageDigest.isEqual(actualChecksum.getBytes(StandardCharsets.US_ASCII),
                    metadata.sha256().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("FHIR Bundle SHA-256 checksum mismatch");
        }
        validateSearchsetBundle(payload);

        String visitedJson = encodeVisited(visited);
        try {
            db.update("""
                    INSERT INTO sync_bundle_inbox
                        (bundle_id, origin_site_id, sender_site_id, connector_id, resource_type,
                         patient_uuid, page_sequence, payload, payload_sha256, visited_sites)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                    """,
                    metadata.bundleId(), metadata.originSiteId(), senderSiteId,
                    metadata.connectorId(), metadata.resourceType(), metadata.patientUuid(),
                    metadata.pageSequence(), payload, actualChecksum, visitedJson);
        } catch (DuplicateKeyException duplicate) {
            var existing = db.queryForMap(
                    "SELECT origin_site_id, payload_sha256 FROM sync_bundle_inbox WHERE bundle_id=?",
                    metadata.bundleId());
            if (!metadata.originSiteId().equals(existing.get("origin_site_id"))
                    || !actualChecksum.equals(existing.get("payload_sha256"))) {
                throw new IllegalStateException("FHIR Bundle ID was previously received with different content");
            }
            return new BundleReceipt(metadata.bundleId(), actualChecksum, false, 0);
        }

        List<String> forwardedVisited = new ArrayList<>(visited);
        forwardedVisited.add(localSiteId);
        String forwardedJson = encodeVisited(forwardedVisited);
        try {
            db.update("""
                    INSERT INTO sync_bundle_outbox
                        (bundle_id, origin_site_id, connector_id, resource_type, patient_uuid,
                         page_sequence, payload, payload_sha256, visited_sites)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                    """,
                    metadata.bundleId(), metadata.originSiteId(), metadata.connectorId(),
                    metadata.resourceType(), metadata.patientUuid(), metadata.pageSequence(),
                    payload, actualChecksum, forwardedJson);
        } catch (DuplicateKeyException duplicateForward) {
            var existing = db.queryForList(
                    "SELECT origin_site_id, payload_sha256 FROM sync_bundle_outbox WHERE bundle_id=?",
                    metadata.bundleId());
            if (existing.isEmpty()
                    || !metadata.originSiteId().equals(existing.get(0).get("origin_site_id"))
                    || !actualChecksum.equals(existing.get(0).get("payload_sha256"))) {
                throw new IllegalStateException("FHIR Bundle ID conflicts with an existing forwarding record");
            }
            // A prior successful receive already created this forwarding record.
            return new BundleReceipt(metadata.bundleId(), actualChecksum, true, 0);
        }

        List<String> destinations = db.query(
                "SELECT site_id FROM sync_peer WHERE site_id<>?",
                (rs, rowNum) -> rs.getString(1), localSiteId);
        int deliveries = 0;
        for (String destination : destinations) {
            if (!forwardedVisited.contains(destination)) {
                deliveries += db.update(
                        "INSERT INTO sync_bundle_delivery (bundle_id, peer_site_id) VALUES (?, ?)",
                        metadata.bundleId(), destination);
            }
        }
        if (deliveries == 0) {
            db.update("UPDATE sync_bundle_outbox SET status='NO_DESTINATION' WHERE bundle_id=?",
                    metadata.bundleId());
        }
        log.info("Accepted FHIR Bundle {} from peer {} with {} onward delivery row(s)",
                metadata.bundleId(), senderSiteId, deliveries);
        return new BundleReceipt(metadata.bundleId(), actualChecksum, true, deliveries);
    }

    private String encodeVisited(List<String> visited) {
        try {
            return json.writeValueAsString(visited);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to encode FHIR Bundle routing metadata", e);
        }
    }

    public record BundleMetadata(String bundleId, String originSiteId, String connectorId,
                                 String resourceType, String patientUuid, int pageSequence,
                                 String sha256, List<String> visitedSites) {}

    private void validate(String connectorId, String resourceType, String patientUuid,
                          int pageSequence, byte[] payload) {
        if (connectorId == null || !connectorId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("FHIR Bundle connector ID must be a valid identifier of at most 128 characters");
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

    private void validateSearchsetBundle(byte[] payload) {
        try {
            var bundle = json.readTree(payload);
            if (bundle == null || !bundle.isObject()
                    || !"Bundle".equals(bundle.path("resourceType").asText())
                    || !"searchset".equals(bundle.path("type").asText())) {
                throw new IllegalArgumentException("Received FHIR payload is not a searchset Bundle");
            }
        } catch (java.io.IOException invalidJson) {
            throw new IllegalArgumentException("Received FHIR Bundle is not valid JSON", invalidJson);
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
