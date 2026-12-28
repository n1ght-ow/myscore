package cn.myscore.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.time.LocalDate;
import org.junit.Test;

/** The shared formatters must keep the exact Beijing-time text the UI already ships. */
public final class FormatsTest {
    private static final long BEIJING_2200 = 1793109600000L;

    @Test public void clockUsesBeijingTimeWithoutAllocatingPerRow() {
        Match match = new Match();
        match.start = BEIJING_2200;
        assertEquals("22:00", match.time());
        assertEquals("时间待定", Formats.kickoff(0, "时间待定"));
    }

    @Test public void dateLabelsAreEnglish() {
        LocalDate day = LocalDate.of(2026, 10, 27);
        assertEquals("Tue, Oct 27", Formats.MONTH_DAY_WEEK.format(day));
        assertEquals("日期待定", Formats.date(null, Formats.MONTH_DAY_WEEK, "日期待定"));
    }

    @Test public void lookupsReuseProcessWideInstances() {
        assertSame(Formats.TIME, Formats.zoned("HH:mm"));
        assertSame(Formats.MONTH_DAY_WEEK, Formats.date("EEE, MMM d"));
        assertEquals("10/27 22:00", Formats.zoned("M/d HH:mm").format(java.time.Instant.ofEpochMilli(BEIJING_2200)));
    }
}
