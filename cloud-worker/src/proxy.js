import { COMPETITIONS, findCompetition } from './competitions.js';

const USER_AGENT = 'MyScore-CloudWorker/1.0';
const FETCH_TIMEOUT_MS = 8_000;

function validDigits(value) {
  return typeof value === 'string' && /^[0-9]+$/.test(value);
}

function validDateIso(value) {
  return typeof value === 'string' && /^[0-9]{4}-[0-9]{2}-[0-9]{2}$/.test(value);
}

export function resolveProxyTarget(params) {
  const kind = String(params.get('kind') || '').trim();
  if (kind === 'board') {
    const league = String(params.get('league') || '').trim();
    const date = String(params.get('date') || '').trim();
    const comp = findCompetition(league);
    if (!comp || !comp.path || !validDateIso(date)) return null;
    if (league === 'f1') {
      const year = date.slice(0, 4);
      return {
        url: `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/scoreboard?dates=${year}&limit=1000`,
        ttl: 30,
      };
    }
    const ymd = date.replaceAll('-', '');
    return {
      url: `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/scoreboard?dates=${ymd}&limit=1000`,
      ttl: 15,
    };
  }
  if (kind === 'summary') {
    const league = String(params.get('league') || '').trim();
    const event = String(params.get('event') || '').trim();
    const comp = findCompetition(league);
    if (!comp || !comp.path || !validDigits(event)) return null;
    return {
      url: `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/summary?event=${event}`,
      ttl: 15,
    };
  }
  if (kind === 'schedule') {
    const league = String(params.get('league') || '').trim();
    const id = String(params.get('id') || '').trim();
    const future = params.get('future') === 'true';
    const comp = findCompetition(league);
    if (!comp || !comp.path || !validDigits(id)) return null;
    return {
      url: `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/teams/${id}/schedule${future ? '?fixture=true' : ''}`,
      ttl: 180,
    };
  }
  if (kind === 'roster') {
    const league = String(params.get('league') || '').trim();
    const id = String(params.get('id') || '').trim();
    const comp = findCompetition(league);
    if (!comp || !comp.path || !validDigits(id)) return null;
    return {
      url: `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/teams/${id}/roster`,
      ttl: 180,
    };
  }
  if (kind === 'f1Core') {
    const event = String(params.get('event') || '').trim();
    const session = String(params.get('session') || '').trim();
    if (!validDigits(event) || !validDigits(session)) return null;
    return {
      url: `https://sports.core.api.espn.com/v2/sports/racing/leagues/f1/events/${event}/competitions/${session}?lang=en&region=us`,
      ttl: 30,
    };
  }
  if (kind === 'f1Stats') {
    const event = String(params.get('event') || '').trim();
    const session = String(params.get('session') || '').trim();
    const id = String(params.get('id') || '').trim();
    if (!validDigits(event) || !validDigits(session) || !validDigits(id)) return null;
    return {
      url: `https://sports.core.api.espn.com/v2/sports/racing/leagues/f1/events/${event}/competitions/${session}/competitors/${id}/statistics?lang=en&region=us`,
      ttl: 60,
    };
  }
  if (kind === 'fiveTier') {
    const page = String(params.get('page') || '1').trim();
    if (!/^[1-8]$/.test(page)) return null;
    const current = params.get('current') === 'true';
    const url = current
      ? `https://app.5eplay.com/api/tournament/session_list?game_type=1&game_status=1&grades=&limit=100&page=${page}`
      : `https://app.5eplay.com/api/tournament/session_list?game_type=1&game_status=0&grades=1%2C2%2C7&limit=100&page=${page}`;
    return { url, ttl: 60 };
  }
  if (kind === 'fiveTeam') {
    const id = String(params.get('id') || '').trim();
    const status = String(params.get('status') || 'future').trim();
    const page = String(params.get('page') || '1').trim();
    if (!/^[a-zA-Z0-9_]+$/.test(id) || !validDigits(page) || (status !== 'future' && status !== 'past')) return null;
    return {
      url: `https://esports-data.5eplaycdn.com/v1/api/csgo/team/matches_v1/${id}?page=${page}&limit=30&status=${status}`,
      ttl: 180,
    };
  }
  if (kind === 'fiveDetail') {
    const id = String(params.get('id') || '').trim();
    if (!/^csgo_mc_[0-9]+$/.test(id)) return null;
    return {
      url: `https://esports-data.5eplaycdn.com/v1/api/csgo/matches/${id}/data`,
      ttl: 15,
    };
  }
  return null;
}

async function fetchCachedJson(targetUrl, ttlSeconds, fetchImpl) {
  const edgeCache = typeof caches !== 'undefined' && caches?.default ? caches.default : null;
  const cacheKey = new Request(targetUrl, { method: 'GET' });
  if (edgeCache && fetchImpl === fetch) {
    try {
      const hit = await edgeCache.match(cacheKey);
      if (hit) return await hit.json();
    } catch {
      // Ignore cache API failures and fall through to origin fetch.
    }
  }
  const res = await fetchImpl(targetUrl, {
    headers: {
      Accept: 'application/json',
      'User-Agent': USER_AGENT,
    },
    signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
  });
  if (!res.ok) {
    throw new Error(`HTTP ${res.status}`);
  }
  const text = await res.text();
  const data = JSON.parse(text);
  if (edgeCache && fetchImpl === fetch) {
    try {
      const cacheRes = new Response(text, {
        status: 200,
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': `public, max-age=${ttlSeconds}`,
        },
      });
      await edgeCache.put(cacheKey, cacheRes);
    } catch {
      // Ignore cache store failures.
    }
  }
  return data;
}

export async function handleSourceProxy(url, fetchImpl = fetch) {
  const target = resolveProxyTarget(url.searchParams);
  if (!target) {
    return { status: 400, body: { ok: false, error: 'Unsupported proxy request' } };
  }
  try {
    const data = await fetchCachedJson(target.url, target.ttl, fetchImpl);
    return { status: 200, body: { ok: true, data } };
  } catch (err) {
    return { status: 502, body: { ok: false, error: err?.message || 'Upstream fetch failed' } };
  }
}

export async function handleAggregatedFeed(url, fetchImpl = fetch) {
  const date = String(url.searchParams.get('date') || '').trim();
  if (!validDateIso(date)) {
    return { status: 400, body: { ok: false, error: 'Invalid date parameter (expected YYYY-MM-DD)' } };
  }
  const defaultLeagues = COMPETITIONS.filter((c) => c.path && c.id !== 'national').map((c) => c.id);
  const rawLeagues = String(url.searchParams.get('leagues') || '').trim();
  const requested = rawLeagues
    ? rawLeagues.split(',').map((s) => s.trim()).filter((s) => s && findCompetition(s)?.path)
    : defaultLeagues;

  if (requested.length === 0) {
    return { status: 400, body: { ok: false, error: 'No valid leagues requested' } };
  }

  const leagues = {};
  const errors = {};
  const ymd = date.replaceAll('-', '');
  const year = date.slice(0, 4);

  await Promise.allSettled(
    requested.map(async (id) => {
      const comp = findCompetition(id);
      const param = id === 'f1' ? year : ymd;
      const upstream = `https://site.api.espn.com/apis/site/v2/sports/${comp.path}/scoreboard?dates=${param}&limit=1000`;
      try {
        leagues[id] = await fetchCachedJson(upstream, id === 'f1' ? 30 : 15, fetchImpl);
      } catch (err) {
        leagues[id] = null;
        errors[id] = err?.message || 'Upstream fetch failed';
      }
    }),
  );

  return { status: 200, body: { ok: true, date, leagues, errors } };
}
