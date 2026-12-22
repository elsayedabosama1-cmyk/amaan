-- v2: unbinding, audit log, and retention bookkeeping.
-- Applied to the staging database only. Production is not touched.
-- Photos stay in D1 (base64) for now; R2 is a later decision, not part of this migration.

ALTER TABLE device_bindings ADD COLUMN revoked_at INTEGER;

CREATE TABLE IF NOT EXISTS audit_log (
  id TEXT PRIMARY KEY,
  household_id TEXT,
  actor_device_id TEXT,
  action TEXT NOT NULL,            -- device_revoked | device_deleted | account_deleted
  target TEXT,
  meta TEXT,
  ts INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_audit_household ON audit_log (household_id, ts);

CREATE TABLE IF NOT EXISTS retention_runs (
  id TEXT PRIMARY KEY,
  table_name TEXT NOT NULL,
  deleted INTEGER NOT NULL,
  ran_at INTEGER NOT NULL,
  note TEXT
);
