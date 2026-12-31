-- Raw FHIR searchset Bundle transport.
-- Payloads are stored as bytes (not JSON) so their exact response representation
-- can be checksummed and relayed without parsing and re-serializing the payload.
-- This transport is deliberately separate from the individual-resource event pipeline.

CREATE TABLE sync_bundle_outbox (
    bundle_id CHAR(36) NOT NULL,
    origin_site_id VARCHAR(128) NOT NULL,
    connector_id VARCHAR(128) NOT NULL,
    resource_type VARCHAR(128) NOT NULL,
    patient_uuid CHAR(36) NOT NULL,
    page_sequence INT UNSIGNED NOT NULL,
    payload LONGBLOB NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    visited_sites JSON NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    PRIMARY KEY (bundle_id),
    UNIQUE KEY uk_sync_bundle_source_page (
        origin_site_id, connector_id, resource_type, patient_uuid, payload_sha256
    ),
    KEY idx_sync_bundle_outbox_status_created (status, created_at),
    KEY idx_sync_bundle_outbox_scope (
        origin_site_id, connector_id, resource_type, patient_uuid, created_at
    )
) ENGINE=InnoDB;

CREATE TABLE sync_bundle_delivery (
    bundle_id CHAR(36) NOT NULL,
    peer_site_id VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_error VARCHAR(4000) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    delivered_at DATETIME(6) NULL,
    PRIMARY KEY (bundle_id, peer_site_id),
    KEY idx_sync_bundle_delivery_queue (status, next_attempt_at, created_at),
    CONSTRAINT fk_sync_bundle_delivery_bundle
        FOREIGN KEY (bundle_id) REFERENCES sync_bundle_outbox(bundle_id),
    CONSTRAINT fk_sync_bundle_delivery_peer
        FOREIGN KEY (peer_site_id) REFERENCES sync_peer(site_id)
) ENGINE=InnoDB;

CREATE TABLE sync_bundle_inbox (
    bundle_id CHAR(36) NOT NULL,
    origin_site_id VARCHAR(128) NOT NULL,
    sender_site_id VARCHAR(128) NOT NULL,
    connector_id VARCHAR(128) NOT NULL,
    resource_type VARCHAR(128) NOT NULL,
    patient_uuid CHAR(36) NOT NULL,
    page_sequence INT UNSIGNED NOT NULL,
    payload LONGBLOB NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    visited_sites JSON NOT NULL,
    received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    status VARCHAR(16) NOT NULL DEFAULT 'RECEIVED',
    PRIMARY KEY (bundle_id),
    KEY idx_sync_bundle_inbox_origin (origin_site_id, received_at),
    KEY idx_sync_bundle_inbox_sender (sender_site_id, received_at),
    KEY idx_sync_bundle_inbox_status (status, received_at)
) ENGINE=InnoDB;
