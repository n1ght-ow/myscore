package cn.myscore.app;

import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Modern editorial match cards for the phone score feed.
 * Competition headers act as direct hub jumps into Standings or CS2 Brackets.
 * Per-card provenance noise is removed in favor of crisp status pills, outcome emphasis, and inline actions.
 */
final class ScoreAdapter extends BaseAdapter {
    interface Host {
        void openMatch(Match match);
        void openTeam(Match match, boolean home);
        default void openCompetition(ScoreRow sectionRow) {}
        void toggleSubscription(Match match);
        void openWatch(Match match);
        WatchLinks.Link watchLink(Match match);
        void resolveEmptySchedule();
        void showSourceStatus();
        boolean isSubscribed(String id);
    }

    private final Ui ui;
    private final Host host;
    private List<ScoreRow> rows = new ArrayList<>();
    private ScoreList list;

    ScoreAdapter(Ui ui, Host host) { this.ui = ui; this.host = host; }
    void attach(ScoreList list) { this.list = list; }

    boolean updateRows(List<ScoreRow> next) {
        boolean same = next.size() == rows.size();
        if (same) {
            for (int i = 0; i < next.size(); i++) {
                if (!next.get(i).key().equals(rows.get(i).key())) { same = false; break; }
            }
        }
        rows = next;
        if (!same || (list != null && list.isLayoutRequested())) { notifyDataSetChanged(); return true; }
        if (list == null) return false;
        int first = list.getFirstVisiblePosition() - list.getHeaderViewsCount();
        for (int i = 0; i < list.getChildCount(); i++) {
            int position = first + i;
            if (position >= 0 && position < rows.size()) getView(position, list.getChildAt(i), list);
        }
        return false;
    }

    @Override public int getCount() { return rows.size(); }
    @Override public ScoreRow getItem(int position) { return rows.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public boolean hasStableIds() { return false; }
    @Override public int getViewTypeCount() { return 6; }
    @Override public int getItemViewType(int position) { return rows.get(position).type; }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        ScoreRow row = rows.get(position);
        switch (row.type) {
            case ScoreRow.LOADING: {
                LinearLayout box = (LinearLayout) convertView;
                if (box == null) {
                    box = ui.column();
                    box.setPadding(0, ui.dp(8), 0, ui.dp(12));
                    TextView label = ui.text("", 12, ui.scheduleMuted, true);
                    label.setGravity(Gravity.CENTER_VERTICAL);
                    label.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(10));
                    box.addView(label, new LinearLayout.LayoutParams(-1, -2));
                    for (int i = 0; i < 3; i++) {
                        Ui.ShimmerBox card = new Ui.ShimmerBox(ui.c, ui.dark);
                        card.setBackground(ui.scheduleCard(false, false));
                        card.setClipToOutline(true);
                        card.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
                        card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                        View meta = new View(ui.c);
                        meta.setBackground(ui.shape(ui.scheduleControl, 6));
                        card.addView(meta, new LinearLayout.LayoutParams(ui.dp(108), ui.dp(10)));
                        ui.gap(card, 14);
                        for (int r = 0; r < 2; r++) {
                            if (r > 0) ui.gap(card, 12);
                            LinearLayout rowLine = ui.row();
                            View crest = new View(ui.c);
                            crest.setBackground(ui.shape(ui.scheduleControl, 8));
                            rowLine.addView(crest, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
                            View nameBar = new View(ui.c);
                            nameBar.setBackground(ui.shape(ui.scheduleControl, 6));
                            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ui.dp(12), 1f);
                            np.setMarginStart(ui.dp(12));
                            np.setMarginEnd(ui.dp(r == 0 ? 48 : 72));
                            rowLine.addView(nameBar, np);
                            View scoreBar = new View(ui.c);
                            scoreBar.setBackground(ui.shape(ui.scheduleControl, 6));
                            rowLine.addView(scoreBar, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(16)));
                            card.addView(rowLine);
                        }
                        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
                        if (i > 0) cp.topMargin = ui.dp(8);
                        box.addView(card, cp);
                    }
                }
                ((TextView) box.getChildAt(0)).setText(row.text);
                return box;
            }
            case ScoreRow.SECTION: {
                Object tag = convertView == null ? null : convertView.getTag();
                SectionHolder holder = tag instanceof SectionHolder ? (SectionHolder) tag : new SectionHolder();
                holder.root.setTag(holder);
                holder.bind(row);
                return holder.root;
            }
            case ScoreRow.FAILURE: {
                LinearLayout box = (LinearLayout) convertView;
                if (box == null) {
                    box = ui.column();
                    box.setPadding(0, ui.dp(4), 0, ui.dp(12));
                    LinearLayout banner = ui.row();
                    banner.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
                    ui.clickableDrawable(banner, ui.outlined(ui.errorSoft, Ui.alpha(ui.error, 90), Ui.CARD_RADIUS), Ui.CARD_RADIUS);
                    banner.setFocusable(true);
                    banner.setOnClickListener(v -> host.showSourceStatus());
                    banner.addView(new Ui.Icon(ui.c, "info", ui.error), new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
                    TextView msg = ui.text("", 13, ui.error, true);
                    LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -2, 1);
                    mp.setMarginStart(ui.dp(10));
                    banner.addView(msg, mp);
                    banner.addView(new Ui.Icon(ui.c, "chevron", ui.error), new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
                    box.addView(banner);
                }
                LinearLayout banner = (LinearLayout) box.getChildAt(0);
                ((TextView) banner.getChildAt(1)).setText(row.text);
                return box;
            }
            case ScoreRow.EMPTY: {
                Object tag = convertView == null ? null : convertView.getTag();
                EmptyHolder holder = tag instanceof EmptyHolder ? (EmptyHolder) tag : new EmptyHolder();
                holder.root.setTag(holder);
                holder.root.bind(row);
                return holder.root;
            }
            case ScoreRow.F1: {
                Object tag = convertView == null ? null : convertView.getTag();
                F1Holder holder = tag instanceof F1Holder ? (F1Holder) tag : new F1Holder();
                holder.root.setTag(holder);
                holder.bind(row);
                return holder.root;
            }
            default: {
                Object tag = convertView == null ? null : convertView.getTag();
                MatchHolder holder = tag instanceof MatchHolder ? (MatchHolder) tag : new MatchHolder();
                holder.root.setTag(holder);
                holder.bind(row);
                return holder.root;
            }
        }
    }

    private void text(TextView view, String value) {
        String shown = EnglishDisplay.text(value);
        if (!shown.contentEquals(view.getText())) view.setText(shown);
    }

    private void bindStatus(View dot, TextView label, Match m) {
        if (m.live()) {
            dot.setVisibility(View.VISIBLE);
            String clock = !m.status.isBlank() ? m.status : "LIVE";
            text(label, clock);
            label.setTextColor(ui.live);
        } else if (m.scheduled()) {
            dot.setVisibility(View.GONE);
            text(label, m.timeConfirmed ? m.time() : "TBD");
            label.setTextColor(ui.text);
        } else if (m.cancelled()) {
            dot.setVisibility(View.GONE);
            text(label, Rules.stateLabel(m.state));
            label.setTextColor(ui.error);
        } else if ("delayed".equals(m.state)) {
            dot.setVisibility(View.GONE);
            text(label, Rules.stateLabel(m.state));
            label.setTextColor(ui.warn);
        } else {
            dot.setVisibility(View.GONE);
            text(label, Rules.stateLabel(m.state));
            label.setTextColor(ui.scheduleMuted);
        }
    }

    private FrameLayout crestSlot(Logos.Crest crest) {
        FrameLayout slot = new FrameLayout(ui.c);
        FrameLayout frame = new FrameLayout(ui.c);
        frame.setBackground(ui.shape(ui.scheduleControl, 10));
        frame.addView(crest.box, new FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER));
        slot.addView(frame, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.START | Gravity.CENTER_VERTICAL));
        ui.clickable(slot, Color.TRANSPARENT, 12);
        return slot;
    }

    private void teamSlot(FrameLayout slot, String id, String name, boolean home, Match m) {
        boolean available = id != null && !id.isBlank();
        slot.setClickable(available);
        slot.setFocusable(available);
        slot.setContentDescription(available ? "View " + EnglishDisplay.text(name) + " schedule" : null);
        slot.setOnClickListener(available ? v -> host.openTeam(m, home) : null);
    }

    private void bindActionPills(LinearLayout bar, LinearLayout watchBtn, Ui.Icon watchIcon, TextView watchLabel,
                                 FrameLayout remindWrap, LinearLayout remindBtn, Ui.Icon remindIcon, TextView remindLabel, Match m) {
        WatchLinks.Link link = host.watchLink(m);
        boolean canWatch = link != null;
        boolean subscribed = host.isSubscribed(m.id);
        boolean canSubscribe = CloudPushSync.canSubscribe(m) || subscribed;

        if (canWatch) {
            boolean activeLive = m.live() && link.kind != WatchLinks.Kind.PENDING && link.kind != WatchLinks.Kind.REPLAY;
            int tint = activeLive && ui.dark ? ui.live : ui.scheduleAccent;
            watchBtn.setVisibility(View.VISIBLE);
            watchIcon.set(link.kind.icon, tint);
            text(watchLabel, link.shortProvider + " · " + link.kind.label);
            watchLabel.setTextColor(tint);
            ui.clickable(watchBtn, Color.TRANSPARENT, 8);
            watchBtn.setContentDescription(EnglishDisplay.watchTitle(link) + ", opens in " + EnglishDisplay.text(link.provider));
            watchBtn.setOnClickListener(v -> host.openWatch(m));
        } else {
            watchBtn.setVisibility(View.GONE);
        }

        if (canSubscribe) {
            remindWrap.setVisibility(View.VISIBLE);
            int ink = subscribed ? ui.onAction : ui.text;
            String prevKey = remindWrap.getTag() instanceof String s ? s : null;
            String nextKey = m.id + ":" + (subscribed ? "1" : "0");
            boolean sameMatch = prevKey != null && prevKey.startsWith(m.id + ":");
            boolean stateChanged = sameMatch && !prevKey.equals(nextKey);
            remindWrap.setTag(nextKey);
            if (stateChanged) {
                remindIcon.setAnimated(subscribed ? "bell-check" : "bell", ink, subscribed);
                Ui.swapText(remindLabel, subscribed ? "Saved" : "Remind");
            } else {
                remindIcon.set(subscribed ? "bell-check" : "bell", ink);
                text(remindLabel, subscribed ? "Saved" : "Remind");
            }
            remindLabel.setTextColor(ink);
            remindBtn.setBackground(subscribed
                ? ui.glassTinted(ui.action, Ui.PILL_RADIUS)
                : ui.glassField(Ui.PILL_RADIUS));
            remindWrap.setSelected(subscribed);
            String title = EnglishDisplay.text(m.displayTitle());
            remindWrap.setContentDescription(subscribed ? "Remove alert for " + title : "Set alert for " + title);
            remindWrap.setOnClickListener(v -> host.toggleSubscription(m));
        } else {
            remindWrap.setTag(null);
            remindWrap.setVisibility(View.GONE);
        }

        bar.setVisibility(canWatch || canSubscribe ? View.VISIBLE : View.GONE);
    }

    private final class SectionHolder {
        final LinearLayout root, actionPill;
        final View accentBar;
        final TextView title, countBadge, liveTag, actionText;
        ScoreRow row;

        SectionHolder() {
            root = ui.row();
            root.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));

            accentBar = new View(ui.c);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ui.dp(3.5f), ui.dp(16));
            barLp.setMarginEnd(ui.dp(9));
            root.addView(accentBar, barLp);

            title = ui.text("", 14, ui.text, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

            liveTag = ui.badge("LIVE", ui.liveSoft, ui.live);
            LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(-2, -2);
            liveLp.setMarginStart(ui.dp(6));
            root.addView(liveTag, liveLp);

            countBadge = ui.text("", 12, ui.scheduleMuted, true);
            LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(-2, -2);
            countLp.setMarginStart(ui.dp(8));
            root.addView(countBadge, countLp);

            actionPill = ui.row();
            actionPill.setPadding(ui.dp(10), ui.dp(5), ui.dp(8), ui.dp(5));
            actionPill.setMinimumHeight(ui.dp(48));
            ui.clickable(actionPill, Color.TRANSPARENT, 8);
            actionText = ui.text("", 11, ui.scheduleAccent, true);
            actionPill.addView(actionText);
            Ui.Icon chev = new Ui.Icon(ui.c, "chevron", ui.muted);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13));
            chevLp.setMarginStart(ui.dp(2));
            actionPill.addView(chev, chevLp);
            actionPill.setFocusable(true);
            actionPill.setOnClickListener(v -> { if (row != null) host.openCompetition(row); });
            LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-2, -2);
            actLp.setMarginStart(ui.dp(8));
            root.addView(actionPill, actLp);
        }

        void bind(ScoreRow value) {
            row = value;
            boolean isLiveSection = value.text != null && value.text.startsWith("Live");
            int accent = isLiveSection ? ui.live : ui.sportAccent(value.leagueId, value.sportGroup);
            accentBar.setBackground(ui.shape(accent, 2));
            text(title, value.text);
            title.setTextColor(isLiveSection ? ui.live : ui.text);
            if (value.liveCount > 0 && !isLiveSection) {
                liveTag.setText(value.liveCount + " LIVE");
                liveTag.setVisibility(View.VISIBLE);
            } else {
                liveTag.setVisibility(View.GONE);
            }
            if (value.count > 0) {
                countBadge.setText(String.valueOf(value.count));
                countBadge.setVisibility(View.VISIBLE);
            } else {
                countBadge.setVisibility(View.GONE);
            }
            if (value.actionLabel != null && !value.actionLabel.isEmpty()) {
                text(actionText, value.actionLabel);
                actionPill.setVisibility(View.VISIBLE);
            } else {
                actionPill.setVisibility(View.GONE);
            }
        }
    }

    private final class MatchHolder {
        final LinearLayout root, card, statusPill, actionBar, watchBtn, remindBtn;
        final FrameLayout remindWrap;
        final View accentDot;
        final Ui.LiveDot statusDot;
        final TextView contextLabel, statusLabel, home, away, homeRecord, awayRecord, homeScore, awayScore, stale, watchLabel, remindLabel;
        final Logos.Crest homeCrest, awayCrest;
        final FrameLayout homeSlot, awaySlot;
        final Ui.Icon watchIcon, remindIcon;
        Match match;
        boolean liveStyled;
        String lastMatchId = "", lastHomeScore = "", lastAwayScore = "";

        MatchHolder() {
            root = ui.column();
            root.setPadding(0, 0, 0, ui.dp(8));

            card = ui.column();
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8));
            ui.clickableDrawable(card, ui.scheduleCard(false, false), Ui.CARD_RADIUS);
            card.setFocusable(true);
            card.setOnClickListener(v -> { if (match != null) host.openMatch(match); });

            // Top context strip: non-redundant context on left, status pill on right
            LinearLayout metaRow = ui.row();
            accentDot = new View(ui.c);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
            dotLp.setMarginEnd(ui.dp(7));
            metaRow.addView(accentDot, dotLp);

            contextLabel = ui.text("", 12, ui.scheduleMuted, false);
            metaRow.addView(contextLabel, new LinearLayout.LayoutParams(0, -2, 1f));

            statusPill = ui.row();
            statusDot = new Ui.LiveDot(ui.c, ui.live);
            LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(ui.dp(10), ui.dp(10));
            sdLp.setMarginEnd(ui.dp(3));
            statusPill.addView(statusDot, sdLp);
            statusLabel = Ui.singleLine(ui.text("", 11, ui.text, true));
            statusPill.addView(statusLabel);
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
            pillLp.setMarginStart(ui.dp(8));
            metaRow.addView(statusPill, pillLp);
            card.addView(metaRow);
            ui.gap(card, 8);

            // Home row
            LinearLayout homeRow = ui.row();
            homeCrest = Logos.crest(ui, 24, false);
            homeSlot = crestSlot(homeCrest);
            homeRow.addView(homeSlot, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            home = ui.text("", 15, ui.text, true);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, -2, 1f);
            homeRow.addView(home, hp);
            homeRecord = Ui.singleLine(ui.text("", 11, ui.scheduleMuted, false));
            homeRecord.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hrp = new LinearLayout.LayoutParams(-2, -2);
            hrp.setMarginStart(ui.dp(8));
            homeRow.addView(homeRecord, hrp);
            int scoreColW = ui.scoreColumnWidth(20);
            homeScore = Ui.singleLine(ui.display("—", 20, ui.text));
            homeScore.setMinWidth(scoreColW);
            homeScore.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hsp = new LinearLayout.LayoutParams(-2, -2);
            hsp.setMarginStart(ui.dp(10));
            homeRow.addView(homeScore, hsp);
            card.addView(homeRow);

            // Away row
            LinearLayout awayRow = ui.row();
            awayCrest = Logos.crest(ui, 24, false);
            awaySlot = crestSlot(awayCrest);
            awayRow.addView(awaySlot, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            away = ui.text("", 15, ui.text, true);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, -2, 1f);
            awayRow.addView(away, ap);
            awayRecord = Ui.singleLine(ui.text("", 11, ui.scheduleMuted, false));
            awayRecord.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams arp = new LinearLayout.LayoutParams(-2, -2);
            arp.setMarginStart(ui.dp(8));
            awayRow.addView(awayRecord, arp);
            awayScore = Ui.singleLine(ui.display("—", 20, ui.text));
            awayScore.setMinWidth(scoreColW);
            awayScore.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams asp = new LinearLayout.LayoutParams(-2, -2);
            asp.setMarginStart(ui.dp(10));
            awayRow.addView(awayScore, asp);
            card.addView(awayRow);

            // Action bar (Watch left, Remind ALWAYS pinned right via flexible spacer)
            actionBar = ui.row();
            actionBar.setClipChildren(false);
            actionBar.setClipToPadding(false);
            actionBar.setPadding(0, ui.dp(4), 0, 0);
            watchBtn = ui.row();
            watchBtn.setPadding(0, ui.dp(4), ui.dp(8), ui.dp(4));
            watchBtn.setMinimumHeight(ui.dp(48));
            watchBtn.setFocusable(true);
            watchIcon = new Ui.Icon(ui.c, "play", ui.primary);
            LinearLayout.LayoutParams wiLp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
            wiLp.setMarginEnd(ui.dp(6));
            watchBtn.addView(watchIcon, wiLp);
            watchLabel = ui.text("", 12, ui.scheduleAccent, true);
            watchBtn.addView(watchLabel);
            LinearLayout.LayoutParams wbLp = new LinearLayout.LayoutParams(-2, -2);
            wbLp.setMarginEnd(ui.dp(8));
            actionBar.addView(watchBtn, wbLp);
            actionBar.addView(new View(ui.c), new LinearLayout.LayoutParams(0, 1, 1f));

            remindBtn = ui.row();
            remindBtn.setGravity(Gravity.CENTER_VERTICAL);
            remindBtn.setMinimumHeight(ui.dp(32));
            remindBtn.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            remindIcon = new Ui.Icon(ui.c, "bell", ui.muted);
            LinearLayout.LayoutParams riLp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
            riLp.setMarginEnd(ui.dp(6));
            remindBtn.addView(remindIcon, riLp);
            remindLabel = ui.text("Remind", 12, ui.scheduleMuted, true);
            remindBtn.addView(remindLabel);
            remindWrap = new FrameLayout(ui.c);
            remindWrap.setMinimumHeight(ui.dp(48));
            remindWrap.setFocusable(true);
            remindWrap.setClipChildren(false);
            remindWrap.setClipToPadding(false);
            remindWrap.addView(remindBtn, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            remindWrap.setBackground(null);
            LiquidGlass.attachJellyPress(remindWrap, remindBtn);
            actionBar.addView(remindWrap, new LinearLayout.LayoutParams(-2, -2));
            card.addView(actionBar);

            stale = Ui.singleLine(ui.text("Live signal delayed · pull to refresh", 11, ui.warn, false));
            stale.setPadding(0, ui.dp(6), 0, 0);
            stale.setVisibility(View.GONE);
            card.addView(stale);

            root.addView(card);
        }

        void bind(ScoreRow row) {
            Match m = row.match;
            match = m;
            boolean live = m.live();
            if (live != liveStyled) {
                liveStyled = live;
                ui.clickableDrawable(card, ui.scheduleCard(live, false), Ui.CARD_RADIUS);
            }
            accentDot.setBackground(ui.shape(ui.sportAccent(m.league, m.group), Ui.PILL_RADIUS));
            String meta = cardContext(m, row.hideCompetition);
            text(contextLabel, meta);
            accentDot.setVisibility(row.hideCompetition ? View.GONE : View.VISIBLE);
            bindStatus(statusDot, statusLabel, m);

            text(home, m.home);
            text(away, m.away);

            boolean hasRecords = !m.homeRecord.isEmpty() || !m.awayRecord.isEmpty();
            text(homeRecord, m.homeRecord);
            text(awayRecord, m.awayRecord);
            homeRecord.setVisibility(hasRecords ? View.VISIBLE : View.GONE);
            awayRecord.setVisibility(hasRecords ? View.VISIBLE : View.GONE);

            int homeOutcome = m.outcome(true);
            int awayOutcome = m.outcome(false);
            home.setTextColor(m.finalised() && homeOutcome < 0 ? ui.muted : ui.text);
            away.setTextColor(m.finalised() && awayOutcome < 0 ? ui.muted : ui.text);

            boolean showScore = m.hasScore();
            String nextHomeScore = showScore ? m.displayScore(true) : "–";
            String nextAwayScore = showScore ? m.displayScore(false) : "–";
            boolean sameMatch = m.id.equals(lastMatchId);
            boolean homeChanged = sameMatch && live && showScore && !nextHomeScore.equals(lastHomeScore) && !lastHomeScore.isEmpty();
            boolean awayChanged = sameMatch && live && showScore && !nextAwayScore.equals(lastAwayScore) && !lastAwayScore.isEmpty();
            lastMatchId = m.id;
            lastHomeScore = nextHomeScore;
            lastAwayScore = nextAwayScore;

            text(homeScore, nextHomeScore);
            text(awayScore, nextAwayScore);
            homeScore.setTextColor(!showScore ? ui.dim : live ? ui.live : homeOutcome > 0 ? ui.primary : homeOutcome < 0 ? ui.muted : ui.text);
            awayScore.setTextColor(!showScore ? ui.dim : live ? ui.live : awayOutcome > 0 ? ui.primary : awayOutcome < 0 ? ui.muted : ui.text);
            if (homeChanged) flashScore(homeScore);
            if (awayChanged) flashScore(awayScore);

            boolean staleNow = live && System.currentTimeMillis() - m.updated > 120_000;
            stale.setVisibility(staleNow ? View.VISIBLE : View.GONE);

            Logos.bind(homeCrest, m.homeLogo, m.home);
            Logos.bind(awayCrest, m.awayLogo, m.away);
            teamSlot(homeSlot, m.homeId, m.home, true, m);
            teamSlot(awaySlot, m.awayId, m.away, false, m);

            bindActionPills(actionBar, watchBtn, watchIcon, watchLabel, remindWrap, remindBtn, remindIcon, remindLabel, m);
        }
    }

    static String cardContext(Match m, boolean hideCompetition) {
        if (!hideCompetition) {
            String meta = MatchLabel.of(m);
            if (!m.scheduled() && m.timeConfirmed && !m.time().isBlank()) {
                meta = meta + " · " + m.time();
            }
            return meta;
        }
        String extra = "";
        if ("CS2".equals(m.group)) {
            extra = m.detail == null ? "" : m.detail.trim();
            if (!m.event.isEmpty() && extra.startsWith(m.event)) {
                extra = extra.substring(m.event.length()).replaceFirst("^\\s*·\\s*", "").trim();
            }
        } else if (!"F1".equals(m.group)) {
            extra = m.detail == null ? "" : m.detail.trim();
        }
        if (!m.scheduled() && m.timeConfirmed && !m.time().isBlank()) {
            return extra.isEmpty() ? m.time() : m.time() + " · " + extra;
        }
        return extra;
    }

    static String cleanDriver(String raw) {
        if (raw == null) return "";
        return raw.replaceFirst("^\\d+\\.\\s*", "").trim();
    }

    private final class F1Holder {
        final LinearLayout root, card, statusPill, podiumBox, actionBar, watchBtn, remindBtn;
        final FrameLayout remindWrap;
        final LinearLayout[] podiumRows = new LinearLayout[3];
        final TextView[] podiumNames = new TextView[3];
        final View accentDot;
        final Ui.LiveDot statusDot;
        final TextView sessionLabel, statusLabel, title, stale, watchLabel, remindLabel;
        final Ui.Icon watchIcon, remindIcon;
        Match match;
        boolean liveStyled;

        F1Holder() {
            root = ui.column();
            root.setPadding(0, 0, 0, ui.dp(10));
            card = ui.column();
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            ui.clickableDrawable(card, ui.scheduleCard(false, false), Ui.CARD_RADIUS);
            card.setFocusable(true);
            card.setOnClickListener(v -> { if (match != null) host.openMatch(match); });

            LinearLayout metaRow = ui.row();
            accentDot = new View(ui.c);
            accentDot.setBackground(ui.shape(ui.sportAccent("f1", "F1"), Ui.PILL_RADIUS));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
            dotLp.setMarginEnd(ui.dp(7));
            metaRow.addView(accentDot, dotLp);

            sessionLabel = Ui.singleLine(ui.text("", 12, ui.muted, true));
            metaRow.addView(sessionLabel, new LinearLayout.LayoutParams(0, -2, 1f));

            statusPill = ui.row();
            statusDot = new Ui.LiveDot(ui.c, ui.live);
            LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(ui.dp(10), ui.dp(10));
            sdLp.setMarginEnd(ui.dp(3));
            statusPill.addView(statusDot, sdLp);
            statusLabel = Ui.singleLine(ui.text("", 11, ui.text, true));
            statusPill.addView(statusLabel);
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(-2, -2);
            spLp.setMarginStart(ui.dp(8));
            metaRow.addView(statusPill, spLp);
            card.addView(metaRow);
            ui.gap(card, 8);

            title = ui.display("", 16, ui.text);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(title);

            podiumBox = ui.column();
            podiumBox.setPadding(0, ui.dp(8), 0, 0);
            int[] medalColors = {
                ui.zoneColor(ScoreFeedOrganizer.Zone.PODIUM_GOLD),
                ui.zoneColor(ScoreFeedOrganizer.Zone.PODIUM_SILVER),
                ui.zoneColor(ScoreFeedOrganizer.Zone.PODIUM_BRONZE)
            };
            for (int i = 0; i < 3; i++) {
                LinearLayout pRow = ui.row();
                pRow.setPadding(0, ui.dp(i == 0 ? 0 : 4), 0, 0);
                TextView pos = Ui.singleLine(ui.text("P" + (i + 1), 10, medalColors[i], true));
                pos.setGravity(Gravity.CENTER);
                pos.setBackground(ui.outlined(Ui.alpha(medalColors[i], ui.dark ? 34 : 26), Ui.alpha(medalColors[i], 90), 6));
                pos.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
                LinearLayout.LayoutParams posLp = new LinearLayout.LayoutParams(ui.dp(30), -2);
                posLp.setMarginEnd(ui.dp(8));
                pRow.addView(pos, posLp);
                TextView driver = Ui.singleLine(ui.text("", 13, i == 0 ? ui.text : ui.muted, i == 0));
                pRow.addView(driver, new LinearLayout.LayoutParams(0, -2, 1f));
                podiumRows[i] = pRow;
                podiumNames[i] = driver;
                podiumBox.addView(pRow);
            }
            card.addView(podiumBox);

            actionBar = ui.row();
            actionBar.setClipChildren(false);
            actionBar.setClipToPadding(false);
            actionBar.setPadding(0, ui.dp(10), 0, 0);
            watchBtn = ui.row();
            watchBtn.setVisibility(View.GONE);
            watchIcon = new Ui.Icon(ui.c, "play", ui.primary);
            watchLabel = Ui.singleLine(ui.text("", 12, ui.primary, true));
            watchBtn.addView(watchIcon);
            watchBtn.addView(watchLabel);
            actionBar.addView(watchBtn);
            actionBar.addView(new View(ui.c), new LinearLayout.LayoutParams(0, 1, 1f));

            remindBtn = ui.row();
            remindBtn.setGravity(Gravity.CENTER_VERTICAL);
            remindBtn.setMinimumHeight(ui.dp(32));
            remindBtn.setPadding(ui.dp(11), ui.dp(5), ui.dp(12), ui.dp(5));
            remindIcon = new Ui.Icon(ui.c, "bell", ui.muted);
            LinearLayout.LayoutParams riLp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
            riLp.setMarginEnd(ui.dp(6));
            remindBtn.addView(remindIcon, riLp);
            remindLabel = Ui.singleLine(ui.text("Remind", 12, ui.text, true));
            remindBtn.addView(remindLabel);
            remindWrap = new FrameLayout(ui.c);
            remindWrap.setMinimumHeight(ui.dp(48));
            remindWrap.setFocusable(true);
            remindWrap.setClipChildren(false);
            remindWrap.setClipToPadding(false);
            remindWrap.addView(remindBtn, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            remindWrap.setBackground(null);
            LiquidGlass.attachJellyPress(remindWrap, remindBtn);
            actionBar.addView(remindWrap);
            card.addView(actionBar);

            stale = Ui.singleLine(ui.text("Live signal delayed · pull to refresh", 11, ui.warn, false));
            stale.setPadding(0, ui.dp(6), 0, 0);
            stale.setVisibility(View.GONE);
            card.addView(stale);
            root.addView(card);
        }

        void bind(ScoreRow row) {
            Match m = row.match;
            match = m;
            boolean live = m.live();
            if (live != liveStyled) {
                liveStyled = live;
                ui.clickableDrawable(card, ui.scheduleCard(live, false), Ui.CARD_RADIUS);
            }
            String rawTitle = m.displayTitle();
            String gpTitle = rawTitle;
            String session = "";
            int sep = rawTitle.lastIndexOf(" · ");
            if (sep > 0 && sep + 3 < rawTitle.length()) {
                gpTitle = rawTitle.substring(0, sep).trim();
                session = rawTitle.substring(sep + 3).trim();
            }
            String top = row.hideCompetition ? (session.isEmpty() ? (m.timeConfirmed ? m.time() : "Formula 1") : session)
                : (session.isEmpty() ? MatchLabel.of(m) : "F1 · " + session);
            text(sessionLabel, top);
            bindStatus(statusDot, statusLabel, m);
            text(title, gpTitle);
            boolean anyPodium = !m.results.isEmpty();
            podiumBox.setVisibility(anyPodium ? View.VISIBLE : View.GONE);
            for (int i = 0; i < 3; i++) {
                boolean has = i < m.results.size();
                podiumRows[i].setVisibility(has ? View.VISIBLE : View.GONE);
                if (has) text(podiumNames[i], cleanDriver(m.results.get(i)));
            }
            stale.setVisibility(live && System.currentTimeMillis() - m.updated > 120_000 ? View.VISIBLE : View.GONE);
            bindActionPills(actionBar, watchBtn, watchIcon, watchLabel, remindWrap, remindBtn, remindIcon, remindLabel, m);
        }
    }

    private static void flashScore(TextView scoreView) {
        if (scoreView == null || !android.animation.ValueAnimator.areAnimatorsEnabled()) return;
        scoreView.animate().cancel();
        scoreView.setScaleX(1.22f);
        scoreView.setScaleY(1.22f);
        scoreView.animate().scaleX(1f).scaleY(1f).setDuration(320L)
            .setInterpolator(new android.view.animation.OvershootInterpolator(1.3f))
            .start();
    }

    private final class EmptyHolder {
        final Ui.ScheduleEmpty root;
        EmptyHolder() { root = ui.new ScheduleEmpty(host::resolveEmptySchedule); }
    }
}
