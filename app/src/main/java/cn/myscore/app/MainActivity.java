/** Scores and settings. */

package cn.myscore.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListAdapter;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import cn.myscore.app.BuildConfig;
import cn.myscore.app.CalendarJob;
import cn.myscore.app.CalendarSync;
import cn.myscore.app.Competition;
import cn.myscore.app.DetailActivity;
import cn.myscore.app.Logos;
import cn.myscore.app.Match;
import cn.myscore.app.R;
import cn.myscore.app.RefreshPolicy;
import cn.myscore.app.Repository;
import cn.myscore.app.Rules;
import cn.myscore.app.ScoreAdapter;
import cn.myscore.app.ScoreList;
import cn.myscore.app.ScoreRow;
import cn.myscore.app.Sheet;
import cn.myscore.app.Team;
import cn.myscore.app.TeamActivity;
import cn.myscore.app.Ui;
import cn.myscore.app.UpdateActivity;
import org.json.JSONObject;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity
extends Activity
implements ScoreAdapter.Host {
    private Ui ui;
    private SharedPreferences prefs;
    private Repository repository;
    private Repository prefetchRepository;
    private Repository.Snapshot snapshot = new Repository.Snapshot();
    private Repository.Snapshot allSnapshot;
    private LocalDate allSnapshotDay;
    // A day the user already opened is answered from memory, even after switching away.
    private final LinkedHashMap<String,Repository.Snapshot> daySnapshots = new LinkedHashMap<String,Repository.Snapshot>(8,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Repository.Snapshot> eldest) {return size() > 8;}
    };
    private final Map<String,Long> prefetchedAt = new HashMap<String,Long>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int pendingScorePosition = -1;
    private int pendingScoreTop;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final ExecutorService cacheWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService prefetchWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService calendarWorker = Executors.newSingleThreadExecutor();
    private LinearLayout root;
    private LinearLayout body;
    private LiquidGlass.LensBar nav;
    private PullRefreshLayout pullRefresh;
    private LinearLayout scoreContext;
    private View cs2EventsAction;
    private CompetitionCapsule scoreFilters;
    private LinearLayout dateSelectorView;
    private LiquidGlass.LensBar dateLensBar;
    private List<LocalDate> dateRailDates = List.of();
    private TextView feedStatus;
    private TextView feedSavedChip;
    private LinearLayout feedLiveChip;
    private TextView feedLiveCount;
    private FrameLayout groupToggle;
    private Ui.Icon groupToggleIcon;
    private LocalDate headerDay;
    private FrameLayout stage;
    private PageCrossfade pages;
    private FrameLayout dockFilters;
    private int dockBottom;
    private static final int STANDINGS_TAB = 2;
    private int standingsBackTab;
    private Runnable unregisterStandingsBack;
    private Bundle savedStandings;
    private StandingsPage standings;
    private String standingsSourceGroup;
    private ScrollView scroll;
    private ScoreList scoreList;
    private ScoreAdapter scoreAdapter;
    private int tab = 0;
    private int dayOffset = 0;
    private String group = "全部";
    private String lens = ScoreFeedOrganizer.LENS_ALL;
    private String groupMode = ScoreFeedOrganizer.GROUP_COMPETITION;
    private List<String> competitionOrder = CompetitionOrder.DEFAULT_ORDER;
    private boolean active = false;
    private boolean busy = false;
    private boolean calendarBusy = false;
    private boolean calendarQuerying = false;
    private boolean pending = false;
    private boolean cacheReady = false;
    private boolean pendingForce;
    private boolean selectionLoading;
    private long selectionVersion;
    private long scoreVersion;
    private Future<?> scoreRequest;
    private Future<?> selectionCacheRequest;
    private LocalDate loadedDay;
    private CalendarSync calendarSync;
    private final Set<String> subscribed = new HashSet<String>();
    private final Runnable calendarChanged = () -> {
        if (this.isDestroyed() || this.isFinishing()) return;
        this.refreshSubscribed();
        this.renderedSettings = "";
        if (this.active || this.getWindow().getDecorView().getWindowVisibility() == View.VISIBLE) {
            this.render(true);
        }
        if (this.active && this.hasWindowFocus() && !this.subscribed.isEmpty()) {
            ResultNotify.requestIfNeeded(this);
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener calendarListener = (preferences, key) -> {
        if (key == null || key.startsWith("match:")) {
            this.handler.removeCallbacks(this.calendarChanged);
            this.handler.postDelayed(this.calendarChanged, 32L);
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener cloudListener = (preferences, key) -> {
        this.handler.post(() -> {
            if (this.active && this.tab == 1 && !this.isDestroyed()) {
                this.renderedSettings = "";
                this.render(true);
            }
        });
    };
    private Match pendingSubscription;
    private boolean pendingChooseCalendar;
    private long lastScoreScroll;
    private String renderedScores = "";
    private String renderedSettings = "";
    private final Runnable tick = () -> this.load(false);
    private final Runnable settleLoad = () -> {
        if (this.active && !this.isDestroyed()) {
            this.load(false);
        }
    };
    private Runnable prefetchTask;
    private String prefetchTaskKey;
    private Future<?> prefetchRequest;
    private boolean partialRenderQueued;
    private final Runnable renderPartial = () -> {
        this.partialRenderQueued = false;
        this.renderSoon.run();
    };
    private final Runnable renderSoon = () -> {
        if (this.active && !this.isDestroyed()) {
            this.render(true);
        }
    };
    private WatchRepository watches;
    private WatchLauncher watchLauncher;
    private AutoCloseable networkWatch = () -> {};

    public void onCreate(Bundle state) {
        this.prefs = this.getSharedPreferences("settings", 0);
        boolean dark = Ui.isDark((Context)this);
        this.setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(state);
        this.ui = new Ui((Context)this, dark);
        this.repository = new Repository((Context)this);
        // Prefetch owns a separate failure map so a quiet background miss never shows up as a
        // source error on the day the user later opens.
        this.prefetchRepository = new Repository((Context)this);
        this.calendarSync = new CalendarSync((Context)this);
        this.getSharedPreferences("calendar-links", 0).registerOnSharedPreferenceChangeListener(this.calendarListener);
        this.getSharedPreferences(CalendarCloudSync.STORE, 0).registerOnSharedPreferenceChangeListener(this.cloudListener);
        this.getSharedPreferences(CloudPushSync.STORE, 0).registerOnSharedPreferenceChangeListener(this.cloudListener);
        this.watches = WatchRepository.get(this);
        this.watchLauncher = new WatchLauncher(this, this.watches);
        this.groupMode = this.prefs.getString("feed_group_mode", ScoreFeedOrganizer.GROUP_COMPETITION);
        this.competitionOrder = CompetitionOrder.load(this.prefs);
        if (state != null) {
            this.tab = state.getInt("tab");
            if (state.getInt("navigation_schema", 0) < 2) {
                if (this.tab == 2) {
                    this.tab = 1;
                } else if (this.tab == 1) {
                    this.tab = 0;
                }
            }
            this.dayOffset = state.getInt("offset");
            this.group = state.getString("group", "全部");
            if (!CompetitionCapsule.isScoreFilter(this.group) || "足球".equals(this.group)) this.group = "全部";
            this.lens = state.getString("lens", ScoreFeedOrganizer.LENS_ALL);
            this.savedStandings = state.getBundle("standings");
            this.standingsSourceGroup = state.getString("standings_source_group");
            this.standingsBackTab = state.getInt("standings_back_tab");
            this.pendingScorePosition = state.getInt("score_position", -1);
            if (state.containsKey("score_top")) {
                this.pendingScoreTop = state.getInt("score_top");
            } else if (this.pendingScorePosition > 0) {
                // Older bundles stored the adapter position before the date controls became a list header.
                this.pendingScorePosition++;
            }
            String pending = state.getString("pending_subscription", "");
            if (!pending.isEmpty()) {
                try {
                    this.pendingSubscription = Match.fromJson(new JSONObject(pending));
                    if (Competition.find(this.pendingSubscription.league) == null) this.pendingSubscription = null;
                } catch (Exception ignored) {
                    this.pendingSubscription = null;
                }
            }
        } else {
            int requestedTab = this.getIntent().getIntExtra("tab", -1);
            if (requestedTab == 0 || requestedTab == 1) {
                this.tab = requestedTab;
            }
        }
        this.ui.applyScheduleWindow(this);
        this.root = this.ui.column();
        this.setContentView((View)this.root);
        this.root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(b.left, b.top, b.right, b.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        this.root.requestApplyInsets();
        this.loadedDay = Match.today(System.currentTimeMillis());
        this.refreshSubscribed();
        this.busy = true;
        this.render(false);
        LocalDate initialDay = this.from();
        String initialTag = this.queryTag();
        this.cacheWorker.submit(() -> {
            Repository.Snapshot cached = this.repository.cached(initialDay, initialDay, "全部");
            this.handler.post(() -> {
                if (this.isDestroyed()) {
                    return;
                }
                this.cacheReady = true;
                if (initialTag.equals(this.queryTag())) {
                    this.busy = false;
                    this.rememberAll("全部", initialDay, cached);
                    this.snapshot = subset(cached, this.group);
                    if (this.tab != 0 || !this.snapshot.matches().isEmpty()) this.render(true);
                }
                this.load(false);
            });
        });
        this.calendarWorker.submit(() -> {
            if (CalendarSync.permitted((Context)this)) {
                this.ensureCalendar(false);
                this.handler.post(() -> {
                    if (!this.active || this.tab != 1 || this.isDestroyed()) {
                        return;
                    }
                    this.renderedSettings = "";
                    this.render(true);
                });
            }
            CalendarJob.schedule((Context)this);
        });
    }

    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putInt("navigation_schema", 2);
        b.putInt("tab", this.tab);
        b.putInt("offset", this.dayOffset);
        b.putString("group", this.group);
        b.putString("lens", this.lens);
        if (this.standings != null) {
            this.savedStandings = new Bundle();
            this.standings.saveState(this.savedStandings);
        }
        b.putBundle("standings", this.savedStandings);
        b.putString("standings_source_group", this.standingsSourceGroup);
        b.putInt("standings_back_tab", this.standingsBackTab);
        View firstScoreRow = this.scoreList == null ? null : this.scoreList.getChildAt(0);
        boolean saveVisibleScore = firstScoreRow != null && this.pendingScorePosition < 0;
        b.putInt("score_position", saveVisibleScore ? this.scoreList.getFirstVisiblePosition() : this.pendingScorePosition);
        b.putInt("score_top", saveVisibleScore ? firstScoreRow.getTop() : this.pendingScoreTop);
        if (this.pendingSubscription != null) {
            b.putString("pending_subscription", this.pendingSubscription.json().toString());
        }
    }

    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            Ui.highRefresh(this.getWindow());
            this.requestStartupPermissionsIfNeeded();
        }
    }

    private void requestStartupPermissionsIfNeeded() {
        if (!this.active || this.isFinishing() || this.isDestroyed() || !this.hasWindowFocus()) {
            return;
        }
        if (android.app.ActivityManager.isUserAMonkey() || "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)) {
            return;
        }
        ResultNotify.ensureChannel(this);
        boolean needCalendar = !CalendarSync.permitted((Context)this) && !this.prefs.getBoolean("asked_calendar_startup", false);
        SharedPreferences notifyPrefs = this.getSharedPreferences("result-notifications", 0);
        boolean needNotify = Build.VERSION.SDK_INT >= 33
            && this.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            && !notifyPrefs.getBoolean("asked_permission", false)
            && (needCalendar || !this.subscribed.isEmpty());
        if (!needCalendar && !needNotify) {
            return;
        }
        ArrayList<String> perms = new ArrayList<String>(3);
        if (needCalendar) {
            this.prefs.edit().putBoolean("asked_calendar_startup", true).apply();
            perms.add("android.permission.READ_CALENDAR");
            perms.add("android.permission.WRITE_CALENDAR");
        }
        if (needNotify) {
            notifyPrefs.edit().putBoolean("asked_permission", true).apply();
            perms.add("android.permission.POST_NOTIFICATIONS");
        }
        this.requestPermissions(perms.toArray(new String[0]), 44);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        this.setIntent(intent);
        int requestedTab = intent == null ? -1 : intent.getIntExtra("tab", -1);
        if (requestedTab == 0 || requestedTab == 1) {
            this.select(requestedTab, this.group, this.dayOffset);
        }
    }

    public void onResume() {
        super.onResume();
        this.active = true;
        this.applyCompetitionOrder(CompetitionOrder.load(this.prefs));
        if (this.nav != null) {
            this.nav.setSelectedIndex(this.navigationIndex(), false);
        }
        this.closeNetworkWatch();
        this.networkWatch = Http.onNetworkChanged(() -> this.handler.post(() -> {
            if (!this.active || this.isDestroyed()) {
                return;
            }
            this.renderedSettings = "";
            if (this.tab == 1) {
                this.render(true);
            }
            if (this.snapshot.failed()) {
                this.load(true);
            }
        }));
        CalendarUpdates.startIfNeeded(this);
        this.refreshSubscribed();
        if (this.cacheReady) {
            this.render(true);
            this.load(false);
        }
        if (this.calendarSync.hasSubscriptions() && (this.tab == 1 || System.currentTimeMillis() - this.prefs.getLong("calendar_checked", 0L) > 3600000L)) {
            this.syncSubscriptions(false);
        }
    }

    public void onPause() {
        this.active = false;
        this.closeNetworkWatch();
        this.handler.removeCallbacks(this.tick);
        this.handler.removeCallbacks(this.renderSoon);
        this.cancelPartialRender();
        this.handler.removeCallbacks(this.settleLoad);
        this.cancelPrefetch();
        super.onPause();
    }

    private void closeNetworkWatch() {
        try {
            this.networkWatch.close();
        } catch (Exception ignored) {}
        this.networkWatch = () -> {};
    }

    public void onDestroy() {
        this.active = false;
        if (this.standings != null) this.standings.close();
        if (this.unregisterStandingsBack != null) this.unregisterStandingsBack.run();
        this.getSharedPreferences("calendar-links", 0).unregisterOnSharedPreferenceChangeListener(this.calendarListener);
        this.getSharedPreferences(CalendarCloudSync.STORE, 0).unregisterOnSharedPreferenceChangeListener(this.cloudListener);
        this.getSharedPreferences(CloudPushSync.STORE, 0).unregisterOnSharedPreferenceChangeListener(this.cloudListener);
        Sheet.dismissAll(this);
        this.handler.removeCallbacksAndMessages(null);
        this.executor.shutdownNow();
        this.cacheWorker.shutdownNow();
        this.prefetchWorker.shutdownNow();
        this.calendarWorker.shutdownNow();
        super.onDestroy();
    }

    private LocalDate from() {
        return Match.today(System.currentTimeMillis()).plusDays(this.dayOffset);
    }

    private LocalDate to() {
        return this.from();
    }

    private String queryTag() {
        return this.selectionVersion + ":" + this.tab + ":" + this.from() + ":" + this.to() + ":" + this.group;
    }

    private void load(boolean force) {
        if (this.tab == STANDINGS_TAB) return;
        // Settings uses the source loader on a manual pull, without starting its own polling cycle.
        boolean settingsRefresh = this.tab == 1;
        if (!this.active || (settingsRefresh && (this.pullRefresh == null || !this.pullRefresh.isRefreshing()))) {
            return;
        }
        this.handler.removeCallbacks(this.settleLoad);
        if (force) {
            Logos.retryFailures();
            this.renderedScores = "";
        }
        this.handler.removeCallbacks(this.tick);
        if (!settingsRefresh && !this.loadedDay.equals(Match.today(System.currentTimeMillis()))) {
            this.loadedDay = Match.today(System.currentTimeMillis());
            this.select(this.tab, this.group, this.dayOffset, true);
            return;
        }
        if (this.busy || this.selectionLoading) {
            this.pending = true;
            this.pendingForce |= force;
            return;
        }
        boolean forced = force || this.pendingForce;
        this.pendingForce = false;
        this.busy = true;
        this.pending = false;
        long version = this.scoreVersion;
        LocalDate f = this.from();
        LocalDate t = this.to();
        long started = System.currentTimeMillis();
        java.util.concurrent.atomic.AtomicBoolean firstBatch = new java.util.concurrent.atomic.AtomicBoolean(true);
        this.scoreRequest = this.executor.submit(() -> {
            Repository.Snapshot result;
            try {
                result = this.repository.fetch(f, t, "全部", forced, batch -> this.handler.post(() -> {
                    if (this.isDestroyed() || version != this.scoreVersion) {
                        return;
                    }
                    if (BuildConfig.DEBUG && firstBatch.compareAndSet(true, false)) {
                        Log.i("MyScorePerf", "first source batch in " + (System.currentTimeMillis() - started) + "ms");
                    }
                    Repository.Snapshot all = this.snapshotFor(f, "全部");
                    all = all == null ? new Repository.Snapshot() : subset(all, "全部");
                    all.merge(batch);
                    this.rememberAll("全部", f, all);
                    this.snapshot = settingsRefresh ? all : subset(all, this.group);
                    if (!this.partialRenderQueued) {
                        this.partialRenderQueued = true;
                        this.handler.postDelayed(this.renderPartial, 32L);
                    }
                }));
            }
            catch (RuntimeException e) {
                Log.w((String)"MyScore", (String)"Score refresh interrupted", (Throwable)e);
                result = this.repository.cached(f, t, "全部");
                for (Repository.Batch batch2 : result.batches) {
                    if (!batch2.error.isEmpty()) continue;
                    batch2.error = "Refresh was interrupted; the last data was kept";
                }
            }
            Repository.Snapshot next = result;
            this.handler.post(() -> {
                if (this.isDestroyed() || version != this.scoreVersion) {
                    return;
                }
                this.busy = false;
                Log.i((String)"MyScorePerf", (String)("all sources in " + (System.currentTimeMillis() - started) + "ms"));
                this.handler.removeCallbacks(this.renderSoon);
                this.cancelPartialRender();
                this.rememberAll("全部", f, next);
                this.snapshot = settingsRefresh ? next : subset(next, this.group);
                if (this.pullRefresh != null && (settingsRefresh || !this.pendingForce)) {
                    this.pullRefresh.finishRefresh();
                }
                if (this.active) {
                    this.render(true);
                }
                if (this.active && !settingsRefresh) {
                    if (this.pending) {
                        this.load(false);
                        return;
                    }
                    long now = System.currentTimeMillis();
                    long delay = RefreshPolicy.pollDelay(next.batches, f, Match.today(now), now);
                    long midnight = RefreshPolicy.untilNextDay(now);
                    this.handler.postDelayed(this.tick, delay > 0L ? Math.min(delay, midnight) : midnight);
                    this.schedulePrefetch(f, this.group);
                }
            });
        });
    }

    private void cancelPartialRender() {
        this.partialRenderQueued = false;
        this.handler.removeCallbacks(this.renderPartial);
    }

    private void select(int nextTab, String nextGroup, int offset) {
        this.select(nextTab, nextGroup, offset, false);
    }

    private void select(int nextTab, String nextGroup, int offset, boolean force) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (!force && this.tab == nextTab && this.group.equals(nextGroup) && this.dayOffset == offset) {
            return;
        }
        this.handler.removeCallbacks(this.tick);
        this.handler.removeCallbacks(this.renderSoon);
        this.cancelPartialRender();
        this.handler.removeCallbacks(this.settleLoad);
        this.cancelPrefetch();
        boolean keepScoreRequest = !force && nextTab == 0 && this.tab == 0 && offset == this.dayOffset && this.busy && this.scoreRequest != null;
        ++this.selectionVersion;
        if (!keepScoreRequest) ++this.scoreVersion;
        if (!keepScoreRequest && this.scoreRequest != null) {
            this.scoreRequest.cancel(true);
        }
        if (!keepScoreRequest && this.pullRefresh != null) this.pullRefresh.finishRefresh();
        this.busy = keepScoreRequest;
        this.pending = false;
        if (!keepScoreRequest) this.pendingForce = false;
        if (this.selectionCacheRequest != null) {
            this.selectionCacheRequest.cancel(true);
            this.selectionCacheRequest = null;
        }
        boolean inPlace = nextTab == 0 && this.tab == 0 && this.scoreList != null;
        if (inPlace) {
            this.scoreList.stopScrollForSelection();
            this.pendingScorePosition = -1;
        } else if (nextTab != 0 && this.scoreList != null && this.pendingScorePosition < 0) {
            View first = this.scoreList.getChildAt(0);
            if (first != null) {
                this.pendingScorePosition = this.scoreList.getFirstVisiblePosition();
                this.pendingScoreTop = first.getTop();
            }
        }
        if (nextTab == STANDINGS_TAB) this.standingsBackTab = this.tab;
        this.tab = nextTab;
        this.group = nextGroup;
        this.dayOffset = offset;
        this.lastScoreScroll = 0L;
        if (this.tab != 0) {
            this.selectionLoading = false;
            if (this.tab == 1) this.refreshSubscribed();
            this.render(false);
            if (this.tab == 1) this.syncSubscriptions(false);
            return;
        }
        this.selectionLoading = true;
        LocalDate day = this.from();
        String selectedGroup = this.group;
        String tag = this.queryTag();
        if (this.allSnapshotDay != null && !this.allSnapshotDay.equals(day)) {
            this.allSnapshot = null;
            this.allSnapshotDay = null;
        }
        Repository.Snapshot local = this.snapshotFor(day, selectedGroup);
        this.snapshot = local != null ? local : new Repository.Snapshot();
        this.renderedScores = "";
        if (inPlace) {
            this.rebuildHeader();
            this.updateScoreRows();
            this.scoreList.setSelection(0);
        } else {
            this.render(false);
        }
        this.selectionCacheRequest = this.cacheWorker.submit(() -> {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            Repository.Snapshot cached = this.repository.cached(day, day, "全部");
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            this.handler.post(() -> {
                if (this.isDestroyed() || !tag.equals(this.queryTag())) {
                    return;
                }
                this.selectionLoading = false;
                // Keep the in-memory day (and any batch that arrived while the disk read ran)
                // when it is at least as fresh as the same source on disk.
                Repository.Snapshot memory = this.snapshotFor(day, "全部");
                for (Repository.Batch batch : memory == null ? this.snapshot.batches : memory.batches) {
                    Repository.Batch disk = cached.batches.stream().filter(b -> b.competition.id.equals(batch.competition.id)).findFirst().orElse(null);
                    if (disk != null && disk.fetched > batch.fetched) continue;
                    cached.merge(batch);
                }
                this.rememberAll("全部", day, cached);
                this.snapshot = subset(cached, this.group);
                // Let a quick run of arrow taps settle first; only the final day pays for a
                // network round instead of every intermediate selection.
                if (!this.busy) this.scheduleLoad(150L);
                if (!tag.equals(this.queryTag())) {
                    return;
                }
                this.renderedScores = "";
                if (this.active) {
                    this.render(true);
                }
                if (BuildConfig.DEBUG) {
                    Log.i((String)"MyScorePerf", (String)("selection cache group=" + selectedGroup + " items=" + cached.matches().size()));
                }
            });
        });
    }

    private static Repository.Snapshot subset(Repository.Snapshot source, String group) {
        Repository.Snapshot result = new Repository.Snapshot();
        for (Repository.Batch batch : source.batches) {
            if (!Competition.matchesFilter(group, batch.competition.id, batch.competition.group)) continue;
            result.batches.add(batch);
        }
        return result;
    }

    private void rememberAll(String selectedGroup, LocalDate day, Repository.Snapshot value) {
        this.rememberDay(day, selectedGroup, value);
        if ("全部".equals(selectedGroup)) {
            this.allSnapshot = value;
            this.allSnapshotDay = day;
        } else if (this.allSnapshot != null && day.equals(this.allSnapshotDay)) {
            Repository.Snapshot merged = MainActivity.subset(this.allSnapshot, "全部");
            for (Repository.Batch batch : value.batches) {
                merged.merge(batch);
            }
            this.allSnapshot = merged;
            this.rememberDay(day, "全部", merged);
        }
    }

    private static String dayKey(LocalDate day, String group) {
        return day + "|" + group;
    }

    /** Bounded per-day memory: switching away and back must not re-read or re-request. */
    private void rememberDay(LocalDate day, String group, Repository.Snapshot value) {
        if (value == null) {
            return;
        }
        this.daySnapshots.put(MainActivity.dayKey(day, group), value);
    }

    private Repository.Snapshot snapshotFor(LocalDate day, String group) {
        Repository.Snapshot everything = this.daySnapshots.get(MainActivity.dayKey(day, "全部"));
        if (everything != null) {
            return MainActivity.subset(everything, group);
        }
        Repository.Snapshot exact = this.daySnapshots.get(MainActivity.dayKey(day, group));
        if (exact != null) return exact;
        if (this.allSnapshot != null && day.equals(this.allSnapshotDay)) {
            return "全部".equals(group) ? this.allSnapshot : MainActivity.subset(this.allSnapshot, group);
        }
        return null;
    }

    private void scheduleLoad(long delay) {
        this.handler.removeCallbacks(this.settleLoad);
        this.handler.postDelayed(this.settleLoad, delay);
    }

    /**
     * Warm the next day once the current one has settled. The user browses forward day by day,
     * so the first tap on tomorrow should paint from memory instead of waiting for nine sources.
     */
    private void schedulePrefetch(LocalDate day, String group) {
        if (!this.active || this.isDestroyed() || this.tab != 0) {
            return;
        }
        if (this.snapshot.failed() || this.busy || this.selectionLoading) {
            return;
        }
        LocalDate next = day.plusDays(1L);
        String key = MainActivity.dayKey(next, group);
        if (this.daySnapshots.containsKey(key)) {
            return;
        }
        Long at = this.prefetchedAt.get(key);
        if (at != null && System.currentTimeMillis() - at < 10L * 60_000L) {
            return;
        }
        // A live score tick must not keep deferring the same prefetch forever.
        if (this.prefetchTask != null && key.equals(this.prefetchTaskKey)) {
            return;
        }
        if (this.prefetchTask != null) {
            this.handler.removeCallbacks(this.prefetchTask);
        }
        this.prefetchTaskKey = key;
        this.prefetchTask = () -> this.prefetch(next, group);
        this.handler.postDelayed(this.prefetchTask, 1_200L);
    }

    private void prefetch(LocalDate day, String group) {
        this.prefetchTask = null;
        this.prefetchTaskKey = null;
        if (!this.active || this.isDestroyed() || this.tab != 0) {
            return;
        }
        if (!group.equals(this.group) || !day.equals(this.from().plusDays(1L))) {
            return;
        }
        String key = MainActivity.dayKey(day, group);
        if (this.daySnapshots.containsKey(key)) {
            return;
        }
        this.prefetchedAt.put(key, System.currentTimeMillis());
        Repository source = this.prefetchRepository == null ? this.repository : this.prefetchRepository;
        this.prefetchRequest = this.prefetchWorker.submit(() -> {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            Repository.Snapshot result = source.fetch(day, day, group, false);
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            this.handler.post(() -> {
                if (this.isDestroyed()) {
                    return;
                }
                // A failed quiet read never becomes the day's memory cache; opening it retries.
                if (!result.failed() && !this.daySnapshots.containsKey(key)) {
                    this.rememberDay(day, group, result);
                }
                if (!result.failed()) {
                    this.warmCrests(result.matches());
                }
                if (BuildConfig.DEBUG) {
                    Log.i("MyScorePerf", "prefetch " + key + " items=" + result.matches().size() + " failed=" + result.failed());
                }
            });
        });
    }

    private void cancelPrefetch() {
        if (this.prefetchTask != null) {
            this.handler.removeCallbacks(this.prefetchTask);
            this.prefetchTask = null;
        }
        this.prefetchTaskKey = null;
        if (this.prefetchRequest != null) {
            this.prefetchRequest.cancel(true);
            this.prefetchRequest = null;
        }
    }

    /** Warm list-size crests for a prefetched day so its first paint already has them. */
    private void warmCrests(List<Match> matches) {
        if (matches == null || matches.isEmpty()) {
            return;
        }
        LinkedHashSet<String> urls = new LinkedHashSet<String>();
        int limit = Math.min(matches.size(), 16);
        for (int i = 0; i < limit; i++) {
            Match match = matches.get(i);
            if (match.homeLogo != null && !match.homeLogo.isBlank()) {
                urls.add(match.homeLogo);
            }
            if (match.awayLogo != null && !match.awayLogo.isBlank()) {
                urls.add(match.awayLogo);
            }
        }
        Logos.warm(this.ui, urls, 28);
    }

    private void rebuildHeader() {
        if (this.scoreContext == null || this.isFinishing() || this.isDestroyed()) {
            return;
        }
        this.updateCs2EventsAction();
        this.refreshFilterChips();
        if (!this.from().equals(this.headerDay) && this.dateSelectorView != null) {
            int inRail = this.dateLensBar != null && this.dateRailDates != null
                ? this.dateRailDates.indexOf(this.from()) : -1;
            if (inRail >= 0) {
                this.headerDay = this.from();
                this.dateLensBar.setSelectedIndex(inRail, true);
            } else {
                int index = this.scoreContext.indexOfChild(this.dateSelectorView);
                if (index >= 0) {
                    this.scoreContext.removeView(this.dateSelectorView);
                    this.dateSelectorView = this.dateSelector();
                    this.scoreContext.addView(this.dateSelectorView, index);
                }
            }
        }
    }

    private void refreshFilterChips() {
        if (this.scoreFilters != null) this.scoreFilters.select(this.group, true);
    }

    private void render(boolean preserve) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (preserve && this.tab == STANDINGS_TAB) return;
        if (preserve && this.tab == 0 && this.scoreList != null) {
            if (this.scoreList.isInteracting() || (this.dateLensBar != null && this.dateLensBar.isSettlingDateSelection())
                || SystemClock.uptimeMillis() - this.lastScoreScroll < 250L) {
                this.handler.removeCallbacks(this.renderSoon);
                this.handler.postDelayed(this.renderSoon, 250L);
                return;
            }
            this.updateScoreRows();
            return;
        }
        if (preserve && this.tab == 1 && this.body != null) {
            String key = this.settingsKey();
            if (key.equals(this.renderedSettings)) {
                return;
            }
            this.renderedSettings = key;
            this.body.removeAllViews();
            this.settings();
            return;
        }
        this.buildScreen();
    }

    private void buildScreen() {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        boolean scores = this.tab == 0;
        if (this.stage == null) {
            this.stage = new FrameLayout(this);
            this.stage.setClipChildren(false);
            this.stage.setClipToPadding(false);
            this.root.addView(this.stage, new LinearLayout.LayoutParams(-1, 0, 1f));
            this.pages = new PageCrossfade(this);
            this.stage.addView(this.pages, new FrameLayout.LayoutParams(-1, -1));
        }
        this.pullRefresh = null;
        this.scoreList = null;
        this.scoreAdapter = null;
        this.body = null;
        this.scroll = null;
        this.scoreContext = null;
        this.cs2EventsAction = null;
        this.feedStatus = null;
        this.feedLiveChip = null;
        this.feedLiveCount = null;
        this.feedSavedChip = null;
        this.groupToggle = null;
        this.groupToggleIcon = null;
        this.dateSelectorView = null;
        this.dateLensBar = null;
        this.dateRailDates = List.of();
        this.headerDay = null;
        if (this.tab == STANDINGS_TAB) {
            String sport = CompetitionCapsule.standingsFor(this.group, this.competitionOrder);
            if (this.standings == null) {
                this.standings = new StandingsPage(this, this.ui, sport, this.savedStandings);
                this.savedStandings = null;
            } else if (!this.group.equals(this.standingsSourceGroup)) {
                this.standings.selectSport(sport, true);
            }
            this.standingsSourceGroup = this.group;
            this.standings.refreshIfStale();
            this.pages.show(this.standings.view());
            this.navigation(this.standings.scrollView(), this.standings.filters());
            return;
        }
        if (scores) {
            this.scoreList = new ScoreList((Context)this);
            this.scoreList.setClipToPadding(false);
            this.scoreList.setPadding(this.ui.dp(16), 0, this.ui.dp(16), this.ui.dp(152));
            this.scoreList.setOnScrollPixels(delta -> this.lastScoreScroll = SystemClock.uptimeMillis());
            this.scoreContext = this.ui.column();
            this.dateSelectorView = this.dateSelector();
            this.scoreContext.addView(this.dateSelectorView);
            this.addFeedBar(this.scoreContext);
            this.cs2EventsAction = this.cs2EventsAction();
            this.cs2EventsAction.setPadding(0, 0, 0, this.ui.dp(6));
            this.scoreContext.addView(this.cs2EventsAction);
            this.updateCs2EventsAction();
            this.scoreList.addHeaderView(this.scoreContext, null, false);
            this.scoreAdapter = new ScoreAdapter(this.ui, this);
            this.scoreAdapter.attach(this.scoreList);
            this.scoreList.setAdapter((ListAdapter)this.scoreAdapter);
            this.pageRefresh(this.scoreList, "Refresh matches");
            this.renderedScores = "";
            this.updateScoreRows();
        } else {
            this.scroll = new ScrollView((Context)this);
            this.scroll.setFillViewport(true);
            this.scroll.setClipToPadding(false);
            this.scroll.setVerticalScrollBarEnabled(false);
            this.body = this.ui.column();
            this.body.setPadding(this.ui.dp(16), this.ui.dp(8), this.ui.dp(16), this.ui.dp(96));
            this.scroll.addView((View)this.body);
            this.pageRefresh(this.scroll, "Refresh settings");
            this.settings();
            this.renderedSettings = this.settingsKey();
        }
        FrameLayout page = new FrameLayout(this);
        page.setBackgroundColor(this.ui.scheduleBackground);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -1);
        int inset = this.ui.pageInset();
        params.setMargins(inset, 0, inset, 0);
        page.addView(this.pullRefresh, params);
        this.pages.show(page);
        this.navigation(scores ? this.scoreList : this.scroll, scores ? this.scoreFilters : null);
    }

    private void pageRefresh(View scrolling, String label) {
        this.pullRefresh = new PullRefreshLayout(this.ui, scrolling, label, () -> {
            if (this.tab == 1) {
                this.refreshSubscribed();
                this.render(true);
            }
            this.load(true);
        });
    }

    private void applyPendingScorePosition(int count) {
        if (this.pendingScorePosition < 0 || this.scoreList == null || count <= 0) return;
        int position = Math.min(this.pendingScorePosition, this.scoreList.getCount() - 1);
        this.pendingScorePosition = -1;
        this.scoreList.setSelectionFromTop(position, this.pendingScoreTop);
    }
    private void updateScoreRows() {
        if (this.scoreList == null || this.scoreAdapter == null) {
            return;
        }
        List<Match> all = this.snapshot.matches();
        this.watches.prepare(all, this::onWatchChanged);
        this.refreshFeedBar(all);
        String signature = this.scoreSignature(all);
        if (signature.equals(this.renderedScores)) {
            return;
        }
        this.renderedScores = signature;
        long started = SystemClock.uptimeMillis();
        List<ScoreRow> rows = this.buildScoreRows(all);
        boolean relaid = this.scoreAdapter.updateRows(rows);
        if (relaid) {
            this.scoreList.resetScrollTracking();
        }
        this.applyPendingScorePosition(all.size());
        if (BuildConfig.DEBUG) {
            Log.i((String)"MyScorePerf", (String)("score rows rebound=" + rows.size() + " matches=" + all.size() + " relaid=" + relaid + " in " + (SystemClock.uptimeMillis() - started) + "ms"));
        }
    }

    private void onWatchChanged() {
        if (!this.active || this.isFinishing() || this.isDestroyed()) {
            return;
        }
        this.renderedScores = "";
        if (this.tab == 0) this.render(true);
    }

    private String scoreSignature(List<Match> all) {
        long now = System.currentTimeMillis();
        StringBuilder key = new StringBuilder(256);
        key.append(this.group).append('|').append(this.lens).append('|').append(this.groupMode).append('|').append(this.tab).append('|').append((this.busy || this.selectionLoading) && all.isEmpty()).append('|').append(this.snapshot.failed());
        for (Repository.Batch batch : this.snapshot.batches) {
            key.append('|').append(batch.competition.id).append(':').append(batch.error);
        }
        for (Match m : all) {
            key.append('|').append(m.id).append(',').append(m.league).append(',').append(m.group).append(',').append(m.home).append(',').append(m.away).append(',').append(m.homeRecord).append(',').append(m.awayRecord).append(',').append(m.displayScore(true)).append(',').append(m.displayScore(false)).append(',').append(m.state).append(',').append(m.status).append(',').append(m.start).append(',').append(m.timeConfirmed).append(',').append(m.title).append(',').append(m.homeId).append(',').append(m.awayId).append(',').append(m.homeLogo).append(',').append(m.awayLogo).append(',').append(this.subscribed.contains(m.id)).append(',').append(m.live() && now - m.updated > 120000L).append(',').append(m.source).append(',').append(m.updated / 60000L);
            WatchLinks.Link watch = this.watches.link(m);
            key.append(',').append(watch == null ? "" : watch.url).append(',').append(watch == null ? "" : watch.title);
            for (String result : m.results) {
                key.append(',').append(result);
            }
        }
        return key.toString();
    }

    private List<ScoreRow> buildScoreRows(List<Match> all) {
        ArrayList<ScoreRow> rows = new ArrayList<ScoreRow>();
        List<Match> visible = ScoreFeedOrganizer.filter(all, this.group, this.lens, this.subscribed);
        if (visible.isEmpty()) {
            if (all.isEmpty() && (this.busy || this.selectionLoading)) {
                rows.add(ScoreRow.loading("Syncing live fixtures…"));
                return rows;
            }
            if (this.snapshot.failed()) {
                int failures = 0;
                for (Repository.Batch batch : this.snapshot.batches) {
                    if (!batch.error.isEmpty()) ++failures;
                }
                rows.add(ScoreRow.failure(failureSummary(failures)));
            }
            if (ScoreFeedOrganizer.LENS_LIVE.equals(this.lens)) {
                rows.add(ScoreRow.empty("No live matches right now", "Nothing is currently in play for this selection.", "Show all matches"));
                return rows;
            }
            if (ScoreFeedOrganizer.LENS_SAVED.equals(this.lens)) {
                rows.add(ScoreRow.empty("No saved matches on this day", "Tap Remind on any upcoming match card to track it here and in your calendar.", "Show all matches"));
                return rows;
            }
            rows.add(this.snapshot.failed()
                ? ScoreRow.empty("Schedule unavailable", "Couldn't connect, so matches can't be confirmed yet.", "Try again")
                : ScoreRow.empty(this.group.equals("全部") ? "No matches on this day" : "No " + Competition.filterLabel(this.group) + " matches on this day",
                    EnglishDisplay.text(Formats.MONTH_DAY_WEEK.format(this.from())) + " — no confirmed fixtures.\n" + (this.group.equals("全部") ? "Pick another day from the date strip above." : "Try another sport or date."),
                    this.group.equals("全部") ? "Choose date" : "All sports"));
            return rows;
        }
        if (this.snapshot.failed()) {
            int failures = 0;
            for (Repository.Batch batch : this.snapshot.batches) {
                if (!batch.error.isEmpty()) ++failures;
            }
            rows.add(ScoreRow.failure(failureSummary(failures)));
        }
        if (ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode)) {
            List<ScoreFeedOrganizer.CompetitionGroup> groups = ScoreFeedOrganizer.groupByCompetition(visible);
            for (ScoreFeedOrganizer.CompetitionGroup g : groups) {
                rows.add(ScoreRow.competitionSection(g));
                for (Match m : g.matches()) {
                    rows.add(ScoreRow.match(m, true));
                }
            }
        } else {
            String[] stages = new String[]{"live", "scheduled", "delayed", "unknown", "final", "cancelled"};
            for (String stage : stages) {
                ArrayList<Match> stageMatches = new ArrayList<Match>();
                for (Match m : visible) {
                    if (!m.state.equals(stage)) continue;
                    stageMatches.add(m);
                }
                if (stageMatches.isEmpty()) continue;
                int liveCount = "live".equals(stage) ? stageMatches.size() : 0;
                rows.add(ScoreRow.statusSection(EnglishDisplay.text(Rules.stateLabel(stage)), stageMatches.size(), liveCount));
                for (Match m : stageMatches) {
                    rows.add(ScoreRow.match(m, false));
                }
            }
        }
        return rows;
    }

    private String settingsKey() {
        StringBuilder key = new StringBuilder(128);
        key.append(CalendarSync.permitted((Context)this)).append('|');
        key.append(CalendarCloudSync.status(this)).append('|');
        key.append(CloudPushSync.status(this)).append('|');
        key.append(Http.epoch()).append('|');
        key.append(this.tab).append('|').append(this.calendarBusy).append('|').append(this.calendarName()).append('|').append(this.calendarSync.linkedEvents()).append('|').append(this.prefs.getLong("calendar_checked", 0L)).append('|').append(this.snapshot.failed()).append('|').append(CompetitionOrder.encode(this.competitionOrder));
        for (Repository.Batch batch : this.snapshot.batches) {
            key.append('|').append(batch.competition.id).append(':').append(batch.error);
        }
        return key.toString();
    }

    private void toggleGroupMode() {
        this.groupMode = ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode)
            ? ScoreFeedOrganizer.GROUP_STATUS : ScoreFeedOrganizer.GROUP_COMPETITION;
        this.prefs.edit().putString("feed_group_mode", this.groupMode).apply();
        this.bindGroupToggle();
        this.renderedScores = "";
        this.updateScoreRows();
        Toast.makeText(this, ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode)
            ? "Grouped by competition" : "Grouped by match status", Toast.LENGTH_SHORT).show();
    }

    private void bindGroupToggle() {
        boolean byLeague = ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode);
        this.groupToggleIcon.set(byLeague ? "layers" : "clock", this.ui.text);
        this.groupToggle.setContentDescription(byLeague ? "Grouped by competition · Tap to group by status" : "Grouped by status · Tap to group by competition");
        this.groupToggle.setTooltipText(byLeague ? "Grouped by competition" : "Grouped by status");
    }

    private void toggleLens(String target) {
        this.lens = target.equals(this.lens) ? ScoreFeedOrganizer.LENS_ALL : target;
        this.renderedScores = "";
        this.updateScoreRows();
    }

    private void addFeedBar(LinearLayout parent) {
        LinearLayout bar = this.ui.row();
        bar.setPadding(0, this.ui.dp(2), 0, this.ui.dp(8));
        this.feedStatus = this.ui.text("", 11, this.ui.scheduleMuted, false);
        bar.addView(this.feedStatus, new LinearLayout.LayoutParams(0, -2, 1f));

        this.groupToggle = new FrameLayout(this);
        this.groupToggleIcon = new Ui.Icon(this, "layers", this.ui.text);
        this.groupToggle.addView(this.groupToggleIcon, new FrameLayout.LayoutParams(this.ui.dp(18), this.ui.dp(18), Gravity.CENTER));
        this.ui.clickable(this.groupToggle, 0, Ui.PILL_RADIUS);
        this.groupToggle.setFocusable(true);
        this.groupToggle.setOnClickListener(v -> this.toggleGroupMode());
        this.bindGroupToggle();
        bar.addView(this.groupToggle, new LinearLayout.LayoutParams(this.ui.dp(48), this.ui.dp(48)));

        this.feedLiveChip = this.ui.row();
        this.feedLiveChip.setPadding(this.ui.dp(10), this.ui.dp(4), this.ui.dp(10), this.ui.dp(4));
        View dot = new View(this);
        dot.setBackground(this.ui.shape(this.ui.live, Ui.PILL_RADIUS));
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(this.ui.dp(6), this.ui.dp(6));
        dotParams.setMarginEnd(this.ui.dp(5));
        this.feedLiveChip.addView(dot, dotParams);
        this.feedLiveCount = Ui.singleLine(this.ui.text("", 11, this.ui.live, true));
        this.feedLiveChip.addView(this.feedLiveCount);
        this.feedLiveChip.setFocusable(true);
        this.feedLiveChip.setOnClickListener(v -> this.toggleLens(ScoreFeedOrganizer.LENS_LIVE));
        this.feedLiveChip.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveParams = new LinearLayout.LayoutParams(-2, -2);
        liveParams.setMarginStart(this.ui.dp(8));
        bar.addView(this.feedLiveChip, liveParams);

        this.feedSavedChip = Ui.singleLine(this.ui.text("", 11, this.ui.action, true));
        this.feedSavedChip.setPadding(this.ui.dp(10), this.ui.dp(4), this.ui.dp(10), this.ui.dp(4));
        this.feedSavedChip.setFocusable(true);
        this.feedSavedChip.setOnClickListener(v -> this.toggleLens(ScoreFeedOrganizer.LENS_SAVED));
        this.feedSavedChip.setVisibility(View.GONE);
        LinearLayout.LayoutParams savedParams = new LinearLayout.LayoutParams(-2, -2);
        savedParams.setMarginStart(this.ui.dp(8));
        bar.addView(this.feedSavedChip, savedParams);
        parent.addView(bar);
    }

    private void refreshFeedBar(List<Match> all) {
        if (this.feedStatus == null || this.tab != 0) return;
        ScoreFeedOrganizer.FeedSummary summary = ScoreFeedOrganizer.summarize(all, this.subscribed);

        if (summary.live() > 0) {
            boolean activeLive = ScoreFeedOrganizer.LENS_LIVE.equals(this.lens);
            String liveLabel = summary.live() + " LIVE";
            if (!liveLabel.contentEquals(this.feedLiveCount.getText())) this.feedLiveCount.setText(liveLabel);
            if (this.feedLiveChip.getVisibility() != View.VISIBLE || this.feedLiveChip.isSelected() != activeLive) {
                this.feedLiveChip.setSelected(activeLive);
                this.feedLiveCount.setTextColor(activeLive ? android.graphics.Color.WHITE : this.ui.live);
                this.ui.clickableDrawable(this.feedLiveChip,
                    activeLive ? this.ui.glassTinted(this.ui.live, Ui.PILL_RADIUS)
                        : this.ui.glassField(Ui.PILL_RADIUS),
                    Ui.PILL_RADIUS);
                this.feedLiveChip.setVisibility(View.VISIBLE);
            }
        } else {
            this.feedLiveChip.setVisibility(View.GONE);
            if (ScoreFeedOrganizer.LENS_LIVE.equals(this.lens)) this.lens = ScoreFeedOrganizer.LENS_ALL;
        }

        long latest = 0L;
        for (Repository.Batch b : this.snapshot.batches) latest = Math.max(latest, b.fetched);
        String syncText = latest > 0L ? "Synced " + MainActivity.formatInstant(latest, "HH:mm") : (this.busy ? "Syncing…" : "Ready");
        String statusLine = matchCount(all.size()) + " · " + syncText;
        if (!statusLine.contentEquals(this.feedStatus.getText())) this.feedStatus.setText(statusLine);
        this.feedStatus.setTextColor(this.snapshot.failed() ? this.ui.warn : this.ui.scheduleMuted);

        if (summary.saved() > 0 || ScoreFeedOrganizer.LENS_SAVED.equals(this.lens)) {
            boolean savedOn = ScoreFeedOrganizer.LENS_SAVED.equals(this.lens);
            String savedLabel = "Saved " + summary.saved();
            if (!savedLabel.contentEquals(this.feedSavedChip.getText())) this.feedSavedChip.setText(savedLabel);
            if (this.feedSavedChip.getVisibility() != View.VISIBLE || this.feedSavedChip.isSelected() != savedOn) {
                this.feedSavedChip.setSelected(savedOn);
                this.feedSavedChip.setTextColor(savedOn ? this.ui.onAction : this.ui.action);
                this.ui.clickableDrawable(this.feedSavedChip,
                    savedOn ? this.ui.glassTinted(this.ui.action, Ui.PILL_RADIUS)
                        : this.ui.glassField(Ui.PILL_RADIUS), Ui.PILL_RADIUS);
                this.feedSavedChip.setVisibility(View.VISIBLE);
            }
        } else this.feedSavedChip.setVisibility(View.GONE);
    }

    private View cs2EventsAction() {
        LinearLayout row = this.ui.row();
        LinearLayout pill = this.ui.row();
        pill.setPadding(this.ui.dp(12), this.ui.dp(8), this.ui.dp(12), this.ui.dp(8));
        this.ui.clickableDrawable(pill, this.ui.glassField(Ui.CONTROL_RADIUS), Ui.CONTROL_RADIUS);
        pill.addView(new Ui.Icon(this, "bracket", this.ui.warn), new LinearLayout.LayoutParams(this.ui.dp(16), this.ui.dp(16)));
        TextView label = Ui.singleLine(this.ui.text("CS2 Tournaments & Brackets", 12, this.ui.warn, true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginStart(this.ui.dp(8));
        pill.addView(label, lp);
        pill.addView(new Ui.Icon(this, "chevron", this.ui.warn), new LinearLayout.LayoutParams(this.ui.dp(14), this.ui.dp(14)));
        pill.setFocusable(true);
        pill.setOnClickListener(v -> this.startActivity(new Intent(this, Cs2EventActivity.class).putExtra("day", this.from().toString())));
        row.addView(pill, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void updateCs2EventsAction() {
        if (this.cs2EventsAction == null) return;
        int visibility = this.tab == 0 && this.group.equals("CS2") ? View.VISIBLE : View.GONE;
        if (this.cs2EventsAction.getVisibility() == visibility) return;
        this.cs2EventsAction.setVisibility(visibility);
    }

    /** Seven-day date rail with a draggable selection and a calendar shortcut. */
    private LinearLayout dateSelector() {
        LocalDate today = Match.today(System.currentTimeMillis());
        LocalDate selected = this.from();
        this.headerDay = selected;

        LinearLayout bar = this.ui.row();
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(0, this.ui.dp(4), 0, this.ui.dp(4));

        LiquidGlass.LensBar rail = this.ui.dateRailTrack();
        this.dateLensBar = rail;

        List<ScoreFeedOrganizer.DayChip> days = ScoreFeedOrganizer.weekStrip(selected, today);
        List<LocalDate> railDates = new ArrayList<>(days.size());
        TextView[] wdViews = new TextView[days.size()];
        TextView[] numViews = new TextView[days.size()];
        int selectedIdx = 0;

        for (int i = 0; i < days.size(); i++) {
            ScoreFeedOrganizer.DayChip chip = days.get(i);
            railDates.add(chip.date());
            if (chip.selected()) selectedIdx = i;

            LinearLayout cell = this.ui.column();
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(this.ui.dp(2), this.ui.dp(6), this.ui.dp(2), this.ui.dp(6));
            cell.setMinimumHeight(this.ui.dp(48));
            cell.setFocusable(true);
            cell.setSelected(chip.selected());
            cell.setContentDescription(chip.weekday() + " " + chip.dayNumber() + (chip.selected() ? ", selected" : ""));

            boolean emphasized = chip.selected() || chip.today();
            TextView wd = this.ui.text(chip.weekday(), 10, emphasized ? this.ui.scheduleAccent : this.ui.scheduleMuted, emphasized);
            wd.setSingleLine(true);
            wd.setGravity(Gravity.CENTER);
            TextView num = this.ui.display(chip.dayNumber(), 14, emphasized ? this.ui.scheduleAccent : this.ui.text);
            num.setGravity(Gravity.CENTER);
            cell.addView(wd);
            cell.addView(num);
            wdViews[i] = wd;
            numViews[i] = num;

            LocalDate targetDate = chip.date();
            int index = i;
            cell.setOnClickListener(v -> {
                rail.setSelectedIndex(index, true);
                this.selectDay(targetDate);
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) cp.setMarginStart(this.ui.dp(2));
            rail.addView(cell, cp);
        }
        this.dateRailDates = railDates;

        rail.setHoverStyler((idx, child, highlighted) -> {
            if (idx < 0 || idx >= days.size()) return;
            ScoreFeedOrganizer.DayChip chip = days.get(idx);
            boolean emphasized = highlighted || chip.today();
            wdViews[idx].setTextColor(emphasized ? this.ui.scheduleAccent : this.ui.scheduleMuted);
            wdViews[idx].setTypeface(highlighted || chip.today() ? this.ui.medium : this.ui.regular);
            numViews[idx].setTextColor(emphasized ? this.ui.scheduleAccent : this.ui.text);
            child.setSelected(highlighted);
            child.setContentDescription(chip.weekday() + " " + chip.dayNumber() + (highlighted ? ", selected" : ""));
        });
        rail.setSelectedIndex(selectedIdx, false);
        rail.setOnSelect(idx -> {
            if (idx >= 0 && idx < days.size()) {
                this.selectDay(days.get(idx).date());
            }
        });
        bar.addView(rail, new LinearLayout.LayoutParams(0, -2, 1f));

        FrameLayout calendarBtn = new FrameLayout(this);
        calendarBtn.addView(new Ui.Icon(this, "calendar", this.ui.text), new FrameLayout.LayoutParams(this.ui.dp(18), this.ui.dp(18), Gravity.CENTER));
        this.ui.clickable(calendarBtn, this.ui.scheduleSurface, 16);
        calendarBtn.setContentDescription("Open calendar date picker");
        calendarBtn.setFocusable(true);
        calendarBtn.setOnClickListener(v -> Sheet.date(this, this.from(), this::selectDay));
        LinearLayout.LayoutParams calLp = new LinearLayout.LayoutParams(this.ui.dp(48), this.ui.dp(48));
        calLp.setMarginStart(this.ui.dp(8));
        bar.addView(calendarBtn, calLp);
        return bar;
    }

    private void selectDay(LocalDate day) {
        LocalDate today = Match.today(System.currentTimeMillis());
        int offset = (int)ChronoUnit.DAYS.between(today, day);
        this.select(0, this.group, offset);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void openMatch(Match match) {
        this.startActivity(new Intent(this, DetailActivity.class).putExtra("match", match.json().toString()));
        this.overridePendingTransition(R.anim.page_enter, R.anim.page_hold);
    }

    @Override
    public void openWatch(Match match) {
        this.watchLauncher.open(match);
    }

    @Override
    public WatchLinks.Link watchLink(Match match) {
        return this.watches.link(match);
    }

    @Override
    public void openTeam(Match match, boolean home) {
        Team team = Team.of(match, home);
        if (team == null) {
            this.message("Team schedule unavailable", "The source has not provided an ID for this team. Refresh and try again later.");
            return;
        }
        this.startActivity(new Intent((Context)this, TeamActivity.class).putExtra("team", team.json().toString()));
    }

    @Override
    public void openCompetition(ScoreRow sectionRow) {
        if (sectionRow == null) return;
        if ("cs2".equals(sectionRow.leagueId) && sectionRow.tournamentName != null && !sectionRow.tournamentName.isBlank()) {
            this.startActivity(new Intent(this, Cs2EventActivity.class)
                .putExtra("day", this.from().toString())
                .putExtra("tournament", sectionRow.tournamentName));
            return;
        }
        Intent intent = new Intent(this, StandingsActivity.class);
        if (sectionRow.leagueId != null && !sectionRow.leagueId.isBlank()) intent.putExtra("league", sectionRow.leagueId);
        if (sectionRow.sportGroup != null && !sectionRow.sportGroup.isBlank()) intent.putExtra("group", sectionRow.sportGroup);
        this.startActivity(intent);
    }

    @Override
    public void retryScores() {
        this.load(true);
    }

    @Override
    public void resolveEmptySchedule() {
        if (!ScoreFeedOrganizer.LENS_ALL.equals(this.lens)) {
            this.lens = ScoreFeedOrganizer.LENS_ALL;
            this.renderedScores = "";
            this.updateScoreRows();
            return;
        }
        if (this.snapshot.failed()) this.load(true);
        else if (!this.group.equals("全部")) this.select(0, "全部", this.dayOffset);
        else Sheet.date(this, this.from(), this::selectDay);
    }

    @Override
    public void showSourceStatus() {
        this.sourceStatus();
    }

    @Override
    public boolean isSubscribed(String id) {
        return this.subscribed.contains(id);
    }

    private void settings() {
        // Hero Subscriptions & Calendar Dashboard Card
        LinearLayout hero = this.ui.column();
        hero.setBackground(this.ui.heroPanel(this.ui.primary));
        hero.setPadding(this.ui.dp(18), this.ui.dp(16), this.ui.dp(18), this.ui.dp(16));
        LinearLayout heroTop = this.ui.row();
        heroTop.addView(this.ui.iconBadge("subscriptions", this.ui.primary, this.ui.primarySoft, 40, 20));
        LinearLayout heroCopy = this.ui.column();
        LinearLayout.LayoutParams hcp = new LinearLayout.LayoutParams(0, -2, 1f);
        hcp.setMarginStart(this.ui.dp(12));
        heroCopy.addView(this.ui.eyebrow("MATCH ALERTS HUB", this.ui.primary));
        heroCopy.addView(this.ui.display(CalendarSync.permitted((Context)this) ? matchCount(this.calendarSync.linkedEvents()) + " saved" : "Calendar access off", 18, this.ui.text));
        heroCopy.addView(this.ui.text(this.calendarTargetDetail(), 12, this.ui.muted, false));
        heroTop.addView(heroCopy, hcp);
        hero.addView(heroTop);
        this.ui.gap(hero, 14);
        LinearLayout heroBtns = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int gap = ui.dp(8);
                int column = (MeasureSpec.getSize(widthSpec) - gap * (getChildCount() - 1)) / getChildCount();
                boolean stack = false;
                for (int i = 0; i < getChildCount(); i++) {
                    TextView button = (TextView)getChildAt(i);
                    float needed = button.getPaint().measureText(button.getText().toString())
                        + button.getCompoundPaddingLeft() + button.getCompoundPaddingRight();
                    if (needed > column) { stack = true; break; }
                }
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int i = 0; i < getChildCount(); i++) {
                    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)getChildAt(i).getLayoutParams();
                    boolean last = i + 1 == getChildCount();
                    params.width = stack ? -1 : 0;
                    params.weight = stack ? 0f : 1f;
                    params.setMarginEnd(stack || last ? 0 : gap);
                    params.bottomMargin = stack && !last ? gap : 0;
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        TextView manageBtn = this.ui.accentButton("Manage", this.ui.primary, this.ui.onPrimary, this::subscribedList);
        TextView syncBtn = this.ui.accentButton(this.calendarBusy ? "Syncing…" : "Sync Now", this.ui.tonal, this.ui.text, () -> this.syncSubscriptions(true));
        TextView calBtn = this.ui.accentButton("Calendar", this.ui.tonal, this.ui.text, this::openCalendar);
        for (TextView button : List.of(manageBtn, syncBtn, calBtn)) {
            button.setMinHeight(this.ui.dp(48));
            heroBtns.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        hero.addView(heroBtns);
        this.body.addView(hero);

        this.section("Appearance & feed");
        LinearLayout appearance = this.ui.column();
        appearance.setBackground(this.ui.scheduleCard(false, false));
        LinearLayout appearanceControls = this.ui.column();
        appearanceControls.setPadding(this.ui.dp(16), this.ui.dp(14), this.ui.dp(16), this.ui.dp(14));
        appearanceControls.addView(this.ui.text("Theme", 13, this.ui.muted, true));
        this.ui.gap(appearanceControls, 8);
        LinearLayout themeTrack = this.ui.segmentedTrack();
        String currentTheme = this.prefs.getString("theme", "dark");
        String[] themeVals = new String[]{"dark", "light", "system"};
        String[] themeLabels = new String[]{"Dark", "Light", "System"};
        for (int i = 0; i < themeVals.length; i++) {
            String val = themeVals[i];
            TextView t = this.ui.tab(themeLabels[i], val.equals(currentTheme), () -> {
                if (!val.equals(currentTheme)) {
                    this.prefs.edit().putString("theme", val).apply();
                    this.recreate();
                }
            });
            themeTrack.addView(t, new LinearLayout.LayoutParams(-2, -2, 1f));
        }
        appearanceControls.addView(this.ui.scrollableSegments(themeTrack));
        this.ui.gap(appearanceControls, 14);
        appearanceControls.addView(this.ui.text("Default score grouping", 13, this.ui.muted, true));
        this.ui.gap(appearanceControls, 8);
        LinearLayout groupTrack = this.ui.segmentedTrack();
        boolean byLeague = ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode);
        groupTrack.addView(this.ui.tab("By Competition", byLeague, () -> {
            if (!ScoreFeedOrganizer.GROUP_COMPETITION.equals(this.groupMode)) {
                this.groupMode = ScoreFeedOrganizer.GROUP_COMPETITION;
                this.prefs.edit().putString("feed_group_mode", this.groupMode).apply();
                this.renderedScores = "";
                this.renderedSettings = "";
                this.render(true);
            }
        }), new LinearLayout.LayoutParams(-2, -2, 1f));
        groupTrack.addView(this.ui.tab("By Status", !byLeague, () -> {
            if (!ScoreFeedOrganizer.GROUP_STATUS.equals(this.groupMode)) {
                this.groupMode = ScoreFeedOrganizer.GROUP_STATUS;
                this.prefs.edit().putString("feed_group_mode", this.groupMode).apply();
                this.renderedScores = "";
                this.renderedSettings = "";
                this.render(true);
            }
        }), new LinearLayout.LayoutParams(-2, -2, 1f));
        appearanceControls.addView(this.ui.scrollableSegments(groupTrack));
        appearance.addView(appearanceControls);
        View appearanceDivider = this.ui.divider();
        LinearLayout.LayoutParams appearanceDividerLp = new LinearLayout.LayoutParams(-1, this.ui.dp(1.0f));
        appearanceDividerLp.setMarginStart(this.ui.dp(16.0f));
        appearanceDividerLp.setMarginEnd(this.ui.dp(16.0f));
        appearance.addView(appearanceDivider, appearanceDividerLp);
        this.settingRow(appearance, "reorder", "Competition bar order", CompetitionOrder.summary(this.competitionOrder), this::reorderCompetitions, false);
        this.body.addView(appearance);

        this.section("Calendar & sync");
        LinearLayout calendar = this.ui.column();
        calendar.setBackground(this.ui.scheduleCard(false, false));
        this.settingRow(calendar, "calendar-target", "Reminder calendar", this.calendarTargetDetail(), this::calendarChoice);
        long checked = this.prefs.getLong("calendar_checked", 0L);
        this.settingRow(calendar, "sync-subscriptions", this.calendarBusy ? "Checking…" : "Check subscriptions", checked > 0L ? "Last checked " + MainActivity.formatInstant(checked, "M月d日 HH:mm") : "Sync postponements, cancellations, and final results", () -> this.syncSubscriptions(true));
        this.settingRow(calendar, "calendar-cloud", "Calendar cloud sync", EnglishDisplay.text(CalendarCloudSync.status(this)), this::manageCloudSync);
        this.settingRow(calendar, "bell", "Cloud result push", CloudPushSync.status(this), this::manageCloudPush);
        this.body.addView((View)calendar);

        this.section("Sources & updates");
        LinearLayout updates = this.ui.column();
        updates.setBackground(this.ui.scheduleCard(false, false));
        this.settingRow(updates, "sources", "Data sources & connection", this.snapshot.failed() ? "Some sources need attention" : "All active feeds healthy", this::sourceStatus);
        this.settingRow(updates, "app-update", "Check for updates", "Version " + BuildConfig.VERSION_NAME, () -> this.startActivity(new Intent((Context)this, UpdateActivity.class)));
        this.settingRow(updates, "help", "Help & data notes", "Reminders, sync, and feed coverage", this::help);
        TextView about = this.ui.text("N1ghtScore · Native Android · No ads · Beijing time", 11, this.ui.dim, false);
        about.setPadding(this.ui.dp(16.0f), this.ui.dp(12.0f), this.ui.dp(16.0f), this.ui.dp(14.0f));
        updates.addView((View)about);
        this.body.addView((View)updates);
    }

    private void section(String title) {
        this.ui.gap(this.body, 18);
        TextView h = this.ui.eyebrow(title, this.ui.dim);
        h.setPadding(this.ui.dp(6.0f), 0, 0, this.ui.dp(8.0f));
        this.body.addView((View)h);
    }

    private void settingRow(LinearLayout into, String kind, String title, String detail, Runnable action) {
        this.settingRow(into, kind, title, detail, action, true);
    }

    private void settingRow(LinearLayout into, String kind, String title, String detail, Runnable action, boolean withDivider) {
        if (withDivider && into.getChildCount() > 0) {
            View line = this.ui.divider();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, this.ui.dp(1.0f));
            lp.setMarginStart(this.ui.dp(62.0f));
            lp.setMarginEnd(this.ui.dp(16.0f));
            into.addView(line, (ViewGroup.LayoutParams)lp);
        }
        LinearLayout row = this.ui.row();
        row.setMinimumHeight(this.ui.dp(58.0f));
        row.setPadding(this.ui.dp(14.0f), this.ui.dp(10.0f), this.ui.dp(14.0f), this.ui.dp(10.0f));
        this.ui.clickable((View)row, 0, 14);
        row.setFocusable(true);
        int tint = "sources".equals(kind) && this.snapshot.failed() ? this.ui.error
            : kind.startsWith("calendar") || kind.contains("sub") || "bell".equals(kind) ? this.ui.primary
            : "app-update".equals(kind) || "reorder".equals(kind) ? this.ui.info : this.ui.text;
        int fill = "sources".equals(kind) && this.snapshot.failed() ? this.ui.errorSoft
            : kind.startsWith("calendar") || kind.contains("sub") || "bell".equals(kind) ? this.ui.primarySoft
            : "app-update".equals(kind) || "reorder".equals(kind) ? this.ui.infoSoft : this.ui.tonal;
        FrameLayout symbol = this.ui.iconBadge(kind, tint, fill, 36, 18);
        LinearLayout.LayoutParams symbolParams = new LinearLayout.LayoutParams(this.ui.dp(36.0f), this.ui.dp(36.0f));
        symbolParams.setMarginEnd(this.ui.dp(12.0f));
        row.addView((View)symbol, (ViewGroup.LayoutParams)symbolParams);
        LinearLayout text = this.ui.column();
        text.addView((View)Ui.singleLine(this.ui.text(title, 14, this.ui.text, true)));
        if (!detail.isBlank()) {
            this.ui.gap(text, 2);
            TextView dt = this.ui.text(detail, 12, this.ui.muted, false);
            dt.setMaxLines(2);
            dt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.addView((View)dt);
        }
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(this.ui.dp(16.0f), this.ui.dp(16.0f));
        ip.setMarginStart(this.ui.dp(10.0f));
        row.addView((View)new Ui.Icon((Context)this, "chevron", this.ui.dim), (ViewGroup.LayoutParams)ip);
        row.setOnClickListener(v -> action.run());
        into.addView((View)row);
    }

    private void reorderCompetitions() {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        Sheet.reorderCompetitions(this, this.competitionOrder, next -> {
            CompetitionOrder.save(this.prefs, next);
            this.applyCompetitionOrder(next);
            this.renderedSettings = "";
            if (this.tab == 1) {
                this.render(true);
            }
            Toast.makeText(this, "Competition bar order updated", Toast.LENGTH_SHORT).show();
        });
    }

    private void applyCompetitionOrder(List<String> order) {
        List<String> normalized = CompetitionOrder.normalize(order);
        this.competitionOrder = normalized;
        if (this.scoreFilters != null) {
            this.scoreFilters.applyOrder(normalized);
        }
        if (this.standings != null) {
            this.standings.applyCompetitionOrder(normalized);
        }
    }

    private void openCalendar() {
        try {
            this.startActivity(new Intent("android.intent.action.VIEW", Uri.parse((String)("content://com.android.calendar/time/" + System.currentTimeMillis()))));
        }
        catch (RuntimeException e) {
            this.message("Calendar app not found", "Install or enable the system calendar, then try again.");
        }
    }

    private void help() {
        this.message("Help", "Tap the calendar icon on a match card to subscribe; tap the check to unsubscribe. The system calendar reminds you 5 minutes before kickoff. After a subscribed match ends, an app task checks and posts the final result (the app does not need to stay open; on Xiaomi / HyperOS allow calendar access, notifications, autostart, and calendar notifications).\n\nDevice sync: after signing in to the same Xiaomi account with calendar access on your devices, subscriptions and cancellations usually sync through Xiaomi Calendar in about 45 seconds to 3 minutes. Shizuku is not required. Changing the reminder calendar only affects new subscriptions; existing events stay in their original calendar.\n\nNetwork: domestic sources prefer a direct physical-interface path; overseas sources choose among proxy, direct, and the app's HTTPS relay, recovering after network or proxy changes.\n\nSports data comes from ESPN. Browse club football by date and tap a crest for that team's schedule. CS2 comes from 5EPlay: top-tier events (Major / S+ / S) and all Team Spirit matches. Completed matches and details are read once and stop polling. Pull down from the top of a page to check manually. Failed refreshes back off and keep the last real cache. Missing values are never replaced with zero.");
    }

    private String calendarName() {
        String name = this.calendarSync.calendarName();
        return name == null || name.isBlank() ? "Choose phone calendar" : name;
    }

    private String calendarTargetDetail() {
        return CalendarSync.permitted((Context)this) ? this.calendarName() : "Calendar access off · Tap to allow";
    }

    private void requestCalendarPermission(boolean chooseAfter) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        this.pendingChooseCalendar = chooseAfter;
        this.requestPermissions(new String[]{"android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"}, 42);
    }

    private void manageCloudSync() {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (!CalendarSync.permitted((Context)this)) {
            this.requestCalendarPermission(false);
            return;
        }
        CalendarCloudSync.manage(this, () -> {
            if (this.isDestroyed() || this.isFinishing()) {
                return;
            }
            this.refreshSubscribed();
            this.renderedScores = "";
            this.renderedSettings = "";
            this.render(true);
        });
    }

    private void manageCloudPush() {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        boolean enabled = CloudPushSync.isEnabled(this);
        boolean configured = !CloudPushSync.endpoint(this).isBlank() && !CloudPushSync.token(this).isBlank();
        String lastErr = CloudPushSync.lastError(this);
        String detail = CloudPushSync.status(this) + (lastErr.isEmpty() ? "" : "\n" + lastErr);
        List<Sheet.Item> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add(new Sheet.Item(
            configured ? "Configure endpoint & token" : "Connect Cloudflare Worker",
            configured ? CloudPushSync.endpoint(this) : "Set your Worker URL and sync token",
            false
        ));
        actions.add(() -> Sheet.cloudPushConfig(
            this,
            CloudPushSync.endpoint(this),
            CloudPushSync.token(this),
            (endpoint, token) -> {
                CloudPushSync.configure(this, endpoint, token);
                this.renderedSettings = "";
                this.render(true);
                this.runCloudPushSync();
            }
        ));
        if (configured) {
            items.add(new Sheet.Item(
                "Sync & import now",
                "Import active calendar subscriptions and verify connection",
                false
            ));
            actions.add(() -> {
                if (!enabled) {
                    CloudPushSync.configure(this, CloudPushSync.endpoint(this), CloudPushSync.token(this));
                    this.renderedSettings = "";
                    this.render(true);
                }
                this.runCloudPushSync();
            });
        }
        if (enabled) {
            items.add(new Sheet.Item(
                "Turn off cloud push",
                "Keep local calendar reminders only",
                false
            ));
            actions.add(() -> Sheet.confirm(
                this,
                "Turn off cloud push",
                "Stop syncing new subscriptions to your Cloudflare Worker? Saved credentials remain on this device.",
                "Turn off",
                () -> {
                    CloudPushSync.disable(this, false);
                    this.renderedSettings = "";
                    this.render(true);
                    Toast.makeText(this, "Cloud result push turned off", Toast.LENGTH_SHORT).show();
                }
            ));
        }
        Sheet.choose(this, "Cloud result push", detail, items, -1, index -> actions.get(index).run());
    }

    private void runCloudPushSync() {
        List<Match> current = CalendarSync.permitted(this) ? this.calendarSync.subscriptions() : Collections.emptyList();
        Toast.makeText(this, "Syncing with cloud…", Toast.LENGTH_SHORT).show();
        CloudPushSync.syncAndVerifyAsync(this, current, result -> {
            if (this.isDestroyed() || this.isFinishing()) {
                return;
            }
            this.renderedSettings = "";
            this.render(true);
            if (result.ok()) {
                Toast.makeText(this, result.message(), Toast.LENGTH_SHORT).show();
            } else {
                Sheet.message(this, "Cloud sync incomplete", result.message());
            }
        });
    }

    private void calendarChoice() {
        this.chooseCalendar();
    }

    private void chooseCalendar() {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (!CalendarSync.permitted((Context)this)) {
            this.requestCalendarPermission(true);
            return;
        }
        if (this.calendarQuerying) {
            return;
        }
        this.calendarQuerying = true;
        this.calendarWorker.submit(() -> {
            List<CalendarSync.CalendarChoice> choices;
            try {
                choices = this.calendarSync.calendars();
            }
            catch (RuntimeException e) {
                choices = Collections.emptyList();
            }
            List<CalendarSync.CalendarChoice> result = choices;
            this.handler.post(() -> {
                this.calendarQuerying = false;
                if (this.isDestroyed() || this.isFinishing()) {
                    return;
                }
                if (result.isEmpty()) {
                    Sheet.message(this, "No writable calendar", "Enable a local calendar or writable account in the system calendar, then come back and choose it.");
                    return;
                }
                ArrayList<Sheet.Item> items = new ArrayList<Sheet.Item>();
                int selected = -1;
                for (int i = 0; i < result.size(); ++i) {
                    CalendarSync.CalendarChoice choice = (CalendarSync.CalendarChoice)result.get(i);
                    if (choice.id == this.calendarSync.calendarId()) {
                        selected = i;
                    }
                    items.add(new Sheet.Item(choice.name, choice.local ? "On this device" : "Writable account", choice.id == this.calendarSync.calendarId()));
                }
                Sheet.choose(this, "Choose reminder calendar", "Subscribed matches are written here with a 5-minute reminder.", items, selected, index -> {
                    CalendarSync.CalendarChoice choice = (CalendarSync.CalendarChoice)result.get(index);
                    this.calendarSync.chooseCalendar(choice.id, choice.name);
                    CalendarJob.schedule((Context)this);
                    this.render(true);
                });
            });
        });
    }

    @Override
    public void toggleSubscription(Match m) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (this.calendarBusy) {
            Toast.makeText((Context)this, (CharSequence)"Updating calendar…", (int)0).show();
            return;
        }
        if (this.subscribed.contains(m.id)) {
            Sheet.confirm(this, "Unsubscribe", "Remove \"" + EnglishDisplay.text(m.displayTitle()) + "\" and its reminders from the phone calendar?", "Unsubscribe", () -> this.unsubscribeAsync(m));
            return;
        }
        if (!m.scheduled() || !m.timeConfirmed || m.start <= System.currentTimeMillis()) {
            Sheet.message(this, "Can't subscribe yet", "This match has no confirmed start time, has started, or has finished.");
            return;
        }
        this.pendingSubscription = m;
        if (!CalendarSync.permitted((Context)this)) {
            this.requestCalendarPermission(false);
            return;
        }
        this.subscribePending();
    }

    private boolean ensureCalendar(boolean complain) {
        long id = this.calendarSync.calendarId();
        if (id >= 0L && this.calendarSync.hasCalendar(id)) {
            return true;
        }
        CalendarSync.CalendarChoice best = this.calendarSync.bestCalendar();
        if (best == null) {
            if (complain) {
                Sheet.message(this, "No writable calendar", "Enable a local or Xiaomi calendar in the system calendar first.");
            }
            return false;
        }
        this.calendarSync.chooseCalendar(best.id, best.name);
        return true;
    }

    private void subscribePending() {
        if (this.isFinishing() || this.isDestroyed()) {
            this.pendingSubscription = null;
            return;
        }
        Match m = this.pendingSubscription;
        if (m == null) {
            return;
        }
        this.pendingSubscription = null;
        this.calendarBusy = true;
        this.calendarWorker.submit(() -> {
            CalendarSync.Result result;
            try {
                result = this.ensureCalendar(false) ? this.calendarSync.subscribe(m, System.currentTimeMillis()) : MainActivity.noCalendarResult();
            }
            catch (RuntimeException e) {
                result = new CalendarSync.Result();
                result.failed = 1;
                result.error = "Could not write to calendar";
            }
            CalendarSync.Result finalResult = result;
            this.handler.post(() -> {
                this.calendarBusy = false;
                if (this.isDestroyed()) {
                    return;
                }
                this.refreshSubscribed();
                this.render(true);
                CalendarJob.schedule((Context)this);
                if (finalResult.inserted + finalResult.updated > 0) {
                    Toast.makeText((Context)this, (CharSequence)(CloudPushSync.isEnabled(this) ? "Added to calendar · Syncing to cloud…" : "Added to calendar · 5 min reminder"), (int)0).show();
                    ResultNotify.requestIfNeeded(this);
                } else {
                    Sheet.message(this, "Couldn't add to calendar", finalResult.error.isEmpty() ? "Check calendar access and the selected calendar." : EnglishDisplay.text(finalResult.error));
                }
            });
        });
    }

    private static CalendarSync.Result noCalendarResult() {
        CalendarSync.Result result = new CalendarSync.Result();
        result.failed = 1;
        result.error = "Enable a local or Xiaomi calendar in the system calendar first.";
        return result;
    }

    private void unsubscribeAsync(Match m) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        this.calendarBusy = true;
        this.calendarWorker.submit(() -> {
            CalendarSync.Result result;
            try {
                result = this.calendarSync.unsubscribe(m.id);
            }
            catch (RuntimeException e) {
                result = new CalendarSync.Result();
                result.failed = 1;
                result.error = "Could not read calendar";
            }
            CalendarSync.Result finalResult = result;
            this.handler.post(() -> {
                this.calendarBusy = false;
                if (this.isDestroyed()) {
                    return;
                }
                this.refreshSubscribed();
                this.render(true);
                CalendarJob.schedule((Context)this);
                if (finalResult.failed > 0) {
                    Sheet.message(this, "Couldn't unsubscribe", finalResult.error.isEmpty() ? "Check calendar access and try again." : EnglishDisplay.text(finalResult.error));
                } else {
                    Toast.makeText((Context)this, (CharSequence)"Unsubscribed", (int)0).show();
                }
            });
        });
    }

    private void subscribedList() {
        if (!CalendarSync.permitted((Context)this)) {
            this.requestCalendarPermission(false);
            return;
        }
        List<Match> list = this.calendarSync.subscriptions();
        if (list.isEmpty()) {
            Sheet.message(this, "No subscriptions", "Tap Subscribe on a match card to add a single match to the phone calendar.");
            return;
        }
        ArrayList<Sheet.Item> items = new ArrayList<Sheet.Item>();
        for (Match m : list) {
            String cloudTag = CloudPushSync.matchStatusTag(this, m.id);
            String rowDetail = MainActivity.formatInstant(m.start, "M月d日 HH:mm") + " · " + EnglishDisplay.text(MatchLabel.of(m))
                + (cloudTag.isEmpty() ? "" : " · " + cloudTag);
            items.add(new Sheet.Item(EnglishDisplay.text(m.displayTitle()).toString(), rowDetail, false));
        }
        Sheet.choose(this, "Subscribed matches", "Choose a match to unsubscribe. The system calendar reminds you before kickoff and posts the final result.", items, -1, index -> {
            Match m = (Match)list.get(index);
            Sheet.confirm(this, "Unsubscribe", "Remove the calendar event and reminders for \"" + EnglishDisplay.text(m.displayTitle()) + "\"?", "Unsubscribe", () -> this.unsubscribeAsync(m));
        });
    }

    private void syncSubscriptions(boolean feedback) {
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (!CalendarSync.permitted((Context)this)) {
            if (feedback) {
                this.requestCalendarPermission(false);
            }
            return;
        }
        if (this.calendarBusy) {
            return;
        }
        if (!this.calendarSync.hasSubscriptions()) {
            if (feedback) {
                Sheet.message(this, "No subscriptions", "Tap Subscribe on a match card to add a single match to the phone calendar.");
            }
            return;
        }
        this.calendarBusy = true;
        if (this.tab == 1) {
            this.render(true);
        }
        this.calendarWorker.submit(() -> {
            String text;
            try {
                CalendarSync.Result result = this.calendarSync.sync(Collections.emptyList(), System.currentTimeMillis());
                text = result.message();
            }
            catch (RuntimeException e) {
                text = "Check failed. Check your network and calendar access, then try again.";
            }
            String finalText = text;
            this.handler.post(() -> {
                this.calendarBusy = false;
                if (this.isDestroyed()) {
                    return;
                }
                if (this.active) {
                    this.refreshSubscribed();
                    this.render(true);
                    if (feedback) {
                        Sheet.message(this, "Subscription check", finalText + "\nConfirm that reminders appear in the system calendar.");
                    }
                }
            });
        });
    }

    private void refreshSubscribed() {
        this.subscribed.clear();
        this.subscribed.addAll(this.calendarSync.subscribedIds());
    }

    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != 42 && code != 44) {
            return;
        }
        boolean chooseAfter = this.pendingChooseCalendar;
        this.pendingChooseCalendar = false;
        if (!CalendarSync.permitted((Context)this)) {
            this.pendingSubscription = null;
            this.renderedSettings = "";
            this.render(true);
            if (code == 42) {
                Sheet.message(this, "Calendar access is off", "Allow calendar access to subscribe to matches and sync fixtures through Xiaomi Calendar. Enable calendar read and write in system app permissions.");
            }
            return;
        }
        CalendarUpdates.start(this);
        CalendarUpdates.observe(this, this.snapshot.matches());
        CalendarCloudSync.opened(this);
        this.calendarWorker.submit(() -> {
            this.ensureCalendar(false);
            CalendarJob.schedule((Context)this);
            this.handler.post(() -> {
                if (this.isDestroyed()) {
                    return;
                }
                this.refreshSubscribed();
                this.renderedScores = "";
                this.renderedSettings = "";
                this.render(true);
                if (this.calendarSync.hasSubscriptions()) {
                    ResultNotify.requestIfNeeded(this);
                    this.syncSubscriptions(false);
                }
            });
        });
        if (this.pendingSubscription != null) {
            this.subscribePending();
        } else if (chooseAfter) {
            this.chooseCalendar();
        }
    }

    private void sourceStatus() {
        Repository.Snapshot source = this.snapshot;
        StringBuilder content = new StringBuilder();
        content.append(EnglishDisplay.text(Http.statusSummary())).append("\n\n");
        for (Repository.Batch b : this.orderedSourceBatches(source)) {
            content.append(EnglishDisplay.text(b.competition.name)).append("\n").append(b.fetched > 0L ? "Last success " + MainActivity.formatInstant(b.fetched, "M月d日 HH:mm:ss") + " · " + matchCount(b.matches.size()) : "No successful fetch yet");
            if (!b.error.isEmpty()) {
                content.append("\n").append(EnglishDisplay.text(b.error));
            }
            content.append("\n\n");
        }
        content.append("Sources: ESPN and 5EPlay. Data may be delayed. When a connection fails, the last successful data is kept. Completed matches and details stop updating automatically.");
        content.append(" Pull down from the top of Scores, Settings or match details to check manually.");
        Sheet.message(this, "Data sources & connection", content.toString());
    }

    private int navigationIndex() {
        return this.tab == STANDINGS_TAB ? 1 : this.tab == 1 ? 2 : 0;
    }

    private void navigation(View backdrop, CompetitionCapsule filters) {
        int index = this.navigationIndex();
        if (this.nav == null) {
            this.nav = this.ui.bottomNavBar(index, target -> {
                this.select(target == 1 ? STANDINGS_TAB : target == 2 ? 1 : 0, this.group, this.dayOffset);
            });
            this.scoreFilters = new CompetitionCapsule(this.ui, true, filter -> this.select(0, filter, this.dayOffset));
            this.dockFilters = new FrameLayout(this);
            this.dockFilters.addView(this.scoreFilters, new FrameLayout.LayoutParams(-1, -2));
            this.ui.placeBottomNavigation(this.stage, this.pages, this.nav, this.dockFilters, bottom -> {
                this.dockBottom = bottom;
                this.reserveDockSpace(bottom);
            });
            if (this.tab == 0) filters = this.scoreFilters;
        }
        this.scoreFilters.setVisibility(filters == this.scoreFilters ? View.VISIBLE : View.GONE);
        this.scoreFilters.setBackdropSource(filters == this.scoreFilters ? backdrop : null, this.ui.scheduleBackground);
        if (this.standings != null) {
            CompetitionCapsule standingsFilters = this.standings.filters();
            if (standingsFilters.getParent() == null) {
                this.dockFilters.addView(standingsFilters, new FrameLayout.LayoutParams(-1, -2));
            }
            standingsFilters.setVisibility(filters == standingsFilters ? View.VISIBLE : View.GONE);
        }
        this.dockFilters.setVisibility(filters == null ? View.GONE : View.VISIBLE);
        this.nav.setBackdropSource(backdrop, this.nav, this.ui.scheduleBackground);
        this.nav.setSelectedIndex(index, true);
        if (this.tab == 0) this.scoreFilters.select(this.group, false);
        if (this.dockBottom > 0) this.reserveDockSpace(this.dockBottom);
        this.updateBackNavigation();
    }

    private void reserveDockSpace(int bottom) {
        if (this.tab == STANDINGS_TAB) {
            this.standings.reserveBottom(bottom);
        } else {
            View content = this.tab == 0 ? this.scoreList : this.body;
            if (content.getPaddingBottom() != bottom) {
                content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(), bottom);
            }
        }
    }

    private void updateBackNavigation() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (this.tab == STANDINGS_TAB && this.unregisterStandingsBack == null) {
            android.window.OnBackInvokedDispatcher dispatcher = this.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback = this::backFromStandings;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            this.unregisterStandingsBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        } else if (this.tab != STANDINGS_TAB && this.unregisterStandingsBack != null) {
            this.unregisterStandingsBack.run();
            this.unregisterStandingsBack = null;
        }
    }

    private void backFromStandings() {
        this.select(this.standingsBackTab, this.group, this.dayOffset);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (this.tab == STANDINGS_TAB) {
            this.backFromStandings();
        } else {
            super.onBackPressed();
        }
    }

    private void message(String title, String text) {
        if (!this.isFinishing() && !this.isDestroyed()) {
            Sheet.message(this, title, text);
        }
    }

    private static String formatInstant(long millis, String pattern) {
        return EnglishDisplay.text(Formats.instant(millis, pattern, "Not fetched")).toString();
    }

    private static String failureSummary(int failures) {
        return failures + (failures == 1 ? " source needs attention" : " sources need attention") + " · View connection status";
    }

    private static String matchCount(int count) {
        return count + (count == 1 ? " match" : " matches");
    }

    private List<Repository.Batch> orderedSourceBatches(Repository.Snapshot source) {
        List<Repository.Batch> ordered = new ArrayList<Repository.Batch>();
        if (source == null) {
            return ordered;
        }
        for (Competition competition : Competition.ALL) {
            for (Repository.Batch batch : source.batches) {
                if (batch.competition.id.equals(competition.id)) {
                    ordered.add(batch);
                    break;
                }
            }
        }
        return ordered;
    }

}
