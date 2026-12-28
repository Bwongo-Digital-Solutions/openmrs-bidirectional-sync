CREATE TABLE sync_connector (
  connector_id VARCHAR(64) PRIMARY KEY,
  connector_type VARCHAR(32) NOT NULL,
  display_name VARCHAR(128) NOT NULL,
  token_salt CHAR(32) NOT NULL,
  token_hash CHAR(64) NOT NULL,
  token_iterations INT NOT NULL DEFAULT 120000,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  last_seen_at DATETIME(6),
  last_accepted_at DATETIME(6),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT chk_sync_connector_type CHECK (connector_type IN ('OPENMRS_OMOD','MYSQL_CDC','ATOMFEED','REST_FHIR','CUSTOM'))
) ENGINE=InnoDB;

CREATE TABLE sync_connector_checkpoint (
  connector_id VARCHAR(64) PRIMARY KEY,
  source_cursor TEXT,
  last_event_id CHAR(36),
  accepted_events BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_connector_checkpoint FOREIGN KEY(connector_id) REFERENCES sync_connector(connector_id) ON DELETE CASCADE
) ENGINE=InnoDB;
