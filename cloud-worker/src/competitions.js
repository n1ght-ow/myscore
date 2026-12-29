export const COMPETITIONS = [
  { id: 'epl', name: '英超', group: '足球', path: 'soccer/eng.1' },
  { id: 'ucl', name: '欧冠', group: '足球', path: 'soccer/uefa.champions' },
  { id: 'efl', name: 'Carabao Cup', group: '足球', path: 'soccer/eng.league_cup' },
  { id: 'fa', name: 'FA Cup', group: '足球', path: 'soccer/eng.fa' },
  { id: 'nba', name: 'NBA', group: 'NBA', path: 'basketball/nba' },
  { id: 'nfl', name: 'NFL', group: 'NFL', path: 'football/nfl' },
  { id: 'f1', name: 'F1', group: 'F1', path: 'racing/f1' },
  { id: 'cs2', name: 'CS2', group: 'CS2', path: '' },
  { id: 'national', name: '国家队', group: '足球', path: 'soccer/all' },
];

const BY_ID = new Map(COMPETITIONS.map((c) => [c.id, c]));

export function findCompetition(id) {
  return BY_ID.get(String(id ?? '')) ?? null;
}

/** Mirrors Rules.java state(name, rawState). */
export function normalizeState(name = '', rawState = '') {
  const n = String(name ?? '').toLowerCase();
  const r = String(rawState ?? '');
  if (n.includes('cancel') || n.includes('abandon')) return 'cancelled';
  if (n.includes('postpon') || n.includes('delay') || n.includes('suspend')) return 'delayed';
  if (n.includes('final') || n === 'finished' || n === 'defwin' || r === 'post') return 'final';
  if (r === 'in' || n === 'current' || n === 'running') return 'live';
  if (r === 'pre' || n === 'upcoming' || n.includes('scheduled')) return 'scheduled';
  return 'unknown';
}

/** First in-match wake-up offset from scheduled startMs. */
export function firstCheckOffsetMs(group, title = '') {
  switch (group) {
    case '足球':
      return 45 * 60_000;
    case 'NBA':
      return 50 * 60_000;
    case 'NFL':
      return 30 * 60_000;
    case 'CS2':
      return 25 * 60_000;
    case 'F1': {
      const t = String(title ?? '').toLowerCase();
      if (
        t.includes('sprint') || t.includes('qual') || t.includes('sq') ||
        t.includes('fp') || t.includes('practice') ||
        t.includes('冲刺') || t.includes('排位') || t.includes('练习')
      ) {
        return 30 * 60_000;
      }
      if (t.includes('race') || t.includes('正赛')) {
        return 75 * 60_000;
      }
      return 50 * 60_000;
    }
    default:
      return 45 * 60_000;
  }
}

/** Sleep window after pushing a milestone before polling for the next milestone/finish. */
export function cooldownAfterMilestoneMs(group, milestoneKey = '') {
  switch (group) {
    case '足球':
      return milestoneKey === 'ht' ? 45 * 60_000 : 10 * 60_000;
    case 'NBA':
      return milestoneKey === 'ht' ? 50 * 60_000 : 10 * 60_000;
    case 'NFL':
      if (milestoneKey === 'ht') return 35 * 60_000;
      if (milestoneKey === 'q1' || milestoneKey === 'q3') return 25 * 60_000;
      return 10 * 60_000;
    case 'CS2':
      if (milestoneKey === 'start') return 20 * 60_000;
      return milestoneKey.startsWith('map') ? 20 * 60_000 : 10 * 60_000;
    default:
      return 10 * 60_000;
  }
}

export function parseMilestoneSet(raw) {
  const set = new Set();
  for (const part of String(raw ?? '').split(',')) {
    const key = part.trim();
    if (key) set.add(key);
  }
  return set;
}

const BJT_OFFSET_MS = 8 * 3600_000;

export function isQuietHour(nowMs, quietStartHour, quietEndHour) {
  const start = Number(quietStartHour);
  const end = Number(quietEndHour);
  if (!Number.isFinite(start) || !Number.isFinite(end)) return false;
  if (start < 0 || start > 23 || end < 0 || end > 23 || start === end) return false;
  const hour = new Date(nowMs + BJT_OFFSET_MS).getUTCHours();
  if (start < end) return hour >= start && hour < end;
  return hour >= start || hour < end;
}

export function nextQuietEndMs(nowMs, quietStartHour, quietEndHour) {
  const end = Number(quietEndHour);
  if (!isQuietHour(nowMs, quietStartHour, end)) return nowMs;
  const bjt = new Date(nowMs + BJT_OFFSET_MS);
  const target = Date.UTC(bjt.getUTCFullYear(), bjt.getUTCMonth(), bjt.getUTCDate(), end, 0, 0, 0);
  const endUtc = target - BJT_OFFSET_MS;
  return endUtc > nowMs ? endUtc : endUtc + 24 * 3600_000;
}

export function computeNextCheckAt({ startMs, group, nowMs, checkNow = false, sentMilestones = '', title = '' }) {
  if (checkNow) return nowMs;
  if (!startMs || startMs <= 0) return nowMs + 5 * 60_000;
  const sentSet = parseMilestoneSet(sentMilestones);

  if (group === 'CS2') {
    if (!sentSet.has('start')) {
      const preWindow = startMs - 15 * 60_000;
      if (nowMs >= preWindow) return nowMs;
      if (startMs - nowMs > 6 * 3600_000) {
        return Math.min(preWindow, nowMs + 6 * 3600_000);
      }
      return preWindow;
    }
    const mapWindow = startMs + firstCheckOffsetMs('CS2', title);
    return nowMs >= mapWindow ? nowMs : mapWindow;
  }

  if (!sentSet.has('pre5') && nowMs < startMs + 5 * 60_000) {
    const rescheduleWindow = startMs - 15 * 60_000;
    const pre5Window = startMs - 6 * 60_000;
    if (nowMs >= pre5Window) return nowMs;
    if (nowMs >= rescheduleWindow) return pre5Window;
    if (startMs - nowMs > 6 * 3600_000) {
      return Math.min(rescheduleWindow, nowMs + 6 * 3600_000);
    }
    return rescheduleWindow;
  }

  const firstWindow = startMs + firstCheckOffsetMs(group, title);
  return nowMs >= firstWindow ? nowMs : firstWindow;
}
