import { computeNextCheckAt, cooldownAfterMilestoneMs, firstCheckOffsetMs } from './competitions.js';
import {
  formatMilestoneNotification,
  formatNotification,
  formatPreMatchNotification,
  formatScore,
  sendScmax,
} from './notify.js';
import { fetchMatchesBatch } from './sources.js';

export const MAX_PER_TICK = 12;
export const POLL_INTERVAL_MS = 60_000;
export const EXPIRE_AFTER_START_MS = 24 * 3600_000;
export const MAX_SEND_RETRIES = 6;

function isCompleteResult(sub, match) {
  if ((match.league || sub.league) === 'f1') {
    return Array.isArray(match.results) && match.results.length > 0;
  }
  return match.homeScore !== '' && match.awayScore !== '';
}

function shouldExpire(sub, startMs, nowMs, checkCount) {
  return startMs > 0 && nowMs - startMs > EXPIRE_AFTER_START_MS && checkCount >= 10;
}

function parseMilestones(raw) {
  const set = new Set();
  for (const part of String(raw ?? '').split(',')) {
    const key = part.trim();
    if (key) set.add(key);
  }
  return set;
}

function mergeMilestones(raw, keys) {
  const set = parseMilestones(raw);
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

export async function runCheckCycle(db, env, options = {}) {
  const nowMs = options.nowMs ?? Date.now();
  const fetchImpl = options.fetchImpl ?? fetch;

  const summary = {
    checked: 0,
    sent: 0,
    milestonesSent: 0,
    cancelled: 0,
    rescheduled: 0,
    retrying: 0,
    uncertain: 0,
    skipped: 0,
  };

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
  if (due.length === 0) return summary;

  const batch = await fetchMatchesBatch(due, fetchImpl);

  for (const sub of due) {
    summary.checked += 1;
    const fetched = batch.get(sub.match_id);
    const prevCount = Number(sub.check_count || 0);
    const startMs = Number(sub.start_ms || 0);

    if (!fetched || !fetched.ok) {
      const nextCount = prevCount + 1;
      const errMsg = fetched?.error || 'fetch failed';
      if (shouldExpire(sub, startMs, nowMs, nextCount)) {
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
      if (shouldExpire(sub, effectiveStart, nowMs, nextCount)) {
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
      const sentSet = parseMilestones(prevMilestones);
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
        const nextCheckAt = Math.max(nowMs + POLL_INTERVAL_MS, effectiveStart + firstCheckOffsetMs(group));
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
        const sendResult = await sendScmax(env, payload, fetchImpl);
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
      if (shouldExpire(sub, effectiveStart, nowMs, nextCount)) {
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
        const milestone = detectMilestone(sub, match, parseMilestones(prevMilestones));
        if (milestone) {
          const nextMilestones = mergeMilestones(prevMilestones, milestone.markKeys);
          const cooldownMs = cooldownAfterMilestoneMs(match.group || sub.sport_group, milestone.key);
          const milestoneScore =
            milestone.kind === 'start'
              ? score
              : `${milestone.homeScore}–${milestone.awayScore}`;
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
              : formatMilestoneNotification(sub, match, milestone);
          const sendResult = await sendScmax(env, payload, fetchImpl);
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

      const payload = formatNotification(sub, match);
      const sendResult = await sendScmax(env, payload, fetchImpl);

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

  return summary;
}
