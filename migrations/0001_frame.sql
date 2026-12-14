CREATE TABLE IF NOT EXISTS ramka_settings (
  id TEXT PRIMARY KEY CHECK (id = 'frame'),
  location_json TEXT NOT NULL,
  revision INTEGER NOT NULL DEFAULT 0,
  preferences_json TEXT,
  native_json TEXT
);
CREATE TABLE IF NOT EXISTS ramka_snapshots (
  id TEXT PRIMARY KEY,
  cipher TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS ramka_pairings (
  id TEXT PRIMARY KEY,
  secret_hash TEXT NOT NULL,
  expires_at INTEGER NOT NULL,
  session_hash TEXT UNIQUE,
  comparison_code TEXT,
  approved_at INTEGER,
  revoked_at INTEGER
);
CREATE TABLE IF NOT EXISTS ramka_sessions (
  token_hash TEXT PRIMARY KEY,
  pairing_id TEXT NOT NULL UNIQUE REFERENCES ramka_pairings(id),
  csrf_hash TEXT NOT NULL,
  expires_at INTEGER NOT NULL,
  revoked_at INTEGER
);
CREATE INDEX IF NOT EXISTS ramka_pairing_expiry ON ramka_pairings(expires_at);
CREATE INDEX IF NOT EXISTS ramka_session_expiry ON ramka_sessions(expires_at);
CREATE TABLE IF NOT EXISTS ramka_rate_limits (
  id TEXT PRIMARY KEY,
  window_start INTEGER NOT NULL,
  attempts INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS ramka_assets (
  id TEXT PRIMARY KEY,
  cipher TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
