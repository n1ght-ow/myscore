import {
  computeNextCheckAt,
  cooldownAfterMilestoneMs,
  firstCheckOffsetMs,
  isQuietHour,
  nextQuietEndMs,
  parseMilestoneSet,
} from './competitions.js';
import { ensureSchema, getMeta, getPreferences, setMeta } from './db.js';
import {
  formatMilestoneNotification,
  formatNotification,
  formatPreMatchNotification,
  formatScore,
  sendAlert,
} from './notify.js';
import { fetchMatchesBatch, fetchTeamUpcomingMatches } from './sources.js';

export const MAX_PER_TICK = 12;
export const POLL_INTERVAL_MS = 60_000;
export const EXPIRE_AFTER_START_MS = 24 * 3600_000;
export const MAX_SEND_RETRIES = 6;
export const STALE_SENDING_MS = 5 * 60_000;
export const RETENTION_MS = 30 * 24 * 3600_000;
export const TEAM_SYNC_INTERVAL_MS = 3 * 3600_000;

function isCompleteResult(sub, match) {
  if ((match.league || sub.league) === 'f1') {
    return Array.isArray(match.results) && match.results.length > 0;
  }
  return match.homeScore !== '' && match.awayScore !== '';
}

function shouldExpire(startMs, nowMs, checkCount) {
  return startMs > 0 && nowMs - startMs > EXPIRE_AFTER_START_MS && checkCount >= 10;
}

function mergeMilestones(raw, keys) {
  const set = parseMilestoneSet(raw);
  for (const k of keys) {
    if (k) set.add(k);
  }
  return [...set].sort().join(',');
}

function sumThroughPeriod(quarterScores, targetPeriod) {
  if (!Array.isArray(quarterScores) || quarterScores.length === 0) return null;
  let home = 0;
  let away = 0;
  let matched = 0;
  for (let p = 1; p <= targetPeriod; p++) {
    const row = quarterScores.find((q) => Number(q.period) === p);
    if (!row) return null;
    home += Number(row.home);
    away += Number(row.away);
    matched += 1;
  }
  return matched === targetPeriod ? { homeScore: String(home), awayScore: String(away) } : null;
}

export function detectMilestone(sub, match, sentSet) {
  if (!match || match.state !== 'live') return null;
  const league = match.league || sub.league;
  const group = match.group || sub.sport_group;
  const rawName = String(match.rawStatusName || match.status || '').toUpperCase();
  const period = Number(match.period || 0);
  const isHalftime = rawName.includes('HALFTIME');
  const isEndPeriod = rawName.includes('END_PERIOD');

  if (group === '足球') {
    if (!sentSet.has('ht') && isHalftime && match.homeScore !== '' && match.awayScore !== '') {
      return {
        key: 'ht',
        markKeys: ['ht'],
        label: '半场结束',
        homeScore: match.homeScore,
        awayScore: match.awayScore,
      };
    }
    return null;
  }

  if (league === 'nba') {
    const reachedHt = (period === 2 && (isHalftime || isEndPeriod)) || period >= 3;
    if (!sentSet.has('ht') && reachedHt) {
      const exact = sumThroughPeriod(match.quarterScores, 2);
      const scores =
        exact ||
        (isHalftime && match.homeScore !== '' && match.awayScore !== ''
          ? { homeScore: match.homeScore, awayScore: match.awayScore }
          : null);
      if (scores) {
        return {
          key: 'ht',
          markKeys: ['ht'],
          label: '半场结束',
          homeScore: scores.homeScore,
          awayScore: scores.awayScore,
        };
      }
    }
    return null;
  }

  if (league === 'nfl') {
    const checks = [
      { key: 'q3', period: 3, label: '第 3 节结束', reached: (period === 3 && isEndPeriod) || period >= 4, prior: ['q1', 'ht'] },
      { key: 'ht', period: 2, label: '半场结束', reached: (period === 2 && (isHalftime || isEndPeriod)) || period >= 3, prior: ['q1'] },
      { key: 'q1', period: 1, label: '第 1 节结束', reached: (period === 1 && isEndPeriod) || period >= 2, prior: [] },
    ];
    for (const c of checks) {
      if (!c.reached || sentSet.has(c.key)) continue;
      const exact = sumThroughPeriod(match.quarterScores, c.period);
      const scores =
        exact ||
        (c.key === 'ht' && isHalftime && match.homeScore !== '' && match.awayScore !== ''
          ? { homeScore: match.homeScore, awayScore: match.awayScore }
          : null);
      if (scores) {
        return {
          key: c.key,
          markKeys: [...c.prior, c.key],
          label: c.label,
          homeScore: scores.homeScore,
          awayScore: scores.awayScore,
        };
      }
    }
    return null;
  }

  if (league === 'cs2') {
    const completed = Array.isArray(match.completedMaps) ? match.completedMaps : [];
    const unsent = completed
      .filter((m) => m.boutNum && !sentSet.has(`map${m.boutNum}`))
      .sort((a, b) => Number(a.boutNum) - Number(b.boutNum));
    if (!sentSet.has('start') && unsent.length === 0) {
      return {
        key: 'start',
        markKeys: ['start'],
        kind: 'start',
        label: '比赛开始',
      };
    }
    if (unsent.length > 0 && match.homeScore !== '' && match.awayScore !== '') {
      const latest = unsent[unsent.length - 1];
      const mapScore =
        latest.homeScore !== '' && latest.awayScore !== ''
          ? ` ${latest.homeScore}:${latest.awayScore}`
          : '';
      const mapNamePart = latest.mapName ? ` · ${latest.mapName}` : '';
      const markKeys = unsent.map((m) => `map${m.boutNum}`);
      if (!sentSet.has('start')) markKeys.unshift('start');
      return {
        key: `map${latest.boutNum}`,
        markKeys,
        label: `第 ${latest.boutNum} 图结束${mapNamePart}${mapScore}`,
        homeScore: match.homeScore,
        awayScore: match.awayScore,
      };
    }
    return null;
  }

  return null;
}

export async function syncSingleFollowedTeam(db, team, nowMs = Date.now(), fetchImpl = fetch) {
  let added = 0;
  const upcoming = await fetchTeamUpcomingMatches(team, nowMs, fetchImpl);
  for (const m of upcoming) {
    const existing = await db
      .prepare('SELECT match_id, version, status FROM subscriptions WHERE match_id = ?')
      .bind(m.matchId)
      .first();
    // Never override an existing subscription or manual cancel tombstone.
    if (existing) continue;
    const nextCheckAt = computeNextCheckAt({
      startMs: m.startMs,
      group: m.sportGroup,
      nowMs,
      title: m.title,
    });
    await db
      .prepare(
        `INSERT INTO subscriptions (
           match_id, league, sport_group, source, title, home, away, event_name,
           start_ms, version, status, next_check_at, created_at, updated_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'tracking', ?, ?, ?)`,
      )
      .bind(
        m.matchId,
        m.league,
        m.sportGroup,
        m.source,
        m.title || '',
        m.home || '',
        m.away || '',
        m.eventName || '',
        m.startMs,
        1,
        nextCheckAt,
        nowMs,
        nowMs,
      )
      .run();
    added += 1;
  }
  return added;
}

export async function syncFollowedTeams(db, nowMs = Date.now(), fetchImpl = fetch, force = false) {
  const lastRaw = await getMeta(db, 'last_team_sync_at');
  const lastAt = Number(lastRaw || 0);
  if (!force && lastAt > 0 && nowMs - lastAt < TEAM_SYNC_INTERVAL_MS) {
    return 0;
  }
  let teams = [];
  try {
    const res = await db.prepare('SELECT * FROM followed_teams ORDER BY created_at DESC LIMIT 50').all();
    teams = res?.results ?? [];
  } catch {
    return 0;
  }
  let added = 0;
  for (const team of teams) {
    try {
      added += await syncSingleFollowedTeam(db, team, nowMs, fetchImpl);
    } catch {
      // Keep syncing remaining teams even if one upstream fails.
    }
  }
  try {
    await setMeta(db, 'last_team_sync_at', String(nowMs), nowMs);
  } catch {
    // Best effort metadata update.
  }
  return added;
}

export async function runCheckCycle(db, env, options = {}) {
  const nowMs = options.nowMs ?? Date.now();
  const fetchImpl = options.fetchImpl ?? fetch;

  await ensureSchema(db);

  const summary = {
    checked: 0,
    sent: 0,
    milestonesSent: 0,
    cancelled: 0,
    rescheduled: 0,
    retrying: 0,
    uncertain: 0,
    skipped: 0,
    recovered: 0,
    pruned: 0,
    autoTracked: 0,
    deferredQuiet: 0,
  };

  // Recover zombie 'sending' rows stuck for > 5 minutes.
  try {
    const rec = await db
      .prepare(
        `UPDATE subscriptions
         SET status = 'uncertain', last_error = 'Recovered from interrupted send', updated_at = ?
         WHERE status = 'sending' AND updated_at < ?`,
      )
      .bind(nowMs, nowMs - STALE_SENDING_MS)
      .run();
    summary.recovered = rec?.meta?.changes ?? 0;
  } catch {
    // Mock or legacy DB compatibility.
  }

  // Prune terminal rows older than 30 days.
  try {
    const del = await db
      .prepare(
        `DELETE FROM subscriptions
         WHERE status IN ('sent', 'cancelled', 'expired') AND updated_at < ?`,
      )
      .bind(nowMs - RETENTION_MS)
      .run();
    summary.pruned = del?.meta?.changes ?? 0;
  } catch {
    // Mock or legacy DB compatibility.
  }

  const preferences = await getPreferences(db);
  const quietNow = isQuietHour(nowMs, preferences.quietStartHour, preferences.quietEndHour);

  if (!options.skipTeamSync) {
    summary.autoTracked = await syncFollowedTeams(db, nowMs, fetchImpl, options.forceTeamSync === true);
  }

  const dueRes = await db
    .prepare(
      `SELECT * FROM subscriptions
       WHERE status = 'tracking' AND next_check_at <= ?
       ORDER BY next_check_at ASC
       LIMIT ?`,
    )
    .bind(nowMs, MAX_PER_TICK)
    .all();

  const due = dueRes?.results ?? [];
  if (due.length === 0) {
    try {
      await setMeta(db, 'last_cron_at', String(nowMs), nowMs);
      await setMeta(db, 'last_cron_summary', JSON.stringify(summary), nowMs);
    } catch {
      // Best effort metadata update.
    }
    return summary;
  }

  const batch = await fetchMatchesBatch(due, fetchImpl);

  for (const sub of due) {
    summary.checked += 1;
    const fetched = batch.get(sub.match_id);
    const prevCount = Number(sub.check_count || 0);
    const startMs = Number(sub.start_ms || 0);

    if (!fetched || !fetched.ok) {
      const nextCount = prevCount + 1;
      const errMsg = fetched?.error || 'fetch failed';
      if (shouldExpire(startMs, nowMs, nextCount)) {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'expired', check_count = ?, last_checked_at = ?, last_error = ?, updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(nextCount, nowMs, errMsg, nowMs, sub.match_id)
          .run();
      } else {
        const backoff = Math.min(30 * 60_000, POLL_INTERVAL_MS * Math.min(6, nextCount));
        await db
          .prepare(
            `UPDATE subscriptions
             SET check_count = ?, next_check_at = ?, last_checked_at = ?, last_error = ?, updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(nextCount, nowMs + backoff, nowMs, errMsg, nowMs, sub.match_id)
          .run();
      }
      summary.retrying += 1;
      continue;
    }

    const match = fetched.match;
    const effectiveStart = match.startMs > 0 ? match.startMs : startMs;
    const effectiveTitle = match.title || sub.title || '';

    if (match.state === 'cancelled') {
      await db
        .prepare(
          `UPDATE subscriptions
           SET status = 'cancelled', last_state = 'cancelled', last_checked_at = ?, last_error = '', updated_at = ?
           WHERE match_id = ? AND status = 'tracking'`,
        )
        .bind(nowMs, nowMs, sub.match_id)
        .run();
      summary.cancelled += 1;
      continue;
    }

    if (match.state === 'scheduled' || match.state === 'delayed') {
      const nextCount = prevCount + 1;
      if (shouldExpire(effectiveStart, nowMs, nextCount)) {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'expired', start_ms = ?, last_state = ?, check_count = ?, last_checked_at = ?, updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(effectiveStart, match.state, nextCount, nowMs, nowMs, sub.match_id)
          .run();
        summary.retrying += 1;
        continue;
      }

      const prevMilestones = String(sub.sent_milestones || '');
      const sentSet = parseMilestoneSet(prevMilestones);
      const league = match.league || sub.league;
      const group = match.group || sub.sport_group;

      if (
        match.state === 'scheduled' &&
        league !== 'cs2' &&
        !sentSet.has('pre5') &&
        effectiveStart > 0 &&
        nowMs >= effectiveStart - 6 * 60_000 &&
        nowMs < effectiveStart + 5 * 60_000
      ) {
        const nextMilestones = mergeMilestones(prevMilestones, ['pre5']);
        const nextCheckAt = Math.max(nowMs + POLL_INTERVAL_MS, effectiveStart + firstCheckOffsetMs(group, effectiveTitle));

        if (!preferences.preMatch || quietNow) {
          await db
            .prepare(
              `UPDATE subscriptions
               SET sent_milestones = ?, start_ms = ?, last_state = 'scheduled', next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
               WHERE match_id = ? AND status = 'tracking' AND sent_milestones = ?`,
            )
            .bind(nextMilestones, effectiveStart, nextCheckAt, nextCount, nowMs, nowMs, sub.match_id, prevMilestones)
            .run();
          summary.rescheduled += 1;
          continue;
        }

        const claim = await db
          .prepare(
            `UPDATE subscriptions
             SET sent_milestones = ?, start_ms = ?, last_state = 'scheduled', next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
             WHERE match_id = ? AND status = 'tracking' AND sent_milestones = ?`,
          )
          .bind(nextMilestones, effectiveStart, nextCheckAt, nextCount, nowMs, nowMs, sub.match_id, prevMilestones)
          .run();

        if ((claim?.meta?.changes ?? 0) !== 1) {
          summary.skipped += 1;
          continue;
        }

        const payload = formatPreMatchNotification(sub, match, 'pre5');
        const sendResult = await sendAlert(env, payload, fetchImpl);
        if (sendResult.outcome === 'sent') {
          summary.milestonesSent += 1;
        } else if (sendResult.outcome === 'failed' && sendResult.retryable) {
          await db
            .prepare(
              `UPDATE subscriptions
               SET sent_milestones = ?, next_check_at = ?, last_error = ?, updated_at = ?
               WHERE match_id = ? AND status = 'tracking'`,
            )
            .bind(prevMilestones, nowMs + POLL_INTERVAL_MS, sendResult.error || 'pre5 send failed', nowMs, sub.match_id)
            .run();
          summary.retrying += 1;
        } else {
          await db
            .prepare(
              `UPDATE subscriptions
               SET last_error = ?, updated_at = ?
               WHERE match_id = ? AND status = 'tracking'`,
            )
            .bind(sendResult.error || 'pre5 send uncertain', nowMs, sub.match_id)
            .run();
          summary.uncertain += 1;
        }
        continue;
      }

      const computed = computeNextCheckAt({
        startMs: effectiveStart,
        group,
        nowMs,
        sentMilestones: prevMilestones,
        title: effectiveTitle,
      });
      const nextCheckAt = computed <= nowMs ? nowMs + POLL_INTERVAL_MS : computed;
      await db
        .prepare(
          `UPDATE subscriptions
           SET start_ms = ?, last_state = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
           WHERE match_id = ? AND status = 'tracking'`,
        )
        .bind(effectiveStart, match.state, nextCheckAt, nextCount, nowMs, nowMs, sub.match_id)
        .run();
      summary.rescheduled += 1;
      continue;
    }

    if (match.state === 'live' || match.state === 'unknown') {
      const nextCount = prevCount + 1;
      const score = formatScore(match);
      if (shouldExpire(effectiveStart, nowMs, nextCount)) {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'expired', start_ms = ?, last_state = ?, last_score = ?, check_count = ?, last_checked_at = ?, updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(effectiveStart, match.state, score, nextCount, nowMs, nowMs, sub.match_id)
          .run();
        summary.retrying += 1;
        continue;
      }

      if (match.state === 'live') {
        const prevMilestones = String(sub.sent_milestones || '');
        const milestone = detectMilestone(sub, match, parseMilestoneSet(prevMilestones));
        if (milestone) {
          const nextMilestones = mergeMilestones(prevMilestones, milestone.markKeys);
          const cooldownMs = cooldownAfterMilestoneMs(match.group || sub.sport_group, milestone.key);
          const milestoneScore =
            milestone.kind === 'start'
              ? score
              : `${milestone.homeScore}–${milestone.awayScore}`;

          const milestoneAllowed = milestone.kind === 'start' ? preferences.preMatch : preferences.milestones;
          if (!milestoneAllowed || quietNow) {
            await db
              .prepare(
                `UPDATE subscriptions
                 SET sent_milestones = ?, start_ms = ?, last_state = 'live', last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
                 WHERE match_id = ? AND status = 'tracking' AND sent_milestones = ?`,
              )
              .bind(
                nextMilestones,
                effectiveStart,
                milestoneScore,
                nowMs + cooldownMs,
                nextCount,
                nowMs,
                nowMs,
                sub.match_id,
                prevMilestones,
              )
              .run();
            summary.rescheduled += 1;
            continue;
          }

          const claim = await db
            .prepare(
              `UPDATE subscriptions
               SET sent_milestones = ?, start_ms = ?, last_state = 'live', last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
               WHERE match_id = ? AND status = 'tracking' AND sent_milestones = ?`,
            )
            .bind(
              nextMilestones,
              effectiveStart,
              milestoneScore,
              nowMs + cooldownMs,
              nextCount,
              nowMs,
              nowMs,
              sub.match_id,
              prevMilestones,
            )
            .run();

          if ((claim?.meta?.changes ?? 0) !== 1) {
            summary.skipped += 1;
            continue;
          }

          const payload =
            milestone.kind === 'start'
              ? formatPreMatchNotification(sub, match, 'start')
              : formatMilestoneNotification(sub, match, milestone, { spoilerFree: preferences.spoilerFree });
          const sendResult = await sendAlert(env, payload, fetchImpl);
          if (sendResult.outcome === 'sent') {
            summary.milestonesSent += 1;
          } else if (sendResult.outcome === 'failed' && sendResult.retryable) {
            await db
              .prepare(
                `UPDATE subscriptions
                 SET sent_milestones = ?, next_check_at = ?, last_error = ?, updated_at = ?
                 WHERE match_id = ? AND status = 'tracking'`,
              )
              .bind(prevMilestones, nowMs + POLL_INTERVAL_MS, sendResult.error || 'milestone send failed', nowMs, sub.match_id)
              .run();
            summary.retrying += 1;
          } else {
            await db
              .prepare(
                `UPDATE subscriptions
                 SET last_error = ?, updated_at = ?
                 WHERE match_id = ? AND status = 'tracking'`,
              )
              .bind(sendResult.error || 'milestone send uncertain', nowMs, sub.match_id)
              .run();
            summary.uncertain += 1;
          }
          continue;
        }
      }

      await db
        .prepare(
          `UPDATE subscriptions
           SET start_ms = ?, last_state = ?, last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
           WHERE match_id = ? AND status = 'tracking'`,
        )
        .bind(effectiveStart, match.state, score, nowMs + POLL_INTERVAL_MS, nextCount, nowMs, nowMs, sub.match_id)
        .run();
      summary.retrying += 1;
      continue;
    }

    if (match.state === 'final') {
      if (!isCompleteResult(sub, match)) {
        const nextCount = prevCount + 1;
        await db
          .prepare(
            `UPDATE subscriptions
             SET start_ms = ?, last_state = 'final', next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = 'final result incomplete', updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(effectiveStart, nowMs + POLL_INTERVAL_MS, nextCount, nowMs, nowMs, sub.match_id)
          .run();
        summary.retrying += 1;
        continue;
      }

      const score =
        (match.league || sub.league) === 'f1'
          ? (match.results || []).slice(0, 3).join(' / ')
          : formatScore(match);

      if (!preferences.finalScore) {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'sent', scmax_message_id = 'muted', sent_at = ?, last_error = '', updated_at = ?
             WHERE match_id = ?`,
          )
          .bind(nowMs, nowMs, sub.match_id)
          .run();
        summary.skipped += 1;
        continue;
      }

      if (quietNow) {
        const deferTo = nextQuietEndMs(nowMs, preferences.quietStartHour, preferences.quietEndHour);
        await db
          .prepare(
            `UPDATE subscriptions
             SET start_ms = ?, last_state = 'final', last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(effectiveStart, score, deferTo, prevCount + 1, nowMs, nowMs, sub.match_id)
          .run();
        summary.deferredQuiet += 1;
        continue;
      }

      const claim = await db
        .prepare(
          `UPDATE subscriptions
           SET status = 'sending', last_state = 'final', last_score = ?, last_checked_at = ?, updated_at = ?
           WHERE match_id = ? AND status = 'tracking'`,
        )
        .bind(score, nowMs, nowMs, sub.match_id)
        .run();

      if ((claim?.meta?.changes ?? 0) !== 1) {
        summary.skipped += 1;
        continue;
      }

      const payload = formatNotification(sub, match, { spoilerFree: preferences.spoilerFree });
      const sendResult = await sendAlert(env, payload, fetchImpl);

      if (sendResult.outcome === 'sent') {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'sent', scmax_message_id = ?, sent_at = ?, last_error = '', updated_at = ?
             WHERE match_id = ?`,
          )
          .bind(sendResult.messageId || '', nowMs, nowMs, sub.match_id)
          .run();
        summary.sent += 1;
      } else if (sendResult.outcome === 'uncertain') {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'uncertain', last_error = ?, updated_at = ?
             WHERE match_id = ?`,
          )
          .bind(sendResult.error || 'uncertain send outcome', nowMs, sub.match_id)
          .run();
        summary.uncertain += 1;
      } else if (sendResult.retryable && prevCount < MAX_SEND_RETRIES) {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'tracking', check_count = ?, next_check_at = ?, last_error = ?, updated_at = ?
             WHERE match_id = ?`,
          )
          .bind(prevCount + 1, nowMs + POLL_INTERVAL_MS, sendResult.error || 'send failed', nowMs, sub.match_id)
          .run();
        summary.retrying += 1;
      } else {
        await db
          .prepare(
            `UPDATE subscriptions
             SET status = 'uncertain', last_error = ?, updated_at = ?
             WHERE match_id = ?`,
          )
          .bind(sendResult.error || 'send failed', nowMs, sub.match_id)
          .run();
        summary.uncertain += 1;
      }
    }
  }

  try {
    await setMeta(db, 'last_cron_at', String(nowMs), nowMs);
    await setMeta(db, 'last_cron_summary', JSON.stringify(summary), nowMs);
  } catch {
    // Best effort metadata update.
  }

  return summary;
}
