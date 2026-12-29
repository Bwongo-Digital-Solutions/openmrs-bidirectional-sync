CREATE TABLE sync_fhir_source_checkpoint (
  connector_id VARCHAR(64) NOT NULL,
  resource_type VARCHAR(32) NOT NULL,
  last_updated DATETIME(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (connector_id, resource_type),
  CONSTRAINT fk_fhir_source_checkpoint_connector
    FOREIGN KEY (connector_id) REFERENCES sync_connector(connector_id) ON DELETE CASCADE,
  CONSTRAINT chk_fhir_source_resource_type
    CHECK (resource_type IN ('Patient', 'Encounter', 'Observation'))
) ENGINE=InnoDB;
