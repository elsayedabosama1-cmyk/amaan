-- v4: the three tables the deployed Worker writes that this repository never had.
-- The published bundle (see backend/deployed/worker.bundle.js) inserts into device_apps,
-- command_states and relink_requests; a database built only from schema.sql + 0002 + 0003 is
-- missing all three, so app blocking and device relinking fail on their first write.
-- Safe to apply to an existing database: every statement is idempotent.

-- The child's installed-app list, uploaded only when the person turned sharing on. One row per
-- package, and the whole list is replaced on every upload so an uninstalled app disappears.
CREATE TABLE IF NOT EXISTS device_apps (
  device_id TEXT NOT NULL,
  household_id TEXT NOT NULL,
  package TEXT NOT NULL,
  label TEXT,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (device_id, package)
);
CREATE INDEX IF NOT EXISTS idx_device_apps_household ON device_apps (household_id);

-- The state of one block/unblock command as the child's phone reported it: the parent only ever
-- sees "active" after the phone said so. One row per command id.
CREATE TABLE IF NOT EXISTS command_states (
  command_id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  issued_by TEXT,
  type TEXT NOT NULL,
  package TEXT,
  label TEXT,
  until INTEGER,                     -- when the block expires, in ms; NULL means until undone
  state TEXT NOT NULL DEFAULT 'pending',   -- pending | active | failed | expired
  reason TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_command_states_device ON command_states (device_id, created_at);
CREATE INDEX IF NOT EXISTS idx_command_states_household ON command_states (household_id, created_at);

-- Re-pairing a replacement phone to the same child, approved by the parent: the child shows a
-- short code, the parent approves, and the new device takes over the old one's identity in the
-- household. status: waiting | claimed | done | cancelled.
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
