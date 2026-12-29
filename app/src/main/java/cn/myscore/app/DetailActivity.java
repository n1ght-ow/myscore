/** Source-backed match detail and statistics. */

package cn.myscore.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class DetailActivity
extends Activity {
    static final String EXTRA_PARENT_TOURNAMENT = "parentTournament";
    private Ui ui;
    private Match match;
    private MatchDetail detail;
    private DetailRepository repository;
    private WatchRepository watches;
    private WatchLauncher watchLauncher;
    private Ui.WatchRow headerWatch;
    private View headerWatchGap;
    private LinearLayout root;
    private LinearLayout body;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView status;
    private TextView headerTitle;
    private TextView headerState;
    private LinearLayout headerLivePill;
    private TextView headerLiveText;
    private TextView headerStart;
    private TextView headerHome;
    private TextView headerAway;
    private TextView headerHomeRecord;
    private TextView headerAwayRecord;
    private LinearLayout headerScorersHost;
    private List<MatchDetail.Goal> headerGoals = List.of();
    private String headerGoalHome = "", headerGoalAway = "";
    private TextView headerHomeScore;
    private TextView headerAwayScore;
    private Ui.ScoreText headerScore;
    private Logos.Crest headerHomeCrest;
    private Logos.Crest headerAwayCrest;
    private FrameLayout headerHomeSlot;
    private FrameLayout headerAwaySlot;
    private LinearLayout headerRemindBtn;
    private FrameLayout headerRemindWrap;
    private Ui.Icon headerRemindIcon;
    private TextView headerRemindLabel;
    private TextView[] tabLabels;
    private String[] tabKeys;
    private String[] tabNames;
    private String renderedTab;
    private View tabStrip;
    private LiquidGlass.LensBar tabTrack;
    private Drawable tabTrackRestingBg;
    private boolean tabsPinned;
    private String tab = "overview";
    private String error = "";
    private boolean busy;
    private boolean active;
    private boolean chromeBuilt;
    private boolean fingerDown;
    private int failures;
    private boolean pendingForce;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener cloudListener = (prefs, key) -> {
        this.handler.post(() -> {
            if (this.active && !this.isDestroyed()) {
                this.updateRemindControl();
            }
        });
    };
    private final Runnable tick = () -> this.load(false);
    private String rendered = "";
    private long lastScroll;
    private String teamFilter = "all";
    private Boolean lastRemindSaved = null;
    private String categoryFilter = "";
    private String sortColumn = "";
    private String mapFilter = "";
    private boolean descending = true;
    private int metricsX;
    private int eventsLimit = 50;
    private int playerLimit = 16;
    private int pendingScrollY = -1;
    private final Map<String,Integer> tableScroll = new LinkedHashMap<>();
    private final Runnable update = () -> {
        if (this.active && !this.isDestroyed()) {
            this.render(true);
        }
    };
    private PullRefreshLayout pullRefresh;
    private AutoCloseable networkWatch = () -> {};

    public void onCreate(Bundle saved) {
        boolean dark = Ui.isDark((Context)this);
        this.setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(saved);
        this.ui = new Ui((Context)this, dark);
        try {
            this.match = Match.fromJson(new JSONObject(this.getIntent().getStringExtra("match")));
            if (this.match.id.isBlank() || Competition.find(this.match.league) == null) {
                throw new IllegalArgumentException();
            }
        }
        catch (Exception e) {
            this.finish();
            return;
        }
        if (saved != null) {
            this.tab = saved.getString("tab", "overview");
            this.teamFilter = saved.getString("team", "all");
            this.categoryFilter = saved.getString("category", "");
            this.sortColumn = saved.getString("sort", "");
            this.descending = saved.getBoolean("descending", true);
            this.mapFilter = saved.getString("map", "");
            this.metricsX = saved.getInt("metricsX");
            this.eventsLimit = saved.getInt("eventsLimit", 50);
            this.playerLimit = saved.getInt("playerLimit", 16);
            this.pendingScrollY = saved.getInt("scrollY", -1);
            ArrayList<String> tableKeys = saved.getStringArrayList("table_keys");
            ArrayList<Integer> tableValues = saved.getIntegerArrayList("table_scroll");
            if (tableKeys != null && tableValues != null) {
                for (int i = 0; i < Math.min(tableKeys.size(), tableValues.size()); i++) {
                    this.tableScroll.put(tableKeys.get(i), tableValues.get(i));
                }
            }
        }
        if (this.match.group.equals("F1") && this.tab.equals("events")) {
            this.tab = "overview";
        }
        if (Build.VERSION.SDK_INT >= 34) {
            this.overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.page_enter, R.anim.page_hold);
            this.overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.page_hold, R.anim.page_exit);
        }
        this.repository = new DetailRepository((Context)this);
        this.getSharedPreferences(CloudPushSync.STORE, 0).registerOnSharedPreferenceChangeListener(this.cloudListener);
        this.watches = WatchRepository.get(this);
        this.watchLauncher = new WatchLauncher(this, this.watches);
        this.ui.applyWindow(this);
        this.root = this.ui.column();
        this.setContentView((View)this.root);
        this.root.setOnApplyWindowInsetsListener((v, insets) -> {
            int inset = this.ui.pageInset();
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left + inset, i.top, i.right + inset, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft() + inset, insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight() + inset, insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        this.root.requestApplyInsets();
        this.render(false);
    }

    public void onResume() {
        super.onResume();
        this.active = true;
        this.closeNetworkWatch();
        this.networkWatch = Http.onNetworkChanged(() -> this.handler.post(() -> {
            if (!this.active || this.isDestroyed()) {
                return;
            }
            if (!this.error.isEmpty()) {
                this.load(true);
            }
            this.resolveWatch();
        }));
        if (this.repository != null && !this.isFinishing()) {
            this.render(true);
            this.load(false);
            this.resolveWatch();
        }
    }

    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            Ui.highRefresh(this.getWindow());
        }
    }

    public void onPause() {
        this.active = false;
        this.closeNetworkWatch();
        this.fingerDown = false;
        this.handler.removeCallbacks(this.tick);
        this.handler.removeCallbacks(this.update);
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
        this.getSharedPreferences(CloudPushSync.STORE, 0).unregisterOnSharedPreferenceChangeListener(this.cloudListener);
        Sheet.dismissAll(this);
        this.handler.removeCallbacksAndMessages(null);
        this.worker.shutdownNow();
        super.onDestroy();
    }

    private boolean canRemindMatch() {
        if (this.match == null) return false;
        if (CloudPushSync.isSubscribed(this, this.match.id)) return true;
        return CloudPushSync.canSubscribe(this.match);
    }

    private void toggleSubscription() {
        if (this.match == null) return;
        Match target = this.match;
        if (CloudPushSync.isSubscribed(this, target.id)) {
            Sheet.confirm(this, "Unsubscribe", "Stop cloud alerts for “" + EnglishDisplay.text(target.displayTitle()) + "”?", "Unsubscribe", () -> {
                CloudPushSync.unsubscribe(this, target.id);
                this.updateRemindControl();
                android.widget.Toast.makeText(this, "Unsubscribed · syncing…", android.widget.Toast.LENGTH_SHORT).show();
            });
            return;
        }
        if (!CloudPushSync.canSubscribe(target)) {
            Sheet.message(this, "Can't subscribe", "This match has already finished or been cancelled.");
            return;
        }
        if (!CloudPushSync.isEnabled(this)) {
            Sheet.cloudPushConfig(
                this,
                CloudPushSync.endpoint(this),
                CloudPushSync.token(this),
                (endpoint, token) -> {
                    CloudPushSync.configure(this, endpoint, token);
                    CloudPushSync.subscribe(this, target);
                    this.updateRemindControl();
                    android.widget.Toast.makeText(this, "Connected · subscribed to match", android.widget.Toast.LENGTH_SHORT).show();
                }
            );
            return;
        }
        CloudPushSync.subscribe(this, target);
        this.updateRemindControl();
        android.widget.Toast.makeText(this, "Subscribed · syncing to cloud…", android.widget.Toast.LENGTH_SHORT).show();
    }

    private LinearLayout buildRemindPill() {
        LinearLayout pill = this.ui.row();
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(this.ui.dp(38));
        pill.setPadding(this.ui.dp(13), this.ui.dp(7), this.ui.dp(14), this.ui.dp(7));
        Ui.Icon ic = new Ui.Icon(this, "bell", this.ui.text);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(this.ui.dp(15), this.ui.dp(15));
        ip.setMarginEnd(this.ui.dp(6));
        pill.addView(ic, ip);
        TextView lbl = this.ui.text("Remind", 12, this.ui.text, true);
        pill.addView(lbl);
        this.styleRemindPill(pill, ic, lbl);
        return pill;
    }

    private FrameLayout buildHitWrap(LinearLayout pill, Runnable onClick) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setMinimumHeight(this.ui.dp(48));
        wrap.setFocusable(true);
        wrap.addView(pill, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        wrap.setOnClickListener(v -> onClick.run());
        return wrap;
    }

    private void styleRemindPill(LinearLayout pill, Ui.Icon ic, TextView lbl) {
        if (pill == null) return;
        boolean eligible = this.canRemindMatch();
        pill.setVisibility(eligible ? View.VISIBLE : View.GONE);
        if (this.headerRemindWrap != null) {
            this.headerRemindWrap.setVisibility(eligible ? View.VISIBLE : View.GONE);
        }
        if (!eligible) return;
        boolean saved = CloudPushSync.isSubscribed(this, this.match.id);
        boolean stateChanged = this.lastRemindSaved != null && this.lastRemindSaved != saved;
        this.lastRemindSaved = saved;
        int ink = saved ? this.ui.onAction : this.ui.text;
        if (stateChanged) {
            ic.setAnimated(saved ? "bell-check" : "bell", ink, saved);
            Ui.swapText(lbl, saved ? "Saved" : "Remind");
        } else {
            ic.set(saved ? "bell-check" : "bell", ink);
            lbl.setText(saved ? "Saved" : "Remind");
        }
        lbl.setTextColor(ink);
        pill.setBackground(saved
            ? this.ui.glassTinted(this.ui.action, Ui.PILL_RADIUS)
            : this.ui.glassField(Ui.PILL_RADIUS));
        pill.setEnabled(true);
        pill.setAlpha(1f);
        String desc = saved ? "Remove match alert" : "Set match alert";
        pill.setContentDescription(desc);
        if (this.headerRemindWrap != null) {
            this.headerRemindWrap.setContentDescription(desc);
        }
    }

    private void updateRemindControl() {
        this.styleRemindPill(this.headerRemindBtn, this.headerRemindIcon, this.headerRemindLabel);
    }

    private FrameLayout buildSharePill() {
        FrameLayout btn = new FrameLayout(this);
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(this.ui.glassField(Ui.PILL_RADIUS));
        circle.addView(new Ui.Icon(this, "share", this.ui.text), new FrameLayout.LayoutParams(this.ui.dp(16), this.ui.dp(16), Gravity.CENTER));
        btn.addView(circle, new FrameLayout.LayoutParams(this.ui.dp(38), this.ui.dp(38), Gravity.CENTER));
        this.ui.clickable(btn, android.graphics.Color.TRANSPARENT, Ui.PILL_RADIUS);
        btn.setFocusable(true);
        btn.setContentDescription("Share match summary");
        btn.setTooltipText("Share match summary");
        btn.setOnClickListener(v -> this.shareSummary());
        return btn;
    }

    private void shareSummary() {
        if (this.match == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(EnglishDisplay.text(MatchLabel.of(this.match)));
        String stateLabel = this.match.status.isBlank() ? Rules.stateLabel(this.match.state) : this.match.status;
        if (!stateLabel.isBlank()) sb.append(" · ").append(EnglishDisplay.text(stateLabel));
        sb.append("\n");
        if ("F1".equals(this.match.group)) {
            sb.append(EnglishDisplay.text(this.match.displayTitle()));
        } else if (this.match.hasScore()) {
            sb.append(EnglishDisplay.text(this.match.home))
              .append(" ").append(this.match.displayScore(true))
              .append("–").append(this.match.displayScore(false))
              .append(" ").append(EnglishDisplay.text(this.match.away));
        } else {
            sb.append(EnglishDisplay.text(this.match.home)).append(" vs ").append(EnglishDisplay.text(this.match.away));
        }
        if (this.match.timeConfirmed && this.match.start > 0) {
            sb.append("\n").append(DetailActivity.time(this.match.start, "MMM d, HH:mm")).append(" (Beijing Time)");
        }
        if (!this.match.results.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < Math.min(6, this.match.results.size()); i++) {
                sb.append("\n").append(EnglishDisplay.text(this.match.results.get(i)));
            }
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, sb.toString().trim());
        try {
            this.startActivity(Intent.createChooser(send, "Share match summary"));
        } catch (ActivityNotFoundException ignored) {
            android.widget.Toast.makeText(this, "No share app available", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private FrameLayout buildCompetitionPill() {
        boolean tournament = "cs2".equals(this.match.league) && this.match.eventId.matches("csgo_tt_[0-9]+");
        if (tournament && this.match.eventId.equals(this.getIntent().getStringExtra(EXTRA_PARENT_TOURNAMENT))) return null;
        String label = tournament ? "Bracket" : StandingsActivity.competitionLinkLabel(this.match.league);
        if (label.isBlank()) return null;
        String shortLabel = tournament ? "Tournament" : ("fa".equals(this.match.league) || "efl".equals(this.match.league)) ? "Cup Rounds" : "cs2".equals(this.match.league) ? "Rankings" : "Standings";
        int accent = this.ui.sportAccent(this.match.league, this.match.group);
        LinearLayout pill = this.ui.row();
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(this.ui.dp(38));
        pill.setPadding(this.ui.dp(13), this.ui.dp(7), this.ui.dp(12), this.ui.dp(7));
        Ui.Icon ic = new Ui.Icon(this, tournament ? "bracket" : "trophy", accent);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(this.ui.dp(15), this.ui.dp(15));
        ip.setMarginEnd(this.ui.dp(6));
        pill.addView(ic, ip);
        pill.addView(this.ui.text(shortLabel, 12, this.ui.text, true));
        Ui.Icon chev = new Ui.Icon(this, "chevron", this.ui.muted);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(this.ui.dp(13), this.ui.dp(13));
        cp.setMarginStart(this.ui.dp(4));
        pill.addView(chev, cp);
        pill.setBackground(this.ui.glassField(Ui.PILL_RADIUS));
        FrameLayout wrap = this.buildHitWrap(pill, () -> {
            if (tournament) {
                this.startActivity(new Intent(this, Cs2EventActivity.class)
                    .putExtra("event", this.match.eventId)
                    .putExtra("name", this.match.event)
                    .putExtra("day", this.match.day() == null ? "" : this.match.day().toString()));
            } else {
                this.startActivity(StandingsActivity.forCompetition(this, this.match.league));
            }
        });
        this.ui.clickable(wrap, android.graphics.Color.TRANSPARENT, Ui.PILL_RADIUS);
        wrap.setTag(tournament ? "cs2-tournament-overview" : "match-competition");
        wrap.setContentDescription(shortLabel);
        return wrap;
    }

    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("tab", this.tab);
        state.putString("team", this.teamFilter);
        state.putString("category", this.categoryFilter);
        state.putString("sort", this.sortColumn);
        state.putBoolean("descending", this.descending);
        state.putString("map", this.mapFilter);
        state.putInt("metricsX", this.metricsX);
        state.putInt("eventsLimit", this.eventsLimit);
        state.putInt("playerLimit", this.playerLimit);
        state.putInt("scrollY", this.scroll == null ? this.pendingScrollY : this.scroll.getScrollY());
        ArrayList<String> tableKeys = new ArrayList<>(this.tableScroll.keySet());
        ArrayList<Integer> tableValues = new ArrayList<>();
        for (String key : tableKeys) tableValues.add(this.tableScroll.get(key));
        state.putStringArrayList("table_keys", tableKeys);
        state.putIntegerArrayList("table_scroll", tableValues);
    }

    private void load(boolean force) {
        if (force) {
            Logos.retryFailures();
            this.rendered = "";
        }
        this.handler.removeCallbacks(this.tick);
        if (this.busy || !this.active) {
            this.pendingForce |= force;
            return;
        }
        boolean forced = force || this.pendingForce;
        this.pendingForce = false;
        this.busy = true;
        if (this.status != null) {
            this.status.setText((CharSequence)"Refreshing match details…");
        }
        Match requested = this.match;
        boolean needsCache = this.detail == null;
        this.worker.submit(() -> {
            MatchDetail cached;
            if (needsCache && (cached = this.repository.cached(requested)) != null) {
                this.handler.post(() -> {
                    if (this.isDestroyed()) {
                        return;
                    }
                    this.detail = cached;
                    if (cached.match.updated >= this.match.updated) {
                        this.match = cached.match;
                    }
                    if (this.active) {
                        this.render(true);
                    }
                    this.enrichProfiles(cached);
                });
            }
            MatchDetail next = null;
            String problem = "";
            try {
                next = this.repository.fetch(requested, forced);
            }
            catch (Exception e) {
                problem = Http.friendlyError(e.getMessage());
            }
            MatchDetail result = next;
            String failure = problem;
            this.handler.post(() -> {
                this.busy = false;
                if (this.isDestroyed()) {
                    return;
                }
                if (!this.pendingForce) {
                    this.pullRefresh.finishRefresh();
                }
                this.error = failure;
                int n = this.failures = failure.isEmpty() ? 0 : this.failures + 1;
                if (result != null) {
                    this.detail = result;
                    // The repository may answer from a shared/older cache; never roll the header
                    // back to an older match snapshot.
                    if (result.match.updated >= this.match.updated) {
                        this.match = result.match;
                    }
                }
                if (this.active) {
                    this.render(true);
                    this.resolveWatch();
                    this.enrichProfiles(result != null ? result : this.detail);
                    if (this.pendingForce) {
                        this.load(true);
                        return;
                    }
                    if (RefreshPolicy.incompleteF1(this.detail)) {
                        this.handler.postDelayed(this.tick, RefreshPolicy.retry(RefreshPolicy.SLOW_POLL, this.failures));
                    } else if (!this.match.finalised() && !this.match.cancelled() || !failure.isEmpty()) {
                        long interval = RefreshPolicy.detail(this.match, System.currentTimeMillis());
                        long elapsed = result == null ? 0L : Math.max(0L, System.currentTimeMillis() - result.fetched);
                        this.handler.postDelayed(this.tick, RefreshPolicy.remaining(RefreshPolicy.retry(interval, this.failures), elapsed));
                    } else {
                        // A finished detail is normally frozen, but re-read it once after the
                        // long settled interval so a source correction is not lost forever.
                        long age = result == null ? 0L : Math.max(0L, System.currentTimeMillis() - result.fetched);
                        this.handler.postDelayed(this.tick, Math.max(60_000L, RefreshPolicy.SETTLED_RECHECK - age));
                    }
                }
            });
        });
    }

    private void enrichProfiles(MatchDetail target) {
        if (target == null) return;
        this.repository.enrichProfiles(target, enriched -> this.handler.post(() -> {
            if (!this.active || this.isFinishing() || this.isDestroyed()) return;
            if (enriched == target) return;
            // A cached preview and the network result can be different objects with the same
            // identity/fetch stamp; the enriched result must still replace either one.
            if (this.detail != target && (this.detail == null
                || !enriched.match.id.equals(this.detail.match.id)
                || enriched.fetched != this.detail.fetched)) return;
            this.detail = enriched;
            if (enriched.match.updated >= this.match.updated) this.match = enriched.match;
            this.render(true);
        }));
    }

    private void render(boolean preserve) {
        boolean changed;
        boolean first;
        if (this.isFinishing() || this.isDestroyed()) {
            return;
        }
        if (preserve && (this.fingerDown || SystemClock.uptimeMillis() - this.lastScroll < 200L)) {
            this.handler.removeCallbacks(this.update);
            this.handler.postDelayed(this.update, 200L);
            return;
        }
        first = !this.chromeBuilt;
        if (first) {
            this.buildChrome();
        } else {
            this.updateChrome();
        }
        String key = this.bodyKey();
        long started = SystemClock.uptimeMillis();
        changed = first || !key.equals(this.rendered);
        if (changed) {
            this.rendered = key;
            if (BuildConfig.DEBUG) {
                Log.i((String)"MyScorePerf", (String)("detail body rebuilt tab=" + this.tab + " detail=" + (this.detail != null)));
            }
            this.rebuildBody(preserve);
        } else {
            this.updateStatus();
        }
        if (BuildConfig.DEBUG) {
            Log.i((String)"MyScorePerf", (String)("detail update ms=" + (SystemClock.uptimeMillis() - started) + " rebuilt=" + changed));
        }
    }

    @SuppressLint(value={"ClickableViewAccessibility"})
    private void trackTouch(View view) {
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                this.fingerDown = true;
            } else if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
                this.fingerDown = false;
                this.lastScroll = SystemClock.uptimeMillis();
            }
            return false;
        });
    }

    private void openUrl() {
        if (this.match.url.isBlank()) {
            Sheet.message(this, "Source page", "The source did not provide a page to open.");
            return;
        }
        try {
            this.startActivity(new Intent("android.intent.action.VIEW", Uri.parse((String)this.match.url)));
        }
        catch (ActivityNotFoundException e) {
            Sheet.message(this, "Unable to open source", "No browser is available on this device.");
        }
    }

    private void openWatch() {
        this.watchLauncher.open(this.match);
    }

    private void resolveWatch() {
        if (this.watches == null || this.match == null) {
            return;
        }
        // A result that arrived while paused was intentionally ignored; rebind the cached
        // destination before asking for another upgrade so the header cannot stay stale.
        if (this.headerWatch != null) {
            WatchLinks.Link link = this.watches.link(this.match);
            this.headerWatch.bind(link, this.match.live(), this::openWatch);
            if (this.headerWatchGap != null) this.headerWatchGap.setVisibility(link != null ? View.VISIBLE : View.GONE);
        }
        this.watches.resolve(this.match, () -> {
            if (!this.active || this.isFinishing() || this.isDestroyed()) {
                return;
            }
            if (this.headerWatch != null) {
                WatchLinks.Link link = this.watches.link(this.match);
                this.headerWatch.bind(link, this.match.live(), this::openWatch);
                if (this.headerWatchGap != null) this.headerWatchGap.setVisibility(link != null ? View.VISIBLE : View.GONE);
            }
        });
    }

    private void buildChrome() {
        this.root.removeAllViews();
        this.scroll = new ScrollView((Context)this);
        this.scroll.setFillViewport(true);
        this.scroll.setVerticalScrollBarEnabled(false);
        this.scroll.setOnScrollChangeListener((v, x, sy, ox, oy) -> {
            this.lastScroll = SystemClock.uptimeMillis();
            this.updateStickyTabs();
        });
        this.trackTouch(this.scroll);
        this.content = this.ui.column();
        this.content.setClipChildren(false);
        this.content.setClipToPadding(false);
        this.scroll.addView((View)this.content);
        this.pullRefresh = new PullRefreshLayout(this.ui, this.scroll, "Refresh match details", () -> this.load(true));
        this.root.addView(this.pullRefresh, new LinearLayout.LayoutParams(-1, 0, 1f));
        this.buildScoreHeader();
        this.buildTabs();
        this.chromeBuilt = true;
    }

    private void buildScoreHeader() {
        int accent = this.ui.sportAccent(this.match.league, this.match.group);
        LinearLayout card = this.ui.column();
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(this.ui.heroPanel(accent));
        card.setPadding(this.ui.dp(14.0f), this.ui.dp(12.0f), this.ui.dp(14.0f), this.ui.dp(12.0f));

        LinearLayout heroTop = this.ui.row();
        TextView compBadge = this.ui.eyebrow(displayText(MatchLabel.of(this.match)), accent);
        LinearLayout.LayoutParams cbp = new LinearLayout.LayoutParams(0, -2, 1f);
        cbp.setMarginEnd(this.ui.dp(8));
        heroTop.addView(compBadge, cbp);
        this.headerLivePill = this.ui.liveBadge(displayText(this.match.status.isBlank() ? "LIVE" : this.match.status));
        this.headerLiveText = (TextView) this.headerLivePill.getChildAt(1);
        this.headerLivePill.setVisibility(this.match.live() ? View.VISIBLE : View.GONE);
        heroTop.addView(this.headerLivePill);
        this.headerState = this.ui.badge(displayText(this.match.status.isBlank() ? Rules.stateLabel(this.match.state) : this.match.status), this.ui.tonal, this.ui.muted);
        this.headerState.setVisibility(this.match.live() ? View.GONE : View.VISIBLE);
        heroTop.addView(this.headerState);
        card.addView(heroTop);
        this.ui.gap(card, 10);

        if (this.match.group.equals("F1")) {
            this.headerTitle = this.ui.display(displayText(this.match.displayTitle()), 20, this.ui.text);
            this.headerTitle.setGravity(Gravity.CENTER);
            this.headerTitle.setMaxLines(2);
            this.headerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView((View)this.headerTitle);
            this.ui.gap(card, 6);
            this.headerStart = Ui.singleLine(this.ui.text(this.match.timeConfirmed ? DetailActivity.time(this.match.start, "MMM d · HH:mm") : "Time TBD", 12, this.ui.muted, false));
            this.headerStart.setGravity(Gravity.CENTER);
            card.addView((View)this.headerStart);
        } else if (this.getResources().getConfiguration().fontScale >= 1.5f || this.getResources().getConfiguration().fontScale >= 1.25f && this.ui.contentWidthDp() < 400) {
            this.headerHomeScore = this.stackedTeam(card, true);
            this.ui.gap(card, 10);
            this.headerAwayScore = this.stackedTeam(card, false);
            this.ui.gap(card, 8);
            this.headerStart = Ui.singleLine(this.ui.text(this.match.timeConfirmed ? DetailActivity.time(this.match.start, "MMM d · HH:mm") : "Time TBD", 12, this.ui.muted, false));
            card.addView((View)this.headerStart);
        } else {
            LinearLayout row = this.ui.row();
            row.setGravity(Gravity.TOP);
            LinearLayout homeSide = this.team(true);
            row.addView((View)homeSide, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.05f));
            LinearLayout center = this.ui.column();
            center.setGravity(Gravity.CENTER);
            center.setPadding(0, this.ui.dp(4), 0, 0);
            this.headerScore = this.ui.score(this.match.displayScore(true), this.match.displayScore(false), this.match.hasScore(), 32);
            this.headerScore.setResultColors(this.ui.scoreColor(this.match, true), this.ui.scoreColor(this.match, false));
            center.addView((View)this.headerScore, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
            this.ui.gap(center, 6);
            this.headerStart = Ui.singleLine(this.ui.text(this.match.timeConfirmed ? DetailActivity.time(this.match.start, "MMM d · HH:mm") : "Time TBD", 11, this.ui.muted, false));
            this.headerStart.setGravity(Gravity.CENTER);
            center.addView((View)this.headerStart, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
            row.addView((View)center, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.25f));
            LinearLayout awaySide = this.team(false);
            row.addView((View)awaySide, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.05f));
            card.addView((View)row);
            this.headerHome = (TextView)homeSide.getChildAt(2);
            this.headerAway = (TextView)awaySide.getChildAt(2);
        }
        this.headerScorersHost = this.ui.column();
        this.headerScorersHost.setVisibility(View.GONE);
        card.addView((View)this.headerScorersHost);

        // Integrated Quick Actions row: Remind + Standings/Bracket directly in Match Center hero
        LinearLayout quick = this.ui.row();
        quick.setClipChildren(false);
        quick.setClipToPadding(false);
        this.headerRemindBtn = this.buildRemindPill();
        this.headerRemindIcon = (Ui.Icon) this.headerRemindBtn.getChildAt(0);
        this.headerRemindLabel = (TextView) this.headerRemindBtn.getChildAt(1);
        this.headerRemindWrap = this.buildHitWrap(this.headerRemindBtn, this::toggleSubscription);
        this.headerRemindWrap.setClipChildren(false);
        this.headerRemindWrap.setClipToPadding(false);
        this.headerRemindWrap.setBackground(null);
        LiquidGlass.attachJellyPress(this.headerRemindWrap, this.headerRemindBtn);
        boolean hasRemind = this.canRemindMatch();
        this.headerRemindWrap.setVisibility(hasRemind ? View.VISIBLE : View.GONE);
        this.styleRemindPill(this.headerRemindBtn, this.headerRemindIcon, this.headerRemindLabel);
        FrameLayout compPill = this.buildCompetitionPill();
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (hasRemind) rp.setMarginEnd(this.ui.dp(8));
        quick.addView(this.headerRemindWrap, rp);
        if (compPill != null) {
            LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(0, -2, 1f);
            cpLp.setMarginEnd(this.ui.dp(8));
            quick.addView(compPill, cpLp);
        }
        FrameLayout sharePill = this.buildSharePill();
        quick.addView(sharePill, new LinearLayout.LayoutParams(this.ui.dp(48), this.ui.dp(48)));
        this.ui.gap(card, 10);
        card.addView(quick);

        WatchLinks.Link watch = this.watches.link(this.match);
        this.headerWatchGap = new View((Context)this);
        this.headerWatchGap.setVisibility(watch != null ? View.VISIBLE : View.GONE);
        card.addView(this.headerWatchGap, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(1, this.ui.dp(8.0f)));
        this.headerWatch = this.ui.watchRow();
        this.headerWatch.bind(watch, this.match.live(), this::openWatch);
        card.addView((View)this.headerWatch);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.setMargins(this.ui.dp(16.0f), this.ui.dp(6.0f), this.ui.dp(16.0f), this.ui.dp(4.0f));
        this.content.addView((View)card, (ViewGroup.LayoutParams)cp);
    }

    private TextView stackedTeam(LinearLayout card, boolean home) {
        LinearLayout side = this.team(home);
        TextView name = (TextView)side.getChildAt(2);
        if (home) {
            this.headerHome = name;
        } else {
            this.headerAway = name;
        }
        View crest = side.getChildAt(0);
        side.removeView(crest);
        LinearLayout line = this.ui.row();
        line.addView(crest, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(this.ui.dp(56.0f), this.ui.dp(56.0f)));
        TextView score = this.ui.display(this.match.hasScore() ? this.match.displayScore(home) : "—", 28, this.ui.scoreColor(this.match, home));
        score.setGravity(Gravity.END);
        line.addView((View)score, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        card.addView((View)line);
        name.setGravity(Gravity.START);
        TextView rec = home ? this.headerHomeRecord : this.headerAwayRecord;
        if (rec != null) rec.setGravity(Gravity.START);
        side.setGravity(Gravity.START);
        card.addView((View)side, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        return score;
    }

    private void updateChrome() {
        String stateText = displayText(this.match.status.isBlank() ? Rules.stateLabel(this.match.state) : this.match.status);
        if (this.headerLivePill != null) {
            this.headerLivePill.setVisibility(this.match.live() ? View.VISIBLE : View.GONE);
            if (this.headerLiveText != null) this.headerLiveText.setText(stateText.isBlank() ? "LIVE" : stateText);
        }
        if (this.headerState != null) {
            this.headerState.setVisibility(this.match.live() ? View.GONE : View.VISIBLE);
            this.headerState.setText(stateText);
        }
        if (this.match.group.equals("F1")) {
            if (this.headerTitle != null) {
                this.headerTitle.setText((CharSequence)displayText(this.match.displayTitle()));
            }
            if (this.headerStart != null) {
                this.headerStart.setText(this.match.timeConfirmed ? DetailActivity.time(this.match.start, "MMM d · HH:mm") : "Time TBD");
            }
        } else if (this.headerHome != null) {
            this.headerHome.setText((CharSequence)this.match.home);
            this.headerAway.setText((CharSequence)this.match.away);
            if (this.headerHomeRecord != null) {
                String hr = this.match.homeRecord == null ? "" : this.match.homeRecord;
                this.headerHomeRecord.setText(hr);
                this.headerHomeRecord.setVisibility(hr.isBlank() ? View.GONE : View.VISIBLE);
            }
            if (this.headerAwayRecord != null) {
                String ar = this.match.awayRecord == null ? "" : this.match.awayRecord;
                this.headerAwayRecord.setText(ar);
                this.headerAwayRecord.setVisibility(ar.isBlank() ? View.GONE : View.VISIBLE);
            }
            if (this.headerScore != null) {
                this.headerScore.setScore(this.match.displayScore(true), this.match.displayScore(false), this.match.hasScore());
                this.headerScore.setResultColors(this.ui.scoreColor(this.match, true), this.ui.scoreColor(this.match, false));
            } else if (this.headerHomeScore != null && this.headerAwayScore != null) {
                this.headerHomeScore.setText((CharSequence)this.match.displayScore(true));
                this.headerAwayScore.setText((CharSequence)this.match.displayScore(false));
                this.headerHomeScore.setTextColor(this.ui.scoreColor(this.match, true));
                this.headerAwayScore.setTextColor(this.ui.scoreColor(this.match, false));
            }
            if (this.headerStart != null) {
                this.headerStart.setText((CharSequence)(this.match.timeConfirmed ? DetailActivity.time(this.match.start, "MMM d · HH:mm") : "Time TBD"));
            }
            this.bindHeaderTeam(true);
            this.bindHeaderTeam(false);
        }
        List<MatchDetail.Goal> goals = this.detail == null ? List.of() : this.detail.goals;
        if (!goals.equals(this.headerGoals)
            || !this.match.homeId.equals(this.headerGoalHome) || !this.match.awayId.equals(this.headerGoalAway)) {
            this.headerGoals = goals;
            this.headerGoalHome = this.match.homeId;
            this.headerGoalAway = this.match.awayId;
            this.headerScorersHost.removeAllViews();
            LinearLayout strip = this.ui.goalScorersStrip(this.match, goals);
            if (strip != null) {
                this.ui.gap(this.headerScorersHost, 10);
                this.headerScorersHost.addView(strip);
                this.headerScorersHost.setVisibility(View.VISIBLE);
            } else {
                this.headerScorersHost.setVisibility(View.GONE);
            }
        }
        this.updateRemindControl();
        this.updateTabs();
        this.updateStatus();
    }

    private void bindHeaderTeam(boolean home) {
        Logos.Crest crest = home ? this.headerHomeCrest : this.headerAwayCrest;
        FrameLayout slot = home ? this.headerHomeSlot : this.headerAwaySlot;
        if (crest == null || slot == null) return;
        String name = home ? this.match.home : this.match.away;
        String logo = home ? this.match.homeLogo : this.match.awayLogo;
        String id = home ? this.match.homeId : this.match.awayId;
        Logos.bind(crest, logo, name);
        boolean available = id != null && !id.isBlank();
        slot.setClickable(available);
        slot.setFocusable(available);
        slot.setContentDescription(available ? displayText("View " + name + " schedule") : null);
        slot.setOnClickListener(available ? v -> this.openTeam(home) : null);
    }

    private void updateStatus() {
        if (this.status != null) {
            this.status.setText((CharSequence)this.statusText());
        }
    }

    private String bodyKey() {
        StringBuilder key = new StringBuilder(96).append(this.tab).append(':').append(this.teamFilter).append(':').append(this.categoryFilter).append(':').append(this.mapFilter).append(':').append(this.sortColumn).append(':').append(this.descending).append(':').append(this.eventsLimit).append(':').append(this.playerLimit).append(':').append(this.error).append(':').append(this.match.group);
        key.append(':').append(this.match.eventId);
        if (this.detail == null) {
            key.append(":empty:").append(this.busy);
        } else {
            key.append(':').append(this.detail.bodySignature());
        }
        return key.toString();
    }

    private void rebuildBody(boolean preserve) {
        int y = this.scroll.getScrollY();
        if (!preserve) y = Math.min(y, this.tabStrip.getTop());
        if (this.pendingScrollY >= 0 && this.detail != null) {
            y = this.pendingScrollY;
            this.pendingScrollY = -1;
        }
        LinearLayout previous = this.body;
        this.body = this.ui.column();
        this.body.setPadding(this.ui.dp(16.0f), this.ui.dp(8.0f), this.ui.dp(16.0f), this.ui.dp(24.0f));
        if (previous != null) this.content.removeView(previous);
        this.content.addView(this.body);
        if (this.tabsPinned && this.tabTrack != null) {
            this.tabTrack.setBackdropSource(this.body, this.tabTrack, this.ui.bg);
        }
        this.status = null;
        if (!this.error.isEmpty()) {
            LinearLayout warning = this.panel();
            warning.addView((View)this.ui.text("Update failed · " + this.error + (this.detail == null ? "" : "\nShowing the last saved data"), 13, this.ui.error, false));
            this.ui.gap(warning, 12);
            warning.addView((View)this.ui.button("Reload", false, () -> this.load(true)));
            this.body.addView((View)warning);
            this.ui.gap(this.body, 14);
        }
        if (this.detail == null) {
            this.empty(this.busy ? "Loading match data" : "Match details are unavailable", this.busy ? "Connecting to this match's source." : "Check your connection and reload. The match list keeps its last record.");
        } else if (this.tab.equals("overview")) {
            this.overview();
        } else if (this.tab.equals("stats")) {
            this.statistics();
        } else if (this.tab.equals("events")) {
            this.events();
        } else if (this.match.group.equals("足球")) {
            new FootballLineupView(this.ui, this.detail, this.body).show(this.teamFilter, id -> {
                this.teamFilter = id;
                this.render(true);
                Ui.revealPage(this.body);
            });
        } else if (this.match.group.equals("F1")) {
            this.f1Drivers();
        } else {
            this.roster("lineup");
        }
        if (!(this.detail == null || this.detail.warning.isBlank() || this.match.group.equals("CS2") && !this.tab.equals("overview"))) {
            this.ui.gap(this.body, 16);
            this.body.addView((View)this.ui.text(displayText(this.detail.warning), 12, this.ui.muted, false));
        }
        this.status = Ui.singleLine(this.ui.text(this.statusText(), 11, this.ui.dim, false));
        this.ui.gap(this.body, 14);
        this.body.addView((View)this.status);
        int targetY = y;
        LinearLayout renderedBody = this.body;
        this.scroll.post(() -> {
            if (renderedBody == this.body && this.active) {
                this.scroll.scrollTo(0, targetY);
                this.updateStickyTabs();
            }
        });
    }

    private String statusText() {
        if (this.detail == null) {
            return this.busy ? "Loading details…" : "Details not loaded";
        }
        return (System.currentTimeMillis() - this.detail.fetched > 120000L ? "Cached · " : "") + displayText(this.detail.source) + " · " + DetailActivity.time(this.detail.fetched, "HH:mm:ss");
    }

    private LinearLayout team(boolean home) {
        String name = home ? this.match.home : this.match.away;
        String logo = home ? this.match.homeLogo : this.match.awayLogo;
        String id = home ? this.match.homeId : this.match.awayId;
        LinearLayout side = this.ui.column();
        side.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout slot = new FrameLayout((Context)this);
        Logos.Crest crest = Logos.crest(this.ui, 36, false);
        Logos.bind(crest, logo, name);
        if (home) {
            this.headerHomeCrest = crest;
            this.headerHomeSlot = slot;
        } else {
            this.headerAwayCrest = crest;
            this.headerAwaySlot = slot;
        }
        slot.addView((View)crest.box, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(this.ui.dp(36.0f), this.ui.dp(36.0f), Gravity.CENTER));
        this.ui.clickableDrawable(slot, this.ui.outlined(this.ui.tonal, this.ui.border, 14), 14);
        boolean available = id != null && !id.isBlank();
        slot.setClickable(available);
        slot.setFocusable(available);
        slot.setContentDescription(available ? displayText("View " + name + " schedule") : null);
        slot.setOnClickListener(available ? v -> this.openTeam(home) : null);
        side.addView((View)slot, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(this.ui.dp(50.0f), this.ui.dp(50.0f)));
        this.ui.gap(side, 8);
        TextView text = this.ui.text(name, 13, this.ui.text, true);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        side.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        String record = home ? this.match.homeRecord : this.match.awayRecord;
        TextView rec = Ui.singleLine(this.ui.text(record == null ? "" : record, 11, this.ui.dim, false));
        rec.setGravity(Gravity.CENTER);
        rec.setPadding(0, this.ui.dp(2), 0, 0);
        rec.setVisibility(record == null || record.isBlank() ? View.GONE : View.VISIBLE);
        if (home) this.headerHomeRecord = rec; else this.headerAwayRecord = rec;
        side.addView((View)rec, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        return side;
    }

    private void openTeam(boolean home) {
        Team team = Team.of(this.match, home);
        if (team == null) {
            Sheet.message(this, "Team schedule unavailable", "The source did not provide a complete identity for this team.");
            return;
        }
        this.startActivity(new Intent((Context)this, TeamActivity.class).putExtra("team", team.json().toString()));
    }

    private String lineupName() {
        return switch (this.match.group) {
            case "足球" -> "Lineup";
            case "F1" -> "Drivers";
            case "CS2" -> "Players";
            default -> "Players";
        };
    }

    private void buildTabs() {
        boolean f1 = this.match.group.equals("F1");
        boolean cs = this.match.group.equals("CS2");
        if (cs && this.tab.equals("stats")) {
            this.tab = "lineup";
        }
        if (cs) {
            this.tabKeys = new String[]{"overview", "lineup", "events"};
            this.tabNames = new String[]{"Overview", "Players", "Maps"};
        } else if (f1) {
            this.tabKeys = new String[]{"overview", "lineup", "stats"};
            this.tabNames = new String[]{"Overview", "Drivers", "Results"};
        } else {
            this.tabKeys = new String[]{"overview", "lineup", "stats", "events"};
            this.tabNames = new String[]{"Overview", this.lineupName(), "Stats", "Events"};
        }
        this.tabLabels = new TextView[this.tabKeys.length];
        LiquidGlass.LensBar track = this.ui.segmentedTrack();
        this.tabTrack = track;
        this.tabTrackRestingBg = track.getBackground();
        for (int i = 0; i < this.tabKeys.length; ++i) {
            String key = this.tabKeys[i];
            TextView label = this.ui.tab(this.tabNames[i], this.tab.equals(key), () -> this.selectTab(key));
            label.setPadding(this.ui.dp(6), this.ui.dp(8), this.ui.dp(6), this.ui.dp(8));
            label.setMinWidth(0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2, 1f);
            if (i > 0) lp.setMarginStart(this.ui.dp(4));
            track.addView(label, lp);
            this.tabLabels[i] = label;
        }
        track.setOnSelect(idx -> {
            if (idx >= 0 && idx < this.tabKeys.length) this.selectTab(this.tabKeys[idx]);
        });
        FrameLayout sticky = new FrameLayout(this);
        sticky.setClipChildren(false);
        sticky.setClipToPadding(false);
        sticky.setTranslationZ(this.ui.dp(10));
        HorizontalScrollView segmentScroll = this.ui.scrollableSegments(track);
        segmentScroll.setClipChildren(false);
        segmentScroll.setClipToPadding(false);
        segmentScroll.setPadding(this.ui.dp(16), this.ui.dp(8), this.ui.dp(16), this.ui.dp(8));
        sticky.addView(segmentScroll, new FrameLayout.LayoutParams(-1, -2));
        this.tabStrip = sticky;
        this.tabsPinned = false;
        this.content.addView(this.tabStrip, new LinearLayout.LayoutParams(-1, -2));
        this.updateTabs();
    }

    private void updateStickyTabs() {
        if (this.tabStrip == null || this.scroll == null) return;
        int scrollY = this.scroll.getScrollY();
        int top = this.tabStrip.getTop();
        boolean pinned = scrollY > top;
        this.tabStrip.setTranslationY(pinned ? scrollY - top : 0f);
        if (pinned != this.tabsPinned) {
            this.tabsPinned = pinned;
            if (this.tabTrack != null) {
                if (pinned) {
                    this.tabTrack.setBackground(this.ui.floatingBarBg());
                    this.ui.elevateGlass(this.tabTrack, 14f);
                    this.tabTrack.setBackdropSource(this.body, this.tabTrack, this.ui.bg);
                } else {
                    this.tabTrack.setBackground(this.tabTrackRestingBg);
                    this.tabTrack.setElevation(0f);
                    this.tabTrack.setBackdropSource(null, null, 0);
                }
            }
        }
    }

    private void selectTab(String key) {
        if (this.tab.equals(key)) return;
        this.tab = key;
        this.categoryFilter = "";
        this.sortColumn = "";
        this.metricsX = 0;
        this.playerLimit = 16;
        this.pendingScrollY = -1;
        this.handler.removeCallbacks(this.update);
        this.render(false);
        Ui.revealPage(this.body);
    }

    private void updateTabs() {
        if (this.tab.equals(this.renderedTab)) return;
        this.renderedTab = this.tab;
        for (int i = 0; i < this.tabLabels.length; ++i) {
            boolean on = this.tabKeys[i].equals(this.tab);
            this.ui.selectTab(this.tabLabels[i], on);
            this.tabLabels[i].setContentDescription((CharSequence)(this.tabNames[i] + (on ? ", selected" : "")));
        }
    }

    private LinearLayout panel() {
        LinearLayout card = this.ui.column();
        card.setBackground((Drawable)this.ui.panel());
        card.setPadding(this.ui.dp(16.0f), this.ui.dp(14.0f), this.ui.dp(16.0f), this.ui.dp(14.0f));
        return card;
    }

    private void heading(String text) {
        this.ui.gap(this.body, 16);
        this.body.addView((View)this.ui.eyebrow(displayText(text), this.ui.muted));
        this.ui.gap(this.body, 8);
    }

    private void headingAction(String text, String actionLabel, Runnable action) {
        this.ui.gap(this.body, 12);
        LinearLayout row = this.ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(this.ui.dp(48));
        row.addView(this.ui.eyebrow(displayText(text), this.ui.muted), new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout link = this.ui.row();
        link.setGravity(Gravity.CENTER_VERTICAL);
        link.setMinimumHeight(this.ui.dp(48));
        link.setPadding(this.ui.dp(10), 0, this.ui.dp(4), 0);
        this.ui.clickable(link, android.graphics.Color.TRANSPARENT, Ui.PILL_RADIUS);
        link.setFocusable(true);
        link.addView(Ui.singleLine(this.ui.text(actionLabel, 12, this.ui.action, true)));
        Ui.Icon chev = new Ui.Icon(this, "chevron", this.ui.action);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(this.ui.dp(13), this.ui.dp(13));
        cp.setMarginStart(this.ui.dp(2));
        link.addView(chev, cp);
        link.setOnClickListener(v -> action.run());
        row.addView(link, new LinearLayout.LayoutParams(-2, -2));
        this.body.addView(row);
        this.ui.gap(this.body, 4);
    }

    private void overview() {
        int i;
        if (!this.match.group.equals("CS2")) {
            this.tables("overview");
        }
        if (!this.detail.stats.isEmpty()) {
            if (!this.match.group.equals("CS2") && !this.match.group.equals("F1")) {
                this.headingAction("Key stats", "All stats", () -> this.selectTab("stats"));
            } else {
                this.heading("Key stats");
            }
            LinearLayout card = this.panel();
            this.teamNames(card);
            int statLimit = Math.min(4, this.detail.stats.size());
            for (i = 0; i < statLimit; ++i) {
                this.stat(card, this.detail.stats.get(i), i < statLimit - 1);
            }
            this.body.addView((View)card);
        }
        if (!this.detail.events.isEmpty()) {
            if (!this.match.group.equals("F1") && !this.match.group.equals("CS2")) {
                this.headingAction("Latest events", "All events", () -> this.selectTab("events"));
            } else {
                this.heading("Latest events");
            }
            LinearLayout timeline = this.panel();
            for (i = 0; i < Math.min(5, this.detail.events.size()); ++i) {
                this.event(timeline, this.detail.events.get(i));
            }
            this.body.addView((View)timeline);
        }
        this.information();
        this.sourceLink();
    }


    private Map<String, List<String>> matchFacts() {
        Map<String, List<String>> facts = new LinkedHashMap<>();
        String competition = displayText(MatchLabel.of(this.match));
        for (MatchDetail.Fact f : this.detail.facts) {
            String label = DetailParsers.label(DetailParsers.plain(f.label()));
            if (label.equals("阵容资料版本")) continue;
            label = displayText(label);
            String value = displayText(DetailParsers.plain(f.value()));
            if (value.isBlank()) continue;
            if ("Competition".equals(label) && value.equals(competition)) continue;
            facts.computeIfAbsent(label.isBlank() ? "Information" : label, k -> new ArrayList()).add(value);
        }
        if (!this.match.group.equals("F1") && !this.match.group.equals("CS2") && !facts.containsKey("Venue")) {
            String venue = displayText(DetailParsers.plain(this.match.detail));
            if (!venue.isBlank()) facts.put("Venue", List.of(venue));
        }
        return facts;
    }

    private void information() {
        Map<String, List<String>> facts = this.matchFacts();
        if (facts.isEmpty()) return;
        LinearLayout card = this.panel();
        this.heading("Match information");
        int index = 0;
        for (Map.Entry<String, List<String>> fact : facts.entrySet()) {
            if (index++ > 0) {
                card.addView(this.ui.divider());
            }
            LinearLayout row = this.ui.row();
            row.setGravity(48);
            row.setPadding(0, this.ui.dp(10.0f), 0, this.ui.dp(10.0f));
            TextView label = this.ui.text(fact.getKey(), 12, this.ui.muted, false);
            TextView value = this.ui.text(String.join("\n", new LinkedHashSet<>(fact.getValue())), 13, this.ui.text, false);
            value.setLineSpacing((float)this.ui.dp(4.0f), 1.0f);
            row.addView((View)label, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
            row.addView((View)value, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 2.0f));
            card.addView((View)row);
        }
        this.body.addView((View)card);
    }

    private void sourceLink() {
        if (this.match.url.isBlank()) return;
        this.ui.gap(this.body, 12);
        this.body.addView((View)this.ui.textButton("Open source page", () -> this.openUrl()));
    }

    private void statistics() {
        if (this.match.group.equals("F1")) {
            this.roster("stats");
            return;
        }
        if (!this.detail.stats.isEmpty()) {
            this.heading("Team comparison");
            LinearLayout card = this.panel();
            this.teamNames(card);
            int statCount = this.detail.stats.size();
            for (int i = 0; i < statCount; ++i) {
                this.stat(card, this.detail.stats.get(i), i < statCount - 1);
            }
            this.body.addView((View)card);
        }
        if (!this.tables("stats") && this.detail.stats.isEmpty()) {
            if (this.match.group.equals("CS2")) {
                this.empty("Player data is grouped by overall and map", "Use the Players tab to compare K/D/A, ADR, KAST and source Rating.");
                this.body.addView((View)this.ui.button("View player data", false, () -> this.selectTab("lineup")));
            } else {
                this.empty("Match statistics are not available", this.missing());
            }
        }
    }

    private void f1Drivers() {
        TreeMap<String, List<List<String>>> teams = new TreeMap<>();
        for (MatchDetail.Table table : this.detail.tables) {
            if (!table.tab.equals("lineup")) continue;
            for (List<String> row2 : table.rows) {
                int team = table.columns.indexOf("车队");
                int number = table.columns.indexOf("车号");
                teams.computeIfAbsent(DetailRows.cell(row2, team), key -> new ArrayList()).add(List.of(DetailRows.cell(row2, 0), DetailRows.cell(row2, number)));
            }
        }
        if (teams.isEmpty()) {
            this.empty("Drivers are not available", this.missing());
            return;
        }
        this.body.addView((View)this.ui.text("Teams and drivers", 15, this.ui.text, true));
        this.ui.gap(this.body, 4);
        this.body.addView((View)this.ui.text("Car numbers and this session's entry list", 11, this.ui.muted, false));
        this.ui.gap(this.body, 10);
        LinearLayout left = this.ui.column();
        LinearLayout right = this.ui.column();
        int total = teams.size();
        int split = (total + 1) / 2;
        int teamIndex = 0;
        for (Map.Entry<String, List<List<String>>> entry : teams.entrySet()) {
            LinearLayout column = teamIndex < split ? left : right;
            if (column.getChildCount() > 0) {
                this.ui.gap(column, 10);
            }
            LinearLayout card = this.ui.column();
            card.setBackground((Drawable)this.ui.panel());
            card.setPadding(this.ui.dp(14.0f), this.ui.dp(11.0f), this.ui.dp(14.0f), this.ui.dp(8.0f));
            card.addView((View)Ui.singleLine(this.ui.text(entry.getKey(), 13, this.ui.text, true)));
            this.ui.gap(card, 6);
            card.addView(this.ui.divider());
            List<List<String>> drivers = entry.getValue();
            drivers.sort(Comparator.comparing(row -> row.get(0)));
            for (int d = 0; d < drivers.size(); ++d) {
                if (d > 0) {
                    card.addView(this.ui.divider());
                }
                List<String> driver = drivers.get(d);
                LinearLayout row3 = this.ui.row();
                row3.setPadding(0, this.ui.dp(8.0f), 0, this.ui.dp(8.0f));
                TextView number = Ui.singleLine(this.ui.text(driver.get(1), 13, this.ui.text, true));
                number.setGravity(Gravity.CENTER);
                number.setBackground((Drawable)this.ui.shape(this.ui.tonal, 8));
                number.setPadding(0, this.ui.dp(4.0f), 0, this.ui.dp(4.0f));
                number.setContentDescription((CharSequence)("Car number " + driver.get(1)));
                row3.addView((View)number, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(this.ui.dp(36.0f), -2));
                TextView driverName = Ui.singleLine(this.ui.text(driver.get(0), 14, this.ui.text, true));
                LinearLayout.LayoutParams dnp = new LinearLayout.LayoutParams(0, -2, 1.0f);
                dnp.setMarginStart(this.ui.dp(10.0f));
                row3.addView((View)driverName, (ViewGroup.LayoutParams)dnp);
                card.addView((View)row3);
            }
            column.addView((View)card);
            teamIndex++;
        }
        this.body.addView((View)this.ui.columns(left, right, 260, 12), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
    }

    private void teamNames(LinearLayout card) {
        LinearLayout names = this.ui.row();
        TextView home = Ui.singleLine(this.ui.text(this.match.home, 12, this.ui.primary, true));
        TextView away = Ui.singleLine(this.ui.text(this.match.away, 12, this.ui.info, true));
        away.setGravity(Gravity.END);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        hp.setMarginEnd(this.ui.dp(8));
        names.addView((View)home, (ViewGroup.LayoutParams)hp);
        names.addView((View)away, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        card.addView((View)names);
        this.ui.gap(card, 10);
        card.addView(this.ui.divider());
    }

    private void stat(LinearLayout card, MatchDetail.Stat stat, boolean hasNext) {
        card.addView(this.ui.statComparisonRow(this.statLabel(stat.label()), stat.home(), stat.away()));
        if (hasNext) {
            card.addView(this.ui.divider());
        }
    }

    private String statLabel(String label) {
        if (this.match.group.equals("足球")) {
            return switch (label) {
                case "进球" -> "Goals";
                case "助攻" -> "Assists";
                case "抢断" -> "Tackles";
                case "传球" -> "Passes";
                default -> displayText(label);
            };
        }
        return displayText(label);
    }

    private static String displayText(String value) {
        if (value == null) return "";
        return EnglishDisplay.text(value
            .replace("英超官方 FPL（照片按姓名与出生日期匹配）", "Official Premier League FPL (photos matched by name and date of birth)")
            .replace("英超官方 FPL (照片按姓名与出生日期匹配)", "Official Premier League FPL (photos matched by name and date of birth)"));
    }

    private boolean tables(String key) {
        boolean found = false;
        for (MatchDetail.Table t : this.detail.tables) {
            if (!t.tab.equals(key)) continue;
            this.heading(t.title);
            String scrollKey = key + "|" + t.title;
            int scrollX = this.tableScroll.getOrDefault(scrollKey, 0);
            this.body.addView(new DetailTableView(this.ui)
                .simple(t, x -> {
                    this.tableScroll.put(scrollKey, x);
                    this.lastScroll = SystemClock.uptimeMillis();
                }, scrollX), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
            found = true;
        }
        return found;
    }

    private void roster(String key) {
        if (this.match.group.equals("NBA")) {
            new TeamPanelsView(this.ui, this.detail, this.body).show(this.teamFilter, id -> {
                this.teamFilter = id;
                this.render(true);
                Ui.revealPage(this.body);
            }, this.sortColumn, this.descending, sort -> {
                this.sortColumn = sort.column();
                this.descending = sort.descending();
                this.render(true);
            }, this.metricsX, value -> {
                this.metricsX = value;
                this.lastScroll = SystemClock.uptimeMillis();
            });
            return;
        }
        if (this.match.group.equals("CS2")) {
            new TeamPanelsView(this.ui, this.detail, this.body).show(this.sortColumn, this.descending, sort -> {
                this.sortColumn = sort.column();
                this.descending = sort.descending();
                this.render(true);
            }, this.metricsX, value -> {
                this.metricsX = value;
                this.lastScroll = SystemClock.uptimeMillis();
            });
            return;
        }
        new PlayerStatsView(this.ui, this.detail, this.body).show(key, new PlayerStatsView.Selection(this.teamFilter, this.categoryFilter, this.sortColumn, this.descending), selection -> {
            if (!this.categoryFilter.isBlank() && !selection.category().equals(this.categoryFilter)) {
                this.metricsX = 0;
            }
            if (!selection.team().equals(this.teamFilter) || !selection.category().equals(this.categoryFilter)) {
                this.playerLimit = 16;
            }
            this.teamFilter = selection.team();
            this.categoryFilter = selection.category();
            this.sortColumn = selection.sort();
            this.descending = selection.descending();
            this.render(false);
        }, this.metricsX, value -> {
            this.metricsX = value;
            this.lastScroll = SystemClock.uptimeMillis();
        }, this.playerLimit, () -> {
            this.playerLimit = Math.min(400, this.playerLimit + 24);
            this.render(true);
        });
    }

    private void events() {
        if (this.match.group.equals("CS2")) {
            this.cs2Maps();
            return;
        }
        boolean found = this.tables("events");
        if (!this.detail.events.isEmpty()) {
            this.heading(this.match.group.equals("足球") ? "Key events" : (this.match.group.equals("NFL") ? "Scoring plays" : "Play-by-play"));
            LinearLayout timeline = this.panel();
            for (int i = 0; i < Math.min(this.eventsLimit, this.detail.events.size()); ++i) {
                this.event(timeline, this.detail.events.get(i));
            }
            this.body.addView((View)timeline);
            if (this.detail.events.size() > this.eventsLimit) {
                this.ui.gap(this.body, 12);
                this.body.addView((View)this.ui.button("Load more events · " + (this.detail.events.size() - this.eventsLimit) + " remaining", false, () -> {
                    this.eventsLimit += 50;
                    this.render(true);
                }));
            }
        } else if (!found) {
            this.empty("No events are available", this.missing());
        }
    }

    private void cs2Maps() {
        LinkedHashSet<String> maps = new LinkedHashSet<String>();
        for (MatchDetail.Table table : this.detail.tables) {
            if (!table.tab.equals("lineup") || table.category.isBlank() || table.category.equals("全场") || table.category.equals("伤停") || table.rows.isEmpty()) continue;
            maps.add(table.category);
        }
        if (maps.isEmpty()) {
            this.empty("Map data is not available for this match", this.missing());
            return;
        }
        String selected = maps.contains(this.mapFilter) ? this.mapFilter : (String)maps.iterator().next();
        HorizontalScrollView scroll = new HorizontalScrollView((Context)this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setTag((Object)"cs2-map-filter");
        LinearLayout chips = this.ui.row();
        int index = 0;
        for (String map : maps) {
            String mapText = displayText(map);
            TextView chip = this.ui.chip(mapText, map.equals(selected), () -> {
                this.mapFilter = map;
                this.render(true);
            });
            chip.setTag((Object)"cs2-map-chip");
            chip.setContentDescription((CharSequence)(mapText + (map.equals(selected) ? ", selected" : "")));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            if (index++ > 0) {
                params.setMarginStart(this.ui.dp(8.0f));
            }
            chips.addView((View)chip, (ViewGroup.LayoutParams)params);
            if (!map.equals(selected)) continue;
            chip.post(() -> scroll.scrollTo(Math.max(0, chip.getLeft() - this.ui.dp(8.0f)), 0));
        }
        scroll.addView((View)chips);
        this.body.addView((View)scroll, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        this.ui.gap(this.body, 16);
        MatchDetail.Table halves = null;
        for (MatchDetail.Table table : this.detail.tables) {
            if (!table.tab.equals("events") || !table.title.startsWith(selected + " · ")) continue;
            halves = table;
        }
        String scrollKey = "cs2|" + selected;
        int scrollX = this.tableScroll.getOrDefault(scrollKey, 0);
        new TeamPanelsView(this.ui, this.detail, this.body).scope(selected, this.sortColumn, this.descending, sort -> {
            this.sortColumn = sort.column();
            this.descending = sort.descending();
            this.render(true);
        }, scrollX, x -> {
            this.tableScroll.put(scrollKey, x);
            this.lastScroll = SystemClock.uptimeMillis();
        }, this.scoreCells(halves, this.match.home), this.scoreCells(halves, this.match.away));
        List<String> missing = this.missingMaps(maps);
        if (!missing.isEmpty()) {
            this.ui.gap(this.body, 16);
            TextView note = this.ui.text(String.join((CharSequence)", ", missing) + " have no per-map data", 12, this.ui.muted, false);
            note.setTag((Object)"map-missing");
            this.body.addView((View)note);
        }
        if (!this.detail.events.isEmpty()) {
            this.heading("Play-by-play");
            LinearLayout timeline = this.panel();
            for (int i = 0; i < Math.min(this.eventsLimit, this.detail.events.size()); ++i) {
                this.event(timeline, this.detail.events.get(i));
            }
            this.body.addView((View)timeline);
        }
    }

    private Map<String, String> scoreCells(MatchDetail.Table halves, String team) {
        LinkedHashMap<String, String> cells = new LinkedHashMap<String, String>();
        if (halves == null) {
            return cells;
        }
        int teamColumn = Math.max(0, halves.columns.indexOf("球队"));
        for (List<String> row : halves.rows) {
            int index;
            if (!DetailRows.cell(row, teamColumn).equals(team)) continue;
            int startColumn = halves.columns.indexOf("首开方");
            int tColumn = halves.columns.indexOf("T 方");
            int ctColumn = halves.columns.indexOf("CT 方");
            if (tColumn >= 0 && ctColumn >= 0) {
                String start = startColumn < 0 ? "" : DetailRows.cell(row, startColumn);
                String first = start.equals("CT") ? "CT 方" : "T 方";
                String second = first.equals("T 方") ? "CT 方" : "T 方";
                cells.put(first, DetailRows.cell(row, first.equals("T 方") ? tColumn : ctColumn));
                cells.put(second, DetailRows.cell(row, second.equals("T 方") ? tColumn : ctColumn));
            } else {
                for (String label : new String[]{"上半场", "下半场"}) {
                    index = halves.columns.indexOf(label);
                    if (index < 0) continue;
                    cells.put(label, DetailRows.cell(row, index));
                }
            }
            for (String label : new String[]{"加时", "总分"}) {
                index = halves.columns.indexOf(label);
                if (index < 0) continue;
                cells.put(label, DetailRows.cell(row, index));
            }
        }
        return cells;
    }

    private List<String> missingMaps(Set<String> maps) {
        ArrayList<String> missing = new ArrayList<String>();
        for (MatchDetail.Table score : this.detail.tables) {
            if (!score.tab.equals("overview")) continue;
            int nameColumn = Math.max(0, score.columns.indexOf("地图"));
            int statusColumn = score.columns.indexOf("状态");
            for (List<String> row : score.rows) {
                String name = DetailRows.cell(row, nameColumn).replaceFirst("^\\d+\\s+", "").trim();
                if (name.isBlank() || maps.contains(name) || missing.contains(name) || statusColumn >= 0 && !DetailRows.cell(row, statusColumn).equals("已结束")) continue;
                missing.add(name);
            }
        }
        return missing;
    }

    private void event(LinearLayout timeline, MatchDetail.Event event) {
        if (timeline.getChildCount() > 0) {
            timeline.addView(this.ui.divider());
        }
        LinearLayout row = this.ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, this.ui.dp(10.0f), 0, this.ui.dp(10.0f));
        String title = displayText(DetailParsers.plain(event.title()));
        String text = displayText(DetailParsers.plain(event.text()));
        String combined = (title + " " + text).toLowerCase(java.util.Locale.ROOT);
        int pillBg = this.ui.tonal;
        int pillInk = this.ui.muted;
        if (combined.contains("goal") || combined.contains("touchdown") || combined.contains("penalty scored") || combined.contains("进球")) {
            pillBg = this.ui.primarySoft;
            pillInk = this.ui.primary;
        } else if (combined.contains("red card") || combined.contains("红牌") || combined.contains("sent off")) {
            pillBg = this.ui.errorSoft;
            pillInk = this.ui.error;
        } else if (combined.contains("yellow card") || combined.contains("黄牌")) {
            pillBg = this.ui.warnSoft;
            pillInk = this.ui.warn;
        } else if (combined.contains("substit") || combined.contains("换人")) {
            pillBg = this.ui.infoSoft;
            pillInk = this.ui.info;
        }
        String clockText = displayText(event.time());
        TextView clock = this.ui.badge(clockText.isBlank() ? "•" : clockText, pillBg, pillInk);
        clock.setMinWidth(this.ui.dp(52.0f));
        LinearLayout.LayoutParams clockSlot = new LinearLayout.LayoutParams(-2, -2);
        clockSlot.setMarginEnd(this.ui.dp(12.0f));
        row.addView(clock, clockSlot);
        LinearLayout words = this.ui.column();
        if (!title.isBlank()) {
            words.addView((View)this.ui.text(title, 13, this.ui.text, true));
            this.ui.gap(words, 3);
        }
        if (!text.isBlank()) {
            words.addView((View)this.ui.text(text, 13, title.isBlank() ? this.ui.text : this.ui.muted, false));
        }
        row.addView((View)words, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        timeline.addView((View)row);
    }

    private String missing() {
        return this.match.scheduled() ? "Pre-match data has not been published" : "No data available";
    }

    private void empty(String title, String message) {
        this.ui.gap(this.body, 24);
        LinearLayout card = this.panel();
        card.addView((View)this.ui.text(displayText(title), 18, this.ui.text, true));
        this.ui.gap(card, 10);
        card.addView((View)this.ui.text(displayText(message), 14, this.ui.muted, false));
        this.body.addView((View)card);
    }

    private static String time(long value, String pattern) {
        return Formats.instant(value, pattern, "Not provided");
    }
}
