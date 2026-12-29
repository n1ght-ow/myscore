import { computeNextCheckAt, findCompetition } from './competitions.js';
import { ensureSchema, getMeta, getPreferences, savePreferences } from './db.js';
import { sendAlert } from './notify.js';
import { handleAggregatedFeed, handleSourceProxy } from './proxy.js';
import { runCheckCycle, syncSingleFollowedTeam } from './scheduler.js';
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

async function runBatch(db, statements) {
  if (statements.length === 0) return;
  if (typeof db.batch === 'function') {
    await db.batch(statements);
    return;
  }
  for (const stmt of statements) {
    await stmt.run();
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
  const writes = [];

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
      title: item.title,
    });

    if (!existing) {
      writes.push(
        env.DB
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
          ),
      );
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

    const nextVersion = item.forceReset ? Math.max(item.version, existingVersion + 1) : item.version;
    writes.push(
      env.DB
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
          nextVersion,
          nextCheckAt,
          nowMs,
          item.matchId,
        ),
    );

    results.push({ ok: true, matchId: item.matchId, action: item.forceReset ? 'reset' : 'updated', version: nextVersion, nextCheckAt });
  }

  await runBatch(env.DB, writes);
  return json({ ok: true, results });
}

async function cancelOne(db, raw, nowMs, writes) {
  const matchId = String(raw?.matchId ?? raw?.match_id ?? raw?.id ?? '').trim();
  const parsed = parseMatchId(matchId);
  if (!parsed) {
    return { ok: false, error: `Invalid matchId: ${matchId}` };
  }
  const versionRaw = Number(raw?.version ?? 1);
  const version = Number.isFinite(versionRaw) && versionRaw >= 1 ? Math.trunc(versionRaw) : 1;

  const existing = await db
    .prepare('SELECT match_id, version, status FROM subscriptions WHERE match_id = ?')
    .bind(parsed.matchId)
    .first();

  if (!existing) {
    writes.push(
      db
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
        ),
    );
    return { ok: true, matchId: parsed.matchId, action: 'tombstoned', version };
  }

  const existingVersion = Number(existing.version || 0);
  if (version < existingVersion) {
    return { ok: true, matchId: parsed.matchId, action: 'ignored_stale', version: existingVersion, status: existing.status };
  }

  writes.push(
    db
      .prepare(
        `UPDATE subscriptions
         SET status = 'cancelled', version = ?, updated_at = ?
         WHERE match_id = ?`,
      )
      .bind(version, nowMs, parsed.matchId),
  );

  return { ok: true, matchId: parsed.matchId, action: 'cancelled', version };
}

async function handleCancel(request, env) {
  const body = await readJson(request);
  if (!body || typeof body !== 'object') {
    return json({ error: 'Invalid JSON body' }, 400);
  }
  const nowMs = Date.now();
  const writes = [];

  if (Array.isArray(body.cancels)) {
    const results = [];
    for (const item of body.cancels) {
      results.push(await cancelOne(env.DB, item, nowMs, writes));
    }
    await runBatch(env.DB, writes);
    return json({ ok: true, results });
  }

  const outcome = await cancelOne(env.DB, body, nowMs, writes);
  if (!outcome.ok) return json(outcome, 400);
  await runBatch(env.DB, writes);
  return json(outcome);
}

async function handleListSubscriptions(env) {
  const trackingRes = await env.DB
    .prepare("SELECT * FROM subscriptions WHERE status = 'tracking' ORDER BY start_ms ASC")
    .all();
  const recentRes = await env.DB
    .prepare("SELECT * FROM subscriptions WHERE status != 'tracking' ORDER BY updated_at DESC LIMIT 30")
    .all();

  const tracking = trackingRes?.results ?? [];
  const recent = recentRes?.results ?? [];
  const combined = [...tracking, ...recent];
  let maxVersion = 0;
  for (const row of combined) {
    const v = Number(row?.version || 0);
    if (v > maxVersion) maxVersion = v;
  }
  return json({ ok: true, subscriptions: combined, maxVersion });
}

async function handleDiagnostics(env) {
  const trackingRes = await env.DB
    .prepare("SELECT * FROM subscriptions WHERE status = 'tracking' ORDER BY start_ms ASC")
    .all();
  const recentSentRes = await env.DB
    .prepare("SELECT * FROM subscriptions WHERE status = 'sent' ORDER BY updated_at DESC LIMIT 20")
    .all();
  const issuesRes = await env.DB
    .prepare("SELECT * FROM subscriptions WHERE status IN ('uncertain', 'expired') OR (last_error != '' AND status = 'tracking') ORDER BY updated_at DESC LIMIT 20")
    .all();
  let followedTeamsCount = 0;
  try {
    const teamRes = await env.DB.prepare('SELECT * FROM followed_teams ORDER BY created_at DESC LIMIT 100').all();
    followedTeamsCount = (teamRes?.results ?? []).length;
  } catch {
    followedTeamsCount = 0;
  }

  const lastCronRaw = await getMeta(env.DB, 'last_cron_at');
  const lastSummaryRaw = await getMeta(env.DB, 'last_cron_summary');
  let lastCronSummary = null;
  if (lastSummaryRaw) {
    try {
      lastCronSummary = JSON.parse(lastSummaryRaw);
    } catch {
      lastCronSummary = null;
    }
  }
  const preferences = await getPreferences(env.DB);
  const tracking = trackingRes?.results ?? [];
  const recentDeliveries = recentSentRes?.results ?? [];
  const issues = issuesRes?.results ?? [];

  let uncertain = 0;
  let expired = 0;
  for (const row of issues) {
    if (row.status === 'uncertain') uncertain += 1;
    if (row.status === 'expired') expired += 1;
  }

  return json({
    ok: true,
    lastCronAt: Number(lastCronRaw || 0),
    lastCronSummary,
    counts: {
      tracking: tracking.length,
      sent: recentDeliveries.length,
      uncertain,
      expired,
      followedTeams: followedTeamsCount,
    },
    recentDeliveries: recentDeliveries.map((r) => ({
      matchId: r.match_id,
      league: r.league,
      title: r.title || `${r.home} ${r.last_score || 'vs'} ${r.away}`.trim(),
      sentAt: r.sent_at || r.updated_at,
      messageId: r.scmax_message_id || '',
    })),
    issues: issues.map((r) => ({
      matchId: r.match_id,
      league: r.league,
      title: r.title || `${r.home} vs ${r.away}`.trim(),
      status: r.status,
      error: r.last_error || '',
      updatedAt: r.updated_at || 0,
    })),
    preferences,
  });
}

async function handleTestPush(env) {
  const now = new Date(Date.now() + 8 * 3600_000);
  const stamp = `${now.getUTCFullYear()}-${String(now.getUTCMonth() + 1).padStart(2, '0')}-${String(now.getUTCDate()).padStart(2, '0')} ${String(now.getUTCHours()).padStart(2, '0')}:${String(now.getUTCMinutes()).padStart(2, '0')}`;
  const result = await sendAlert(env, {
    title: 'MyScore 测试推送',
    short: `云端推送链路正常 · ${stamp} (北京时间)`,
    desp: `**N1ghtScore 云端测试通知**\n\n- 时间：${stamp} (北京时间)\n- 状态：Worker 与推送通道工作正常`,
    tags: ['MyScore', 'Test'],
  });
  return json({
    ok: result.outcome === 'sent',
    outcome: result.outcome,
    channel: result.channel || 'scmax',
    messageId: result.messageId || '',
    error: result.error || '',
  }, result.outcome === 'sent' ? 200 : 502);
}

async function handleFollowTeam(request, env) {
  const body = await readJson(request);
  if (!body || typeof body !== 'object') {
    return json({ error: 'Invalid JSON body' }, 400);
  }
  const league = String(body.league ?? '').trim();
  const teamId = String(body.teamId ?? body.team_id ?? '').trim();
  const teamName = String(body.teamName ?? body.team_name ?? '').trim();
  const logo = String(body.logo ?? '').trim();
  const comp = findCompetition(league);
  if (!comp || !teamId || !teamName) {
    return json({ error: 'Invalid league, teamId, or teamName' }, 400);
  }
  const teamKey = `${league}:${teamId}`;
  const sportGroup = String(body.sportGroup ?? comp.group);
  const nowMs = Date.now();
  await env.DB
    .prepare(
      `INSERT INTO followed_teams (team_key, league, sport_group, team_id, team_name, logo, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(team_key) DO UPDATE SET team_name = excluded.team_name, logo = excluded.logo`,
    )
    .bind(teamKey, league, sportGroup, teamId, teamName, logo, nowMs)
    .run();

  let added = 0;
  try {
    added = await syncSingleFollowedTeam(
      env.DB,
      { team_key: teamKey, league, sport_group: sportGroup, team_id: teamId, team_name: teamName, logo },
      nowMs,
      fetch,
    );
  } catch {
    added = 0;
  }
  return json({ ok: true, teamKey, added });
}

async function handleUnfollowTeam(request, env) {
  const body = await readJson(request);
  if (!body || typeof body !== 'object') {
    return json({ error: 'Invalid JSON body' }, 400);
  }
  const teamKey = String(
    body.teamKey ?? body.team_key ?? (body.league && body.teamId ? `${body.league}:${body.teamId}` : ''),
  ).trim();
  if (!teamKey) {
    return json({ error: 'Missing teamKey' }, 400);
  }
  await env.DB.prepare('DELETE FROM followed_teams WHERE team_key = ?').bind(teamKey).run();
  return json({ ok: true, teamKey });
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

    await ensureSchema(env.DB);

    if (request.method === 'GET' && pathname === '/v1/subscriptions') {
      return handleListSubscriptions(env);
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

    if (request.method === 'GET' && pathname === '/v1/diagnostics') {
      return handleDiagnostics(env);
    }

    if (request.method === 'POST' && pathname === '/v1/test-push') {
      return handleTestPush(env);
    }

    if (request.method === 'GET' && pathname === '/v1/preferences') {
      const preferences = await getPreferences(env.DB);
      return json({ ok: true, preferences });
    }

    if ((request.method === 'POST' || request.method === 'PUT') && pathname === '/v1/preferences') {
      const body = await readJson(request);
      if (!body || typeof body !== 'object') {
        return json({ error: 'Invalid JSON body' }, 400);
      }
      const preferences = await savePreferences(env.DB, body, Date.now());
      return json({ ok: true, preferences });
    }

    if (request.method === 'GET' && pathname === '/v1/followed-teams') {
      const res = await env.DB.prepare('SELECT * FROM followed_teams ORDER BY created_at DESC LIMIT 100').all();
      return json({ ok: true, teams: res?.results ?? [] });
    }

    if (request.method === 'POST' && pathname === '/v1/followed-teams/follow') {
      return handleFollowTeam(request, env);
    }

    if (request.method === 'POST' && pathname === '/v1/followed-teams/unfollow') {
      return handleUnfollowTeam(request, env);
    }

    if (request.method === 'GET' && pathname === '/v1/source') {
      const res = await handleSourceProxy(url);
      return json(res.body, res.status);
    }

    if (request.method === 'GET' && pathname === '/v1/feed') {
      const res = await handleAggregatedFeed(url);
      return json(res.body, res.status);
    }

    return json({ error: 'Not found' }, 404);
  },

  async scheduled(_event, env, ctx) {
    ctx.waitUntil(runCheckCycle(env.DB, env));
  },
};
