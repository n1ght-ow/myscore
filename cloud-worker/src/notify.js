import { findCompetition } from './competitions.js';

const SEND_TIMEOUT_MS = 8_000;

export function resolveScmaxUrl(env) {
  if (env?.SCMAX_API_URL) return String(env.SCMAX_API_URL).trim();
  const key = String(env?.SCMAX_SENDKEY ?? '').trim();
  const match = key.match(/^scx-([a-zA-Z0-9]+)-/);
  if (!match) return '';
  return `https://${match[1]}.max.ft07.com/v1/send`;
}

export function hasShootout(match) {
  if (!match) return false;
  const comp = findCompetition(match.league);
  if (!comp || comp.group !== '足球') return false;
  return (
    /^\d+$/.test(String(match.homeScore ?? '')) &&
    /^\d+$/.test(String(match.awayScore ?? '')) &&
    Number(match.homeScore) === Number(match.awayScore) &&
    /^\d+$/.test(String(match.homeShootout ?? '')) &&
    /^\d+$/.test(String(match.awayShootout ?? ''))
  );
}

export function formatScore(match) {
  if (!match || match.homeScore === '' || match.awayScore === '') return '';
  if (hasShootout(match)) {
    return `${match.homeScore}(${match.homeShootout})–${match.awayScore}(${match.awayShootout})`;
  }
  return `${match.homeScore}–${match.awayScore}`;
}

function formatBeijingTime(ms) {
  if (!ms || ms <= 0) return '时间待定';
  const bjt = new Date(ms + 8 * 3600_000);
  const y = bjt.getUTCFullYear();
  const m = String(bjt.getUTCMonth() + 1).padStart(2, '0');
  const d = String(bjt.getUTCDate()).padStart(2, '0');
  const hh = String(bjt.getUTCHours()).padStart(2, '0');
  const mm = String(bjt.getUTCMinutes()).padStart(2, '0');
  return `${y}-${m}-${d} ${hh}:${mm} (北京时间)`;
}

function truncate(str, max) {
  const s = String(str ?? '').trim();
  return s.length > max ? s.slice(0, max - 1) + '…' : s;
}

const NBA_TEAM_PREFIXES = [
  'Atlanta', 'Boston', 'Brooklyn', 'Charlotte', 'Chicago', 'Cleveland', 'Dallas', 'Denver',
  'Detroit', 'Golden State', 'Houston', 'Indiana', 'Los Angeles', 'LA', 'Memphis', 'Miami',
  'Milwaukee', 'Minnesota', 'New Orleans', 'New York', 'Oklahoma City', 'Orlando',
  'Philadelphia', 'Phoenix', 'Portland', 'Sacramento', 'San Antonio', 'Toronto', 'Utah',
  'Washington',
];

const NBA_PREFIX_RE = new RegExp(`^(?:${NBA_TEAM_PREFIXES.join('|')})\\s+`, 'i');

export function stripNbaCity(name) {
  const clean = String(name ?? '').trim();
  if (!clean) return clean;
  return clean.replace(NBA_PREFIX_RE, '').trim() || clean;
}

export function formatNotification(sub, match) {
  const league = match.league || sub.league;
  const comp = findCompetition(league);
  const leagueLabel = comp?.name || match.event || sub.event_name || sub.league;
  const startMs = match.startMs || Number(sub.start_ms || 0);
  const source = match.source || sub.source || 'ESPN';

  if (league === 'f1') {
    const titleBase = match.title || sub.title || 'F1';
    const top3 = (match.results || []).slice(0, 3).join(' / ');
    const title = truncate(top3 ? `${titleBase}｜${top3}` : titleBase, 100);
    const short = `${leagueLabel} · 已结束`;
    const lines = [
      `**${titleBase}**`,
      '',
      ...(match.results || []).slice(0, 10).map((r) => `- ${r}`),
      '',
      `- 开赛时间：${formatBeijingTime(startMs)}`,
      `- 数据来源：${source}`,
    ];
    return {
      title,
      short,
      desp: lines.join('\n'),
      tags: ['MyScore', leagueLabel],
    };
  }

  const rawHome = match.home || sub.home || '主队';
  const rawAway = match.away || sub.away || '客队';
  const home = league === 'nba' ? stripNbaCity(rawHome) : rawHome;
  const away = league === 'nba' ? stripNbaCity(rawAway) : rawAway;
  const score = formatScore(match);
  const title = truncate(`${home} ${score} ${away}`, 100);
  const eventSuffix = match.event && match.event !== leagueLabel ? ` · ${match.event}` : '';
  const short = truncate(`${leagueLabel} · 全场结束`, 200);
  const lines = [
    `**${home} ${score} ${away}**`,
    '',
    `- 赛事：${leagueLabel}${eventSuffix}`,
    `- 开赛时间：${formatBeijingTime(startMs)}`,
    `- 数据来源：${source}`,
  ];
  if (Array.isArray(match.results) && match.results.length > 0) {
    lines.push('', '分节 / 局分：', ...match.results.slice(0, 10).map((r) => `- ${r}`));
  }
  return {
    title,
    short,
    desp: lines.join('\n'),
    tags: ['MyScore', leagueLabel],
  };
}

export function formatPreMatchNotification(sub, match, kind = 'pre5') {
  const league = match.league || sub.league;
  const comp = findCompetition(league);
  const leagueLabel = comp?.name || match.event || sub.event_name || sub.league;
  const startMs = match.startMs || Number(sub.start_ms || 0);
  const source = match.source || sub.source || 'ESPN';
  const eventSuffix = match.event && match.event !== leagueLabel ? ` · ${match.event}` : '';

  if (league === 'f1') {
    const title = truncate(match.title || sub.title || 'F1', 100);
    const stageLabel = '5 分钟后开始';
    const short = 'F1 · 5 分钟后开始';
    const lines = [
      `**${title}**`,
      '',
      `- 赛事：${leagueLabel}${eventSuffix}`,
      `- 节点：${stageLabel}`,
      `- 开赛时间：${formatBeijingTime(startMs)}`,
      `- 数据来源：${source}`,
    ];
    return {
      title,
      short,
      desp: lines.join('\n'),
      tags: ['MyScore', leagueLabel],
    };
  }

  const rawHome = match.home || sub.home || '主队';
  const rawAway = match.away || sub.away || '客队';
  const home = league === 'nba' ? stripNbaCity(rawHome) : rawHome;
  const away = league === 'nba' ? stripNbaCity(rawAway) : rawAway;
  const title = truncate(`${home} vs ${away}`, 100);
  const isStart = kind === 'start';
  const stageLabel = isStart ? '比赛开始' : '5 分钟后开赛';
  const short = isStart ? 'CS2 · 比赛开始' : truncate(`${leagueLabel} · 5 分钟后开赛`, 200);
  const lines = [
    `**${home} vs ${away}**`,
    '',
    `- 赛事：${leagueLabel}${eventSuffix}`,
    `- 节点：${stageLabel}`,
    `- 开赛时间：${formatBeijingTime(startMs)}`,
    `- 数据来源：${source}`,
  ];
  return {
    title,
    short,
    desp: lines.join('\n'),
    tags: ['MyScore', leagueLabel],
  };
}

export function formatMilestoneNotification(sub, match, milestone) {
  const league = match.league || sub.league;
  const comp = findCompetition(league);
  const leagueLabel = comp?.name || match.event || sub.event_name || sub.league;
  const startMs = match.startMs || Number(sub.start_ms || 0);
  const source = match.source || sub.source || 'ESPN';
  const rawHome = match.home || sub.home || '主队';
  const rawAway = match.away || sub.away || '客队';
  const home = league === 'nba' ? stripNbaCity(rawHome) : rawHome;
  const away = league === 'nba' ? stripNbaCity(rawAway) : rawAway;
  const score = `${milestone.homeScore}–${milestone.awayScore}`;
  const title = truncate(`${home} ${score} ${away}`, 100);
  const short = truncate(`${leagueLabel} · ${milestone.label}`, 200);
  const eventSuffix = match.event && match.event !== leagueLabel ? ` · ${match.event}` : '';
  const lines = [
    `**${home} ${score} ${away}**`,
    '',
    `- 赛事：${leagueLabel}${eventSuffix}`,
    `- 节点：${milestone.label}`,
    `- 开赛时间：${formatBeijingTime(startMs)}`,
    `- 数据来源：${source}`,
  ];
  if (milestone.detail) {
    lines.push(`- 详情：${milestone.detail}`);
  }
  if (Array.isArray(match.results) && match.results.length > 0) {
    lines.push('', '分节 / 局分：', ...match.results.slice(0, 10).map((r) => `- ${r}`));
  }
  return {
    title,
    short,
    desp: lines.join('\n'),
    tags: ['MyScore', leagueLabel],
  };
}

export async function sendScmax(env, payload, fetchImpl = fetch) {
  const sendKey = String(env?.SCMAX_SENDKEY ?? '').trim();
  const url = resolveScmaxUrl(env);
  if (!sendKey || !url) {
    return { outcome: 'failed', retryable: false, error: 'SCMAX_SENDKEY or SCMAX_API_URL not configured' };
  }

  let res;
  try {
    res = await fetchImpl(url, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${sendKey}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(SEND_TIMEOUT_MS),
    });
  } catch (err) {
    return {
      outcome: 'uncertain',
      error: err?.message || 'SCMax request timed out or network aborted',
    };
  }

  if (res.ok) {
    let messageId = '';
    try {
      const data = await res.json();
      messageId = String(data?.message_id ?? data?.data?.message_id ?? data?.pushid ?? '');
    } catch {
      // Accepted with 2xx even if body cannot be parsed.
    }
    return { outcome: 'sent', messageId };
  }

  let detail = '';
  try {
    detail = (await res.text()).slice(0, 200);
  } catch {
    // Ignore body read error.
  }
  return {
    outcome: 'failed',
    retryable: res.status >= 500 || res.status === 429,
    error: detail ? `HTTP ${res.status}: ${detail}` : `HTTP ${res.status}`,
  };
}
