import { computeNextCheckAt } from './competitions.js';
import { formatNotification, formatScore, sendScmax } from './notify.js';
import { fetchMatchesBatch } from './sources.js';

export const MAX_PER_TICK = 12;
export const POLL_INTERVAL_MS = 5 * 60_000;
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

export async function runCheckCycle(db, env, options = {}) {
  const nowMs = options.nowMs ?? Date.now();
  const fetchImpl = options.fetchImpl ?? fetch;

  const summary = {
    checked: 0,
    sent: 0,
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
      const computed = computeNextCheckAt({
        startMs: effectiveStart,
        group: match.group || sub.sport_group,
        nowMs,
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
      } else {
        await db
          .prepare(
            `UPDATE subscriptions
             SET start_ms = ?, last_state = ?, last_score = ?, next_check_at = ?, check_count = ?, last_checked_at = ?, last_error = '', updated_at = ?
             WHERE match_id = ? AND status = 'tracking'`,
          )
          .bind(effectiveStart, match.state, score, nowMs + POLL_INTERVAL_MS, nextCount, nowMs, nowMs, sub.match_id)
          .run();
      }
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
