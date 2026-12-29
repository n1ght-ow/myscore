package cn.myscore.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.RemoteViews;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Compact 4x2 home screen widget showing up to 3 prioritized cached matches
 * (live -> saved/subscribed -> upcoming -> final). Zero third-party dependencies.
 */
public final class ScoreWidgetProvider extends AppWidgetProvider {
    static final String ACTION_REFRESH = "cn.myscore.app.widget.REFRESH";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "myscore-widget");
        t.setDaemon(true);
        return t;
    });

    private static final int[] ROW_IDS = { R.id.widget_row_1, R.id.widget_row_2, R.id.widget_row_3 };
    private static final int[] STATUS_IDS = { R.id.widget_row_1_status, R.id.widget_row_2_status, R.id.widget_row_3_status };
    private static final int[] TEAM_IDS = { R.id.widget_row_1_teams, R.id.widget_row_2_teams, R.id.widget_row_3_teams };
    private static final int[] SCORE_IDS = { R.id.widget_row_1_score, R.id.widget_row_2_score, R.id.widget_row_3_score };

    static void refreshAll(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(app, ScoreWidgetProvider.class));
            if (ids == null || ids.length == 0) return;
            WORKER.execute(() -> updateWidgets(app, mgr, ids));
        } catch (RuntimeException ignored) {}
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] appWidgetIds) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> updateWidgets(app, mgr, appWidgetIds));
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_REFRESH.equals(intent == null ? null : intent.getAction())) {
            refreshAll(context);
        }
    }

    private static void updateWidgets(Context app, AppWidgetManager mgr, int[] ids) {
        LocalDate today = Match.today(System.currentTimeMillis());
        Repository repo = new Repository(app);
        Repository.Snapshot snap = repo.cached(today, today, "全部");
        Set<String> saved = CloudPushSync.subscribedIds(app);
        List<Match> ranked = new ArrayList<>(snap.matches());
        ranked.sort(Comparator
            .comparingInt((Match m) -> priority(m, saved))
            .thenComparingLong(m -> m.start == 0 ? Long.MAX_VALUE : m.start));
        int count = Math.min(3, ranked.size());

        long latest = 0L;
        for (Repository.Batch b : snap.batches) latest = Math.max(latest, b.fetched);
        String updated = latest > 0L ? Formats.instant(latest, "HH:mm", "") : "";

        Intent openApp = new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openAppPi = PendingIntent.getActivity(app, 0, openApp, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent refreshIntent = new Intent(app, ScoreWidgetProvider.class).setAction(ACTION_REFRESH);
        PendingIntent refreshPi = PendingIntent.getBroadcast(app, 1, refreshIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        for (int widgetId : ids) {
            RemoteViews views = new RemoteViews(app.getPackageName(), R.layout.score_widget);
            views.setTextViewText(R.id.widget_updated, updated);
            views.setOnClickPendingIntent(R.id.widget_root, openAppPi);
            views.setOnClickPendingIntent(R.id.widget_refresh, refreshPi);
            views.setViewVisibility(R.id.widget_empty, count == 0 ? View.VISIBLE : View.GONE);

            for (int i = 0; i < 3; i++) {
                if (i >= count) {
                    views.setViewVisibility(ROW_IDS[i], View.GONE);
                    continue;
                }
                Match m = ranked.get(i);
                views.setViewVisibility(ROW_IDS[i], View.VISIBLE);
                String statusText = m.live()
                    ? (m.status.isBlank() ? "LIVE" : EnglishDisplay.text(m.status).toString())
                    : m.scheduled()
                    ? (m.timeConfirmed ? m.time() : "TBD")
                    : EnglishDisplay.text(Rules.stateLabel(m.state)).toString();
                views.setTextViewText(STATUS_IDS[i], statusText);
                views.setTextColor(STATUS_IDS[i], m.live() ? 0xFFFF453A : saved.contains(m.id) ? 0xFF60A5FA : 0xA8EBF2FF);

                String teams = "F1".equals(m.group)
                    ? EnglishDisplay.text(m.displayTitle()).toString()
                    : EnglishDisplay.text(m.home + " vs " + m.away).toString();
                views.setTextViewText(TEAM_IDS[i], teams);

                String score = m.hasScore() ? m.displayScore(true) + "–" + m.displayScore(false) : "—";
                views.setTextViewText(SCORE_IDS[i], score);
                views.setTextColor(SCORE_IDS[i], m.live() ? 0xFFFF453A : m.finalised() ? 0xFF30D158 : 0xFFFFFFFF);

                Intent detail = new Intent(app, DetailActivity.class)
                    .putExtra("match", m.json().toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                PendingIntent detailPi = PendingIntent.getActivity(app, 100 + widgetId * 10 + i, detail, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                views.setOnClickPendingIntent(ROW_IDS[i], detailPi);
            }
            mgr.updateAppWidget(widgetId, views);
        }
    }

    private static int priority(Match m, Set<String> saved) {
        if (m.live()) return 0;
        if (saved.contains(m.id) && m.scheduled()) return 1;
        if (m.scheduled()) return 2;
        if (m.finalised()) return 3;
        return 4;
    }
}
