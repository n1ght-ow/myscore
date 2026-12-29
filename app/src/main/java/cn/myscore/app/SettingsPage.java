package cn.myscore.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * Encapsulated Settings destination: alerts hub, appearance/feed preferences,
 * competition bar ordering, cloud push configuration/diagnostics, and updates.
 */
final class SettingsPage {
    interface Host {
        boolean snapshotFailed();
        String groupMode();
        void setGroupMode(String mode);
        List<String> competitionOrder();
        void applyCompetitionOrder(List<String> order);
        void onSubscriptionsChanged();
        void onSettingsChanged();
        void showSourceStatus();
        void recreateForTheme();
        void syncNow();
        void runCloudPushSync();
    }

    private final Activity activity;
    private final Ui ui;
    private final SharedPreferences prefs;
    private final Host host;

    SettingsPage(Activity activity, Ui ui, SharedPreferences prefs, Host host) {
        this.activity = activity;
        this.ui = ui;
        this.prefs = prefs;
        this.host = host;
    }

    void renderInto(LinearLayout body) {
        // Hero Subscriptions & Alerts Dashboard Card
        LinearLayout hero = ui.column();
        hero.setBackground(ui.heroPanel(ui.action));
        hero.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16));
        LinearLayout heroTop = ui.row();
        heroTop.addView(ui.iconBadge("subscriptions", ui.action, ui.infoSoft, 40, 20));
        LinearLayout heroCopy = ui.column();
        LinearLayout.LayoutParams hcp = new LinearLayout.LayoutParams(0, -2, 1f);
        hcp.setMarginStart(ui.dp(12));
        heroCopy.addView(ui.eyebrow("MATCH ALERTS HUB", ui.action));
        boolean cloudEnabled = CloudPushSync.isEnabled(activity);
        heroCopy.addView(ui.display(cloudEnabled ? matchCount(CloudPushSync.subscriptionCount(activity)) + " tracked" : "Cloud alerts off", 18, ui.text));
        heroCopy.addView(ui.text(CloudPushSync.status(activity), 12, ui.muted, false));
        heroTop.addView(heroCopy, hcp);
        hero.addView(heroTop);
        ui.gap(hero, 14);
        LinearLayout heroBtns = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int gap = ui.dp(8);
                int column = (MeasureSpec.getSize(widthSpec) - gap * (getChildCount() - 1)) / getChildCount();
                boolean stack = false;
                for (int i = 0; i < getChildCount(); i++) {
                    TextView button = (TextView) getChildAt(i);
                    float needed = button.getPaint().measureText(button.getText().toString())
                        + button.getCompoundPaddingLeft() + button.getCompoundPaddingRight();
                    if (needed > column) { stack = true; break; }
                }
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int i = 0; i < getChildCount(); i++) {
                    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) getChildAt(i).getLayoutParams();
                    boolean last = i + 1 == getChildCount();
                    params.width = stack ? -1 : 0;
                    params.weight = stack ? 0f : 1f;
                    params.setMarginEnd(stack || last ? 0 : gap);
                    params.bottomMargin = stack && !last ? gap : 0;
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        TextView manageBtn = ui.accentButton("Manage", ui.action, ui.onAction, this::subscribedList);
        TextView syncBtn = ui.accentButton("Sync Now", ui.tonal, ui.text, host::syncNow);
        for (TextView button : List.of(manageBtn, syncBtn)) {
            button.setMinHeight(ui.dp(48));
            heroBtns.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        hero.addView(heroBtns);
        body.addView(hero);

        section(body, "Appearance & feed");
        LinearLayout appearance = ui.column();
        appearance.setBackground(ui.scheduleCard(false, false));
        LinearLayout appearanceControls = ui.column();
        appearanceControls.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        appearanceControls.addView(ui.text("Theme", 13, ui.muted, true));
        ui.gap(appearanceControls, 8);
        LinearLayout themeTrack = ui.segmentedTrack();
        String currentTheme = prefs.getString("theme", "dark");
        String[] themeVals = new String[]{"dark", "light", "system"};
        String[] themeLabels = new String[]{"Dark", "Light", "System"};
        for (int i = 0; i < themeVals.length; i++) {
            String val = themeVals[i];
            TextView t = ui.tab(themeLabels[i], val.equals(currentTheme), () -> {
                if (!val.equals(currentTheme)) {
                    prefs.edit().putString("theme", val).apply();
                    host.recreateForTheme();
                }
            });
            themeTrack.addView(t, new LinearLayout.LayoutParams(-2, -2, 1f));
        }
        appearanceControls.addView(ui.scrollableSegments(themeTrack));
        ui.gap(appearanceControls, 14);
        appearanceControls.addView(ui.text("Default score grouping", 13, ui.muted, true));
        ui.gap(appearanceControls, 8);
        LinearLayout groupTrack = ui.segmentedTrack();
        boolean byLeague = ScoreFeedOrganizer.GROUP_COMPETITION.equals(host.groupMode());
        groupTrack.addView(ui.tab("By Competition", byLeague, () -> {
            if (!ScoreFeedOrganizer.GROUP_COMPETITION.equals(host.groupMode())) {
                host.setGroupMode(ScoreFeedOrganizer.GROUP_COMPETITION);
            }
        }), new LinearLayout.LayoutParams(-2, -2, 1f));
        groupTrack.addView(ui.tab("By Status", !byLeague, () -> {
            if (!ScoreFeedOrganizer.GROUP_STATUS.equals(host.groupMode())) {
                host.setGroupMode(ScoreFeedOrganizer.GROUP_STATUS);
            }
        }), new LinearLayout.LayoutParams(-2, -2, 1f));
        appearanceControls.addView(ui.scrollableSegments(groupTrack));
        appearance.addView(appearanceControls);
        View appearanceDivider = ui.divider();
        LinearLayout.LayoutParams appearanceDividerLp = new LinearLayout.LayoutParams(-1, ui.dp(1.0f));
        appearanceDividerLp.setMarginStart(ui.dp(16.0f));
        appearanceDividerLp.setMarginEnd(ui.dp(16.0f));
        appearance.addView(appearanceDivider, appearanceDividerLp);
        settingRow(appearance, "reorder", "Competition bar order", CompetitionOrder.summary(host.competitionOrder()), this::reorderCompetitions, false);
        body.addView(appearance);

        section(body, "Cloud alerts");
        LinearLayout alerts = ui.column();
        alerts.setBackground(ui.scheduleCard(false, false));
        settingRow(alerts, "bell", "Cloud result push", CloudPushSync.status(activity), this::manageCloudPush);
        if (cloudEnabled) {
            CloudPushSync.AlertPreferences alertPrefs = CloudPushSync.cachedPreferences(activity);
            settingRow(alerts, "preferences", "Alert preferences", alertPrefs.summary(), this::manageAlertPreferences);
            int teamCount = CloudPushSync.followedTeams(activity).size();
            settingRow(alerts, "heart", "Followed teams",
                teamCount == 0 ? "Auto-track upcoming matches from team pages" : teamCount + (teamCount == 1 ? " team auto-tracked" : " teams auto-tracked"),
                this::manageFollowedTeams);
            settingRow(alerts, "activity", "Cloud delivery log", "Check heartbeat, sent alerts & errors", this::showDiagnostics);
        }
        body.addView(alerts);

        section(body, "Sources & updates");
        LinearLayout updates = ui.column();
        updates.setBackground(ui.scheduleCard(false, false));
        settingRow(updates, "sources", "Data sources & connection", host.snapshotFailed() ? "Some sources need attention" : "All active feeds healthy", host::showSourceStatus);
        settingRow(updates, "app-update", "Check for updates", "Version " + BuildConfig.VERSION_NAME, () -> activity.startActivity(new Intent((Context) activity, UpdateActivity.class)));
        settingRow(updates, "help", "Help & data notes", "Reminders, sync, and feed coverage", this::help);
        TextView about = ui.text("N1ghtScore · Native Android · No ads · Beijing time", 11, ui.dim, false);
        about.setPadding(ui.dp(16.0f), ui.dp(12.0f), ui.dp(16.0f), ui.dp(14.0f));
        updates.addView(about);
        body.addView(updates);
    }

    private void section(LinearLayout body, String title) {
        ui.gap(body, 18);
        TextView h = ui.eyebrow(title, ui.dim);
        h.setPadding(ui.dp(6.0f), 0, 0, ui.dp(8.0f));
        body.addView(h);
    }

    private void settingRow(LinearLayout into, String kind, String title, String detail, Runnable action) {
        settingRow(into, kind, title, detail, action, true);
    }

    private void settingRow(LinearLayout into, String kind, String title, String detail, Runnable action, boolean withDivider) {
        if (withDivider && into.getChildCount() > 0) {
            View line = ui.divider();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ui.dp(1.0f));
            lp.setMarginStart(ui.dp(62.0f));
            lp.setMarginEnd(ui.dp(16.0f));
            into.addView(line, lp);
        }
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(58.0f));
        row.setPadding(ui.dp(14.0f), ui.dp(10.0f), ui.dp(14.0f), ui.dp(10.0f));
        ui.clickable(row, 0, 14);
        row.setFocusable(true);
        int tint = "sources".equals(kind) && host.snapshotFailed() ? ui.error
            : kind.startsWith("calendar") || kind.contains("sub") || "bell".equals(kind) || "heart".equals(kind) ? ui.primary
            : "app-update".equals(kind) || "reorder".equals(kind) || "activity".equals(kind) || "preferences".equals(kind) ? ui.info : ui.text;
        int fill = "sources".equals(kind) && host.snapshotFailed() ? ui.errorSoft
            : kind.startsWith("calendar") || kind.contains("sub") || "bell".equals(kind) || "heart".equals(kind) ? ui.primarySoft
            : "app-update".equals(kind) || "reorder".equals(kind) || "activity".equals(kind) || "preferences".equals(kind) ? ui.infoSoft : ui.tonal;
        FrameLayout symbol = ui.iconBadge(kind, tint, fill, 36, 18);
        LinearLayout.LayoutParams symbolParams = new LinearLayout.LayoutParams(ui.dp(36.0f), ui.dp(36.0f));
        symbolParams.setMarginEnd(ui.dp(12.0f));
        row.addView(symbol, symbolParams);
        LinearLayout text = ui.column();
        text.addView(Ui.singleLine(ui.text(title, 14, ui.text, true)));
        if (!detail.isBlank()) {
            ui.gap(text, 2);
            TextView dt = ui.text(detail, 12, ui.muted, false);
            dt.setMaxLines(2);
            dt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.addView(dt);
        }
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1.0f));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ui.dp(16.0f), ui.dp(16.0f));
        ip.setMarginStart(ui.dp(10.0f));
        row.addView(new Ui.Icon((Context) activity, "chevron", ui.dim), ip);
        row.setOnClickListener(v -> action.run());
        into.addView(row);
    }

    void manageCloudPush() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        boolean enabled = CloudPushSync.isEnabled(activity);
        boolean configured = CloudPushSync.hasCredentials(activity);
        String lastErr = CloudPushSync.lastError(activity);
        String detail = CloudPushSync.status(activity) + (lastErr.isEmpty() ? "" : "\n" + lastErr);
        List<Sheet.Item> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add(new Sheet.Item(
            configured ? "Configure endpoint & token" : "Connect Cloudflare Worker",
            configured ? CloudPushSync.endpoint(activity) : "Set your Worker URL and sync token"
        ));
        actions.add(() -> Sheet.cloudPushConfig(
            activity,
            CloudPushSync.endpoint(activity),
            CloudPushSync.token(activity),
            (endpoint, token) -> {
                CloudPushSync.configure(activity, endpoint, token);
                host.onSubscriptionsChanged();
                host.runCloudPushSync();
            }
        ));
        if (configured) {
            items.add(new Sheet.Item("Sync with cloud now", "Push pending changes and pull active matches"));
            actions.add(() -> {
                if (!enabled) {
                    CloudPushSync.configure(activity, CloudPushSync.endpoint(activity), CloudPushSync.token(activity));
                    host.onSubscriptionsChanged();
                }
                host.runCloudPushSync();
            });
            items.add(new Sheet.Item("Send test notification", "Verify Worker -> ServerChan Max delivery"));
            actions.add(() -> {
                if (!enabled) {
                    CloudPushSync.configure(activity, CloudPushSync.endpoint(activity), CloudPushSync.token(activity));
                    host.onSubscriptionsChanged();
                }
                Toast.makeText(activity, "Sending test alert…", Toast.LENGTH_SHORT).show();
                CloudPushSync.sendTestPushAsync(activity, res -> {
                    if (activity.isDestroyed() || activity.isFinishing()) return;
                    if (res.ok()) {
                        Toast.makeText(activity, res.message(), Toast.LENGTH_SHORT).show();
                    } else {
                        Sheet.message(activity, "Test push failed", res.message());
                    }
                });
            });
        }
        if (enabled) {
            items.add(new Sheet.Item("Turn off cloud alerts", "Stop syncing subscriptions (keeps saved credentials)"));
            actions.add(() -> Sheet.confirm(
                activity,
                "Turn off cloud alerts",
                "Stop syncing subscriptions to your Cloudflare Worker? Saved credentials remain on this device.",
                "Turn off",
                () -> {
                    CloudPushSync.disable(activity, false);
                    host.onSubscriptionsChanged();
                    Toast.makeText(activity, "Cloud alerts turned off", Toast.LENGTH_SHORT).show();
                }
            ));
        }
        Sheet.choose(activity, "Cloud result push", detail, items, -1, index -> actions.get(index).run());
    }

    private void manageAlertPreferences() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CloudPushSync.fetchPreferencesAsync(activity, current -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            Sheet.alertPreferences(activity, current, updated -> {
                CloudPushSync.savePreferencesAsync(activity, updated, ok -> {
                    if (activity.isDestroyed() || activity.isFinishing()) return;
                    host.onSettingsChanged();
                    Toast.makeText(activity, ok ? "Alert preferences saved" : "Saved locally · sync failed", Toast.LENGTH_SHORT).show();
                });
            });
        });
    }

    private void manageFollowedTeams() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CloudPushSync.refreshFollowedTeamsAsync(activity, teams -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            if (teams.isEmpty()) {
                Sheet.message(activity, "No followed teams", "Open any team schedule by tapping its crest on a match card, then tap Follow to auto-track its upcoming matches.");
                return;
            }
            List<Sheet.Item> items = new ArrayList<>();
            for (CloudPushSync.FollowedTeam ft : teams) {
                items.add(new Sheet.Item(ft.teamName(), Competition.filterLabel(ft.league()) + " · Auto-tracking next 48h"));
            }
            Sheet.choose(activity, "Followed teams", "Tap a team to stop auto-tracking future matches.", items, -1, index -> {
                CloudPushSync.FollowedTeam target = teams.get(index);
                Sheet.confirm(activity, "Unfollow team", "Stop auto-tracking \"" + target.teamName() + "\"?", "Unfollow", () -> {
                    CloudPushSync.unfollowTeamAsync(activity, target.teamKey(), ok -> {
                        if (activity.isDestroyed() || activity.isFinishing()) return;
                        host.onSettingsChanged();
                        Toast.makeText(activity, ok ? "Unfollowed " + target.teamName() : "Failed to unfollow", Toast.LENGTH_SHORT).show();
                    });
                });
            });
        });
    }

    private void showDiagnostics() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Toast.makeText(activity, "Loading cloud delivery log…", Toast.LENGTH_SHORT).show();
        CloudPushSync.fetchDiagnosticsAsync(activity, diag -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            if (!diag.ok()) {
                Sheet.message(activity, "Cloud delivery log", diag.error());
                return;
            }
            StringBuilder sb = new StringBuilder();
            String heartbeat = diag.lastCronAt() > 0
                ? EnglishDisplay.text(Formats.instant(diag.lastCronAt(), "MMM d, HH:mm:ss", "Never")).toString()
                : "No cron run recorded yet";
            sb.append("Last cron: ").append(heartbeat).append("\n");
            sb.append("Tracking: ").append(diag.tracking())
              .append(" · Sent: ").append(diag.sent())
              .append(" · Uncertain: ").append(diag.uncertain())
              .append(" · Expired: ").append(diag.expired()).append("\n\n");
            if (!diag.issues().isEmpty()) {
                sb.append("Issues:\n");
                for (String line : diag.issues()) sb.append("• ").append(line).append("\n");
                sb.append("\n");
            }
            sb.append("Recent deliveries:\n");
            if (diag.recentDeliveries().isEmpty()) {
                sb.append("• None yet");
            } else {
                for (String line : diag.recentDeliveries()) sb.append("• ").append(line).append("\n");
            }
            Sheet.message(activity, "Cloud delivery log", sb.toString().trim());
        });
    }

    void subscribedList() {
        if (!CloudPushSync.isEnabled(activity)) {
            manageCloudPush();
            return;
        }
        List<Match> list = CloudPushSync.subscriptions(activity);
        if (list.isEmpty()) {
            Sheet.message(activity, "No tracked matches", "Tap Remind on any upcoming or live match to receive cloud alerts via ServerChan Max.");
            return;
        }
        ArrayList<Sheet.Item> items = new ArrayList<>();
        for (Match m : list) {
            String cloudTag = CloudPushSync.matchStatusTag(activity, m.id);
            String rowDetail = (m.start > 0 ? EnglishDisplay.text(Formats.instant(m.start, "MMM d, HH:mm", "Not fetched")) : "Live")
                + " · " + EnglishDisplay.text(MatchLabel.of(m))
                + (cloudTag.isEmpty() ? "" : " · " + cloudTag);
            items.add(new Sheet.Item(EnglishDisplay.text(m.displayTitle()).toString(), rowDetail));
        }
        Sheet.choose(activity, "Tracked matches", "Choose a match to stop cloud alerts.", items, -1, index -> {
            Match m = list.get(index);
            Sheet.confirm(activity, "Unsubscribe", "Stop cloud alerts for \"" + EnglishDisplay.text(m.displayTitle()) + "\"?", "Unsubscribe", () -> {
                CloudPushSync.unsubscribe(activity, m.id);
                host.onSubscriptionsChanged();
                Toast.makeText(activity, "Unsubscribed · syncing…", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void reorderCompetitions() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Sheet.reorderCompetitions(activity, host.competitionOrder(), next -> {
            CompetitionOrder.save(prefs, next);
            host.applyCompetitionOrder(next);
            host.onSettingsChanged();
            Toast.makeText(activity, "Competition bar order updated", Toast.LENGTH_SHORT).show();
        });
    }

    private void help() {
        Sheet.message(activity, "Help", "Tap Remind on a match card to subscribe via your personal Cloudflare Worker. Subscriptions sync across all devices connected to the same Worker and require no calendar permission.\n\nAlert schedule: Football, NBA, NFL, and F1 send a reminder 5 minutes before kickoff (automatically rescheduled if delayed). CS2 skips pre-match estimates and alerts when the match actually goes live. Halftime, NFL quarters, CS2 map finishes, and final results are pushed via ServerChan Max even with the app closed.\n\nUse Follow on any team schedule page to auto-track its upcoming matches. Open Alert preferences to toggle milestones, spoiler-free mode, or quiet hours.\n\nNetwork: domestic sources prefer a direct physical-interface path; overseas sources choose among proxy, direct, and your Worker's HTTPS relay, recovering after network or proxy changes.");
    }

    private static String matchCount(int count) {
        return count + (count == 1 ? " match" : " matches");
    }
}
