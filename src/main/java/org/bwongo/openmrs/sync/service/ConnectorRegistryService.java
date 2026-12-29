package org.bwongo.openmrs.sync.service;

import org.bwongo.openmrs.sync.model.SyncEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

@Service
public class ConnectorRegistryService {
    private static final int ITERATIONS = 120000;
    private final JdbcTemplate db;
    private final SecureRandom random = new SecureRandom();

    public ConnectorRegistryService(JdbcTemplate db) { this.db = db; }

    public record Registration(String connectorId, String connectorType, String displayName,
                               boolean enabled, String token) {}
    public record ConnectorStatus(String connectorId, String connectorType, String displayName,
                                  boolean enabled, java.time.LocalDateTime lastSeenAt,
                                  java.time.LocalDateTime lastAcceptedAt,
                                  String sourceCursor, String lastEventId, long acceptedEvents) {}

    @Transactional
    public Registration register(String id, String type, String name) {
        byte[] secret = new byte[32];
        byte[] salt = new byte[16];
        random.nextBytes(secret);
        random.nextBytes(salt);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        String saltHex = HexFormat.of().formatHex(salt);
        String hash = hash(token, salt, ITERATIONS);
        db.update("INSERT INTO sync_connector(connector_id,connector_type,display_name,token_salt,token_hash,token_iterations) VALUES (?,?,?,?,?,?)",
                id, type, name, saltHex, hash, ITERATIONS);
        db.update("INSERT INTO sync_connector_checkpoint(connector_id) VALUES (?)", id);
        return new Registration(id, type, name, true, token);
    }

    /**
     * Authenticate a connector without constraining its registered type.
     * Used by generic ingestion endpoints that accept multiple connector kinds.
     */
    public boolean authenticate(String id, String suppliedToken) {
        return authenticate(id, suppliedToken, null);
    }

    /**
     * Authenticate only when the connector is enabled, its token is valid,
     * and (when supplied) its registered type matches the expected type.
     */
    public boolean authenticate(String id, String suppliedToken, String expectedType) {
        if (suppliedToken == null || suppliedToken.isBlank()) return false;
        String sql = "SELECT token_salt,token_hash,token_iterations FROM sync_connector WHERE connector_id=? AND enabled=TRUE"
                + (expectedType == null ? "" : " AND connector_type=?");
        List<Map<String,Object>> rows = expectedType == null
                ? db.queryForList(sql, id)
                : db.queryForList(sql, id, expectedType);
        if (rows.isEmpty()) return false;
        Map<String,Object> row = rows.get(0);
        byte[] salt = HexFormat.of().parseHex((String) row.get("token_salt"));
        String calculated = hash(suppliedToken, salt, ((Number) row.get("token_iterations")).intValue());
        return MessageDigest.isEqual(calculated.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                ((String) row.get("token_hash")).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    @Transactional
    public boolean accept(String id, SyncEvent event, String cursor, SyncStore store) {
        int seen = db.update("UPDATE sync_connector SET last_seen_at=CURRENT_TIMESTAMP(6) WHERE connector_id=? AND enabled=TRUE", id);
        if (seen == 0) throw new IllegalStateException("Connector is not registered and enabled");
        // A duplicate event is already durable in the outbox. Treat it as an
        // idempotent ingestion success for checkpoint purposes; otherwise a
        // replay after a crash can remain stuck forever on the same entry.
        boolean accepted = store.enqueue(event);
        db.update("UPDATE sync_connector SET last_accepted_at=CURRENT_TIMESTAMP(6) WHERE connector_id=?", id);
        if (cursor != null) {
            db.update("UPDATE sync_connector_checkpoint SET source_cursor=?,last_event_id=?,accepted_events=accepted_events+1 WHERE connector_id=?",
                    cursor, event.eventId().toString(), id);
        } else {
            db.update("UPDATE sync_connector_checkpoint SET last_event_id=?,accepted_events=accepted_events+1 WHERE connector_id=?",
                    event.eventId().toString(), id);
        }
        return accepted;
    }

    @Transactional
    public void setEnabled(String id, boolean enabled) {
        if (db.update("UPDATE sync_connector SET enabled=? WHERE connector_id=?", enabled, id) == 0)
            throw new NoSuchElementException("Connector not found");
    }

    public String sourceCursor(String id) {
        List<String> values = db.query("SELECT source_cursor FROM sync_connector_checkpoint WHERE connector_id=?", (rs,n) -> rs.getString(1), id);
        if (values.isEmpty()) throw new NoSuchElementException("Connector checkpoint not found");
        return values.get(0);
    }

    public List<ConnectorStatus> list() {
        return db.query("SELECT c.connector_id,c.connector_type,c.display_name,c.enabled,c.last_seen_at,c.last_accepted_at,k.source_cursor,k.last_event_id,k.accepted_events FROM sync_connector c JOIN sync_connector_checkpoint k ON k.connector_id=c.connector_id ORDER BY c.connector_id",
                (rs,n) -> new ConnectorStatus(rs.getString("connector_id"),rs.getString("connector_type"),
                        rs.getString("display_name"),rs.getBoolean("enabled"),rs.getTimestamp("last_seen_at")==null?null:rs.getTimestamp("last_seen_at").toLocalDateTime(),
                        rs.getTimestamp("last_accepted_at")==null?null:rs.getTimestamp("last_accepted_at").toLocalDateTime(),
                        rs.getString("source_cursor"),rs.getString("last_event_id"),rs.getLong("accepted_events")));
    }

    private String hash(String token, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(token.toCharArray(), salt, iterations, 256);
        try {
            return HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded());
        } catch (Exception e) { throw new IllegalStateException("Unable to hash connector token", e); }
        finally { spec.clearPassword(); }
    }
}
