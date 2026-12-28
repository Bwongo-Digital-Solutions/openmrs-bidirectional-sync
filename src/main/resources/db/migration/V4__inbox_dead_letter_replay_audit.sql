ALTER TABLE sync_inbox
  ADD COLUMN replay_count INT NOT NULL DEFAULT 0,
  ADD COLUMN last_replayed_at DATETIME(6) NULL;
