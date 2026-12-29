import test from 'node:test';
import assert from 'node:assert/strict';

import worker from '../src/index.js';
import { findCompetition } from '../src/competitions.js';
import { parseEspnEvents, parseFiveMatch } from '../src/sources.js';
import { formatNotification, formatScore, resolveScmaxUrl, stripNbaCity } from '../src/notify.js';
import { POLL_INTERVAL_MS, runCheckCycle } from '../src/scheduler.js';

function createMockD1() {
  const rows = new Map();
  const meta = new Map();
  const followedTeams = new Map();

  function normalizeSql(sql) {
    return sql.replace(/\s+/g, ' ').trim();
  }

  function cloneRow(row) {
    return row ? { ...row } : null;
  }

  function exec(rawSql, args, mode) {
    const sql = normalizeSql(rawSql);

    if (sql.startsWith('CREATE TABLE') || sql.startsWith('CREATE INDEX')) {
      return { success: true, meta: { changes: 0 } };
    }

    if (sql === 'SELECT value FROM meta WHERE key = ?') {
      const row = meta.get(args[0]);
      if (!row) return mode === 'first' ? null : { results: [] };
      return mode === 'first' ? { value: row.value } : { results: [{ value: row.value }] };
    }

    if (sql.startsWith('INSERT INTO meta (key, value, updated_at)')) {
      const [key, value, updated_at] = args;
      meta.set(key, { key, value, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'SELECT * FROM followed_teams ORDER BY created_at DESC LIMIT 50' || sql === 'SELECT * FROM followed_teams ORDER BY created_at DESC LIMIT 100') {
      const list = [...followedTeams.values()].sort((a, b) => b.created_at - a.created_at).map(cloneRow);
      return { results: list };
    }

    if (sql.startsWith('INSERT INTO followed_teams')) {
      const [team_key, league, sport_group, team_id, team_name, logo, created_at] = args;
      followedTeams.set(team_key, { team_key, league, sport_group, team_id, team_name, logo, created_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'DELETE FROM followed_teams WHERE team_key = ?') {
      const deleted = followedTeams.delete(args[0]) ? 1 : 0;
      return { success: true, meta: { changes: deleted } };
    }

    if (sql === "SELECT * FROM subscriptions WHERE status = 'tracking' ORDER BY start_ms ASC") {
      const list = [...rows.values()]
        .filter((r) => r.status === 'tracking')
        .sort((a, b) => a.start_ms - b.start_ms)
        .map(cloneRow);
      return { results: list };
    }

    if (sql === "SELECT * FROM subscriptions WHERE status != 'tracking' ORDER BY updated_at DESC LIMIT 30") {
      const list = [...rows.values()]
        .filter((r) => r.status !== 'tracking')
        .sort((a, b) => b.updated_at - a.updated_at)
        .slice(0, 30)
        .map(cloneRow);
      return { results: list };
    }

    if (sql === "SELECT * FROM subscriptions WHERE status = 'sent' ORDER BY updated_at DESC LIMIT 20") {
      const list = [...rows.values()]
        .filter((r) => r.status === 'sent')
        .sort((a, b) => b.updated_at - a.updated_at)
        .slice(0, 20)
        .map(cloneRow);
      return { results: list };
    }

    if (sql.startsWith("SELECT * FROM subscriptions WHERE status IN ('uncertain', 'expired') OR (last_error != '' AND status = 'tracking')")) {
      const list = [...rows.values()]
        .filter((r) => r.status === 'uncertain' || r.status === 'expired' || (r.last_error && r.status === 'tracking'))
        .sort((a, b) => b.updated_at - a.updated_at)
        .slice(0, 20)
        .map(cloneRow);
      return { results: list };
    }

    if (sql === "UPDATE subscriptions SET status = 'uncertain', last_error = 'Recovered from interrupted send', updated_at = ? WHERE status = 'sending' AND updated_at < ?") {
      const [nowMs, cutoff] = args;
      let changes = 0;
      for (const row of rows.values()) {
        if (row.status === 'sending' && row.updated_at < cutoff) {
          row.status = 'uncertain';
          row.last_error = 'Recovered from interrupted send';
          row.updated_at = nowMs;
          changes += 1;
        }
      }
      return { success: true, meta: { changes } };
    }

    if (sql === "DELETE FROM subscriptions WHERE status IN ('sent', 'cancelled', 'expired') AND updated_at < ?") {
      const [cutoff] = args;
      let changes = 0;
      for (const [k, row] of rows.entries()) {
        if ((row.status === 'sent' || row.status === 'cancelled' || row.status === 'expired') && row.updated_at < cutoff) {
          rows.delete(k);
          changes += 1;
        }
      }
      return { success: true, meta: { changes } };
    }

    if (sql === "UPDATE subscriptions SET status = 'sent', scmax_message_id = 'muted', sent_at = ?, last_error = '', updated_at = ? WHERE match_id = ?") {
      const [sent_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'sent', scmax_message_id: 'muted', sent_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === "UPDATE subscriptions SET start_ms = ?, last_state = 'final', last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ? WHERE match_id = ? AND status = 'tracking'") {
      const [start_ms, last_score, next_check_at, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { start_ms, last_state: 'final', last_score, next_check_at, check_count, last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql.startsWith('SELECT * FROM subscriptions WHERE status = \'tracking\' AND next_check_at <= ?')) {
      const [nowMs, limit] = args;
      const list = [...rows.values()]
        .filter((r) => r.status === 'tracking' && r.next_check_at <= nowMs)
        .sort((a, b) => a.next_check_at - b.next_check_at)
        .slice(0, limit)
        .map(cloneRow);
      return { results: list };
    }

    if (sql === 'SELECT * FROM subscriptions ORDER BY updated_at DESC LIMIT 100') {
      const list = [...rows.values()]
        .sort((a, b) => b.updated_at - a.updated_at)
        .slice(0, 100)
        .map(cloneRow);
      return { results: list };
    }

    if (sql === 'SELECT match_id, version, status FROM subscriptions WHERE match_id = ?') {
      const row = rows.get(args[0]);
      if (!row) return mode === 'first' ? null : { results: [] };
      const picked = { match_id: row.match_id, version: row.version, status: row.status };
      return mode === 'first' ? picked : { results: [picked] };
    }

    if (sql.startsWith('INSERT INTO subscriptions ( match_id, league, sport_group, source, title, home, away, event_name, start_ms, version, status, next_check_at, created_at, updated_at )')) {
      const [match_id, league, sport_group, source, title, home, away, event_name, start_ms, version, next_check_at, created_at, updated_at] = args;
      rows.set(match_id, {
        match_id,
        league,
        sport_group,
        source,
        title,
        home,
        away,
        event_name,
        start_ms,
        version,
        status: 'tracking',
        next_check_at,
        check_count: 0,
        last_state: '',
        last_score: '',
        last_checked_at: 0,
        last_error: '',
        scmax_message_id: '',
        sent_at: 0,
        created_at,
        updated_at,
      });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql.startsWith('INSERT INTO subscriptions ( match_id, league, sport_group, source, start_ms, version, status, next_check_at, created_at, updated_at )')) {
      const [match_id, league, sport_group, source, version, created_at, updated_at] = args;
      rows.set(match_id, {
        match_id,
        league,
        sport_group,
        source,
        title: '',
        home: '',
        away: '',
        event_name: '',
        start_ms: 0,
        version,
        status: 'cancelled',
        next_check_at: 0,
        check_count: 0,
        last_state: '',
        last_score: '',
        last_checked_at: 0,
        last_error: '',
        scmax_message_id: '',
        sent_at: 0,
        created_at,
        updated_at,
      });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql.startsWith('UPDATE subscriptions SET league = ?, sport_group = ?, source = ?, title = ?, home = ?, away = ?, event_name = ?, start_ms = ?, version = ?, status = \'tracking\', next_check_at = ?, check_count = 0, last_error = \'\', updated_at = ? WHERE match_id = ?')) {
      const [league, sport_group, source, title, home, away, event_name, start_ms, version, next_check_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, {
        league, sport_group, source, title, home, away, event_name, start_ms, version,
        status: 'tracking', next_check_at, check_count: 0, last_error: '', updated_at,
      });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'cancelled\', version = ?, updated_at = ? WHERE match_id = ?') {
      const [version, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'cancelled', version, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'cancelled\', last_state = \'cancelled\', last_checked_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'cancelled', last_state: 'cancelled', last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'sending\', last_state = \'final\', last_score = ?, last_checked_at = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [last_score, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'sending', last_state: 'final', last_score, last_checked_at, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'sent\', scmax_message_id = ?, sent_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ?') {
      const [scmax_message_id, sent_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'sent', scmax_message_id, sent_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'uncertain\', last_error = ?, updated_at = ? WHERE match_id = ?') {
      const [last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'uncertain', last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'tracking\', check_count = ?, next_check_at = ?, last_error = ?, updated_at = ? WHERE match_id = ?') {
      const [check_count, next_check_at, last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row) return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'tracking', check_count, next_check_at, last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET start_ms = ?, last_state = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [start_ms, last_state, next_check_at, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { start_ms, last_state, next_check_at, check_count, last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET start_ms = ?, last_state = ?, last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [start_ms, last_state, last_score, next_check_at, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { start_ms, last_state, last_score, next_check_at, check_count, last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET start_ms = ?, last_state = \'final\', next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = \'final result incomplete\', updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [start_ms, next_check_at, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { start_ms, last_state: 'final', next_check_at, check_count, last_checked_at, last_error: 'final result incomplete', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET check_count = ?, next_check_at = ?, last_checked_at = ?, last_error = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [check_count, next_check_at, last_checked_at, last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { check_count, next_check_at, last_checked_at, last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'expired\', check_count = ?, last_checked_at = ?, last_error = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [check_count, last_checked_at, last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'expired', check_count, last_checked_at, last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'expired\', start_ms = ?, last_state = ?, check_count = ?, last_checked_at = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [start_ms, last_state, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'expired', start_ms, last_state, check_count, last_checked_at, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET status = \'expired\', start_ms = ?, last_state = ?, last_score = ?, check_count = ?, last_checked_at = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [start_ms, last_state, last_score, check_count, last_checked_at, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { status: 'expired', start_ms, last_state, last_score, check_count, last_checked_at, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET sent_milestones = ?, start_ms = ?, last_state = \'scheduled\', next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ? AND status = \'tracking\' AND sent_milestones = ?') {
      const [sent_milestones, start_ms, next_check_at, check_count, last_checked_at, updated_at, match_id, expected_milestones] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking' || String(row.sent_milestones ?? '') !== String(expected_milestones ?? '')) {
        return { success: true, meta: { changes: 0 } };
      }
      Object.assign(row, { sent_milestones, start_ms, last_state: 'scheduled', next_check_at, check_count, last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET sent_milestones = ?, start_ms = ?, last_state = \'live\', last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = \'\', updated_at = ? WHERE match_id = ? AND status = \'tracking\' AND sent_milestones = ?') {
      const [sent_milestones, start_ms, last_score, next_check_at, check_count, last_checked_at, updated_at, match_id, expected_milestones] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking' || String(row.sent_milestones ?? '') !== String(expected_milestones ?? '')) {
        return { success: true, meta: { changes: 0 } };
      }
      Object.assign(row, { sent_milestones, start_ms, last_state: 'live', last_score, next_check_at, check_count, last_checked_at, last_error: '', updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET sent_milestones = ?, next_check_at = ?, last_error = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [sent_milestones, next_check_at, last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { sent_milestones, next_check_at, last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    if (sql === 'UPDATE subscriptions SET last_error = ?, updated_at = ? WHERE match_id = ? AND status = \'tracking\'') {
      const [last_error, updated_at, match_id] = args;
      const row = rows.get(match_id);
      if (!row || row.status !== 'tracking') return { success: true, meta: { changes: 0 } };
      Object.assign(row, { last_error, updated_at });
      return { success: true, meta: { changes: 1 } };
    }

    throw new Error(`Unhandled SQL in mock D1: ${sql}`);
  }

  return {
    rows,
    meta,
    followedTeams,
    seed(row) {
      rows.set(row.match_id, {
        title: '', home: '', away: '', event_name: '',
        version: 1, status: 'tracking', check_count: 0,
        last_state: '', last_score: '', last_checked_at: 0, last_error: '',
        sent_milestones: '',
        scmax_message_id: '', sent_at: 0, created_at: 1, updated_at: 1,
        ...row,
      });
    },
    async batch(statements) {
      const out = [];
      for (const s of statements) out.push(await s.run());
      return out;
    },
    prepare(sql) {
      return {
        async all() {
          return exec(sql, [], 'all');
        },
        async run() {
          return exec(sql, [], 'run');
        },
        bind(...args) {
          return {
            all: async () => exec(sql, args, 'all'),
            first: async () => exec(sql, args, 'first'),
            run: async () => exec(sql, args, 'run'),
          };
        },
      };
    },
  };
}

function espnBoard(eventId, compId, { date = '2026-12-27T15:00Z', statusName = 'STATUS_FINAL', state = 'post', home = 'Manchester City', away = 'Chelsea', homeScore = '3', awayScore = '2', homePen, awayPen, venue = 'Etihad Stadium' } = {}) {
  const homeObj = {
    homeAway: 'home',
    score: homeScore,
    team: { displayName: home },
    ...(homePen !== undefined ? { shootoutScore: String(homePen) } : {}),
  };
  const awayObj = {
    homeAway: 'away',
    score: awayScore,
    team: { displayName: away },
    ...(awayPen !== undefined ? { shootoutScore: String(awayPen) } : {}),
  };
  return {
    events: [
      {
        id: eventId,
        date,
        links: [{ href: `https://www.espn.com/soccer/match/_/gameId/${eventId}` }],
        competitions: [
          {
            id: compId,
            date,
            timeValid: true,
            venue: { fullName: venue },
            status: { type: { name: statusName, state } },
            competitors: [homeObj, awayObj],
          },
        ],
      },
    ],
  };
}

function jsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

test('1. football normal final + shootout formatting and ServerChan Max payload', async () => {
  const env = { SCMAX_SENDKEY: 'scx-uid123-secretkeyvalue' };
  assert.equal(resolveScmaxUrl(env), 'https://uid123.max.ft07.com/v1/send');

  const epl = findCompetition('epl');
  const normal = parseEspnEvents(espnBoard('7001', '7001'), epl)[0];
  assert.equal(formatScore(normal), '3–2');

  const shootout = parseEspnEvents(
    espnBoard('7002', '7002', { statusName: 'STATUS_FINAL_PEN', homeScore: '2', awayScore: '2', homePen: 4, awayPen: 3 }),
    findCompetition('fa'),
  )[0];
  assert.equal(formatScore(shootout), '2(4)–2(3)');

  const payload = formatNotification({ league: 'fa', event_name: 'FA Cup' }, shootout);
  assert.equal(payload.title, 'Manchester City 2(4)–2(3) Chelsea');
  assert.equal(payload.short, 'FA Cup · 全场结束');
  assert.match(payload.desp, /北京时间/);

  const db = createMockD1();
  const startMs = Date.parse('2026-12-27T15:00Z');
  db.seed({
    match_id: 'espn:fa:7002:7002',
    league: 'fa',
    sport_group: '足球',
    source: 'ESPN',
    home: 'Manchester City',
    away: 'Chelsea',
    start_ms: startMs,
    next_check_at: startMs + 95 * 60_000,
  });

  const sentRequests = [];
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('site.api.espn.com')) {
      return jsonResponse(espnBoard('7002', '7002', { statusName: 'STATUS_FINAL_PEN', homeScore: '2', awayScore: '2', homePen: 4, awayPen: 3 }));
    }
    sentRequests.push({ url: String(url), init });
    return jsonResponse({ message_id: 'msg-abc-999' });
  };

  const summary = await runCheckCycle(db, env, { nowMs: startMs + 120 * 60_000, fetchImpl });
  assert.equal(summary.sent, 1);
  assert.equal(sentRequests.length, 1);
  assert.equal(sentRequests[0].url, 'https://uid123.max.ft07.com/v1/send');
  assert.equal(sentRequests[0].init.headers.Authorization, 'Bearer scx-uid123-secretkeyvalue');

  const sentBody = JSON.parse(sentRequests[0].init.body);
  assert.equal(sentBody.title, 'Manchester City 2(4)–2(3) Chelsea');
  const saved = db.rows.get('espn:fa:7002:7002');
  assert.equal(saved.status, 'sent');
  assert.equal(saved.scmax_message_id, 'msg-abc-999');
});

test('2. live -> final state machine sends once and does not resend', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-42-key' };
  const startMs = Date.parse('2026-12-27T15:00Z');
  db.seed({
    match_id: 'espn:epl:8001:8001',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs,
  });

  let phase = 'live';
  let sendCount = 0;
  const fetchImpl = async (url) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse(
        phase === 'live'
          ? espnBoard('8001', '8001', { statusName: 'STATUS_IN_PROGRESS', state: 'in', homeScore: '1', awayScore: '1' })
          : espnBoard('8001', '8001', { statusName: 'STATUS_FINAL', state: 'post', homeScore: '2', awayScore: '1' }),
      );
    }
    sendCount += 1;
    return jsonResponse({ message_id: `m-${sendCount}` });
  };

  const t1 = await runCheckCycle(db, env, { nowMs: startMs + 95 * 60_000, fetchImpl });
  assert.equal(t1.sent, 0);
  assert.equal(t1.retrying, 1);
  assert.equal(sendCount, 0);
  assert.equal(db.rows.get('espn:epl:8001:8001').next_check_at, startMs + 95 * 60_000 + POLL_INTERVAL_MS);

  phase = 'final';
  const t2 = await runCheckCycle(db, env, { nowMs: startMs + 100 * 60_000, fetchImpl });
  assert.equal(t2.sent, 1);
  assert.equal(sendCount, 1);

  const t3 = await runCheckCycle(db, env, { nowMs: startMs + 105 * 60_000, fetchImpl });
  assert.equal(t3.checked, 0);
  assert.equal(sendCount, 1);
});

test('3. atomic lock deduplicates concurrent ticks on same finished match', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-99-key' };
  const startMs = Date.parse('2026-12-27T15:00Z');
  db.seed({
    match_id: 'espn:epl:8002:8002',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs,
  });

  let sendCount = 0;
  const fetchImpl = async (url) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse(espnBoard('8002', '8002'));
    }
    sendCount += 1;
    await new Promise((r) => setTimeout(r, 10));
    return jsonResponse({ message_id: 'dedup-1' });
  };

  const [r1, r2] = await Promise.all([
    runCheckCycle(db, env, { nowMs: startMs + 100 * 60_000, fetchImpl }),
    runCheckCycle(db, env, { nowMs: startMs + 100 * 60_000, fetchImpl }),
  ]);

  assert.equal(r1.sent + r2.sent, 1);
  assert.equal(r1.skipped + r2.skipped, 1);
  assert.equal(sendCount, 1);
});

test('4. monotonic version ordering and cancel tombstone block stale upsert', async () => {
  const db = createMockD1();
  const env = { DB: db, SYNC_TOKEN: 'test-token-123' };
  const authHeaders = { Authorization: 'Bearer test-token-123', 'Content-Type': 'application/json' };

  // Cancel arrives first with version 3 (creates tombstone).
  const cancelRes = await worker.fetch(
    new Request('https://worker.test/v1/subscriptions/cancel', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({ matchId: 'espn:epl:9001:9001', version: 3 }),
    }),
    env,
  );
  assert.equal(cancelRes.status, 200);
  const cancelJson = await cancelRes.json();
  assert.equal(cancelJson.action, 'tombstoned');

  // Delayed older upsert (version 2) must be ignored.
  const staleRes = await worker.fetch(
    new Request('https://worker.test/v1/subscriptions/upsert', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({ matchId: 'espn:epl:9001:9001', version: 2, startMs: Date.now() + 3600_000 }),
    }),
    env,
  );
  assert.equal(staleRes.status, 200);
  const staleJson = await staleRes.json();
  assert.equal(staleJson.results[0].action, 'ignored_stale');
  assert.equal(db.rows.get('espn:epl:9001:9001').status, 'cancelled');

  // Newer re-subscribe (version 4) reactivates tracking.
  const resubRes = await worker.fetch(
    new Request('https://worker.test/v1/subscriptions/upsert', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({ matchId: 'espn:epl:9001:9001', version: 4, startMs: Date.now() + 3600_000 }),
    }),
    env,
  );
  const resubJson = await resubRes.json();
  assert.equal(resubJson.results[0].action, 'updated');
  assert.equal(db.rows.get('espn:epl:9001:9001').status, 'tracking');
});

test('5. postponed match reschedules and cancelled match stops without sending', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-11-key' };
  const startMs = Date.parse('2026-12-27T15:00Z');
  const postponedMs = Date.parse('2026-12-29T20:00Z');

  db.seed({ match_id: 'espn:epl:9101:9101', league: 'epl', sport_group: '足球', source: 'ESPN', start_ms: startMs, next_check_at: startMs });
  db.seed({ match_id: 'espn:epl:9102:9102', league: 'epl', sport_group: '足球', source: 'ESPN', start_ms: startMs, next_check_at: startMs });

  let sendCount = 0;
  const fetchImpl = async (url) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse({
        events: [
          ...espnBoard('9101', '9101', { date: '2026-12-29T20:00Z', statusName: 'STATUS_POSTPONED', state: 'pre' }).events,
          ...espnBoard('9102', '9102', { statusName: 'STATUS_CANCELED', state: 'post' }).events,
        ],
      });
    }
    sendCount += 1;
    return jsonResponse({ message_id: 'should-not-send' });
  };

  const summary = await runCheckCycle(db, env, { nowMs: startMs + 100 * 60_000, fetchImpl });
  assert.equal(summary.rescheduled, 1);
  assert.equal(summary.cancelled, 1);
  assert.equal(sendCount, 0);
  assert.equal(db.rows.get('espn:epl:9101:9101').start_ms, postponedMs);
  assert.ok(db.rows.get('espn:epl:9101:9101').next_check_at > startMs + 100 * 60_000);
  assert.equal(db.rows.get('espn:epl:9102:9102').status, 'cancelled');
});

test('6. F1 weekend scoreboard top-3 parsing and CS2 5EPlay parsing', () => {
  const f1 = findCompetition('f1');
  const f1Parsed = parseEspnEvents({
    events: [
      {
        id: '60005',
        name: 'Abu Dhabi Grand Prix',
        date: '2026-12-06T13:00Z',
        competitions: [
          {
            id: '6000504',
            date: '2026-12-06T13:00Z',
            type: { abbreviation: 'Race' },
            status: { type: { name: 'STATUS_FINAL', state: 'post' } },
            competitors: [
              { order: 2, athlete: { displayName: 'Lando Norris' } },
              { order: 1, athlete: { displayName: 'Max Verstappen' } },
              { order: 3, athlete: { displayName: 'Charles Leclerc' } },
            ],
          },
        ],
      },
    ],
  }, f1)[0];

  assert.equal(f1Parsed.title, 'Abu Dhabi Grand Prix · 正赛');
  assert.deepEqual(f1Parsed.results, ['1. Max Verstappen', '2. Lando Norris', '3. Charles Leclerc']);
  const f1Note = formatNotification({ league: 'f1' }, f1Parsed);
  assert.equal(f1Note.title, 'Abu Dhabi Grand Prix · 正赛｜1. Max Verstappen / 2. Lando Norris / 3. Charles Leclerc');
  assert.equal(f1Note.short, 'F1 · 已结束');

  // NBA strips city names via shortDisplayName and full-name fallback.
  assert.equal(stripNbaCity('Houston Rockets'), 'Rockets');
  assert.equal(stripNbaCity('Oklahoma City Thunder'), 'Thunder');
  assert.equal(stripNbaCity('Portland Trail Blazers'), 'Trail Blazers');
  const nbaParsed = parseEspnEvents({
    events: [
      {
        id: '401910195',
        date: '2026-12-28T01:00Z',
        competitions: [
          {
            id: '401910195',
            date: '2026-12-28T01:00Z',
            status: { type: { name: 'STATUS_FINAL', state: 'post' } },
            competitors: [
              { homeAway: 'home', score: '102', team: { displayName: 'Houston Rockets', shortDisplayName: 'Rockets', name: 'Rockets' } },
              { homeAway: 'away', score: '119', team: { displayName: 'Oklahoma City Thunder', shortDisplayName: 'Thunder', name: 'Thunder' } },
            ],
          },
        ],
      },
    ],
  }, findCompetition('nba'))[0];
  assert.equal(nbaParsed.home, 'Rockets');
  assert.equal(nbaParsed.away, 'Thunder');
  const nbaNote = formatNotification({ league: 'nba' }, nbaParsed);
  assert.equal(nbaNote.title, 'Rockets 102–119 Thunder');
  assert.equal(nbaNote.short, 'NBA · 全场结束');

  const cs2 = parseFiveMatch({
    success: true,
    data: {
      match: {
        mc_info: {
          id: 'csgo_mc_123456',
          ts: '1798372800',
          format: '3',
          tt_stage_desc: 'Grand Final',
          t1_info: { disp_name: 'Team Spirit' },
          t2_info: { disp_name: 'Vitality' },
        },
        tt_info: { disp_name: 'IEM Katowice' },
        global_state: { status: '2', t1_score: '2', t2_score: '1' },
        bouts_state: [
          { bout_num: '1', map_name: 'Dust2', status: '2', result: 't1', t1_stats: { all_score: '13' }, t2_stats: { all_score: '9' } },
        ],
      },
    },
  });
  assert.equal(cs2.id, 'five:cs2:csgo_mc_123456');
  assert.equal(cs2.state, 'final');
  assert.equal(formatScore(cs2), '2–1');
  assert.deepEqual(cs2.results, ['第 1 图 · Dust2 · 13 : 9 · Team Spirit 获胜']);
});

test('7. SCMax timeout marks uncertain without retry; HTTP 500 reverts to tracking with backoff', async () => {
  const startMs = Date.parse('2026-12-27T15:00Z');
  const nowMs = startMs + 120 * 60_000;
  const env = { SCMAX_SENDKEY: 'scx-55-key' };

  // Timeout -> uncertain
  const dbTimeout = createMockD1();
  dbTimeout.seed({ match_id: 'espn:epl:9201:9201', league: 'epl', sport_group: '足球', source: 'ESPN', start_ms: startMs, next_check_at: startMs });
  const timeoutFetch = async (url) => {
    if (String(url).includes('espn.com')) return jsonResponse(espnBoard('9201', '9201'));
    throw new Error('Request timed out');
  };
  const rTimeout = await runCheckCycle(dbTimeout, env, { nowMs, fetchImpl: timeoutFetch });
  assert.equal(rTimeout.uncertain, 1);
  assert.equal(dbTimeout.rows.get('espn:epl:9201:9201').status, 'uncertain');

  // HTTP 500 -> reverts to tracking with POLL_INTERVAL_MS backoff
  const db500 = createMockD1();
  db500.seed({ match_id: 'espn:epl:9202:9202', league: 'epl', sport_group: '足球', source: 'ESPN', start_ms: startMs, next_check_at: startMs });
  const err500Fetch = async (url) => {
    if (String(url).includes('espn.com')) return jsonResponse(espnBoard('9202', '9202'));
    return new Response('server error', { status: 500 });
  };
  const r500 = await runCheckCycle(db500, env, { nowMs, fetchImpl: err500Fetch });
  assert.equal(r500.retrying, 1);
  const row500 = db500.rows.get('espn:epl:9202:9202');
  assert.equal(row500.status, 'tracking');
  assert.equal(row500.check_count, 1);
  assert.equal(row500.next_check_at, nowMs + POLL_INTERVAL_MS);
});

test('8. HTTP API auth, /health, upsert with checkNow, and /v1/check-now', async () => {
  const db = createMockD1();
  const env = { DB: db, SYNC_TOKEN: 'my-secret-token', SCMAX_SENDKEY: 'scx-1-key' };

  const health = await worker.fetch(new Request('https://worker.test/health'), env);
  assert.equal(health.status, 200);
  assert.equal((await health.json()).service, 'myscore-notify');

  const noAuth = await worker.fetch(new Request('https://worker.test/v1/subscriptions'), env);
  assert.equal(noAuth.status, 401);

  const badAuth = await worker.fetch(
    new Request('https://worker.test/v1/subscriptions', { headers: { Authorization: 'Bearer wrong' } }),
    env,
  );
  assert.equal(badAuth.status, 401);

  const authHeaders = { Authorization: 'Bearer my-secret-token', 'Content-Type': 'application/json' };
  const upsert = await worker.fetch(
    new Request('https://worker.test/v1/subscriptions/upsert', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({
        matches: [{ matchId: 'espn:nba:401800001:401800001', startMs: Date.now() - 3600_000, checkNow: true }],
      }),
    }),
    env,
  );
  assert.equal(upsert.status, 200);
  const upsertJson = await upsert.json();
  assert.equal(upsertJson.results[0].action, 'inserted');

  const listRes = await worker.fetch(new Request('https://worker.test/v1/subscriptions', { headers: authHeaders }), env);
  assert.equal(listRes.status, 200);
  const listJson = await listRes.json();
  assert.equal(listJson.subscriptions.length, 1);

  const origFetch = globalThis.fetch;
  globalThis.fetch = async () => jsonResponse(espnBoard('401800001', '401800001', { home: 'Lakers', away: 'Celtics', homeScore: '108', awayScore: '105' }));
  try {
    const checkNow = await worker.fetch(
      new Request('https://worker.test/v1/check-now', { method: 'POST', headers: authHeaders }),
      { ...env, SCMAX_SENDKEY: '' },
    );
    assert.equal(checkNow.status, 200);
    assert.ok('summary' in (await checkNow.json()));
  } finally {
    globalThis.fetch = origFetch;
  }
});

test('9. football halftime -> cooldown -> final sends exactly 2 notifications', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-12-key' };
  const startMs = Date.parse('2026-12-27T15:00Z');
  db.seed({
    match_id: 'espn:epl:9501:9501',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs + 45 * 60_000,
  });

  const sent = [];
  let mode = 'ht';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('espn.com')) {
      if (mode === 'ht') {
        return jsonResponse(espnBoard('9501', '9501', { statusName: 'STATUS_HALFTIME', state: 'in', homeScore: '1', awayScore: '0' }));
      }
      return jsonResponse(espnBoard('9501', '9501', { statusName: 'STATUS_FULL_TIME', state: 'post', homeScore: '2', awayScore: '1' }));
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `fb-${sent.length}` });
  };

  const t1 = await runCheckCycle(db, env, { nowMs: startMs + 46 * 60_000, fetchImpl });
  assert.equal(t1.milestonesSent, 1);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].title, 'Manchester City 1–0 Chelsea');
  assert.equal(sent[0].short, '英超 · 半场结束');
  assert.equal(db.rows.get('espn:epl:9501:9501').sent_milestones, 'ht');
  assert.equal(db.rows.get('espn:epl:9501:9501').next_check_at, startMs + 91 * 60_000);

  // Calling again while still at HT must not resend.
  const tDup = await runCheckCycle(db, env, { nowMs: startMs + 91 * 60_000, fetchImpl });
  assert.equal(tDup.milestonesSent, 0);
  assert.equal(sent.length, 1);

  mode = 'final';
  const t2 = await runCheckCycle(db, env, { nowMs: startMs + 100 * 60_000, fetchImpl });
  assert.equal(t2.sent, 1);
  assert.equal(sent.length, 2);
  assert.equal(sent[1].title, 'Manchester City 2–1 Chelsea');
  assert.equal(sent[1].short, '英超 · 全场结束');
});

test('10. NBA halftime computes exact Q1+Q2 sum even when Q3 already started', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-13-key' };
  const startMs = Date.parse('2026-12-28T01:00Z');
  db.seed({
    match_id: 'espn:nba:9502:9502',
    league: 'nba',
    sport_group: 'NBA',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs + 50 * 60_000,
  });

  const sent = [];
  let mode = 'q3';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse({
        events: [
          {
            id: '9502',
            date: '2026-12-28T01:00Z',
            competitions: [
              {
                id: '9502',
                date: '2026-12-28T01:00Z',
                status: {
                  period: mode === 'q3' ? 3 : 4,
                  type: { name: mode === 'q3' ? 'STATUS_IN_PROGRESS' : 'STATUS_FINAL', state: mode === 'q3' ? 'in' : 'post' },
                },
                competitors: [
                  {
                    homeAway: 'home',
                    score: mode === 'q3' ? '64' : '102',
                    team: { displayName: 'Houston Rockets', shortDisplayName: 'Rockets', name: 'Rockets' },
                    linescores: [{ value: 27, period: 1 }, { value: 33, period: 2 }, { value: 4, period: 3 }],
                  },
                  {
                    homeAway: 'away',
                    score: mode === 'q3' ? '59' : '119',
                    team: { displayName: 'Oklahoma City Thunder', shortDisplayName: 'Thunder', name: 'Thunder' },
                    linescores: [{ value: 31, period: 1 }, { value: 25, period: 2 }, { value: 3, period: 3 }],
                  },
                ],
              },
            ],
          },
        ],
      });
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `nba-${sent.length}` });
  };

  const t1 = await runCheckCycle(db, env, { nowMs: startMs + 60 * 60_000, fetchImpl });
  assert.equal(t1.milestonesSent, 1);
  assert.equal(sent[0].title, 'Rockets 60–56 Thunder');
  assert.equal(sent[0].short, 'NBA · 半场结束');
  assert.equal(db.rows.get('espn:nba:9502:9502').next_check_at, startMs + 110 * 60_000);

  mode = 'final';
  const t2 = await runCheckCycle(db, env, { nowMs: startMs + 135 * 60_000, fetchImpl });
  assert.equal(t2.sent, 1);
  assert.equal(sent[1].title, 'Rockets 102–119 Thunder');
  assert.equal(sent[1].short, 'NBA · 全场结束');
});

test('11. NFL sends Q1, halftime, Q3, and final with exact cumulative scores', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-14-key' };
  const startMs = Date.parse('2026-12-27T18:00Z');
  db.seed({
    match_id: 'espn:nfl:9503:9503',
    league: 'nfl',
    sport_group: 'NFL',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs + 30 * 60_000,
  });

  const sent = [];
  let phase = 'q1';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('espn.com')) {
      const cfg = {
        q1: { period: 1, name: 'STATUS_END_PERIOD', state: 'in', hs: '3', as: '7', hl: [3], al: [7] },
        ht: { period: 2, name: 'STATUS_HALFTIME', state: 'in', hs: '6', as: '20', hl: [3, 3], al: [7, 13] },
        q3: { period: 3, name: 'STATUS_END_PERIOD', state: 'in', hs: '9', as: '23', hl: [3, 3, 3], al: [7, 13, 3] },
        final: { period: 4, name: 'STATUS_FINAL', state: 'post', hs: '9', as: '26', hl: [3, 3, 3, 0], al: [7, 13, 3, 3] },
      }[phase];
      return jsonResponse({
        events: [
          {
            id: '9503',
            date: '2026-12-27T18:00Z',
            competitions: [
              {
                id: '9503',
                date: '2026-12-27T18:00Z',
                status: { period: cfg.period, type: { name: cfg.name, state: cfg.state } },
                competitors: [
                  { homeAway: 'home', score: cfg.hs, team: { displayName: 'Atlanta Falcons' }, linescores: cfg.hl.map((v, i) => ({ value: v, period: i + 1 })) },
                  { homeAway: 'away', score: cfg.as, team: { displayName: 'Tampa Bay Buccaneers' }, linescores: cfg.al.map((v, i) => ({ value: v, period: i + 1 })) },
                ],
              },
            ],
          },
        ],
      });
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `nfl-${sent.length}` });
  };

  await runCheckCycle(db, env, { nowMs: startMs + 35 * 60_000, fetchImpl });
  phase = 'ht';
  await runCheckCycle(db, env, { nowMs: startMs + 70 * 60_000, fetchImpl });
  phase = 'q3';
  await runCheckCycle(db, env, { nowMs: startMs + 115 * 60_000, fetchImpl });
  phase = 'final';
  await runCheckCycle(db, env, { nowMs: startMs + 165 * 60_000, fetchImpl });

  assert.equal(sent.length, 4);
  assert.deepEqual(
    sent.map((x) => [x.title, x.short]),
    [
      ['Atlanta Falcons 3–7 Tampa Bay Buccaneers', 'NFL · 第 1 节结束'],
      ['Atlanta Falcons 6–20 Tampa Bay Buccaneers', 'NFL · 半场结束'],
      ['Atlanta Falcons 9–23 Tampa Bay Buccaneers', 'NFL · 第 3 节结束'],
      ['Atlanta Falcons 9–26 Tampa Bay Buccaneers', 'NFL · 全场结束'],
    ],
  );
});

test('12. CS2 pushes per-map finish while live and only final when series ends', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-15-key' };
  const startMs = Date.parse('2026-12-27T12:00Z');
  db.seed({
    match_id: 'five:cs2:csgo_mc_777',
    league: 'cs2',
    sport_group: 'CS2',
    source: '5EPlay',
    start_ms: startMs,
    next_check_at: startMs + 25 * 60_000,
  });

  const sent = [];
  let mode = 'map1';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('5eplaycdn.com')) {
      return jsonResponse({
        success: true,
        data: {
          match: {
            mc_info: { id: 'csgo_mc_777', ts: String(startMs / 1000), format: '3', t1_info: { disp_name: 'Team Spirit' }, t2_info: { disp_name: 'Vitality' } },
            tt_info: { disp_name: 'IEM Katowice' },
            global_state: mode === 'map1' ? { status: '1', t1_score: '1', t2_score: '0' } : { status: '2', t1_score: '2', t2_score: '0' },
            bouts_state: mode === 'map1'
              ? [
                  { bout_num: '1', map_name: 'Dust2', status: '2', result: 't1', t1_stats: { all_score: '13' }, t2_stats: { all_score: '9' } },
                  { bout_num: '2', map_name: 'Mirage', status: '1' },
                ]
              : [
                  { bout_num: '1', map_name: 'Dust2', status: '2', result: 't1', t1_stats: { all_score: '13' }, t2_stats: { all_score: '9' } },
                  { bout_num: '2', map_name: 'Mirage', status: '2', result: 't1', t1_stats: { all_score: '13' }, t2_stats: { all_score: '7' } },
                ],
          },
        },
      });
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `cs-${sent.length}` });
  };

  // Map 1 is already complete in this snapshot, so start is marked silently and Map 1 is sent directly.
  const t1 = await runCheckCycle(db, env, { nowMs: startMs + 45 * 60_000, fetchImpl });
  assert.equal(t1.milestonesSent, 1);
  assert.equal(sent[0].title, 'Team Spirit 1–0 Vitality');
  assert.equal(sent[0].short, 'CS2 · 第 1 图结束 · Dust2 13:9');
  assert.equal(db.rows.get('five:cs2:csgo_mc_777').sent_milestones, 'map1,start');

  mode = 'final';
  const t2 = await runCheckCycle(db, env, { nowMs: startMs + 95 * 60_000, fetchImpl });
  assert.equal(t2.sent, 1);
  assert.equal(sent.length, 2);
  assert.equal(sent[1].title, 'Team Spirit 2–0 Vitality');
  assert.equal(sent[1].short, 'CS2 · 全场结束');
});

test('13. NBA sends pre5 kickoff reminder, jumps to halftime window, then HT and final', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-16-key' };
  const startMs = Date.parse('2026-12-28T01:00Z');
  db.seed({
    match_id: 'espn:nba:9601:9601',
    league: 'nba',
    sport_group: 'NBA',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: startMs - 6 * 60_000,
  });

  const sent = [];
  let mode = 'pre';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse({
        events: [
          {
            id: '9601',
            date: '2026-12-28T01:00Z',
            competitions: [
              {
                id: '9601',
                date: '2026-12-28T01:00Z',
                status: mode === 'pre'
                  ? { period: 0, type: { name: 'STATUS_SCHEDULED', state: 'pre' } }
                  : mode === 'ht'
                    ? { period: 2, type: { name: 'STATUS_HALFTIME', state: 'in' } }
                    : { period: 4, type: { name: 'STATUS_FINAL', state: 'post' } },
                competitors: [
                  {
                    homeAway: 'home',
                    score: mode === 'pre' ? '0' : mode === 'ht' ? '60' : '102',
                    team: { displayName: 'Houston Rockets', shortDisplayName: 'Rockets', name: 'Rockets' },
                    linescores: mode === 'pre' ? [] : [{ value: 27, period: 1 }, { value: 33, period: 2 }],
                  },
                  {
                    homeAway: 'away',
                    score: mode === 'pre' ? '0' : mode === 'ht' ? '56' : '119',
                    team: { displayName: 'Oklahoma City Thunder', shortDisplayName: 'Thunder', name: 'Thunder' },
                    linescores: mode === 'pre' ? [] : [{ value: 31, period: 1 }, { value: 25, period: 2 }],
                  },
                ],
              },
            ],
          },
        ],
      });
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `pre-${sent.length}` });
  };

  // At T-5m -> sends pre5 and jumps straight to start + 50m (halftime window).
  const tPre = await runCheckCycle(db, env, { nowMs: startMs - 5 * 60_000, fetchImpl });
  assert.equal(tPre.milestonesSent, 1);
  assert.equal(sent[0].title, 'Rockets vs Thunder');
  assert.equal(sent[0].short, 'NBA · 5 分钟后开赛');
  assert.equal(db.rows.get('espn:nba:9601:9601').sent_milestones, 'pre5');
  assert.equal(db.rows.get('espn:nba:9601:9601').next_check_at, startMs + 50 * 60_000);

  mode = 'ht';
  await runCheckCycle(db, env, { nowMs: startMs + 55 * 60_000, fetchImpl });
  assert.equal(sent[1].title, 'Rockets 60–56 Thunder');
  assert.equal(sent[1].short, 'NBA · 半场结束');

  mode = 'final';
  await runCheckCycle(db, env, { nowMs: startMs + 135 * 60_000, fetchImpl });
  assert.equal(sent.length, 3);
  assert.equal(sent[2].title, 'Rockets 102–119 Thunder');
  assert.equal(sent[2].short, 'NBA · 全场结束');
});

test('14. CS2 skips pre5, resleeps on delay, and sends start only when truly live', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-17-key' };
  const startMs = Date.parse('2026-12-28T10:00Z');
  const delayedMs = Date.parse('2026-12-28T10:40Z');
  db.seed({
    match_id: 'five:cs2:csgo_mc_888',
    league: 'cs2',
    sport_group: 'CS2',
    source: '5EPlay',
    start_ms: startMs,
    next_check_at: startMs - 15 * 60_000,
  });

  const sent = [];
  let mode = 'delayed';
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('5eplaycdn.com')) {
      return jsonResponse({
        success: true,
        data: {
          match: {
            mc_info: {
              id: 'csgo_mc_888',
              ts: String(delayedMs / 1000),
              format: '3',
              t1_info: { disp_name: 'Team Spirit' },
              t2_info: { disp_name: 'Vitality' },
            },
            tt_info: { disp_name: 'IEM Katowice' },
            global_state: mode === 'live' ? { status: '1', t1_score: '0', t2_score: '0' } : { status: '0', t1_score: '0', t2_score: '0' },
            bouts_state: mode === 'live' ? [{ bout_num: '1', map_name: 'Mirage', status: '1' }] : [],
          },
        },
      });
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: `cs-d-${sent.length}` });
  };

  // Even inside T-5m of the old time, CS2 must NOT send pre5; it resleeps until delayedMs - 15m.
  const t1 = await runCheckCycle(db, env, { nowMs: startMs - 5 * 60_000, fetchImpl });
  assert.equal(t1.milestonesSent, 0);
  assert.equal(t1.rescheduled, 1);
  assert.equal(sent.length, 0);
  assert.equal(db.rows.get('five:cs2:csgo_mc_888').start_ms, delayedMs);
  assert.equal(db.rows.get('five:cs2:csgo_mc_888').next_check_at, delayedMs - 15 * 60_000);

  // When 5EPlay flips to live, CS2 sends start notification immediately and cools down 20m.
  mode = 'live';
  const t2 = await runCheckCycle(db, env, { nowMs: delayedMs + 2 * 60_000, fetchImpl });
  assert.equal(t2.milestonesSent, 1);
  assert.equal(sent[0].title, 'Team Spirit vs Vitality');
  assert.equal(sent[0].short, 'CS2 · 比赛开始');
  assert.equal(db.rows.get('five:cs2:csgo_mc_888').next_check_at, delayedMs + 22 * 60_000);
});

test('15. GET /v1/subscriptions returns all tracking rows even with >100 terminal rows', async () => {
  const db = createMockD1();
  const env = { DB: db, SYNC_TOKEN: 'secret' };
  const now = Date.parse('2026-12-29T08:00Z');
  db.seed({
    match_id: 'espn:epl:7777:7777',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: now + 3600_000,
    version: 42,
    status: 'tracking',
    next_check_at: now + 3600_000,
    updated_at: 100,
  });
  for (let i = 0; i < 120; i++) {
    db.seed({
      match_id: `espn:epl:${9000 + i}:${9000 + i}`,
      league: 'epl',
      sport_group: '足球',
      source: 'ESPN',
      start_ms: now - 3600_000,
      version: i + 1,
      status: 'sent',
      next_check_at: 0,
      updated_at: 1000 + i,
    });
  }
  const req = new Request('https://worker.example/v1/subscriptions', {
    headers: { Authorization: 'Bearer secret' },
  });
  const res = await worker.fetch(req, env);
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.subscriptions.some((r) => r.match_id === 'espn:epl:7777:7777'), true);
  assert.equal(body.subscriptions.filter((r) => r.status !== 'tracking').length, 30);
  assert.equal(body.maxVersion, 120);
});

test('16. stale sending rows recover to uncertain and terminal rows >30d prune', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-17-key' };
  const now = Date.parse('2026-12-29T08:00Z');
  db.seed({
    match_id: 'espn:epl:5501:5501',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: now - 3600_000,
    status: 'sending',
    next_check_at: 0,
    updated_at: now - 10 * 60_000,
  });
  db.seed({
    match_id: 'espn:epl:5502:5502',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: now - 40 * 86400_000,
    status: 'sent',
    next_check_at: 0,
    updated_at: now - 35 * 86400_000,
  });
  const summary = await runCheckCycle(db, env, { nowMs: now, skipTeamSync: true, fetchImpl: async () => jsonResponse({}) });
  assert.equal(summary.recovered, 1);
  assert.equal(summary.pruned, 1);
  assert.equal(db.rows.get('espn:epl:5501:5501').status, 'uncertain');
  assert.equal(db.rows.has('espn:epl:5502:5502'), false);
});

test('17. SCMax non-zero code triggers fallback webhook channel', async () => {
  const { sendAlert } = await import('../src/notify.js');
  const calls = [];
  const fetchImpl = async (url, init = {}) => {
    calls.push({ url: String(url), body: JSON.parse(init.body) });
    if (String(url).includes('max.ft07.com')) {
      return jsonResponse({ code: 40001, message: 'quota exhausted' });
    }
    return jsonResponse({ ok: true });
  };
  const res = await sendAlert(
    {
      SCMAX_SENDKEY: 'scx-17-key',
      FALLBACK_WEBHOOK_URL: 'https://bark.example/push',
      FALLBACK_WEBHOOK_TYPE: 'bark',
    },
    { title: 'Arsenal 2–1 Chelsea', short: '英超 · 全场结束', desp: 'body' },
    fetchImpl,
  );
  assert.equal(res.outcome, 'sent');
  assert.equal(res.channel, 'fallback');
  assert.equal(calls.length, 2);
  assert.equal(calls[1].body.title, 'Arsenal 2–1 Chelsea');
  assert.equal(calls[1].body.group, 'MyScore');
});

test('18. spoiler-free mode hides scores and quiet hours defer final delivery', async () => {
  const db = createMockD1();
  const env = { SCMAX_SENDKEY: 'scx-17-key' };
  const startMs = Date.parse('2026-12-28T16:00Z'); // 00:00 BJT
  const quietNow = Date.parse('2026-12-28T18:00Z'); // 02:00 BJT
  db.meta.set('preferences', {
    key: 'preferences',
    value: JSON.stringify({
      preMatch: true,
      milestones: true,
      finalScore: true,
      spoilerFree: true,
      quietStartHour: 1,
      quietEndHour: 7,
    }),
    updated_at: quietNow,
  });
  db.seed({
    match_id: 'espn:epl:6601:6601',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: startMs,
    next_check_at: quietNow,
  });

  const sent = [];
  const fetchImpl = async (url, init = {}) => {
    if (String(url).includes('espn.com')) {
      return jsonResponse(espnBoard('6601', '6601', { date: '2026-12-28T16:00Z', home: 'Arsenal', away: 'Chelsea', homeScore: '3', awayScore: '1' }));
    }
    sent.push(JSON.parse(init.body));
    return jsonResponse({ message_id: 'sp-1' });
  };

  const tQuiet = await runCheckCycle(db, env, { nowMs: quietNow, skipTeamSync: true, fetchImpl });
  assert.equal(tQuiet.deferredQuiet, 1);
  assert.equal(tQuiet.sent, 0);
  const expectedWake = Date.parse('2026-12-28T23:00Z'); // 07:00 BJT
  assert.equal(db.rows.get('espn:epl:6601:6601').next_check_at, expectedWake);

  const tWake = await runCheckCycle(db, env, { nowMs: expectedWake, skipTeamSync: true, fetchImpl });
  assert.equal(tWake.sent, 1);
  assert.equal(sent[0].title, 'Arsenal vs Chelsea');
  assert.equal(sent[0].short.includes('防剧透'), true);
  assert.equal(sent[0].desp.includes('3–1'), false);
});

test('19. F1 Sprint/Qual wakes at +30m while Race wakes at +75m', async () => {
  const { firstCheckOffsetMs } = await import('../src/competitions.js');
  assert.equal(firstCheckOffsetMs('F1', 'Miami GP · 冲刺赛'), 30 * 60_000);
  assert.equal(firstCheckOffsetMs('F1', 'Miami GP · Sprint Qual'), 30 * 60_000);
  assert.equal(firstCheckOffsetMs('F1', 'Miami GP · 排位赛'), 30 * 60_000);
  assert.equal(firstCheckOffsetMs('F1', 'Miami GP · 正赛'), 75 * 60_000);
  assert.equal(firstCheckOffsetMs('F1', 'Miami GP · Race'), 75 * 60_000);
});

test('20. batch cancel, preferences, diagnostics, and followed-teams endpoints', async () => {
  const db = createMockD1();
  const env = { DB: db, SYNC_TOKEN: 'secret' };
  const auth = { Authorization: 'Bearer secret', 'Content-Type': 'application/json' };

  const prefRes = await worker.fetch(new Request('https://worker.example/v1/preferences', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ preMatch: false, milestones: true, finalScore: true, spoilerFree: true, quietStartHour: 23, quietEndHour: 7 }),
  }), env);
  assert.equal(prefRes.status, 200);
  const prefBody = await prefRes.json();
  assert.equal(prefBody.preferences.preMatch, false);
  assert.equal(prefBody.preferences.spoilerFree, true);

  const cancelRes = await worker.fetch(new Request('https://worker.example/v1/subscriptions/cancel', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({
      cancels: [
        { matchId: 'espn:epl:111:111', version: 5 },
        { matchId: 'espn:nba:222:222', version: 6 },
      ],
    }),
  }), env);
  assert.equal(cancelRes.status, 200);
  const cancelBody = await cancelRes.json();
  assert.equal(cancelBody.results.length, 2);
  assert.equal(db.rows.get('espn:epl:111:111').status, 'cancelled');
  assert.equal(db.rows.get('espn:nba:222:222').status, 'cancelled');

  const diagRes = await worker.fetch(new Request('https://worker.example/v1/diagnostics', { headers: auth }), env);
  assert.equal(diagRes.status, 200);
  const diagBody = await diagRes.json();
  assert.equal(diagBody.ok, true);
  assert.equal(diagBody.preferences.spoilerFree, true);
});

test('21. followed team auto-track inserts upcoming matches and respects manual cancel tombstone', async () => {
  const { syncSingleFollowedTeam } = await import('../src/scheduler.js');
  const db = createMockD1();
  const now = Date.parse('2026-12-29T08:00Z');
  db.seed({
    match_id: 'espn:epl:8001:8001',
    league: 'epl',
    sport_group: '足球',
    source: 'ESPN',
    start_ms: now + 3 * 3600_000,
    status: 'cancelled',
    version: 5,
    next_check_at: 0,
  });
  const fetchImpl = async () => jsonResponse({
    events: [
      {
        id: '8001',
        competitions: [{
          id: '8001',
          date: new Date(now + 3 * 3600_000).toISOString(),
          status: { type: { name: 'STATUS_SCHEDULED', state: 'pre' } },
          competitors: [
            { homeAway: 'home', team: { displayName: 'Manchester City' } },
            { homeAway: 'away', team: { displayName: 'Arsenal' } },
          ],
        }],
      },
      {
        id: '8002',
        competitions: [{
          id: '8002',
          date: new Date(now + 24 * 3600_000).toISOString(),
          status: { type: { name: 'STATUS_SCHEDULED', state: 'pre' } },
          competitors: [
            { homeAway: 'home', team: { displayName: 'Manchester City' } },
            { homeAway: 'away', team: { displayName: 'Liverpool' } },
          ],
        }],
      },
    ],
  });
  const added = await syncSingleFollowedTeam(
    db,
    { league: 'epl', team_id: '382', team_name: 'Manchester City', sport_group: '足球' },
    now,
    fetchImpl,
  );
  assert.equal(added, 1);
  assert.equal(db.rows.get('espn:epl:8001:8001').status, 'cancelled');
  assert.equal(db.rows.get('espn:epl:8002:8002').status, 'tracking');
});

test('22. proxy allowlist blocks arbitrary URLs and allows exact feeds', async () => {
  const { handleSourceProxy, resolveProxyTarget } = await import('../src/proxy.js');
  assert.equal(resolveProxyTarget(new URLSearchParams('kind=evil&url=https://evil.com')), null);
  const valid = resolveProxyTarget(new URLSearchParams('kind=board&league=epl&date=2026-12-29'));
  assert.equal(valid?.url, 'https://site.api.espn.com/apis/site/v2/sports/soccer/eng.1/scoreboard?dates=20261229&limit=1000');

  const blocked = await handleSourceProxy(new URL('https://worker.example/v1/source?kind=invalid'));
  assert.equal(blocked.status, 400);
  const ok = await handleSourceProxy(
    new URL('https://worker.example/v1/source?kind=fiveDetail&id=csgo_mc_12345'),
    async () => jsonResponse({ success: true }),
  );
  assert.equal(ok.status, 200);
  assert.equal(ok.body.data.success, true);
});
