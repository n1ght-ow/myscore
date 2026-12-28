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

export function finishCheckOffsetMs(group) {
  switch (group) {
    case '足球':
      return 95 * 60_000;
    case 'NBA':
      return 130 * 60_000;
    case 'NFL':
      return 180 * 60_000;
    case 'F1':
      return 60 * 60_000;
    case 'CS2':
      return 75 * 60_000;
    default:
      return 100 * 60_000;
  }
}

export function computeNextCheckAt({ startMs, group, nowMs, checkNow = false }) {
  if (checkNow) return nowMs;
  if (!startMs || startMs <= 0) return nowMs + 5 * 60_000;
  const finishWindow = startMs + finishCheckOffsetMs(group);
  if (nowMs >= finishWindow) return nowMs;
  if (startMs - nowMs > 6 * 3600_000) {
    return Math.min(finishWindow, nowMs + 6 * 3600_000);
  }
  return finishWindow;
}
