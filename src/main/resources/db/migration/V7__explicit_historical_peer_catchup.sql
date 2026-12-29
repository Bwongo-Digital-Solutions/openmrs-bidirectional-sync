-- Distinguish events that have no eligible destination from successfully delivered events.
ALTER TABLE sync_outbox
  DROP CHECK chk_outbox_status,
  ADD CONSTRAINT chk_outbox_status
    CHECK (status IN ('PENDING','DELIVERED','DEAD','NO_DESTINATION'));

-- Historical delivery is opt-in and auditable. A row is written for every operator request,
-- including requests that find no eligible events.
CREATE TABLE sync_historical_catchup_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  peer_site_id VARCHAR(128) NOT NULL,
  requested_from DATETIME(6) NOT NULL,
  requested_until DATETIME(6) NOT NULL,
  requested_limit INT NOT NULL,
  requested_offset INT NOT NULL,
  deliveries_created INT NOT NULL,
  reason VARCHAR(500) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX sync_historical_catchup_peer_idx(peer_site_id, created_at),
  CONSTRAINT fk_historical_catchup_peer
    FOREIGN KEY (peer_site_id) REFERENCES sync_peer(site_id)
) ENGINE=InnoDB;
