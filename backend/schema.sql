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
  attempts INTEGER NOT NULL DEFAULT 0,
  -- The parent's signature over this command, carried through unchanged for the child to check:
  -- one client id per command, this relay's host as the audience, and the moment it stops being valid.
  client_id TEXT,
  exp INTEGER,
  aud TEXT,
  sig TEXT
);

CREATE TABLE IF NOT EXISTS photos (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  kind TEXT,
  bytes_b64 TEXT NOT NULL,         -- the JPEG itself, base64. Capped by MAX_PHOTO_BYTES and the quota
  size INTEGER NOT NULL,           -- the raw byte length, which is what the quota counts
  created_at INTEGER NOT NULL,
  fetched_at INTEGER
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


-- Protection state transitions. One row per real change, never one per request: the parent app
-- notifies from these rows, so an alert cannot repeat for the same event. Written lazily, when the
-- parent asks for the protection state (there is no cron on the free plan).
CREATE TABLE IF NOT EXISTS protection_events (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  state TEXT NOT NULL,             -- 'protected' | 'paused' | 'stopped'
  prev_state TEXT,                 -- NULL for the first row ever recorded for that device
  ts INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_protection_device ON protection_events (device_id, ts);

-- The child's installed-app list (opt-in), the state of each block command as the phone reported
-- it, and the approved re-pairing of a replacement phone. Created for existing databases by
-- migrations/0004-apps-states-relink.sql; the deployed Worker writes all three.
CREATE TABLE IF NOT EXISTS device_apps (
  device_id TEXT NOT NULL,
  household_id TEXT NOT NULL,
  package TEXT NOT NULL,
  label TEXT,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (device_id, package)
);
CREATE INDEX IF NOT EXISTS idx_device_apps_household ON device_apps (household_id);

CREATE TABLE IF NOT EXISTS command_states (
  command_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  issued_by TEXT,
  type TEXT NOT NULL,
  package TEXT,
  label TEXT,
  until INTEGER,
  state TEXT NOT NULL DEFAULT 'pending',
  reason TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  applied_at INTEGER                -- when the child reported the block really took effect
);
CREATE INDEX IF NOT EXISTS idx_command_states_device ON command_states (device_id, created_at);
CREATE INDEX IF NOT EXISTS idx_command_states_household ON command_states (household_id, created_at);

CREATE TABLE IF NOT EXISTS relink_requests (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  old_device_id TEXT NOT NULL,
  new_device_id TEXT,
  requested_by TEXT,
  code TEXT,
  status TEXT NOT NULL DEFAULT 'waiting',
  same_key INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  claimed_at INTEGER,
  decided_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_relink_household ON relink_requests (household_id, old_device_id, status);
CREATE INDEX IF NOT EXISTS idx_relink_code ON relink_requests (code, status);

-- Profile pictures (the parent's own, and one per child). Separate from photos on purpose: an
-- avatar is not a live capture, it does not count against the photo quota, and the retention sweep
-- never touches it. One row per device, so replacing an avatar frees the old bytes immediately.
CREATE TABLE IF NOT EXISTS avatars (
  device_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  bytes_b64 TEXT NOT NULL,
  size INTEGER NOT NULL,
  hash TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
