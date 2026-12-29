ALTER TABLE sync_delivery
  ADD COLUMN replay_count INT NOT NULL DEFAULT 0,
  ADD COLUMN last_replayed_at DATETIME(6) NULL;

CREATE TABLE sync_delivery_replay_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  event_id CHAR(36) NOT NULL,
  peer_site_id VARCHAR(128) NOT NULL,
  attempts_before INT NOT NULL,
  error_before TEXT NULL,
  replay_reason VARCHAR(500) NOT NULL,
  replayed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX sync_delivery_replay_audit_event_idx(event_id, peer_site_id, replayed_at),
  CONSTRAINT fk_delivery_replay_audit_delivery
    FOREIGN KEY (event_id, peer_site_id)
    REFERENCES sync_delivery(event_id, peer_site_id)
) ENGINE=InnoDB;
