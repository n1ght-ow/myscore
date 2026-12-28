import test from 'node:test';
import assert from 'node:assert/strict';

import worker from '../src/index.js';
import { findCompetition } from '../src/competitions.js';
import { parseEspnEvents, parseFiveMatch } from '../src/sources.js';
import { formatNotification, formatScore, resolveScmaxUrl } from '../src/notify.js';
import { POLL_INTERVAL_MS, runCheckCycle } from '../src/scheduler.js';

function createMockD1() {
  const rows = new Map();

  function normalizeSql(sql) {
    return sql.replace(/\s+/g, ' ').trim();
  }

  function cloneRow(row) {
    return row ? { ...row } : null;
  }

  function exec(rawSql, args, mode) {
    const sql = normalizeSql(rawSql);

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

    throw new Error(`Unhandled SQL in mock D1: ${sql}`);
  }

  return {
    rows,
    seed(row) {
      rows.set(row.match_id, {
        title: '', home: '', away: '', event_name: '',
        version: 1, status: 'tracking', check_count: 0,
        last_state: '', last_score: '', last_checked_at: 0, last_error: '',
        scmax_message_id: '', sent_at: 0, created_at: 1, updated_at: 1,
        ...row,
      });
    },
    prepare(sql) {
      return {
        async all() {
          return exec(sql, [], 'all');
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
  assert.match(payload.short, /FA Cup/);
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
  assert.equal(db.rows.get('espn:epl:8001:8001').next_check_at, startMs + 100 * 60_000);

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
