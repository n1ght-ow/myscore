CREATE TABLE IF NOT EXISTS subscriptions (
  match_id TEXT PRIMARY KEY,
  league TEXT NOT NULL,
  sport_group TEXT NOT NULL,
  source TEXT NOT NULL,
  title TEXT NOT NULL DEFAULT '',
  home TEXT NOT NULL DEFAULT '',
  away TEXT NOT NULL DEFAULT '',
  event_name TEXT NOT NULL DEFAULT '',
  start_ms INTEGER NOT NULL,
  version INTEGER NOT NULL DEFAULT 1,
  status TEXT NOT NULL DEFAULT 'tracking',
  next_check_at INTEGER NOT NULL,
  check_count INTEGER NOT NULL DEFAULT 0,
  last_state TEXT NOT NULL DEFAULT '',
  last_score TEXT NOT NULL DEFAULT '',
  last_checked_at INTEGER NOT NULL DEFAULT 0,
  last_error TEXT NOT NULL DEFAULT '',
  sent_milestones TEXT NOT NULL DEFAULT '',
  scmax_message_id TEXT NOT NULL DEFAULT '',
  sent_at INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_subscriptions_due
  ON subscriptions (status, next_check_at);

CREATE INDEX IF NOT EXISTS idx_subscriptions_status_updated
  ON subscriptions (status, updated_at DESC);

CREATE TABLE IF NOT EXISTS meta (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS followed_teams (
  team_key TEXT PRIMARY KEY,
  league TEXT NOT NULL,
  sport_group TEXT NOT NULL,
  team_id TEXT NOT NULL,
  team_name TEXT NOT NULL,
  logo TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL
);
