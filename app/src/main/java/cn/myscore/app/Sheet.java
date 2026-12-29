package cn.myscore.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** Modern elevated modal sheets and calendar picker sharing the unified design system. */
final class Sheet {
    private static final WeakHashMap<Activity, List<Dialog>> OPEN = new WeakHashMap<>();
    interface Pick { void onPick(int index); }
    interface PickDate { void onDate(LocalDate date); }
    interface Action { void run(); }
    interface Reorder { void onSave(List<String> order); }
    interface CloudPushSave { void onSave(String endpoint, String token); }
    static final class Item {
        final String title, detail;
        Item(String title, String detail) { this.title = title; this.detail = detail; }
    }
    record PlayerStat(String label, String value) {}
    record PlayerCard(
        String name,
        String subtitle,
        String badge,
        boolean badgePositive,
        String photoUrl,
        String teamLogoUrl,
        String teamName,
        List<PlayerStat> highlights,
        List<PlayerStat> details
    ) {}
    private Sheet() {}

    static void choose(Activity activity, String title, String message, List<Item> items, int selected, Pick pick) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = content(activity, ui, dialog, title, message);
        LinearLayout list = ui.column();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            boolean on = i == selected;
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(ui.dp(54));
            row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            ui.clickableDrawable(row, on ? ui.glassLensBg(Ui.CONTROL_RADIUS) : ui.shape(Color.TRANSPARENT, Ui.CONTROL_RADIUS), Ui.CONTROL_RADIUS);
            row.setSelected(on);
            row.setFocusable(true);
            row.setContentDescription(item.title + (item.detail.isEmpty() ? "" : ", " + item.detail) + (on ? ", selected" : ""));
            LinearLayout texts = ui.column();
            TextView itemTitle = ui.text(item.title, 15, on ? ui.action : ui.text, true);
            itemTitle.setMaxLines(2);
            itemTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(itemTitle);
            if (!item.detail.isEmpty()) {
                ui.gap(texts, 3);
                TextView itemDetail = ui.text(item.detail, 12, ui.muted, false);
                itemDetail.setMaxLines(2);
                itemDetail.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(itemDetail);
            }
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
            if (on) tp.setMarginEnd(ui.dp(8));
            row.addView(texts, tp);
            if (on) {
                FrameLayout tick = new FrameLayout(activity);
                tick.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                tick.setBackground(ui.glassTinted(ui.action, Ui.PILL_RADIUS));
                tick.addView(new Ui.Icon(activity, "check", ui.onAction), new FrameLayout.LayoutParams(ui.dp(15), ui.dp(15), Gravity.CENTER));
                row.addView(tick, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
            }
            final int index = i;
            row.setOnClickListener(v -> { dialog.dismiss(); if (pick != null) pick.onPick(index); });
            list.addView(row);
            if (i < items.size() - 1) ui.gap(list, 4);
        }
        content.addView(list, new LinearLayout.LayoutParams(-1, -2));
        TextView cancel = ui.button("Cancel", false, dialog::dismiss);
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(-1, -2);
        cancelParams.topMargin = ui.dp(14);
        content.addView(cancel, cancelParams);
        show(activity, dialog, content);
    }

    static void date(Activity activity, LocalDate selected, PickDate pick) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = content(activity, ui, dialog, "Select date", null);
        int side = Math.max(0, Math.min(ui.dp(20), (activity.getResources().getDisplayMetrics().widthPixels - ui.dp(336)) / 2));
        content.setPadding(side, content.getPaddingTop(), side, content.getPaddingBottom());
        YearMonth[] month = {YearMonth.from(selected)};
        LocalDate todayDate = Match.today(System.currentTimeMillis());

        LinearLayout nav = ui.row();
        FrameLayout prev = new FrameLayout(activity);
        prev.addView(new Ui.Icon(activity, "back", ui.text), new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
        ui.clickableDrawable(prev, ui.glassIconBg(Ui.PILL_RADIUS), Ui.PILL_RADIUS);
        prev.setFocusable(true);
        prev.setContentDescription("Previous month");
        nav.addView(prev, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));

        TextView title = Ui.singleLine(ui.text("", 16, ui.text, true));
        title.setGravity(Gravity.CENTER);
        nav.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        FrameLayout next = new FrameLayout(activity);
        next.addView(new Ui.Icon(activity, "chevron", ui.text), new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
        ui.clickableDrawable(next, ui.glassIconBg(Ui.PILL_RADIUS), Ui.PILL_RADIUS);
        next.setFocusable(true);
        next.setContentDescription("Next month");
        nav.addView(next, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        content.addView(nav);
        ui.gap(content, 10);

        LinearLayout weekdays = ui.row();
        for (String label : new String[]{"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"}) {
            TextView d = ui.eyebrow(label, ui.dim);
            d.setGravity(Gravity.CENTER);
            d.setPadding(0, ui.dp(4), 0, ui.dp(6));
            weekdays.addView(d, new LinearLayout.LayoutParams(0, -2, 1));
        }
        content.addView(weekdays);
        LinearLayout grid = ui.column();
        content.addView(grid);

        Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            title.setText(month[0].getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month[0].getYear());
            grid.removeAllViews();
            LocalDate first = month[0].atDay(1);
            int offset = first.getDayOfWeek().getValue() - 1;
            int days = month[0].lengthOfMonth();
            int rows = Math.max(5, (offset + days + 6) / 7);
            int day = 1;
            for (int r = 0; r < rows; r++) {
                LinearLayout line = ui.row();
                for (int c = 0; c < 7; c++) {
                    int index = r * 7 + c;
                    if (index < offset || index >= offset + days) {
                        line.addView(new View(activity), new LinearLayout.LayoutParams(0, -2, 1));
                        continue;
                    }
                    LocalDate value = month[0].atDay(day++);
                    boolean picked = value.equals(selected), today = value.equals(todayDate);
                    TextView cell = ui.text(String.valueOf(value.getDayOfMonth()), 14, picked ? ui.onAction : today ? ui.action : ui.text, picked || today);
                    cell.setGravity(Gravity.CENTER);
                    cell.setMinHeight(ui.dp(46));
                    Drawable cellBg = picked ? ui.glassTinted(ui.action, Ui.CONTROL_RADIUS)
                        : today ? ui.glassField(Ui.CONTROL_RADIUS)
                        : ui.shape(Color.TRANSPARENT, Ui.CONTROL_RADIUS);
                    ui.clickableDrawable(cell, cellBg, Ui.CONTROL_RADIUS);
                    cell.setSelected(picked);
                    cell.setFocusable(true);
                    cell.setContentDescription(value.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + value.getDayOfMonth() + ", " + value.getYear() + (picked ? ", selected" : today ? ", today" : ""));
                    cell.setOnClickListener(v -> { dialog.dismiss(); pick.onDate(value); });
                    LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, -2, 1);
                    cellLp.setMargins(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
                    line.addView(cell, cellLp);
                }
                grid.addView(line);
            }
        };
        prev.setOnClickListener(v -> { month[0] = month[0].minusMonths(1); draw[0].run(); });
        next.setOnClickListener(v -> { month[0] = month[0].plusMonths(1); draw[0].run(); });

        LinearLayout footer = ui.row();
        footer.setPadding(0, ui.dp(14), 0, 0);
        TextView jumpToday = ui.button("Today", false, () -> { dialog.dismiss(); pick.onDate(todayDate); });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.setMarginEnd(ui.dp(10));
        footer.addView(jumpToday, tp);
        TextView cancel = ui.button("Cancel", false, dialog::dismiss);
        footer.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(footer);
        draw[0].run();
        show(activity, dialog, content);
    }

    static void message(Activity activity, String title, String message) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = content(activity, ui, dialog, title, message);
        content.addView(actions(activity, ui, dialog, "OK", () -> {}, null));
        show(activity, dialog, content);
    }

    static void player(Activity activity, PlayerCard card) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout root = content(activity, ui, dialog, null, null);

        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        boolean hasPhoto = card.photoUrl() != null && !card.photoUrl().isBlank();
        boolean hasLogo = card.teamLogoUrl() != null && !card.teamLogoUrl().isBlank();
        if (hasPhoto || hasLogo) {
            FrameLayout avatar = new FrameLayout(activity);
            if (hasPhoto) {
                avatar.addView(Logos.artwork(ui, card.photoUrl(), card.name(), 44));
                if (hasLogo) {
                    FrameLayout halo = new FrameLayout(activity);
                    halo.setBackground(ui.shape(ui.bg, Ui.PILL_RADIUS));
                    halo.addView(
                        Logos.view(ui, card.teamLogoUrl(), card.teamName(), 14),
                        new FrameLayout.LayoutParams(ui.dp(14), ui.dp(14), Gravity.CENTER)
                    );
                    avatar.addView(halo, new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.BOTTOM | Gravity.END));
                }
            } else {
                avatar.setBackground(ui.shape(ui.tonal, 14));
                avatar.addView(
                    Logos.view(ui, card.teamLogoUrl(), card.teamName(), 28),
                    new FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), Gravity.CENTER)
                );
            }
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
            ap.setMarginEnd(ui.dp(12));
            header.addView(avatar, ap);
        }
        LinearLayout titleCol = ui.column();
        titleCol.addView(ui.display(card.name(), 19, ui.text));
        if (card.subtitle() != null && !card.subtitle().isBlank()) {
            ui.gap(titleCol, 2);
            titleCol.addView(ui.text(card.subtitle(), 12, ui.muted, false));
        }
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));
        if (card.badge() != null && !card.badge().isBlank()) {
            TextView pill = ui.badge(
                card.badge(),
                card.badgePositive() ? ui.primarySoft : ui.tonal,
                card.badgePositive() ? ui.primary : ui.muted
            );
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.setMarginStart(ui.dp(8));
            header.addView(pill, bp);
        }
        root.addView(header);

        List<PlayerStat> highlights = card.highlights() == null ? List.of() : card.highlights();
        List<PlayerStat> details = new ArrayList<>();
        boolean showHighlights = highlights.size() >= 2;
        if (!showHighlights) {
            details.addAll(highlights);
        }
        if (card.details() != null) {
            details.addAll(card.details());
        }

        if (showHighlights) {
            ui.gap(root, 14);
            LinearLayout strip = ui.row();
            strip.setBackground(ui.shape(ui.tonal, 14));
            strip.setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10));
            for (int i = 0; i < highlights.size(); i++) {
                PlayerStat stat = highlights.get(i);
                LinearLayout cell = ui.column();
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView value = Ui.singleLine(ui.display(stat.value(), 18, "—".equals(stat.value()) ? ui.muted : ui.text));
                value.setGravity(Gravity.CENTER);
                TextView label = Ui.singleLine(ui.text(stat.label(), 10, ui.muted, true));
                label.setGravity(Gravity.CENTER);
                cell.addView(value);
                ui.gap(cell, 2);
                cell.addView(label);
                strip.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            root.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        }

        if (!details.isEmpty()) {
            ui.gap(root, 12);
            LinearLayout grid = ui.column();
            grid.setBackground(ui.panel());
            grid.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4));
            List<PlayerStat> compact = new ArrayList<>();
            List<PlayerStat> wide = new ArrayList<>();
            for (PlayerStat stat : details) {
                if (stat.value().length() > 14 || stat.label().length() > 16) wide.add(stat);
                else compact.add(stat);
            }
            int rowCount = 0;
            for (int i = 0; i < compact.size(); i += 2) {
                if (rowCount++ > 0) grid.addView(ui.divider());
                LinearLayout pair = ui.row();
                pair.setPadding(0, ui.dp(10), 0, ui.dp(10));
                pair.addView(playerCell(ui, compact.get(i)), new LinearLayout.LayoutParams(0, -2, 1f));
                if (i + 1 < compact.size()) {
                    LinearLayout right = playerCell(ui, compact.get(i + 1));
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -2, 1f);
                    rp.setMarginStart(ui.dp(14));
                    pair.addView(right, rp);
                } else {
                    LinearLayout spacer = ui.column();
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1f);
                    sp.setMarginStart(ui.dp(14));
                    pair.addView(spacer, sp);
                }
                grid.addView(pair);
            }
            for (PlayerStat stat : wide) {
                if (rowCount++ > 0) grid.addView(ui.divider());
                LinearLayout line = ui.row();
                line.setGravity(Gravity.TOP);
                line.setPadding(0, ui.dp(10), 0, ui.dp(10));
                line.addView(ui.text(stat.label(), 12, ui.muted, false), new LinearLayout.LayoutParams(0, -2, 1f));
                TextView val = ui.text(stat.value(), 13, "—".equals(stat.value()) ? ui.muted : ui.text, true);
                val.setGravity(Gravity.END);
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, -2, 1.4f);
                vp.setMarginStart(ui.dp(12));
                line.addView(val, vp);
                grid.addView(line);
            }
            root.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        }

        TextView close = ui.button("Close", false, dialog::dismiss);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.topMargin = ui.dp(14);
        root.addView(close, cp);
        show(activity, dialog, root);
    }

    private static LinearLayout playerCell(Ui ui, PlayerStat stat) {
        LinearLayout cell = ui.row();
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.addView(ui.text(stat.label(), 12, ui.muted, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView value = ui.text(stat.value(), 13, "—".equals(stat.value()) ? ui.muted : ui.text, true);
        value.setGravity(Gravity.END);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
        vp.setMarginStart(ui.dp(8));
        cell.addView(value, vp);
        return cell;
    }

    static void confirm(Activity activity, String title, String message, String confirmLabel, Action action) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = content(activity, ui, dialog, title, message);
        content.addView(actions(activity, ui, dialog, confirmLabel, action, "Cancel"));
        show(activity, dialog, content);
    }

    static void cloudPushConfig(Activity activity, String currentEndpoint, String currentToken, CloudPushSave onSave) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        LinearLayout content = content(
            activity,
            ui,
            dialog,
            "Cloud result push",
            "Connect your personal Cloudflare Worker URL and sync token. Subscriptions sync only to your own endpoint."
        );

        TextView urlLabel = ui.text("Worker URL", 13, ui.muted, true);
        content.addView(urlLabel);
        ui.gap(content, 6);
        android.widget.EditText urlInput = new android.widget.EditText(activity);
        urlInput.setSingleLine(true);
        urlInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setHint("https://example.workers.dev");
        urlInput.setText(currentEndpoint == null ? "" : currentEndpoint);
        urlInput.setTextColor(ui.text);
        urlInput.setHintTextColor(ui.dim);
        urlInput.setTextSize(14);
        urlInput.setMinHeight(ui.dp(48));
        urlInput.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        urlInput.setBackground(ui.glassField(Ui.CONTROL_RADIUS));
        content.addView(urlInput, new LinearLayout.LayoutParams(-1, -2));

        ui.gap(content, 12);
        TextView tokenLabel = ui.text("Sync token", 13, ui.muted, true);
        content.addView(tokenLabel);
        ui.gap(content, 6);
        android.widget.EditText tokenInput = new android.widget.EditText(activity);
        tokenInput.setSingleLine(true);
        tokenInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenInput.setTypeface(urlInput.getTypeface());
        tokenInput.setHint("Bearer token from your Worker");
        tokenInput.setText(currentToken == null ? "" : currentToken);
        tokenInput.setTextColor(ui.text);
        tokenInput.setHintTextColor(ui.dim);
        tokenInput.setTextSize(14);
        tokenInput.setMinHeight(ui.dp(48));
        tokenInput.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        tokenInput.setBackground(ui.glassField(Ui.CONTROL_RADIUS));
        content.addView(tokenInput, new LinearLayout.LayoutParams(-1, -2));

        TextView errorView = ui.text("", 12, ui.error, false);
        errorView.setPadding(ui.dp(2), ui.dp(8), ui.dp(2), 0);
        errorView.setVisibility(View.GONE);
        content.addView(errorView);

        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(16), 0, 0);
        TextView cancel = ui.button("Cancel", false, dialog::dismiss);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.setMarginEnd(ui.dp(10));
        row.addView(cancel, cp);
        TextView save = ui.button("Save & Sync", true, () -> {
            String url = CloudPushSync.normalizeEndpoint(urlInput.getText().toString());
            String token = tokenInput.getText().toString().trim();
            if (url.isEmpty()) {
                errorView.setText("Enter a valid https:// Worker URL");
                errorView.setVisibility(View.VISIBLE);
                return;
            }
            if (token.isEmpty()) {
                errorView.setText("Enter your sync token");
                errorView.setVisibility(View.VISIBLE);
                return;
            }
            dialog.dismiss();
            if (onSave != null) onSave.onSave(url, token);
        });
        row.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(row);
        show(activity, dialog, content);
    }

    static void alertPreferences(Activity activity, CloudPushSync.AlertPreferences current,
                                 java.util.function.Consumer<CloudPushSync.AlertPreferences> onSave) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = content(activity, ui, dialog, "Alert preferences",
            "Controls which milestones your Cloudflare Worker delivers. Quiet hours use Beijing Time.");

        CloudPushSync.AlertPreferences basePrefs = current == null ? CloudPushSync.AlertPreferences.defaults() : current;
        boolean[] flags = { basePrefs.preMatch(), basePrefs.milestones(), basePrefs.finalScore(), basePrefs.spoilerFree() };
        int[] quiet = { basePrefs.quietStartHour(), basePrefs.quietEndHour() };

        String[] titles = {
            "Pre-match 5m reminder",
            "In-play milestones (HT / Q / Maps)",
            "Final score alert",
            "Spoiler-free mode"
        };
        String[] subtitles = {
            "Football, NBA, NFL, F1 (CS2 alerts on live start)",
            "Halftime, NFL quarters & CS2 map finishes",
            "Deliver result once match ends",
            "Hide scores and podiums on lockscreen"
        };

        LinearLayout list = ui.column();
        for (int i = 0; i < titles.length; i++) {
            int idx = i;
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(ui.dp(56));
            row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            ui.clickableDrawable(row, flags[idx] ? ui.glassLensBg(Ui.CONTROL_RADIUS) : ui.glassField(Ui.CONTROL_RADIUS), Ui.CONTROL_RADIUS);
            row.setFocusable(true);

            LinearLayout copy = ui.column();
            copy.addView(ui.text(titles[idx], 14, ui.text, true));
            ui.gap(copy, 2);
            copy.addView(ui.text(subtitles[idx], 11, ui.muted, false));
            row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView state = ui.badge(flags[idx] ? "ON" : "OFF",
                flags[idx] ? ui.primarySoft : ui.tonal,
                flags[idx] ? ui.primary : ui.muted);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
            sp.setMarginStart(ui.dp(10));
            row.addView(state, sp);

            row.setOnClickListener(v -> {
                flags[idx] = !flags[idx];
                boolean on = flags[idx];
                ui.clickableDrawable(row, on ? ui.glassLensBg(Ui.CONTROL_RADIUS) : ui.glassField(Ui.CONTROL_RADIUS), Ui.CONTROL_RADIUS);
                state.setText(on ? "ON" : "OFF");
                state.setTextColor(on ? ui.primary : ui.muted);
                state.setBackground(ui.shape(on ? ui.primarySoft : ui.tonal, Ui.PILL_RADIUS));
            });
            list.addView(row);
            if (i < titles.length - 1) ui.gap(list, 6);
        }
        content.addView(list);
        ui.gap(content, 14);

        content.addView(ui.eyebrow("QUIET HOURS (BJT)", ui.dim));
        ui.gap(content, 8);
        int[][] presets = { { -1, -1 }, { 0, 7 }, { 1, 8 }, { 23, 7 } };
        String[] presetLabels = { "Off", "00–07", "01–08", "23–07" };
        TextView[] presetViews = new TextView[presets.length];
        LinearLayout presetRow = ui.row();
        for (int i = 0; i < presets.length; i++) {
            int idx = i;
            boolean selected = quiet[0] == presets[i][0] && quiet[1] == presets[i][1];
            TextView chip = ui.chip(presetLabels[i], selected, ui.action, ui.onAction, () -> {
                quiet[0] = presets[idx][0];
                quiet[1] = presets[idx][1];
                for (int j = 0; j < presetViews.length; j++) {
                    ui.styleChip(presetViews[j], j == idx, ui.action, ui.onAction);
                }
            });
            presetViews[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.setMarginStart(ui.dp(6));
            presetRow.addView(chip, lp);
        }
        content.addView(presetRow);

        LinearLayout actions = ui.row();
        actions.setPadding(0, ui.dp(16), 0, 0);
        TextView cancel = ui.button("Cancel", false, dialog::dismiss);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1f);
        cp.setMarginEnd(ui.dp(10));
        actions.addView(cancel, cp);
        TextView save = ui.button("Save", true, () -> {
            dialog.dismiss();
            if (onSave != null) {
                onSave.accept(new CloudPushSync.AlertPreferences(flags[0], flags[1], flags[2], flags[3], quiet[0], quiet[1]));
            }
        });
        actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(actions);
        show(activity, dialog, content);
    }

    @SuppressLint("ClickableViewAccessibility")
    static void reorderCompetitions(Activity activity, List<String> currentOrder, Reorder onSave) {
        Ui ui = ui(activity);
        Dialog dialog = base(activity, ui);
        LinearLayout content = ui.column();
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setBackground(ui.sheetGlassBg());
        content.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(22));

        View handle = new View(activity);
        handle.setBackground(ui.shape(Ui.alpha(ui.text, ui.dark ? 72 : 44), 3));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.topMargin = ui.dp(4);
        content.addView(handle, handleParams);

        LinearLayout header = ui.row();
        header.setPadding(0, ui.dp(12), 0, 0);
        TextView heading = ui.display("Competition bar order", 19, ui.text);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));

        List<String> working = new ArrayList<>(CompetitionOrder.normalize(currentOrder));
        Map<String, LinearLayout> rowsById = new HashMap<>(working.size());
        Map<String, FrameLayout> upById = new HashMap<>(working.size());
        Map<String, FrameLayout> downById = new HashMap<>(working.size());
        LinearLayout list = ui.column();
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int rowGap = ui.dp(6);

        TextView[] resetRef = new TextView[1];
        Runnable syncControls = () -> {
            for (int i = 0; i < working.size(); i++) {
                String id = working.get(i);
                LinearLayout row = rowsById.get(id);
                if (row != null && row.getLayoutParams() instanceof LinearLayout.LayoutParams lp) {
                    int nextBottom = i == working.size() - 1 ? 0 : rowGap;
                    if (lp.bottomMargin != nextBottom) {
                        lp.bottomMargin = nextBottom;
                        row.setLayoutParams(lp);
                    }
                }
                FrameLayout up = upById.get(id);
                if (up != null) {
                    boolean canUp = i > 0;
                    up.setEnabled(canUp);
                    up.setClickable(canUp);
                    up.setAlpha(canUp ? 1f : 0.25f);
                }
                FrameLayout down = downById.get(id);
                if (down != null) {
                    boolean canDown = i < working.size() - 1;
                    down.setEnabled(canDown);
                    down.setClickable(canDown);
                    down.setAlpha(canDown ? 1f : 0.25f);
                }
            }
            if (resetRef[0] != null) {
                boolean changed = !CompetitionOrder.isDefault(working);
                resetRef[0].setEnabled(changed);
                resetRef[0].setClickable(changed);
                resetRef[0].setAlpha(changed ? 1f : 0.35f);
            }
        };

        TextView reset = ui.textButton("Reset", () -> {
            working.clear();
            working.addAll(CompetitionOrder.DEFAULT_ORDER);
            list.removeAllViews();
            for (String id : working) {
                LinearLayout row = rowsById.get(id);
                if (row != null) list.addView(row);
            }
            syncControls.run();
        });
        reset.setMinHeight(ui.dp(48));
        reset.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        reset.setPadding(ui.dp(12), ui.dp(10), ui.dp(4), ui.dp(10));
        resetRef[0] = reset;
        header.addView(reset, new LinearLayout.LayoutParams(-2, -2));
        content.addView(header);

        TextView body = ui.text("Drag or use arrows to reorder. Applies to both Scores and Standings.", 13, ui.muted, false);
        body.setLineSpacing(ui.dp(3), 1f);
        body.setPadding(0, ui.dp(4), 0, ui.dp(12));
        content.addView(body);

        for (CompetitionCapsule.Entry entry : CompetitionCapsule.orderedEntries(working)) {
            String id = entry.id();
            LinearLayout row = ui.row();
            row.setMinimumHeight(ui.dp(54));
            row.setPadding(ui.dp(4), ui.dp(3), ui.dp(4), ui.dp(3));
            row.setBackground(ui.glassField(Ui.CONTROL_RADIUS));
            row.setTag("reorder-" + id);

            FrameLayout grip = new FrameLayout(activity);
            grip.setContentDescription("Drag " + entry.label() + " to reorder");
            grip.setTooltipText("Drag to reorder");
            grip.addView(new Ui.Icon(activity, "drag-handle", ui.dim),
                new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
            row.addView(grip, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));

            ImageView logo = new ImageView(activity);
            logo.setImageDrawable(activity.getDrawable(entry.resource(ui.dark)));
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24));
            logoLp.setMarginStart(ui.dp(2));
            logoLp.setMarginEnd(ui.dp(12));
            row.addView(logo, logoLp);

            TextView label = ui.text(entry.label(), 15, ui.text, true);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

            FrameLayout up = reorderArrowButton(activity, ui, "chevron-up", "Move " + entry.label() + " up", "Move up", () -> {
                int idx = working.indexOf(id);
                if (idx <= 0) return;
                Collections.swap(working, idx, idx - 1);
                list.removeViewAt(idx);
                list.addView(row, idx - 1);
                row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                syncControls.run();
            });
            FrameLayout down = reorderArrowButton(activity, ui, "chevron-down", "Move " + entry.label() + " down", "Move down", () -> {
                int idx = working.indexOf(id);
                if (idx < 0 || idx >= working.size() - 1) return;
                Collections.swap(working, idx, idx + 1);
                list.removeViewAt(idx);
                list.addView(row, idx + 1);
                row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                syncControls.run();
            });
            row.addView(up, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            row.addView(down, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));

            attachReorderDrag(grip, row, list, working, rowGap, ui, syncControls);

            rowsById.put(id, row);
            upById.put(id, up);
            downById.put(id, down);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            list.addView(row, rowLp);
        }

        syncControls.run();
        content.addView(list, new LinearLayout.LayoutParams(-1, -2));
        content.addView(actions(activity, ui, dialog, "Save", () -> {
            if (onSave != null) onSave.onSave(CompetitionOrder.normalize(working));
        }, "Cancel"));
        show(activity, dialog, content);
    }

    private static FrameLayout reorderArrowButton(Activity activity, Ui ui, String icon, String description, String tooltip, Runnable action) {
        FrameLayout button = new FrameLayout(activity);
        button.addView(new Ui.Icon(activity, icon, ui.text),
            new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
        ui.clickable(button, Color.TRANSPARENT, Ui.PILL_RADIUS);
        button.setFocusable(true);
        button.setContentDescription(description);
        button.setTooltipText(tooltip);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    @SuppressLint("ClickableViewAccessibility")
    private static void attachReorderDrag(View grip, LinearLayout row, LinearLayout list,
                                          List<String> working, int rowGap, Ui ui, Runnable syncControls) {
        final float[] anchorRawY = new float[1];
        final boolean[] dragging = new boolean[1];
        grip.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    anchorRawY[0] = event.getRawY();
                    dragging[0] = true;
                    ViewParent parent = list.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                    row.animate().cancel();
                    row.setBackground(ui.glassLensBg(Ui.CONTROL_RADIUS));
                    row.setTranslationZ(ui.dp(8));
                    row.setScaleX(1.02f);
                    row.setScaleY(1.02f);
                    row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (!dragging[0]) return false;
                    float dy = event.getRawY() - anchorRawY[0];
                    row.setTranslationY(dy);
                    if (list.isLayoutRequested()) return true;
                    int idx = list.indexOfChild(row);
                    if (idx < 0) return true;
                    float draggedCenter = row.getTop() + row.getHeight() * 0.5f + dy;
                    if (idx > 0) {
                        View prev = list.getChildAt(idx - 1);
                        float prevCenter = prev.getTop() + prev.getHeight() * 0.5f;
                        if (draggedCenter < prevCenter) {
                            int shift = prev.getHeight() + rowGap;
                            Collections.swap(working, idx, idx - 1);
                            list.removeViewAt(idx);
                            list.addView(row, idx - 1);
                            anchorRawY[0] -= shift;
                            row.setTranslationY(event.getRawY() - anchorRawY[0]);
                            animateDisplacedRow(prev, -shift);
                            row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            syncControls.run();
                            return true;
                        }
                    }
                    if (idx < list.getChildCount() - 1) {
                        View next = list.getChildAt(idx + 1);
                        float nextCenter = next.getTop() + next.getHeight() * 0.5f;
                        if (draggedCenter > nextCenter) {
                            int shift = next.getHeight() + rowGap;
                            Collections.swap(working, idx, idx + 1);
                            list.removeViewAt(idx);
                            list.addView(row, idx + 1);
                            anchorRawY[0] += shift;
                            row.setTranslationY(event.getRawY() - anchorRawY[0]);
                            animateDisplacedRow(next, shift);
                            row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            syncControls.run();
                            return true;
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging[0]) return false;
                    dragging[0] = false;
                    ViewParent parent = list.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
                    row.setBackground(ui.glassField(Ui.CONTROL_RADIUS));
                    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                        row.animate().translationY(0f).translationZ(0f).scaleX(1f).scaleY(1f)
                            .setDuration(140L).start();
                    } else {
                        row.setTranslationY(0f);
                        row.setTranslationZ(0f);
                        row.setScaleX(1f);
                        row.setScaleY(1f);
                    }
                    syncControls.run();
                    return true;
                }
            }
            return false;
        });
    }

    private static void animateDisplacedRow(View neighbor, float fromTranslationY) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return;
        neighbor.animate().cancel();
        neighbor.setTranslationY(fromTranslationY);
        neighbor.animate().translationY(0f).setDuration(140L).start();
    }

    private static Ui ui(Activity activity) { return new Ui(activity, Ui.isDark(activity)); }

    private static Dialog base(Activity activity, Ui ui) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.42f);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 31) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams attrs = window.getAttributes();
                attrs.setBlurBehindRadius(ui.dp(24));
                window.setAttributes(attrs);
            }
            window.setWindowAnimations(R.style.SheetAnimation);
        }
        return dialog;
    }

    private static LinearLayout content(Activity activity, Ui ui, Dialog dialog, String title, String message) {
        LinearLayout root = ui.column();
        root.setBackground(ui.sheetGlassBg());
        root.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(22));
        View handle = new View(activity);
        handle.setBackground(ui.shape(Ui.alpha(ui.text, ui.dark ? 72 : 44), 3));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.topMargin = ui.dp(4);
        root.addView(handle, handleParams);
        if (title != null && !title.isEmpty()) {
            TextView heading = ui.display(title, 19, ui.text);
            heading.setPadding(0, ui.dp(14), 0, 0);
            root.addView(heading);
        }
        if (message != null && !message.isEmpty()) {
            TextView body = ui.text(message, 13, ui.muted, false);
            body.setLineSpacing(ui.dp(3), 1f);
            body.setPadding(0, ui.dp(6), 0, ui.dp(12));
            root.addView(body);
        } else {
            ui.gap(root, 10);
        }
        return root;
    }

    private static LinearLayout actions(Activity activity, Ui ui, Dialog dialog, String primaryLabel, Action primary, String secondaryLabel) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(12), 0, 0);
        if (secondaryLabel != null) {
            TextView cancel = ui.button(secondaryLabel, false, dialog::dismiss);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
            cp.setMarginEnd(ui.dp(10));
            row.addView(cancel, cp);
        }
        TextView ok = ui.button(primaryLabel, true, () -> { dialog.dismiss(); if (primary != null) primary.run(); });
        row.addView(ok, new LinearLayout.LayoutParams(secondaryLabel == null ? -1 : 0, -2, secondaryLabel == null ? 0 : 1));
        return row;
    }

    private static int maxHeight(Activity activity) {
        return Math.max(activity.getResources().getDisplayMetrics().heightPixels - activity.getResources().getDisplayMetrics().heightPixels / 4, 1);
    }

    private static void show(Activity activity, Dialog dialog, LinearLayout content) {
        Ui ui = ui(activity);
        MaxScroll scroll = new MaxScroll(activity, maxHeight(activity));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(content.getBackground());
        scroll.setClipToOutline(true);
        ui.elevateGlass(scroll, 16f);
        content.setBackground(null);
        scroll.addView(content);
        FrameLayout frame = new FrameLayout(activity);
        int inset = ui.dp(10);
        frame.setPadding(inset, 0, inset, inset);
        frame.addView(scroll, new FrameLayout.LayoutParams(-1, -2));
        dialog.setContentView(frame);
        try { dialog.show(); } catch (RuntimeException e) { android.util.Log.w("MyScore", "Sheet skipped because the activity left"); return; }
        Window window = dialog.getWindow();
        if (window != null) {
            int widthPixels = activity.getResources().getDisplayMetrics().widthPixels;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                try { widthPixels = activity.getWindowManager().getCurrentWindowMetrics().getBounds().width(); }
                catch (RuntimeException ignored) {}
            }
            int wide = ui.dp(640);
            window.setLayout(Math.min(widthPixels, wide), WindowManager.LayoutParams.WRAP_CONTENT);
            window.getDecorView().setPadding(0, 0, 0, 0);
            if (Build.VERSION.SDK_INT >= 31) {
                window.setBackgroundBlurRadius(ui.dp(32));
            }
            Ui.highRefresh(window);
        }
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            android.view.animation.PathInterpolator springEase = new android.view.animation.PathInterpolator(0.22f, 1.12f, 0.36f, 1f);
            scroll.setTranslationY(ui.dp(42));
            scroll.setScaleX(0.965f);
            scroll.setScaleY(0.965f);
            scroll.setAlpha(0f);
            scroll.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(280).setInterpolator(springEase).withLayer().start();
            int staggerCount = Math.min(5, content.getChildCount());
            for (int i = 0; i < staggerCount; i++) {
                View child = content.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE) continue;
                child.setAlpha(0f);
                child.setTranslationY(ui.dp(8));
                child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(18L * i).setDuration(210)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
                    .start();
            }
        }
        List<Dialog> open = OPEN.get(activity);
        if (open == null) { open = new ArrayList<>(); OPEN.put(activity, open); }
        open.add(dialog);
        dialog.setOnDismissListener(d -> {
            List<Dialog> dialogs = OPEN.get(activity);
            if (dialogs == null) return;
            dialogs.remove(dialog);
            if (dialogs.isEmpty()) OPEN.remove(activity);
        });
    }

    static void dismissAll(Activity activity) {
        List<Dialog> dialogs = OPEN.remove(activity);
        if (dialogs == null) return;
        for (Dialog dialog : new ArrayList<>(dialogs)) {
            try { if (dialog.isShowing()) dialog.dismiss(); } catch (RuntimeException ignored) {}
        }
    }

    private static final class MaxScroll extends ScrollView {
        private final int max;
        MaxScroll(Context context, int max) { super(context); this.max = max; setFillViewport(false); setClipToPadding(false); }
        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }
}
