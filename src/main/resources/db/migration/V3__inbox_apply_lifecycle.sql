ALTER TABLE sync_inbox
  ADD COLUMN attempt_count INT NOT NULL DEFAULT 0,
  ADD COLUMN next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  ADD COLUMN processing_updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  ADD COLUMN last_error TEXT NULL,
  ADD INDEX sync_inbox_apply_idx(processing_status,next_attempt_at,received_at);

UPDATE sync_inbox SET processing_status='RECEIVED' WHERE processing_status='RECEIVED';