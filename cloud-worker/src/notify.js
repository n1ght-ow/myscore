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

export function formatNotification(sub, match, options = {}) {
  const spoilerFree = options?.spoilerFree === true;
  const league = match.league || sub.league;
  const comp = findCompetition(league);
  const leagueLabel = comp?.name || match.event || sub.event_name || sub.league;
  const startMs = match.startMs || Number(sub.start_ms || 0);
  const source = match.source || sub.source || 'ESPN';

  if (league === 'f1') {
    const titleBase = match.title || sub.title || 'F1';
    if (spoilerFree) {
      return {
        title: truncate(`${titleBase} · 已完赛`, 100),
        short: `${leagueLabel} · 已结束（防剧透）`,
        desp: [
          `**${titleBase}**`,
          '',
          '- 赛果已隐藏，打开 N1ghtScore 查看成绩。',
          `- 开赛时间：${formatBeijingTime(startMs)}`,
          `- 数据来源：${source}`,
        ].join('\n'),
        tags: ['MyScore', leagueLabel],
      };
    }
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
  const eventSuffix = match.event && match.event !== leagueLabel ? ` · ${match.event}` : '';

  if (spoilerFree) {
    return {
      title: truncate(`${home} vs ${away}`, 100),
      short: truncate(`${leagueLabel} · 全场结束（防剧透）`, 200),
      desp: [
        `**${home} vs ${away}**`,
        '',
        `- 赛事：${leagueLabel}${eventSuffix}`,
        '- 比分已隐藏，打开 N1ghtScore 查看结果。',
        `- 开赛时间：${formatBeijingTime(startMs)}`,
        `- 数据来源：${source}`,
      ].join('\n'),
      tags: ['MyScore', leagueLabel],
    };
  }

  const score = formatScore(match);
  const title = truncate(`${home} ${score} ${away}`, 100);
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

export function formatMilestoneNotification(sub, match, milestone, options = {}) {
  const spoilerFree = options?.spoilerFree === true;
  const league = match.league || sub.league;
  const comp = findCompetition(league);
  const leagueLabel = comp?.name || match.event || sub.event_name || sub.league;
  const startMs = match.startMs || Number(sub.start_ms || 0);
  const source = match.source || sub.source || 'ESPN';
  const rawHome = match.home || sub.home || '主队';
  const rawAway = match.away || sub.away || '客队';
  const home = league === 'nba' ? stripNbaCity(rawHome) : rawHome;
  const away = league === 'nba' ? stripNbaCity(rawAway) : rawAway;
  const eventSuffix = match.event && match.event !== leagueLabel ? ` · ${match.event}` : '';

  if (spoilerFree) {
    const cleanLabel = String(milestone.label || '').replace(/\s*\d+[:–-]\d+\s*/g, '').trim() || '阶段更新';
    return {
      title: truncate(`${home} vs ${away}`, 100),
      short: truncate(`${leagueLabel} · ${cleanLabel}（防剧透）`, 200),
      desp: [
        `**${home} vs ${away}**`,
        '',
        `- 赛事：${leagueLabel}${eventSuffix}`,
        `- 节点：${cleanLabel}`,
        '- 比分已隐藏，打开 N1ghtScore 查看实时比分。',
        `- 开赛时间：${formatBeijingTime(startMs)}`,
        `- 数据来源：${source}`,
      ].join('\n'),
      tags: ['MyScore', leagueLabel],
    };
  }

  const score = `${milestone.homeScore}–${milestone.awayScore}`;
  const title = truncate(`${home} ${score} ${away}`, 100);
  const short = truncate(`${leagueLabel} · ${milestone.label}`, 200);
  const lines = [
    `**${home} ${score} ${away}**`,
    '',
    `- 赛事：${leagueLabel}${eventSuffix}`,
    `- 节点：${milestone.label}`,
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
      if (data && typeof data === 'object') {
        const hasCode = data.code !== undefined && data.code !== null;
        const hasErrno = data.errno !== undefined && data.errno !== null;
        const bizCode = hasCode ? Number(data.code) : hasErrno ? Number(data.errno) : 0;
        if (Number.isFinite(bizCode) && bizCode !== 0) {
          return {
            outcome: 'failed',
            retryable: bizCode === 429 || bizCode >= 500,
            error: String(data.message || data.errmsg || data.error || `SCMax error code ${bizCode}`).slice(0, 200),
          };
        }
        messageId = String(data?.message_id ?? data?.data?.message_id ?? data?.pushid ?? '');
      }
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

export async function sendFallback(env, payload, fetchImpl = fetch) {
  const url = String(env?.FALLBACK_WEBHOOK_URL ?? '').trim();
  if (!url) {
    return { outcome: 'failed', retryable: false, error: 'Fallback webhook not configured' };
  }
  const type = String(env?.FALLBACK_WEBHOOK_TYPE ?? 'webhook').trim().toLowerCase();
  const token = String(env?.FALLBACK_WEBHOOK_TOKEN ?? '').trim();

  let reqUrl = url;
  let reqBody;
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;

  if (type === 'bark') {
    reqBody = {
      title: payload.title,
      body: payload.short || payload.desp,
      group: 'MyScore',
    };
  } else if (type === 'pushplus') {
    reqBody = {
      ...(token ? { token } : {}),
      title: payload.title,
      content: payload.desp || payload.short,
      template: 'markdown',
    };
  } else if (type === 'telegram') {
    const chatId = String(env?.TELEGRAM_CHAT_ID ?? '').trim();
    reqBody = {
      ...(chatId ? { chat_id: chatId } : {}),
      text: `${payload.title}\n${payload.short || ''}`.trim(),
    };
  } else {
    reqBody = payload;
  }

  let res;
  try {
    res = await fetchImpl(reqUrl, {
      method: 'POST',
      headers,
      body: JSON.stringify(reqBody),
      signal: AbortSignal.timeout(SEND_TIMEOUT_MS),
    });
  } catch (err) {
    return { outcome: 'uncertain', error: err?.message || 'Fallback webhook timed out' };
  }

  if (res.ok) {
    return { outcome: 'sent', messageId: `fallback:${type}:${Date.now()}` };
  }
  return {
    outcome: 'failed',
    retryable: res.status >= 500 || res.status === 429,
    error: `Fallback HTTP ${res.status}`,
  };
}

export async function sendAlert(env, payload, fetchImpl = fetch) {
  const primary = await sendScmax(env, payload, fetchImpl);
  if (primary.outcome === 'sent') {
    return { ...primary, channel: 'scmax' };
  }
  if (primary.outcome === 'failed' && String(env?.FALLBACK_WEBHOOK_URL ?? '').trim()) {
    const fb = await sendFallback(env, payload, fetchImpl);
    if (fb.outcome === 'sent') {
      return { ...fb, channel: 'fallback' };
    }
    return {
      outcome: fb.outcome,
      channel: 'fallback',
      retryable: Boolean(primary.retryable || fb.retryable),
      error: `${primary.error || 'primary failed'}; fallback: ${fb.error || 'failed'}`,
    };
  }
  return { ...primary, channel: 'scmax' };
}
