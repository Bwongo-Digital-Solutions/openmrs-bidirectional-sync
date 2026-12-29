package org.bwongo.openmrs.sync.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Service
public class FhirSourceCheckpointService {
    private final JdbcTemplate db;

    public FhirSourceCheckpointService(JdbcTemplate db) {
        this.db = db;
    }

    public Instant get(String connectorId, String resourceType) {
        List<Timestamp> values = db.query(
                "SELECT last_updated FROM sync_fhir_source_checkpoint WHERE connector_id=? AND resource_type=?",
                (rs, row) -> rs.getTimestamp(1), connectorId, resourceType);
        return values.isEmpty() || values.get(0) == null ? null : values.get(0).toInstant();
    }

    public void advance(String connectorId, String resourceType, Instant watermark) {
        db.update("""
                INSERT INTO sync_fhir_source_checkpoint(connector_id, resource_type, last_updated)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE last_updated=GREATEST(
                    COALESCE(last_updated, VALUES(last_updated)), VALUES(last_updated))
                """, connectorId, resourceType, Timestamp.from(watermark));
    }
}
