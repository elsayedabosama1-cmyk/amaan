-- Amaan backend schema (Cloudflare D1 / SQLite).
-- Every row that belongs to a family carries household_id, and every query filters on it, so one
-- family can never read or command another family's device.

CREATE TABLE IF NOT EXISTS users (
  id TEXT PRIMARY KEY,
  name TEXT,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS households (
  id TEXT PRIMARY KEY,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  household_id TEXT,
  role TEXT NOT NULL,              -- 'child' or 'parent'
  name TEXT,
  created_at INTEGER NOT NULL,
  revoked_at INTEGER
);

CREATE TABLE IF NOT EXISTS device_keys (
  device_id TEXT PRIMARY KEY,
  pubkey TEXT NOT NULL,            -- JWK: {"kty":"EC","crv":"P-256","x":..,"y":..}
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS device_bindings (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  bound_at INTEGER NOT NULL,
  revoked_at INTEGER               -- set when the parent unbinds the device; the row stays as history
);

CREATE TABLE IF NOT EXISTS locations (
  id TEXT PRIMARY KEY,
  device_id TEXT NOT NULL,
  household_id TEXT NOT NULL,
  lat REAL NOT NULL,
  lon REAL NOT NULL,
  accuracy REAL,
  ts INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS device_status (
  device_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  battery INTEGER,
  locked INTEGER,
  ts INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS safe_zones (
  device_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  lat REAL NOT NULL,
  lon REAL NOT NULL,
  radius_m INTEGER NOT NULL,
  armed INTEGER NOT NULL DEFAULT 1,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS events (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  type TEXT NOT NULL,
  kind TEXT,
  message TEXT,
  payload TEXT,
  ts INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS commands (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  type TEXT NOT NULL,
  payload TEXT,
  created_at INTEGER NOT NULL,
  acked_at INTEGER,
  status TEXT,                     -- 'executed' or 'failed' once acked
  attempts INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS photos (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  kind TEXT,
  r2_key TEXT NOT NULL,            -- the bytes live in R2; D1 keeps the pointer and the owner
  size INTEGER NOT NULL,
  content_type TEXT,
  created_at INTEGER NOT NULL,
  fetched_at INTEGER,
  deleted_at INTEGER               -- set when an R2 delete failed, so the sweep retries it
);

CREATE TABLE IF NOT EXISTS pair_codes (
  code TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  used_at INTEGER
);

CREATE TABLE IF NOT EXISTS nonces (
  device_id TEXT NOT NULL,
  nonce TEXT NOT NULL,
  ts INTEGER NOT NULL,
  PRIMARY KEY (device_id, nonce)
);

CREATE TABLE IF NOT EXISTS rate_limits (
  device_id TEXT NOT NULL,
  window_start INTEGER NOT NULL,
  count INTEGER NOT NULL,
  PRIMARY KEY (device_id, window_start)
);

CREATE INDEX IF NOT EXISTS idx_commands_device ON commands (device_id, acked_at, created_at);
CREATE INDEX IF NOT EXISTS idx_events_household ON events (household_id, ts);
CREATE INDEX IF NOT EXISTS idx_locations_device ON locations (device_id, ts);
CREATE INDEX IF NOT EXISTS idx_photos_household ON photos (household_id, created_at);

CREATE TABLE IF NOT EXISTS audit_log (
  id TEXT PRIMARY KEY,
  household_id TEXT,
  actor_device_id TEXT,
  action TEXT NOT NULL,            -- device_revoked | device_deleted | account_deleted | register | pair_claim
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
