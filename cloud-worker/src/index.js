import { computeNextCheckAt } from './competitions.js';
import { runCheckCycle } from './scheduler.js';
import { parseMatchId } from './sources.js';

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
  });
}

function timingSafeEqualString(a, b) {
  const enc = new TextEncoder();
  const ab = enc.encode(String(a ?? ''));
  const bb = enc.encode(String(b ?? ''));
  let diff = ab.length ^ bb.length;
  const max = Math.max(ab.length, bb.length);
  for (let i = 0; i < max; i++) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

function authorized(request, env) {
  const expected = String(env?.SYNC_TOKEN ?? '').trim();
  if (!expected) return false;
  const header = request.headers.get('Authorization') || '';
  if (!header.startsWith('Bearer ')) return false;
  const token = header.slice('Bearer '.length).trim();
  return token.length > 0 && timingSafeEqualString(token, expected);
}

async function readJson(request) {
  try {
    return await request.json();
  } catch {
    return null;
  }
}

function normalizeIncomingMatch(raw) {
  const matchId = String(raw?.matchId ?? raw?.match_id ?? raw?.id ?? '').trim();
  const parsed = parseMatchId(matchId);
  if (!parsed) return { error: `Invalid matchId: ${matchId}` };

  const startMs = Number(raw?.startMs ?? raw?.start_ms ?? raw?.start ?? 0);
  const versionRaw = Number(raw?.version ?? 1);
  const version = Number.isFinite(versionRaw) && versionRaw >= 1 ? Math.trunc(versionRaw) : 1;

  return {
    matchId: parsed.matchId,
    league: String(raw?.league || parsed.league),
    sportGroup: String(raw?.sportGroup ?? raw?.sport_group ?? raw?.group ?? parsed.competition.group),
    source: String(raw?.source || (parsed.kind === 'five' ? '5EPlay' : 'ESPN')),
    title: String(raw?.title ?? ''),
    home: String(raw?.home ?? ''),
    away: String(raw?.away ?? ''),
    eventName: String(raw?.eventName ?? raw?.event_name ?? raw?.event ?? ''),
    startMs: Number.isFinite(startMs) && startMs > 0 ? Math.trunc(startMs) : 0,
    version,
    checkNow: raw?.checkNow === true,
    forceReset: raw?.forceReset === true,
  };
}

async function handleUpsert(request, env) {
  const body = await readJson(request);
  if (!body || typeof body !== 'object') {
    return json({ error: 'Invalid JSON body' }, 400);
  }
  const list = Array.isArray(body.matches) ? body.matches : [body];
  if (list.length === 0) {
    return json({ error: 'No matches provided' }, 400);
  }
  const nowMs = Date.now();
  const results = [];

  for (const raw of list) {
    const item = normalizeIncomingMatch(raw);
    if (item.error) {
      results.push({ ok: false, error: item.error });
      continue;
    }

    const existing = await env.DB
      .prepare('SELECT match_id, version, status FROM subscriptions WHERE match_id = ?')
      .bind(item.matchId)
      .first();

    const nextCheckAt = computeNextCheckAt({
      startMs: item.startMs,
      group: item.sportGroup,
      nowMs,
      checkNow: item.checkNow,
    });

    if (!existing) {
      await env.DB
        .prepare(
          `INSERT INTO subscriptions (
             match_id, league, sport_group, source, title, home, away, event_name,
             start_ms, version, status, next_check_at, created_at, updated_at
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'tracking', ?, ?, ?)`,
        )
        .bind(
          item.matchId,
          item.league,
          item.sportGroup,
          item.source,
          item.title,
          item.home,
          item.away,
          item.eventName,
          item.startMs,
          item.version,
          nextCheckAt,
          nowMs,
          nowMs,
        )
        .run();
      results.push({ ok: true, matchId: item.matchId, action: 'inserted', version: item.version, nextCheckAt });
      continue;
    }

    const existingVersion = Number(existing.version || 0);
    if (!item.forceReset && item.version < existingVersion) {
      results.push({ ok: true, matchId: item.matchId, action: 'ignored_stale', version: existingVersion, status: existing.status });
      continue;
    }
    if (!item.forceReset && (existing.status === 'sent' || existing.status === 'sending' || existing.status === 'uncertain')) {
      results.push({ ok: true, matchId: item.matchId, action: 'ignored_terminal', version: existingVersion, status: existing.status });
      continue;
    }
    if (!item.forceReset && existing.status === 'cancelled' && item.version <= existingVersion) {
      results.push({ ok: true, matchId: item.matchId, action: 'ignored_cancelled', version: existingVersion, status: existing.status });
      continue;
    }

    await env.DB
      .prepare(
        `UPDATE subscriptions
         SET league = ?, sport_group = ?, source = ?, title = ?, home = ?, away = ?, event_name = ?,
             start_ms = ?, version = ?, status = 'tracking', next_check_at = ?,
             check_count = 0, last_error = '', updated_at = ?
         WHERE match_id = ?`,
      )
      .bind(
        item.league,
        item.sportGroup,
        item.source,
        item.title,
        item.home,
        item.away,
        item.eventName,
        item.startMs,
        item.forceReset ? Math.max(item.version, existingVersion + 1) : item.version,
        nextCheckAt,
        nowMs,
        item.matchId,
      )
      .run();

    results.push({ ok: true, matchId: item.matchId, action: item.forceReset ? 'reset' : 'updated', nextCheckAt });
  }

  return json({ ok: true, results });
}

async function handleCancel(request, env) {
  const body = await readJson(request);
  if (!body || typeof body !== 'object') {
    return json({ error: 'Invalid JSON body' }, 400);
  }
  const matchId = String(body.matchId ?? body.match_id ?? body.id ?? '').trim();
  const parsed = parseMatchId(matchId);
  if (!parsed) {
    return json({ error: `Invalid matchId: ${matchId}` }, 400);
  }
  const versionRaw = Number(body.version ?? 1);
  const version = Number.isFinite(versionRaw) && versionRaw >= 1 ? Math.trunc(versionRaw) : 1;
  const nowMs = Date.now();

  const existing = await env.DB
    .prepare('SELECT match_id, version, status FROM subscriptions WHERE match_id = ?')
    .bind(parsed.matchId)
    .first();

  if (!existing) {
    await env.DB
      .prepare(
        `INSERT INTO subscriptions (
           match_id, league, sport_group, source, start_ms, version, status, next_check_at, created_at, updated_at
         ) VALUES (?, ?, ?, ?, 0, ?, 'cancelled', 0, ?, ?)`,
      )
      .bind(
        parsed.matchId,
        parsed.league,
        parsed.competition.group,
        parsed.kind === 'five' ? '5EPlay' : 'ESPN',
        version,
        nowMs,
        nowMs,
      )
      .run();
    return json({ ok: true, matchId: parsed.matchId, action: 'tombstoned', version });
  }

  const existingVersion = Number(existing.version || 0);
  if (version < existingVersion) {
    return json({ ok: true, matchId: parsed.matchId, action: 'ignored_stale', version: existingVersion, status: existing.status });
  }

  await env.DB
    .prepare(
      `UPDATE subscriptions
       SET status = 'cancelled', version = ?, updated_at = ?
       WHERE match_id = ?`,
    )
    .bind(version, nowMs, parsed.matchId)
    .run();

  return json({ ok: true, matchId: parsed.matchId, action: 'cancelled', version });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const { pathname } = url;

    if (request.method === 'GET' && pathname === '/health') {
      return json({ ok: true, service: 'myscore-notify' });
    }

    if (!authorized(request, env)) {
      return json({ error: 'Unauthorized' }, 401);
    }

    if (request.method === 'GET' && pathname === '/v1/subscriptions') {
      const res = await env.DB
        .prepare('SELECT * FROM subscriptions ORDER BY updated_at DESC LIMIT 100')
        .all();
      return json({ ok: true, subscriptions: res?.results ?? [] });
    }

    if (request.method === 'POST' && pathname === '/v1/subscriptions/upsert') {
      return handleUpsert(request, env);
    }

    if (request.method === 'POST' && pathname === '/v1/subscriptions/cancel') {
      return handleCancel(request, env);
    }

    if (request.method === 'POST' && pathname === '/v1/check-now') {
      const summary = await runCheckCycle(env.DB, env);
      return json({ ok: true, summary });
    }

    return json({ error: 'Not found' }, 404);
  },

  async scheduled(_event, env, ctx) {
    ctx.waitUntil(runCheckCycle(env.DB, env));
  },
};
