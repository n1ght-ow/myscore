package cn.myscore.app;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class CompetitionOrderTest {
    @Test
    public void defaultOrderMatchesAllEightCompetitions() {
        assertEquals(
            List.of("epl", "ucl", "fa", "efl", "nba", "nfl", "f1", "cs2"),
            CompetitionOrder.DEFAULT_ORDER
        );
        assertTrue(CompetitionOrder.isDefault(CompetitionOrder.DEFAULT_ORDER));
        assertEquals("EPL · UCL · FA · EFL · NBA · NFL · F1 · CS2",
            CompetitionOrder.summary(CompetitionOrder.DEFAULT_ORDER));
    }

    @Test
    public void moveCs2ToFrontUpdatesOrderSummaryAndStandingsFallback() {
        List<String> moved = CompetitionOrder.move(CompetitionOrder.DEFAULT_ORDER, 7, 0);
        assertEquals(
            List.of("cs2", "epl", "ucl", "fa", "efl", "nba", "nfl", "f1"),
            moved
        );
        assertFalse(CompetitionOrder.isDefault(moved));
        assertEquals("cs2", CompetitionOrder.first(moved));
        assertEquals("CS2 · EPL · UCL · FA · EFL · NBA · NFL · F1", CompetitionOrder.summary(moved));
        assertEquals("cs2", CompetitionCapsule.standingsFor("全部", moved));
        assertEquals("nba", CompetitionCapsule.standingsFor("NBA", moved));
    }

    @Test
    public void parseAndEncodeRoundTripAndRecoverCorruptOrPartialPreferences() {
        List<String> custom = List.of("cs2", "nba", "epl", "ucl", "f1", "fa", "efl", "nfl");
        String encoded = CompetitionOrder.encode(custom);
        assertEquals("cs2,nba,epl,ucl,f1,fa,efl,nfl", encoded);
        assertEquals(custom, CompetitionOrder.parse(encoded));

        // Partial, duplicate, whitespace, and unknown IDs are normalized cleanly
        assertEquals(
            List.of("cs2", "nba", "epl", "ucl", "fa", "efl", "nfl", "f1"),
            CompetitionOrder.parse(" cs2 , bogus , cs2 , nba , ")
        );
        assertEquals(CompetitionOrder.DEFAULT_ORDER, CompetitionOrder.parse(null));
        assertEquals(CompetitionOrder.DEFAULT_ORDER, CompetitionOrder.parse("   "));
    }

    @Test
    public void moveHandlesEdgeCasesSafely() {
        assertEquals(CompetitionOrder.DEFAULT_ORDER, CompetitionOrder.move(CompetitionOrder.DEFAULT_ORDER, -1, 0));
        assertEquals(CompetitionOrder.DEFAULT_ORDER, CompetitionOrder.move(CompetitionOrder.DEFAULT_ORDER, 0, 99));
        assertEquals(CompetitionOrder.DEFAULT_ORDER, CompetitionOrder.move(CompetitionOrder.DEFAULT_ORDER, 3, 3));

        List<String> swapped = CompetitionOrder.move(CompetitionOrder.DEFAULT_ORDER, 0, 7);
        assertEquals(
            List.of("ucl", "fa", "efl", "nba", "nfl", "f1", "cs2", "epl"),
            swapped
        );
    }

    @Test
    public void orderedEntriesReflectCustomOrderForBothCapsules() {
        List<String> custom = List.of("cs2", "f1", "nba", "epl", "ucl", "fa", "efl", "nfl");
        List<CompetitionCapsule.Entry> entries = CompetitionCapsule.orderedEntries(custom);
        assertEquals(8, entries.size());
        assertEquals("cs2", entries.get(0).id());
        assertEquals("CS2", entries.get(0).scoreFilter());
        assertEquals("f1", entries.get(1).id());
        assertEquals("F1", entries.get(1).scoreFilter());
        assertEquals("nfl", entries.get(7).id());
    }
}
