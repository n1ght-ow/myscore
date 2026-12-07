package cn.myscore.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Pure ordering, persistence, and summary logic for the shared competition switcher bar
 * used by both Scores and Standings.
 */
final class CompetitionOrder {
    static final String PREF_KEY = "competition_order";

    static final List<String> DEFAULT_ORDER = List.of(
        "epl", "ucl", "fa", "efl", "nba", "nfl", "f1", "cs2"
    );

    private CompetitionOrder() {}

    static List<String> normalize(List<String> requested) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>(DEFAULT_ORDER.size());
        if (requested != null) {
            for (String raw : requested) {
                if (raw == null) continue;
                String id = raw.trim();
                if (DEFAULT_ORDER.contains(id)) ordered.add(id);
            }
        }
        ordered.addAll(DEFAULT_ORDER);
        return Collections.unmodifiableList(new ArrayList<>(ordered));
    }

    static List<String> parse(String stored) {
        if (stored == null || stored.isBlank()) return DEFAULT_ORDER;
        String[] parts = stored.split(",");
        List<String> requested = new ArrayList<>(parts.length);
        for (String part : parts) requested.add(part);
        return normalize(requested);
    }

    static String encode(List<String> order) {
        return String.join(",", normalize(order));
    }

    static boolean isDefault(List<String> order) {
        return DEFAULT_ORDER.equals(normalize(order));
    }

    static String first(List<String> order) {
        return normalize(order).get(0);
    }

    static List<String> move(List<String> order, int from, int to) {
        List<String> next = new ArrayList<>(normalize(order));
        if (from < 0 || from >= next.size() || to < 0 || to >= next.size() || from == to) {
            return Collections.unmodifiableList(next);
        }
        String item = next.remove(from);
        next.add(to, item);
        return Collections.unmodifiableList(next);
    }

    static String shortLabel(String id) {
        if (id == null) return "";
        return switch (id) {
            case "epl" -> "EPL";
            case "ucl" -> "UCL";
            case "fa" -> "FA";
            case "efl" -> "EFL";
            case "nba" -> "NBA";
            case "nfl" -> "NFL";
            case "f1" -> "F1";
            case "cs2" -> "CS2";
            default -> id.toUpperCase(java.util.Locale.ROOT);
        };
    }

    static String summary(List<String> order) {
        List<String> normalized = normalize(order);
        StringBuilder out = new StringBuilder(48);
        for (int i = 0; i < normalized.size(); i++) {
            if (i > 0) out.append(" · ");
            out.append(shortLabel(normalized.get(i)));
        }
        return out.toString();
    }

    static List<String> load(Context context) {
        if (context == null) return DEFAULT_ORDER;
        return load(context.getSharedPreferences("settings", 0));
    }

    static List<String> load(SharedPreferences prefs) {
        if (prefs == null) return DEFAULT_ORDER;
        return parse(prefs.getString(PREF_KEY, null));
    }

    static void save(SharedPreferences prefs, List<String> order) {
        if (prefs == null) return;
        List<String> normalized = normalize(order);
        SharedPreferences.Editor editor = prefs.edit();
        if (DEFAULT_ORDER.equals(normalized)) editor.remove(PREF_KEY);
        else editor.putString(PREF_KEY, encode(normalized));
        editor.apply();
    }
}
