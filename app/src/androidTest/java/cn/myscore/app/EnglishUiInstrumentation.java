package cn.myscore.app;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class EnglishUiInstrumentation extends Instrumentation {
    private int checks;
    private String theme;
    private String only;
    private boolean cachedDetails;
    private final List<String> untranslated = new ArrayList<>();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        theme = args == null ? "dark" : args.getString("theme", "dark");
        only = args == null ? "all" : args.getString("routes", "all");
        cachedDetails = args != null && "true".equals(args.getString("cachedDetails"));
        start();
    }

    @Override public void runOnMainSync(Runnable work) {
        Throwable[] failed = new Throwable[1];
        super.runOnMainSync(() -> { try { work.run(); } catch (Throwable failure) { failed[0] = failure; } });
        if (failed[0] instanceof Error error) throw error;
        if (failed[0] != null) throw new RuntimeException(failed[0]);
    }

    @Override public void onStart() {
        Context context = getTargetContext();
        SharedPreferences settings = context.getSharedPreferences("settings", 0);
        String original = settings.getString("theme", null);
        Bundle report = new Bundle();
        int code = Activity.RESULT_OK;
        try {
            check(android.os.Build.HARDWARE.equals("ranchu") || android.os.Build.HARDWARE.equals("goldfish"), "emulator only");
            settings.edit().putString("theme", theme).commit();
            if (!only.equals("detail")) chrome();
            if (!only.equals("chrome")) details();
            check(untranslated.isEmpty(), "Untranslated content: " + untranslated);
            report.putString("stream", "\nPASS: " + checks + " English UI checks (" + theme + ", " + only
                + (cachedDetails ? ", cached details" : "") + ").\n");
        } catch (Throwable failure) {
            code = Activity.RESULT_CANCELED;
            android.util.Log.e("MyScoreEnglish", "Audit failed", failure);
            report.putString("stream", "\nFAIL after " + checks + ": " + failure + "\n" + android.util.Log.getStackTraceString(failure));
        } finally { settings.edit().putString("theme", original).commit(); }
        finish(code, report);
    }

    private void chrome() throws Exception {
        Activity main = launch(new Intent(getTargetContext(), MainActivity.class));
        waitFor(main, "Scores", 5000);
        checkAndCapture(main, "scores");
        checkScheduleStates(main);
        click(main, "Open calendar date picker", true);
        checkDialog(main, "date");
        closeDialog(main);
        checkMainNavigation(main);
        click(main, "Settings", false);
        waitFor(main, "Check for updates", 5000);
        checkAndCapture(main, "settings");
        click(main, "Help & data notes", false);
        checkDialog(main, "help");
        closeDialog(main);
        runOnMainSync(() -> Sheet.choose(main, "Appearance", null,
            List.of(new Sheet.Item("Light", "", true), new Sheet.Item("Dark", "", false)), 0, ignored -> {}));
        checkDialog(main, "choice");
        closeDialog(main);
        runOnMainSync(() -> Sheet.confirm(main, "Remove reminder?", "Calendar reminder", "Remove", () -> {}));
        checkDialog(main, "confirmation");
        closeDialog(main);
        checkRefreshEntry(main, "Refresh settings");
        end(main);
        Activity update = launch(new Intent(getTargetContext(), UpdateActivity.class));
        checkAndCapture(update, "update");
        checkRefreshEntry(update, "Check for updates");
        end(update);
        Team arsenal = new Team();
        arsenal.league = "epl";
        arsenal.id = "359";
        arsenal.name = "Arsenal";
        Activity team = launch(new Intent(getTargetContext(), TeamActivity.class).putExtra("team", arsenal.json().toString()));
        waitFor(team, "Arsenal", 5000);
        checkAndCapture(team, "team");
        checkRefreshEntry(team, "Refresh schedule");
        end(team);
        Activity tournament = launch(new Intent(getTargetContext(), Cs2EventActivity.class));
        checkAndCapture(tournament, "tournament");
        checkRefreshEntry(tournament, "Refresh tournament");
        end(tournament);
    }

    private void checkMainNavigation(Activity main) throws ReflectiveOperationException {
        var navField = MainActivity.class.getDeclaredField("nav");
        navField.setAccessible(true);
        LiquidGlass.LensBar nav = (LiquidGlass.LensBar) navField.get(main);
        var pagesField = MainActivity.class.getDeclaredField("pages");
        pagesField.setAccessible(true);
        PageCrossfade pages = (PageCrossfade) pagesField.get(main);
        var outgoingField = PageCrossfade.class.getDeclaredField("outgoing");
        outgoingField.setAccessible(true);
        runOnMainSync(() -> {
            for (int target : new int[]{1, 2, 1, 0, 2, 0}) {
                View previous = pages.getChildAt(0);
                boolean fades = previous.isLaidOut() && android.animation.ValueAnimator.areAnimatorsEnabled();
                check(nav.getChildAt(target).performClick(), "main tab responds to rapid selection");
                check(nav.isAttachedToWindow(), "bottom navigation survives each page switch");
                check(nav.getChildAt(target).isSelected(), "selected main tab matches the requested page");
                check(nav.getChildAt(0).getContentDescription().equals("Scores")
                    && nav.getChildAt(1).getContentDescription().equals("Standings")
                    && nav.getChildAt(2).getContentDescription().equals("Settings"), "navigation labels stay stable across selection");
                check(pages.getChildCount() == 1 && pages.getChildAt(0) != previous,
                    "all three destinations replace the page inside MainActivity");
                check(findRefreshSurface(pages.getChildAt(0)) != null, "selected page exposes its refresh surface");
                try {
                    check(outgoingField.get(pages) == (fades ? previous : null), "page transition follows the system animation setting");
                } catch (IllegalAccessException error) { throw new AssertionError(error); }
            }
        });
        check(navField.get(main) == nav, "switching pages keeps the original navigation view");
        waitForIdleSync();
    }

    private void checkRefreshEntry(Activity activity, String label) {
        boolean[] started = {false};
        long until = SystemClock.uptimeMillis() + 8000;
        do {
            runOnMainSync(() -> {
                PullRefreshLayout refresh = findRefreshSurface(activity.getWindow().getDecorView());
                View scroll = refresh.getChildAt(0);
                for (var action : scroll.createAccessibilityNodeInfo().getActionList()) {
                    if (label.equals(action.getLabel())) {
                        started[0] = scroll.performAccessibilityAction(action.getId(), null) && refresh.isRefreshing();
                        return;
                    }
                }
            });
            if (!started[0]) SystemClock.sleep(100);
        } while (!started[0] && SystemClock.uptimeMillis() < until);
        check(started[0], "native refresh starts for " + label);
    }

    private void checkScheduleStates(Activity main) throws Exception {
        var snapshot = MainActivity.class.getDeclaredField("snapshot");
        var busy = MainActivity.class.getDeclaredField("busy");
        var loading = MainActivity.class.getDeclaredField("selectionLoading");
        var render = MainActivity.class.getDeclaredMethod("render", boolean.class);
        snapshot.setAccessible(true);
        busy.setAccessible(true);
        loading.setAccessible(true);
        render.setAccessible(true);
        Object original = snapshot.get(main);
        boolean originalBusy = busy.getBoolean(main), originalLoading = loading.getBoolean(main);
        try {
            for (String state : List.of("empty", "loading", "error")) {
                runOnMainSync(() -> {
                    try {
                        Repository.Snapshot fixture = new Repository.Snapshot();
                        if (state.equals("error")) {
                            Repository.Batch failed = new Repository.Batch(Competition.find("epl"));
                            failed.error = "Network connection failed";
                            fixture.batches.add(failed);
                        }
                        snapshot.set(main, fixture);
                        busy.setBoolean(main, state.equals("loading"));
                        loading.setBoolean(main, state.equals("loading"));
                        render.invoke(main, true);
                    } catch (ReflectiveOperationException failure) {
                        throw new AssertionError(failure);
                    }
                });
                checkAndCapture(main, "scores-" + state);
            }
        } finally {
            runOnMainSync(() -> {
                try {
                    snapshot.set(main, original);
                    busy.setBoolean(main, originalBusy);
                    loading.setBoolean(main, originalLoading);
                    render.invoke(main, true);
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            });
        }
    }

    private void details() throws Exception {
        String[][] targets = {{"epl", "espn:epl:401879256:401879256"}, {"nba", "espn:nba:401909848:401909848"},
            {"nfl", "espn:nfl:401872996:401872996"}, {"f1", "espn:f1:600057427:401839031"}, {"cs2", "five:cs2:csgo_mc_2398756"}};
        DetailRepository repository = new DetailRepository(getTargetContext());
        for (String[] target : targets) {
            Match request = new Match();
            request.league = target[0]; request.id = target[1]; request.group = Competition.find(target[0]).group;
            MatchDetail detail = cachedDetails ? repository.cached(request) : repository.fetch(request, true);
            check(detail != null && detail.match.id.equals(request.id), "real detail " + request.league);
            Activity screen = launch(new Intent(getTargetContext(), DetailActivity.class).putExtra("match", detail.match.json().toString()));
            waitFor(screen, "Overview", 5000);
            SystemClock.sleep(250);
            checkAndCapture(screen, request.league + "-overview");
            List<String> tabs = switch (request.league) {
                case "epl" -> List.of("Lineup", "Stats", "Events");
                case "nba", "nfl" -> List.of("Players", "Stats", "Events");
                case "f1" -> List.of("Drivers", "Results");
                default -> List.of("Players", "Maps");
            };
            for (String tab : tabs) {
                check(canClick(screen, tab), "detail tab " + tab + " for " + request.league);
                click(screen, tab, false);
                checkAndCapture(screen, request.league + "-" + tab.toLowerCase(java.util.Locale.ROOT));
                if (request.league.equals("nba") && tab.equals("Players")) {
                    runOnMainSync(() -> {
                        View player = screen.getWindow().getDecorView().findViewWithTag("nba-player-row");
                        check(player != null && player.performClick(), "NBA player details open");
                    });
                    checkDialog(screen, "nba-player");
                    closeDialog(screen);
                }
            }
            if (request.league.equals("nba") || request.league.equals("nfl")) {
                click(screen, "Overview", false);
                checkCompetitionRoute(screen, request.league, request.group);
            }
            end(screen);
        }
    }

    private void checkCompetitionRoute(Activity detail, String competition, String label) throws IOException {
        ActivityMonitor monitor = addMonitor(StandingsActivity.class.getName(), null, false);
        Activity standings;
        try {
            runOnMainSync(() -> {
                View competitionLink = detail.getWindow().getDecorView().findViewWithTag("match-competition");
                check(competitionLink != null && competitionLink.performClick(), "clicked match standings link");
            });
            standings = waitForMonitorWithTimeout(monitor, 5000);
        } finally { removeMonitor(monitor); }
        check(standings != null, "match opens the standings destination");
        check(competition.equals(standings.getIntent().getStringExtra("competition")), "exact competition carried from the match");
        runOnMainSync(() -> {
            View tab = find(standings.getWindow().getDecorView(), label, false);
            check(tab != null && tab.isSelected(), "selected standings competition " + label);
        });
        checkAndCapture(standings, competition + "-standings");
        if (android.provider.Settings.Secure.getInt(getTargetContext().getContentResolver(), "navigation_mode", 0) == 2) {
            int middle = standings.getWindow().getDecorView().getHeight() / 2;
            try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                getUiAutomation().executeShellCommand("input swipe 1 " + middle + " 300 " + middle + " 330"))) {
                while (input.read() != -1) { /* Wait for input to finish. */ }
            }
        } else {
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        }
        long deadline = SystemClock.uptimeMillis() + 3000;
        while (!detail.hasWindowFocus() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100);
        check(detail.hasWindowFocus() && !detail.isFinishing(), "system back returns focus to the originating match");
    }

    private Activity launch(Intent intent) { return startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
    private void end(Activity activity) { runOnMainSync(activity::finish); waitForIdleSync(); }

    private void closeDialog(Activity activity) {
        runOnMainSync(() -> Sheet.dismissAll(activity));
        waitForIdleSync();
    }

    private void checkDialog(Activity owner, String name) throws Exception {
        waitForIdleSync();
        SystemClock.sleep(400);
        java.lang.reflect.Field windows = Sheet.class.getDeclaredField("OPEN");
        windows.setAccessible(true);
        Map<?, ?> dialogs = (Map<?, ?>)windows.get(null);
        List<String> leftovers = new ArrayList<>();
        Dialog[] current = new Dialog[1];
        runOnMainSync(() -> {
            Object open = dialogs.get(owner);
            check(open instanceof List<?> list && !list.isEmpty(), "dialog root " + name);
            List<?> list = (List<?>)open;
            current[0] = (Dialog)list.get(list.size() - 1);
            inspect(current[0].getWindow().getDecorView(), name, leftovers);
        });
        if (!leftovers.isEmpty()) untranslated.add(name + ": " + leftovers);
        capture(current[0].getWindow(), name);
    }

    private void checkAndCapture(Activity activity, String route) throws IOException {
        waitForIdleSync();
        SystemClock.sleep(320);
        List<String> leftovers = new ArrayList<>();
        runOnMainSync(() -> {
            View decor = activity.getWindow().getDecorView();
            for (String title : List.of("Match Center", "Team Hub", "Back", "Back to settings", "Back to matches", "Refresh match details", "Refresh schedule", "Refresh tournament")) {
                check(find(decor, title, false) == null, route + " removed toolbar item " + title);
            }
            View surface = findRefreshSurface(decor);
            Rect bounds = new Rect();
            check(surface != null && surface.getGlobalVisibleRect(bounds), route + " visible refresh surface");
            android.util.Log.i("MyScoreEnglish", route + " refresh bounds " + bounds.toShortString());
            inspect(decor, route, leftovers);
        });
        if (!leftovers.isEmpty()) untranslated.add(route + ": " + leftovers);
        capture(activity.getWindow(), route);
        android.util.Log.i("MyScoreEnglish", "Checked " + route);
    }

    private void inspect(View view, String route, List<String> leftovers) {
        if ("detail-data-table".equals(view.getTag())) {
            HorizontalScrollView metrics = view.findViewWithTag("detail-metrics-scroll");
            ViewGroup numericRows = (ViewGroup) metrics.getChildAt(0);
            ViewGroup identityRows = (ViewGroup) ((ViewGroup) view).getChildAt(0);
            for (int index = 2; index < numericRows.getChildCount(); index += 2) {
                View numbers = numericRows.getChildAt(index);
                View identity = identityRows.getChildAt(index);
                check(numbers.getBackground() == null, route + " uniform numeric row");
                check(!(identity.getBackground() instanceof android.graphics.drawable.ColorDrawable), route + " uniform identity row");
                check(numbers.getTop() == identity.getTop() && numbers.getHeight() == identity.getHeight(), route + " aligns both halves of a row");
            }
        }
        if (!view.isShown() || !view.getGlobalVisibleRect(new Rect())) return;
        if (containsHan(view.getContentDescription())) leftovers.add("accessibility: " + view.getContentDescription());
        if (view instanceof TextView text && text.getLayout() != null && text.length() > 0) {
            if (containsHan(text.getText())) leftovers.add(text.getText().toString());
            if (text.isClickable()) {
                for (int line = 0; line < text.getLineCount(); line++) {
                    check(text.getLayout().getEllipsisCount(line) == 0, route + " clips action " + text.getText());
                }
            }
        }
        if (view instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) inspect(group.getChildAt(index), route, leftovers);
    }

    private static boolean containsHan(CharSequence text) {
        return text != null && text.toString().codePoints().anyMatch(code -> Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN);
    }

    private boolean canClick(Activity activity, String label) {
        boolean[] result = new boolean[1];
        runOnMainSync(() -> result[0] = find(activity.getWindow().getDecorView(), label, false) != null);
        return result[0];
    }

    private void waitFor(Activity activity, String label, long timeout) {
        long until = SystemClock.uptimeMillis() + timeout;
        while (SystemClock.uptimeMillis() < until && !canClick(activity, label)) SystemClock.sleep(100);
        if (canClick(activity, label)) {
            checks++;
            return;
        }
        runOnMainSync(() -> {
            List<String> labels = new ArrayList<>();
            collectLabels(activity.getWindow().getDecorView(), labels);
            throw new AssertionError("Missing " + label + " on " + activity.getClass().getSimpleName()
                + " (finishing=" + activity.isFinishing() + "): " + labels);
        });
    }

    private static void collectLabels(View view, List<String> labels) {
        if (labels.size() >= 30 || view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView text && text.length() > 0) labels.add(text.getText().toString());
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) collectLabels(group.getChildAt(i), labels);
    }

    private void click(Activity activity, String label, boolean prefix) {
        runOnMainSync(() -> {
            View match = find(activity.getWindow().getDecorView(), label, prefix);
            while (match != null && !match.isClickable() && match.getParent() instanceof View parent) match = parent;
            check(match != null && match.performClick(), "clicked " + label);
        });
        waitForIdleSync();
    }

    private static View find(View view, String label, boolean prefix) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (matches(view.getContentDescription(), label, prefix) || view instanceof TextView text && matches(text.getText(), label, prefix)) return view;
        if (view instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) {
            View match = find(group.getChildAt(index), label, prefix);
            if (match != null) return match;
        }
        return null;
    }

    private static boolean matches(CharSequence value, String label, boolean prefix) {
        return value != null && (label.contentEquals(value) || prefix && value.toString().startsWith(label));
    }

    private static PullRefreshLayout findRefreshSurface(View view) {
        if (view instanceof PullRefreshLayout refresh) return refresh;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            PullRefreshLayout refresh = findRefreshSurface(group.getChildAt(i));
            if (refresh != null) return refresh;
        }
        return null;
    }

    private void capture(android.view.Window window, String name) throws IOException {
        Bitmap image = NativeCapture.take(this, window);
        check(image != null, "capture " + name);
        File folder = new File(getTargetContext().getExternalFilesDir(null), "english-review");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create " + folder);
        try (FileOutputStream out = new FileOutputStream(new File(folder, theme + "-" + name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally { image.recycle(); }
    }

    private void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }
}
