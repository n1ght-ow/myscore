const INITIALIZED = new WeakSet();

export const DEFAULT_PREFERENCES = {
  preMatch: true,
  milestones: true,
  finalScore: true,
  spoilerFree: false,
  quietStartHour: -1,
  quietEndHour: -1,
};

const SCHEMA_STATEMENTS = [
  `CREATE TABLE IF NOT EXISTS subscriptions (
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
  )`,
  `CREATE INDEX IF NOT EXISTS idx_subscriptions_due ON subscriptions (status, next_check_at)`,
  `CREATE INDEX IF NOT EXISTS idx_subscriptions_status_updated ON subscriptions (status, updated_at DESC)`,
  `CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at INTEGER NOT NULL
  )`,
  `CREATE TABLE IF NOT EXISTS followed_teams (
    team_key TEXT PRIMARY KEY,
    league TEXT NOT NULL,
    sport_group TEXT NOT NULL,
    team_id TEXT NOT NULL,
    team_name TEXT NOT NULL,
    logo TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL
  )`,
];

export async function ensureSchema(db) {
  if (!db || INITIALIZED.has(db)) return;
  for (const sql of SCHEMA_STATEMENTS) {
    try {
      await db.prepare(sql).run();
    } catch {
      // Mock DBs or already-migrated DBs without DDL support can safely continue.
    }
  }
  INITIALIZED.add(db);
}

export async function getMeta(db, key) {
  try {
    const row = await db.prepare('SELECT value FROM meta WHERE key = ?').bind(key).first();
    return row?.value ?? null;
  } catch {
    return null;
  }
}

export async function setMeta(db, key, value, nowMs = Date.now()) {
  const serialized = typeof value === 'string' ? value : JSON.stringify(value);
  await db
    .prepare(
      `INSERT INTO meta (key, value, updated_at) VALUES (?, ?, ?)
       ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
    )
    .bind(key, serialized, nowMs)
    .run();
}

export function normalizePreferences(raw) {
  const src = raw && typeof raw === 'object' ? raw : {};
  const hour = (val) => {
    const n = Number(val);
    if (!Number.isFinite(n)) return -1;
    const h = Math.trunc(n);
    return h >= 0 && h <= 23 ? h : -1;
  };
  const qs = hour(src.quietStartHour);
  const qe = hour(src.quietEndHour);
  return {
    preMatch: src.preMatch !== false,
    milestones: src.milestones !== false,
    finalScore: src.finalScore !== false,
    spoilerFree: src.spoilerFree === true,
    quietStartHour: qs >= 0 && qe >= 0 && qs !== qe ? qs : -1,
    quietEndHour: qs >= 0 && qe >= 0 && qs !== qe ? qe : -1,
  };
}

export async function getPreferences(db) {
  const raw = await getMeta(db, 'preferences');
  if (!raw) return { ...DEFAULT_PREFERENCES };
  try {
    return normalizePreferences(JSON.parse(raw));
  } catch {
    return { ...DEFAULT_PREFERENCES };
  }
}

export async function savePreferences(db, prefs, nowMs = Date.now()) {
  const normalized = normalizePreferences(prefs);
  await setMeta(db, 'preferences', JSON.stringify(normalized), nowMs);
  return normalized;
}
