-- v2: unbinding, audit log, retention bookkeeping, and photos moved to R2.
-- Applied to the staging database only. Production is not touched.

ALTER TABLE device_bindings ADD COLUMN revoked_at INTEGER;

CREATE TABLE IF NOT EXISTS audit_log (
  id TEXT PRIMARY KEY,
  household_id TEXT,
  actor_device_id TEXT,
  action TEXT NOT NULL,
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

-- The staging database holds no photos yet, so the table is recreated rather than migrated.
DROP TABLE IF EXISTS photos;
CREATE TABLE photos (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  kind TEXT,
  r2_key TEXT NOT NULL,
  size INTEGER NOT NULL,
  content_type TEXT,
  created_at INTEGER NOT NULL,
  fetched_at INTEGER,
  deleted_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_photos_household ON photos (household_id, created_at);
