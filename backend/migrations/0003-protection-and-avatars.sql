-- v3: tables used by the current Worker but absent from the original v2 migration.
-- Safe to apply to an existing database: both tables and indexes are idempotent.
CREATE TABLE IF NOT EXISTS protection_events (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  state TEXT NOT NULL,
  prev_state TEXT,
  ts INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_protection_device ON protection_events (device_id, ts);

CREATE TABLE IF NOT EXISTS avatars (
  device_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  bytes_b64 TEXT NOT NULL,
  size INTEGER NOT NULL,
  hash TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
