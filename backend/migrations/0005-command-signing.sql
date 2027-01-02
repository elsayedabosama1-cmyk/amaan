-- v5: the columns the deployed Worker writes for signed commands and for the applied block state.
--
-- commands carries the parent's signature over each command (client_id, exp, aud, sig) so the relay
-- can hand it to the child unchanged; command_states records the moment a block really took effect
-- (applied_at). A database built before this migration has neither.
--
-- Apply once. SQLite has no ADD COLUMN IF NOT EXISTS, so this file is not safe to re-run; check
-- first with:
--   SELECT name FROM pragma_table_info('commands') WHERE name IN ('client_id','exp','aud','sig');
ALTER TABLE commands ADD COLUMN client_id TEXT;
ALTER TABLE commands ADD COLUMN exp INTEGER;
ALTER TABLE commands ADD COLUMN aud TEXT;
ALTER TABLE commands ADD COLUMN sig TEXT;
ALTER TABLE command_states ADD COLUMN applied_at INTEGER;

CREATE INDEX IF NOT EXISTS idx_commands_client ON commands (household_id, client_id);
