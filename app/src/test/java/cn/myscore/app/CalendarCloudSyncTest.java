package cn.myscore.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CalendarCloudSyncTest {
    @Test
    public void statusExplainsMissingCalendarPermissionWithoutShizuku() {
        String status = CalendarCloudSync.describeStatus(false, false, false, false, 0, 0, 0);
        assertTrue(status.contains("Calendar permission is off"));
        assertFalse(status.contains("Shizuku"));
    }

    @Test
    public void statusOffersXiaomiSwitchWhenLocalCalendarSelected() {
        assertEquals(
            "Using this device's calendar · Tap to switch to Xiaomi Calendar",
            CalendarCloudSync.describeStatus(true, true, true, true, 1, 0, 0)
        );
        assertEquals(
            "This device's calendar · Sign in to a Xiaomi account for cross-device sync",
            CalendarCloudSync.describeStatus(true, true, true, false, 0, 0, 0)
        );
    }

    @Test
    public void statusReflectsPendingAndSyncedXiaomiSubscriptions() {
        assertEquals(
            "Syncing via Xiaomi Cloud · Usually reaches other devices in 1–3 minutes",
            CalendarCloudSync.describeStatus(true, true, false, true, 1, 1, 0)
        );
        assertEquals(
            "Syncing via Xiaomi Cloud · Usually reaches other devices in 1–3 minutes",
            CalendarCloudSync.describeStatus(true, true, false, true, 0, 0, 1)
        );
        assertEquals(
            "Xiaomi Calendar syncs automatically · 1 subscription uploaded",
            CalendarCloudSync.describeStatus(true, true, false, true, 1, 0, 0)
        );
        assertEquals(
            "Xiaomi Calendar syncs automatically · Your devices stay in sync",
            CalendarCloudSync.describeStatus(true, true, false, true, 0, 0, 0)
        );
    }

    @Test
    public void cloudRefreshRespectsCooldownWindow() {
        long cooldown = 15_000_000_000L;
        assertTrue(CalendarCloudSync.shouldRefresh(0L, 1_000L, cooldown));
        assertFalse(CalendarCloudSync.shouldRefresh(10_000_000_000L, 20_000_000_000L, cooldown));
        assertTrue(CalendarCloudSync.shouldRefresh(10_000_000_000L, 25_000_000_000L, cooldown));
        assertTrue(CalendarCloudSync.shouldRefresh(30_000_000_000L, 10_000_000_000L, cooldown));
    }

    @Test
    public void resumeRecoveryRespectsCooldownWindow() {
        assertTrue(CalendarUpdates.shouldRecoverOnResume(0L, 1_000L, 15_000L));
        assertFalse(CalendarUpdates.shouldRecoverOnResume(10_000L, 24_999L, 15_000L));
        assertTrue(CalendarUpdates.shouldRecoverOnResume(10_000L, 25_000L, 15_000L));
        assertTrue(CalendarUpdates.shouldRecoverOnResume(30_000L, 5_000L, 15_000L));
    }

    @Test
    public void reminderPlanAvoidsWritesWhenSinglePreferredReminderExists() {
        CalendarSync.ReminderPlan noop = CalendarSync.planReminder(
            java.util.List.of(new CalendarSync.ReminderRow(10L, 5, 1)), 1
        );
        assertEquals(CalendarSync.ReminderAction.NOOP, noop.action());
        assertEquals(10L, noop.targetId());
        assertFalse(noop.deleteOthers());

        CalendarSync.ReminderPlan prune = CalendarSync.planReminder(
            java.util.List.of(
                new CalendarSync.ReminderRow(10L, 10, 1),
                new CalendarSync.ReminderRow(11L, 5, 1)
            ),
            1
        );
        assertEquals(CalendarSync.ReminderAction.DELETE_OTHERS, prune.action());
        assertEquals(11L, prune.targetId());
        assertTrue(prune.deleteOthers());

        CalendarSync.ReminderPlan upgradeMethod = CalendarSync.planReminder(
            java.util.List.of(new CalendarSync.ReminderRow(12L, 5, 0)), 1
        );
        assertEquals(CalendarSync.ReminderAction.UPDATE, upgradeMethod.action());
        assertEquals(12L, upgradeMethod.targetId());
        assertFalse(upgradeMethod.deleteOthers());

        CalendarSync.ReminderPlan insertClean = CalendarSync.planReminder(java.util.List.of(), 1);
        assertEquals(CalendarSync.ReminderAction.INSERT, insertClean.action());
        assertFalse(insertClean.deleteOthers());

        CalendarSync.ReminderPlan insertWithStale = CalendarSync.planReminder(
            java.util.List.of(new CalendarSync.ReminderRow(13L, 10, 1)), 1
        );
        assertEquals(CalendarSync.ReminderAction.INSERT, insertWithStale.action());
        assertTrue(insertWithStale.deleteOthers());
    }

    @Test
    public void preferredReminderPrioritizesAlertOverDefault() {
        assertEquals(1, CalendarSync.preferredReminder("0,1,4"));
        assertEquals(4, CalendarSync.preferredReminder("0,4"));
        assertEquals(0, CalendarSync.preferredReminder("0"));
        assertEquals(1, CalendarSync.preferredReminder(null));
    }
}
