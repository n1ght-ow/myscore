import { findCompetition, normalizeState } from './competitions.js';

const USER_AGENT = 'MyScore-CloudWorker/1.0';
const FETCH_TIMEOUT_MS = 8_000;

function text(obj, key, fallback = '') {
  if (!obj || obj[key] === null || obj[key] === undefined) return fallback;
  const val = String(obj[key]).trim();
  return val === '' || val === 'null' ? fallback : val;
}

function scoreValue(obj, key) {
  if (!obj || obj[key] === null || obj[key] === undefined) return '';
  const raw = obj[key];
  if (typeof raw === 'object') {
    const dv = raw.displayValue;
    if (dv !== null && dv !== undefined && String(dv).trim() !== '') return String(dv).trim();
    const v = raw.value;
    if (v !== null && v !== undefined && String(v).trim() !== '') return String(v).trim();
    return '';
  }
  const s = String(raw).trim();
  return s === 'null' ? '' : s;
}

function parseShootout(competitor) {
  if (!competitor) return '';
  let raw = scoreValue(competitor, 'shootoutScore');
  if (!raw && competitor.score && typeof competitor.score === 'object') {
    raw = scoreValue(competitor.score, 'shootoutScore');
  }
  if (!/^\d+$/.test(raw)) return '';
  return String(Number(raw));
}

function parseIsoMs(value) {
  if (!value) return 0;
  const ms = Date.parse(value);
  return Number.isFinite(ms) ? ms : 0;
}

function parseSecondsMs(value) {
  if (value === null || value === undefined || value === '') return 0;
  const num = Number(value);
  return Number.isFinite(num) && num > 0 ? Math.trunc(num * 1000) : 0;
}

function formatUtcYmd(ms) {
  const d = new Date(ms);
  const y = d.getUTCFullYear();
  const m = String(d.getUTCMonth() + 1).padStart(2, '0');
  const day = String(d.getUTCDate()).padStart(2, '0');
  return `${y}${m}${day}`;
}

export function formatEspnDate(startMs, isF1 = false) {
  if (isF1) return String(new Date(startMs).getUTCFullYear());
  return formatUtcYmd(startMs);
}

export function parseMatchId(matchId) {
  if (typeof matchId !== 'string' || !matchId) return null;
  if (matchId.startsWith('espn:')) {
    const parts = matchId.split(':');
    if (parts.length !== 4) return null;
    const [, league, eventId, compId] = parts;
    if (!/^[0-9]+$/.test(eventId) || !/^[0-9]+$/.test(compId)) return null;
    const competition = findCompetition(league);
    if (!competition || !competition.path) return null;
    return { kind: 'espn', matchId, league, competition, eventId, compId };
  }
  if (matchId.startsWith('five:cs2:')) {
    const id = matchId.slice('five:cs2:'.length);
    if (!/^csgo_mc_[0-9]+$/.test(id)) return null;
    const competition = findCompetition('cs2');
    return { kind: 'five', matchId, league: 'cs2', competition, id };
  }
  return null;
}

function f1SessionLabel(abbr) {
  switch (abbr) {
    case 'FP1':
      return '练习赛 1';
    case 'FP2':
      return '练习赛 2';
    case 'FP3':
      return '练习赛 3';
    case 'Qual':
    case 'Q':
      return '排位赛';
    case 'Race':
      return '正赛';
    case 'Sprint':
      return '冲刺赛';
    case 'Sprint Qual':
    case 'Sprint Shootout':
    case 'SQ':
      return '冲刺排位';
    default:
      return abbr || '场次待确认';
  }
}

/** Mirrors Parsers.java espn(). */
export function parseEspnEvents(root, competition) {
  if (!root || !Array.isArray(root.events)) {
    throw new Error('ESPN response missing events array');
  }
  const list = [];
  for (const e of root.events) {
    if (!e || typeof e !== 'object') continue;
    const comps = Array.isArray(e.competitions) ? e.competitions : [];
    for (const comp of comps) {
      if (!comp || typeof comp !== 'object') continue;
      const eventId = text(e, 'id');
      const compId = text(comp, 'id');
      if (!eventId || !compId) continue;

      const startMs = parseIsoMs(comp.date || e.date);
      const timeConfirmed = startMs > 0 && comp.timeValid !== false;
      const statusObj = comp.status || e.status || {};
      const typeObj = statusObj.type || {};
      const rawName = text(typeObj, 'name');
      const rawState = text(typeObj, 'state');
      const state = normalizeState(rawName, rawState);
      const clock = text(statusObj, 'displayClock');

      let url = '';
      if (Array.isArray(e.links)) {
        for (const link of e.links) {
          const href = text(link, 'href');
          if (href.startsWith('https://www.espn.com/')) {
            url = href;
            break;
          }
        }
      }

      const match = {
        id: `espn:${competition.id}:${eventId}:${compId}`,
        league: competition.id,
        group: competition.group,
        source: 'ESPN',
        title: '',
        event: '',
        home: '',
        away: '',
        homeScore: '',
        awayScore: '',
        homeShootout: '',
        awayShootout: '',
        state,
        status: rawName || state,
        rawStatusName: rawName,
        period: Number(statusObj.period || 0),
        detail: '',
        url,
        startMs,
        timeConfirmed,
        results: [],
        quarterScores: [],
        completedMaps: [],
      };

      if (competition.id === 'f1') {
        const abbr = text(comp.type, 'abbreviation');
        const session = f1SessionLabel(abbr);
        match.title = `${text(e, 'name', 'F1')} · ${session}`;
        match.detail = `F1 · ${session}`;
        const drivers = Array.isArray(comp.competitors)
          ? comp.competitors.filter((d) => d && typeof d === 'object')
          : [];
        drivers.sort((a, b) => (Number.isFinite(Number(a.order)) ? Number(a.order) : 999) - (Number.isFinite(Number(b.order)) ? Number(b.order) : 999));
        if (state !== 'scheduled') {
          for (const d of drivers) {
            const name = text(d.athlete, 'displayName');
            if (!name) continue;
            const hasOrder = d.order !== undefined && d.order !== null && d.order !== '';
            match.results.push(hasOrder ? `${d.order}. ${name}` : name);
            if (match.results.length >= 10) break;
          }
        }
      } else {
        const teams = Array.isArray(comp.competitors) ? comp.competitors : [];
        let home = null;
        let away = null;
        for (const t of teams) {
          if (!t || typeof t !== 'object') continue;
          if (t.homeAway === 'home') home = t;
          if (t.homeAway === 'away') away = t;
        }
        if (!home || !away) continue;

        if (competition.id === 'nba') {
          match.home = text(home.team, 'shortDisplayName') || text(home.team, 'name') || text(home.team, 'displayName', '主队待定');
          match.away = text(away.team, 'shortDisplayName') || text(away.team, 'name') || text(away.team, 'displayName', '客队待定');
        } else {
          match.home = text(home.team, 'displayName', '主队待定');
          match.away = text(away.team, 'displayName', '客队待定');
        }
        match.event = text(e.league, 'name');
        if (state !== 'scheduled') {
          match.homeScore = scoreValue(home, 'score');
          match.awayScore = scoreValue(away, 'score');
        }
        if (competition.group === '足球' && state !== 'scheduled' && rawName.includes('PEN')) {
          match.homeShootout = parseShootout(home);
          match.awayShootout = parseShootout(away);
        }
        const hs = Array.isArray(home.linescores) ? home.linescores : [];
        const as = Array.isArray(away.linescores) ? away.linescores : [];
        const len = Math.min(hs.length, as.length);
        for (let i = 0; i < len; i++) {
          const hv = scoreValue(hs[i], 'displayValue') || scoreValue(hs[i], 'value');
          const av = scoreValue(as[i], 'displayValue') || scoreValue(as[i], 'value');
          if (hv !== '' && av !== '') {
            match.results.push(`第 ${i + 1} 节  ${hv} : ${av}`);
            const hNum = Number(hv);
            const aNum = Number(av);
            if (Number.isFinite(hNum) && Number.isFinite(aNum)) {
              const p = Number(hs[i]?.period || i + 1);
              match.quarterScores.push({ period: p, home: hNum, away: aNum });
            }
          }
        }
        match.detail = text(comp.venue, 'fullName') || clock;
      }

      list.push(match);
    }
  }
  return list;
}

/** Mirrors DomesticEsports.fiveMatch(..., confirmed=true). */
export function parseFiveMatch(root) {
  if (!root || root.success !== true || !root.data || !root.data.match) {
    throw new Error('5EPlay match detail unavailable');
  }
  const m = root.data.match;
  const mc = m.mc_info || {};
  const tt = m.tt_info || {};
  const st = m.global_state || {};
  const id = text(mc, 'id');
  if (!/^csgo_mc_[0-9]+$/.test(id)) {
    throw new Error('5EPlay match id missing or invalid');
  }

  const rawStatus = text(st, 'status');
  const state =
    rawStatus === '0' ? 'scheduled' :
    rawStatus === '1' ? 'live' :
    rawStatus === '2' ? 'final' :
    'unknown';

  const homeRaw = text(mc.t1_info, 'disp_name');
  const awayRaw = text(mc.t2_info, 'disp_name');
  const home = !homeRaw || homeRaw.toUpperCase() === 'TBD' || homeRaw === '待定' ? '对阵待定' : homeRaw;
  const away = !awayRaw || awayRaw.toUpperCase() === 'TBD' || awayRaw === '待定' ? '对阵待定' : awayRaw;
  const startMs = parseSecondsMs(mc.ts) || parseSecondsMs(mc.plan_ts);
  const event = text(tt, 'disp_name');
  const format = text(mc, 'format');
  const stage = text(mc, 'tt_stage_desc');
  const detailParts = [event, format ? `BO${format}` : '', stage].filter(Boolean);

  const results = [];
  const completedMaps = [];
  const maps = Array.isArray(m.bouts_state) ? m.bouts_state : [];
  for (const map of maps) {
    if (!map || typeof map !== 'object') continue;
    const ms = text(map, 'status');
    const boutNum = text(map, 'bout_num');
    const mapName = text(map, 'map_name');
    if (ms === '2') {
      const winner = text(map, 'result');
      const winText = winner === 't1' ? `${home} 获胜` : winner === 't2' ? `${away} 获胜` : '已结束';
      const t1s = text(map.t1_stats, 'all_score') || text(map.t1_stats, 'quick_score') || text(map, 't1_score');
      const t2s = text(map.t2_stats, 'all_score') || text(map.t2_stats, 'quick_score') || text(map, 't2_score');
      const scoreSeg = t1s !== '' && t2s !== '' ? ` · ${t1s} : ${t2s}` : '';
      results.push(`第 ${boutNum} 图 · ${mapName}${scoreSeg} · ${winText}`);
      if (boutNum) {
        completedMaps.push({ boutNum, mapName, homeScore: t1s, awayScore: t2s, winner });
      }
    } else if (ms === '1' && mapName) {
      results.push(`第 ${boutNum} 图 · ${mapName} · 进行中`);
    }
  }

  return {
    id: `five:cs2:${id}`,
    league: 'cs2',
    group: 'CS2',
    source: '5EPlay',
    title: '',
    event,
    home,
    away,
    homeScore: state === 'scheduled' ? '' : text(st, 't1_score'),
    awayScore: state === 'scheduled' ? '' : text(st, 't2_score'),
    homeShootout: '',
    awayShootout: '',
    state,
    status: rawStatus,
    rawStatusName: rawStatus,
    period: 0,
    detail: detailParts.join(' · '),
    url: 'https://www.5eplay.com/',
    startMs,
    timeConfirmed: startMs > 0,
    results,
    quarterScores: [],
    completedMaps,
  };
}

async function fetchJson(url, fetchImpl) {
  const res = await fetchImpl(url, {
    headers: {
      Accept: 'application/json',
      'User-Agent': USER_AGENT,
    },
    signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
  });
  if (!res.ok) {
    throw new Error(`HTTP ${res.status}`);
  }
  return res.json();
}

export async function fetchMatchesBatch(subs, fetchImpl = fetch) {
  const results = new Map();
  const espnGroups = new Map();
  const espnNoDate = [];
  const fiveSubs = [];

  for (const sub of subs) {
    const parsed = parseMatchId(sub.match_id);
    if (!parsed) {
      results.set(sub.match_id, { ok: false, error: 'invalid match_id' });
      continue;
    }
    if (parsed.kind === 'five') {
      fiveSubs.push({ sub, parsed });
      continue;
    }
    const startMs = Number(sub.start_ms || 0);
    if (startMs > 0) {
      const dateParam = formatEspnDate(startMs, parsed.league === 'f1');
      const groupKey = `${parsed.league}|${dateParam}`;
      let group = espnGroups.get(groupKey);
      if (!group) {
        group = { competition: parsed.competition, dateParam, items: [] };
        espnGroups.set(groupKey, group);
      }
      group.items.push({ sub, parsed });
    } else {
      espnNoDate.push({ sub, parsed });
    }
  }

  for (const group of espnGroups.values()) {
    const url = `https://site.api.espn.com/apis/site/v2/sports/${group.competition.path}/scoreboard?dates=${group.dateParam}&limit=200`;
    try {
      const root = await fetchJson(url, fetchImpl);
      const matches = parseEspnEvents(root, group.competition);
      const byId = new Map(matches.map((m) => [m.id, m]));
      for (const item of group.items) {
        const hit = byId.get(item.sub.match_id);
        if (hit) {
          results.set(item.sub.match_id, { ok: true, match: hit });
        } else if (item.parsed.league !== 'f1') {
          espnNoDate.push(item);
        } else {
          results.set(item.sub.match_id, { ok: false, error: 'match not found in F1 scoreboard window' });
        }
      }
    } catch (err) {
      for (const item of group.items) {
        if (item.parsed.league !== 'f1') {
          espnNoDate.push(item);
        } else {
          results.set(item.sub.match_id, { ok: false, error: err?.message || 'ESPN scoreboard failed' });
        }
      }
    }
  }

  for (const item of espnNoDate) {
    if (item.parsed.league === 'f1') {
      const year = new Date().getUTCFullYear();
      const url = `https://site.api.espn.com/apis/site/v2/sports/racing/f1/scoreboard?dates=${year}&limit=200`;
      try {
        const root = await fetchJson(url, fetchImpl);
        const hit = parseEspnEvents(root, item.parsed.competition).find((m) => m.id === item.sub.match_id);
        results.set(
          item.sub.match_id,
          hit ? { ok: true, match: hit } : { ok: false, error: 'F1 match not found' },
        );
      } catch (err) {
        results.set(item.sub.match_id, { ok: false, error: err?.message || 'F1 fetch failed' });
      }
      continue;
    }

    const url = `https://site.api.espn.com/apis/site/v2/sports/${item.parsed.competition.path}/summary?event=${item.parsed.eventId}`;
    try {
      const root = await fetchJson(url, fetchImpl);
      if (!root?.header) {
        results.set(item.sub.match_id, { ok: false, error: 'ESPN summary missing header' });
        continue;
      }
      const hit = parseEspnEvents({ events: [root.header] }, item.parsed.competition).find(
        (m) => m.id === item.sub.match_id,
      );
      results.set(
        item.sub.match_id,
        hit ? { ok: true, match: hit } : { ok: false, error: 'match not found in ESPN summary' },
      );
    } catch (err) {
      results.set(item.sub.match_id, { ok: false, error: err?.message || 'ESPN summary failed' });
    }
  }

  for (const item of fiveSubs) {
    const url = `https://esports-data.5eplaycdn.com/v1/api/csgo/matches/${item.parsed.id}/data`;
    try {
      const root = await fetchJson(url, fetchImpl);
      const match = parseFiveMatch(root);
      results.set(item.sub.match_id, { ok: true, match });
    } catch (err) {
      results.set(item.sub.match_id, { ok: false, error: err?.message || '5EPlay fetch failed' });
    }
  }

  return results;
}
