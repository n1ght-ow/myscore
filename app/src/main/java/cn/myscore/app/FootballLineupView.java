/** Source-backed formation and squad events; numbers replace portraits so the shape stays the data. */

package cn.myscore.app;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

final class FootballLineupView {
    private final Ui ui;
    private final MatchDetail detail;
    private final LinearLayout body;

    FootballLineupView(Ui ui, MatchDetail detail, LinearLayout body) {
        this.ui = ui;
        this.detail = detail;
        this.body = body;
    }

    void show(String selected, Consumer<String> changed) {
        Match match = this.detail.match;
        boolean home = !selected.equals(match.awayId);
        String teamId = home ? match.homeId : match.awayId;
        LinearLayout selector = this.ui.segmentedTrack();
        selector.setTag((Object)"football-team-filter");
        String[] ids = new String[]{match.homeId, match.awayId};
        String[] names = new String[]{match.home, match.away};
        String[] logos = new String[]{match.homeLogo, match.awayLogo};
        for (int i = 0; i < 2; ++i) {
            String id = ids[i];
            boolean on = i == 0 ? home : !home;
            LinearLayout choice = this.ui.row();
            choice.setGravity(android.view.Gravity.CENTER);
            choice.setPadding(this.ui.dp(10.0f), this.ui.dp(9.0f), this.ui.dp(10.0f), this.ui.dp(9.0f));
            choice.setMinimumHeight(this.ui.dp(44.0f));
            if (on) {
                this.ui.clickableDrawable(choice, this.ui.outlined(this.ui.elevated, this.ui.borderStrong, Ui.CONTROL_RADIUS - 2), Ui.CONTROL_RADIUS - 2);
            } else {
                this.ui.clickable(choice, Color.TRANSPARENT, Ui.CONTROL_RADIUS - 2);
            }
            choice.addView((View)Logos.view(this.ui, logos[i], names[i], 22));
            TextView name = Ui.singleLine(this.ui.text(names[i], 13, on ? this.ui.text : this.ui.muted, on));
            name.setPadding(this.ui.dp(8.0f), 0, 0, 0);
            choice.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
            choice.setContentDescription((CharSequence)EnglishDisplay.text(names[i] + (on ? ", selected" : ", view lineup")));
            choice.setSelected(on);
            choice.setFocusable(true);
            choice.setOnClickListener(v -> changed.accept(id));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1.0f);
            if (i > 0) {
                params.setMarginStart(this.ui.dp(4.0f));
            }
            selector.addView((View)choice, (ViewGroup.LayoutParams)params);
        }
        this.body.addView((View)selector);
        this.ui.gap(this.body, 16);
        String team = home ? match.home : match.away;
        String formation = this.detail.facts.stream().filter(f -> f.label().equals(team + " 阵型")).map(MatchDetail.Fact::value).findFirst().orElse("");
        MatchDetail.Table starters = this.find(teamId, "首发");
        LinearLayout title = this.ui.row();
        title.addView((View)this.ui.text("Starting XI", 16, this.ui.text, true), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (!formation.isBlank()) {
            title.addView(this.ui.badge(formation, this.ui.primarySoft, this.ui.primary));
        } else {
            title.addView((View)this.ui.text("Formation TBD", 12, this.ui.muted, false));
        }

        List lines = starters == null ? List.of() : FootballLayout.lines(starters, formation);
        LinearLayout pitchHost = this.ui.column(), benchHost = this.ui.column();
        title.setMinimumHeight(this.ui.dp(44));
        pitchHost.addView(title);
        title.setTag("football-starters-heading");
        this.ui.gap(pitchHost, 10);
        this.body.addView(this.ui.columns(pitchHost, benchHost, 360, 24), new LinearLayout.LayoutParams(-1, -2));
        if (lines.isEmpty()) {
            pitchHost.addView((View)this.ui.text("Full starting positions are not available", 13, this.ui.muted, false));
            if (starters != null) {
                this.list(starters, pitchHost);
            }
        } else {
            int grassA = this.ui.dark ? Color.parseColor("#0D3B2A") : Color.parseColor("#136443");
            int grassB = this.ui.dark ? Color.parseColor("#114633") : Color.parseColor("#17744E");
            LinearLayout pitch = new LinearLayout(this.ui.c){
                private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
                private final Paint turf = new Paint(Paint.ANTI_ALIAS_FLAG);

                protected void onDraw(Canvas canvas) {
                    super.onDraw(canvas);
                    float w = this.getWidth();
                    float h = this.getHeight();
                    int stripes = 8;
                    float stripeH = h / (float)stripes;
                    this.turf.setStyle(Paint.Style.FILL);
                    for (int s = 0; s < stripes; s++) {
                        this.turf.setColor((s & 1) == 0 ? grassA : grassB);
                        canvas.drawRect(0f, s * stripeH, w, (s + 1) * stripeH + 1f, this.turf);
                    }
                    // Subtle stadium floodlight radial glow + edge vignette for natural depth.
                    this.turf.setShader(new android.graphics.RadialGradient(
                        w * 0.5f, h * 0.42f, Math.max(1f, Math.max(w, h) * 0.68f),
                        new int[]{Color.argb(FootballLineupView.this.ui.dark ? 28 : 34, 255, 255, 255),
                            Color.TRANSPARENT,
                            Color.argb(FootballLineupView.this.ui.dark ? 62 : 38, 0, 0, 0)},
                        new float[]{0f, 0.55f, 1f},
                        android.graphics.Shader.TileMode.CLAMP));
                    canvas.drawRect(0f, 0f, w, h, this.turf);
                    this.turf.setShader(null);
                    this.ink.setColor(Color.WHITE);
                    this.ink.setAlpha(68);
                    this.ink.setStyle(Paint.Style.STROKE);
                    this.ink.setStrokeWidth((float)FootballLineupView.this.ui.dp(1.2f));
                    float m = FootballLineupView.this.ui.dp(10.0f);
                    float box = w * 0.14f;
                    float goal = w * 0.055f;
                    canvas.drawRect(m, m, w - m, h - m, this.ink);
                    canvas.drawLine(m, h * 0.5f, w - m, h * 0.5f, this.ink);
                    canvas.drawCircle(w / 2.0f, h * 0.5f, w * 0.145f, this.ink);
                    this.ink.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(w / 2.0f, h * 0.5f, (float)FootballLineupView.this.ui.dp(2.0f), this.ink);
                    this.ink.setStyle(Paint.Style.STROKE);
                    canvas.drawRect(w * 0.22f, m, w * 0.78f, m + box, this.ink);
                    canvas.drawRect(w * 0.35f, m, w * 0.65f, m + goal, this.ink);
                    canvas.drawRect(w * 0.22f, h - m - box, w * 0.78f, h - m, this.ink);
                    canvas.drawRect(w * 0.35f, h - m - goal, w * 0.65f, h - m, this.ink);
                    float spot = FootballLineupView.this.ui.dp(1.6f);
                    this.ink.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(w / 2.0f, m + box * 0.64f, spot, this.ink);
                    canvas.drawCircle(w / 2.0f, h - m - box * 0.64f, spot, this.ink);
                    this.ink.setStyle(Paint.Style.STROKE);
                    canvas.drawArc(w / 2.0f - w * 0.1f, m + box * 0.64f - w * 0.1f, w / 2.0f + w * 0.1f, m + box * 0.64f + w * 0.1f, 25.0f, 130.0f, false, this.ink);
                    canvas.drawArc(w / 2.0f - w * 0.1f, h - m - box * 0.64f - w * 0.1f, w / 2.0f + w * 0.1f, h - m - box * 0.64f + w * 0.1f, 205.0f, 130.0f, false, this.ink);
                    float corner = FootballLineupView.this.ui.dp(10.0f);
                    canvas.drawArc(m, m, m + corner * 2.0f, m + corner * 2.0f, 0.0f, 90.0f, false, this.ink);
                    canvas.drawArc(w - m - corner * 2.0f, m, w - m, m + corner * 2.0f, 90.0f, 90.0f, false, this.ink);
                    canvas.drawArc(m, h - m - corner * 2.0f, m + corner * 2.0f, h - m, 270.0f, 90.0f, false, this.ink);
                    canvas.drawArc(w - m - corner * 2.0f, h - m - corner * 2.0f, w - m, h - m, 180.0f, 90.0f, false, this.ink);
                }
            };
            pitch.setOrientation(LinearLayout.VERTICAL);
            pitch.setWillNotDraw(false);
            GradientDrawable background = this.ui.outlined(grassA, Ui.alpha(this.ui.primary, 90), 22);
            pitch.setBackground((Drawable)background);
            pitch.setClipToOutline(true);
            pitch.setTag((Object)"football-pitch");
            pitch.setPadding(this.ui.dp(6.0f), this.ui.dp(12.0f), this.ui.dp(6.0f), this.ui.dp(12.0f));
            float font = this.ui.c.getResources().getConfiguration().fontScale;
            ArrayList display = new ArrayList(lines);
            Collections.reverse(display);
            for (Object lineObj : display) {
                List line = (List)lineObj;
                if (font >= 1.5f) {
                    for (Object playerObj : line) {
                        pitch.addView(this.listPlayer((DetailRows.Entry)playerObj));
                    }
                    continue;
                }
                LinearLayout row = this.ui.row();
                row.setGravity(49);
                row.setPadding(0, this.ui.dp(9.0f), 0, this.ui.dp(9.0f));
                ArrayList across = new ArrayList(line);
                Collections.reverse(across);
                for (Object playerObj : across) {
                    row.addView(this.pitchPlayer((DetailRows.Entry)playerObj, across.size()), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
                }
                pitch.addView((View)row);
            }
            pitchHost.addView((View)pitch, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
            if (font >= 1.5f) {
                this.ui.gap(pitchHost, 8);
                pitchHost.addView((View)this.ui.text("Lines follow the starting formation · Tap a player for details", 11, this.ui.muted, false));
            }
        }
        this.ui.gap(pitchHost, 12);
        this.legend(pitchHost);
        TextView benchHeading = this.ui.text("Substitutes", 16, this.ui.text, true);
        benchHeading.setMinimumHeight(this.ui.dp(44));
        benchHeading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        benchHeading.setTag("football-bench-heading");
        benchHost.addView(benchHeading);
        this.ui.gap(benchHost, 10);
        MatchDetail.Table bench = this.find(teamId, "替补");
        if (bench == null) {
            benchHost.addView((View)this.ui.text("Bench list is not available", 13, this.ui.muted, false));
        } else {
            this.list(bench, benchHost);
        }
        MatchDetail.Table injuries = this.find(teamId, "伤停");
        if (injuries != null) {
            this.headingInto(benchHost, "Injuries and suspensions");
            this.list(injuries, benchHost);
        }

    }

    private MatchDetail.Table find(String team, String category) {
        return this.detail.tables.stream().filter(t -> t.tab.equals("lineup") && t.teamId.equals(team) && t.category.equals(category)).findFirst().orElse(null);
    }

    private void headingInto(LinearLayout host, String title) {
        this.ui.gap(host, 14);
        host.addView((View)this.ui.text(title, 16, this.ui.text, true));
        this.ui.gap(host, 10);
    }

    private void list(MatchDetail.Table table, LinearLayout host) {
        LinearLayout list = this.ui.column();
        list.setPadding(this.ui.dp(12.0f), 0, this.ui.dp(12.0f), 0);
        list.setBackground((Drawable)this.ui.panel());
        for (int i = 0; i < table.rows.size(); ++i) {
            if (i > 0) {
                list.addView(this.ui.divider());
            }
            list.addView(this.listPlayer(new DetailRows.Entry(table, table.rows.get(i), i < table.people.size() ? table.people.get(i) : null)));
        }
        host.addView((View)list);
    }

    private View pitchPlayer(DetailRows.Entry entry, int rowSize) {
        MatchDetail.Person person = entry.person();
        LinearLayout player = this.ui.column();
        player.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        player.setPadding(this.ui.dp(2.0f), this.ui.dp(2.0f), this.ui.dp(2.0f), this.ui.dp(2.0f));
        player.setTag((Object)"football-pitch-player");
        FrameLayout holder = new FrameLayout(this.ui.c);
        holder.addView(this.jersey(person, 42, 46, 15, true), (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(this.ui.dp(42.0f), this.ui.dp(46.0f), android.view.Gravity.CENTER));
        player.addView((View)holder, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, this.ui.dp(48.0f)));
        TextView name = Ui.singleLine(this.ui.text(this.shortName(person), rowSize >= 5 ? 10 : 11, Color.WHITE, true));
        name.setGravity(android.view.Gravity.CENTER);
        int hPad = this.ui.dp(rowSize >= 5 ? 2 : 4);
        name.setPadding(hPad, 0, hPad, 0);
        name.setShadowLayer(this.ui.dp(2.5f), 0f, this.ui.dp(1.0f), Color.argb(190, 0, 0, 0));
        player.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-2, -2));
        View stats = this.stats(entry, false);
        if (stats != null) {
            this.ui.gap(player, 2);
            LinearLayout.LayoutParams statsLp = new LinearLayout.LayoutParams(-2, -2);
            statsLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            player.addView(stats, statsLp);
        }
        this.click((View)player, entry);
        return player;
    }

    private View listPlayer(DetailRows.Entry entry) {
        LinearLayout row = this.ui.row();
        row.setPadding(this.ui.dp(4.0f), this.ui.dp(8.0f), this.ui.dp(4.0f), this.ui.dp(8.0f));
        MatchDetail.Person person = entry.person();
        if (person != null) {
            row.addView(this.jersey(person, 30, 34, 12), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(this.ui.dp(30.0f), this.ui.dp(34.0f)));
        }
        LinearLayout words = this.ui.column();
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        wp.setMarginStart(this.ui.dp(10.0f));
        words.addView((View)Ui.singleLine(this.ui.text(person == null ? DetailRows.cell(entry.values(), 0) : person.name(), 14, this.ui.text, true)));
        View meta = this.stats(entry, true);
        if (meta != null) {
            this.ui.gap(words, 4);
            words.addView(meta, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        }
        row.addView((View)words, (ViewGroup.LayoutParams)wp);
        this.click((View)row, entry);
        return row;
    }

    private View stats(DetailRows.Entry entry, boolean pairing) {
        String swap;
        String position;
        boolean onPitch = !pairing;
        Wrap line = new Wrap(onPitch);
        line.setGap(this.ui.dp(6.0f), this.ui.dp(3.0f));
        if (pairing && entry.person() != null && !(position = DetailParsers.label(entry.person().position())).isBlank() && !position.equals("替补")) {
            line.addView((View)this.ui.text(EnglishDisplay.text(position), 10, this.ui.muted, false));
        }
        int goals = (int)DetailRows.number(FootballLayout.value(entry, "进球"));
        int yellow = (int)DetailRows.number(FootballLayout.value(entry, "黄牌"));
        int red = (int)DetailRows.number(FootballLayout.value(entry, "红牌"));
        if (goals > 0) {
            line.addView(this.mark("goal", goals > 1 ? String.valueOf(goals) : "", onPitch));
        }
        if (yellow > 0) {
            line.addView(this.mark("yellow", yellow > 1 ? String.valueOf(yellow) : "", onPitch));
        }
        if (red > 0) {
            line.addView(this.mark("red", red > 1 ? String.valueOf(red) : "", onPitch));
        }
        String state = FootballLayout.value(entry, "状态");
        boolean off = state.equals("已换下");
        boolean in = state.equals("替补登场");
        if (off || in) {
            line.addView(this.mark(off ? "out" : "in", this.minute(entry), onPitch));
        }
        if (pairing && (off || in) && !(swap = this.replacement(entry)).isBlank()) {
            line.addView((View)this.ui.text(EnglishDisplay.text(swap), 10, this.ui.muted, false));
        }
        if (line.getChildCount() == 0) {
            return null;
        }
        return line;
    }

    private View mark(String kind, String text, boolean onPitch) {
        LinearLayout item = this.ui.row();
        EventMark icon = new EventMark(kind, onPitch);
        item.addView((View)icon, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(this.ui.dp(12.0f), this.ui.dp(12.0f)));
        if (text != null && !text.isBlank()) {
            TextView label = this.ui.text(text, 10, onPitch ? Color.WHITE : this.ui.muted, true);
            label.setPadding(this.ui.dp(2.0f), 0, 0, 0);
            if (onPitch) {
                label.setShadowLayer(this.ui.dp(2.5f), 0f, this.ui.dp(1.0f), Color.argb(190, 0, 0, 0));
            }
            item.addView((View)label);
        }
        return item;
    }

    private String minute(DetailRows.Entry entry) {
        String sub = FootballLayout.value(entry, "换人");
        if (FootballMetrics.missing(sub)) {
            return "";
        }
        String first = sub.split(" ", 2)[0];
        return first.matches("[0-9+'’]+") ? first : "";
    }

    private String replacement(DetailRows.Entry entry) {
        String sub = FootballLayout.value(entry, "换人");
        if (FootballMetrics.missing(sub)) {
            return "";
        }
        int split = sub.indexOf("· ");
        return split < 0 ? "" : sub.substring(split + 2).trim();
    }

    private void legend(LinearLayout host) {
        LinearLayout legend = this.ui.column();
        legend.setTag((Object)"football-event-legend");
        Wrap wrap = new Wrap(true);
        wrap.setGap(this.ui.dp(12.0f), this.ui.dp(4.0f));
        for (String[] item : new String[][]{{"goal", "Goal"}, {"yellow", "Yellow card"}, {"red", "Red card"}, {"out", "Subbed off"}, {"in", "Subbed on"}}) {
            LinearLayout pair = this.ui.row();
            pair.addView(this.mark(item[0], "", false), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-2, -2));
            TextView label = this.ui.text(item[1], 11, this.ui.muted, false);
            label.setPadding(this.ui.dp(4.0f), 0, 0, 0);
            pair.addView((View)label);
            wrap.addView((View)pair);
        }
        legend.addView((View)wrap, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, -2));
        host.addView((View)legend);
    }

    private View jersey(MatchDetail.Person person, int width, int height, int numberSp) {
        return this.jersey(person, width, height, numberSp, false);
    }

    private View jersey(MatchDetail.Person person, int width, int height, int numberSp, boolean onPitch) {
        FrameLayout token = new FrameLayout(this.ui.c);
        boolean keeper = person != null && DetailParsers.label(person.position()).equals("门将");
        token.addView((View)new Jersey(keeper, onPitch), (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(-1, -1));
        int ink = onPitch ? (keeper ? Color.parseColor("#181205") : Color.parseColor("#0A1510")) : (keeper ? this.ui.warn : this.ui.text);
        TextView number = this.ui.text(person == null || person.jersey().isBlank() ? "—" : person.jersey(), numberSp, ink, true);
        number.setTextSize(1, (float)numberSp);
        number.setGravity(android.view.Gravity.CENTER);
        number.setIncludeFontPadding(false);
        token.addView((View)number, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(-1, -1));
        token.setImportantForAccessibility(2);
        return token;
    }

    private String shortName(MatchDetail.Person person) {
        if (person == null) {
            return "";
        }
        String name = DetailFormat.shortName(person.name());
        return name.isBlank() ? person.name() : name;
    }

    private void click(View view, DetailRows.Entry entry) {
        view.setMinimumHeight(this.ui.dp(48.0f));
        view.setFocusable(true);
        this.ui.clickable(view, 0, 8);
        String who = entry.person() == null ? EnglishDisplay.text(DetailRows.cell(entry.values(), 0)) : (entry.person().jersey().isBlank() ? "" : "Jersey " + entry.person().jersey() + ", ") + entry.person().name() + ", " + EnglishDisplay.text(DetailParsers.label(entry.person().position()));
        String events = EnglishDisplay.text(FootballMetrics.events(entry).replace("进球", "Goals").replace("助攻", "Assists").replace("乌龙球", "Own goals").replace("黄牌", "Yellow cards").replace("红牌", "Red cards"));
        view.setContentDescription((CharSequence)EnglishDisplay.text(who + (events.isBlank() ? "" : ", " + events)));
        view.setOnClickListener(v -> {
            MatchDetail.Person person = entry.person();
            String name = person == null ? EnglishDisplay.text(DetailRows.cell(entry.values(), 0)) : person.name();
            ArrayList<String> subParts = new ArrayList<>();
            if (person != null) {
                if (!person.team().isBlank()) subParts.add(person.team());
                String pos = DetailParsers.label(person.position());
                if (!pos.isBlank() && !pos.equals("替补")) subParts.add(EnglishDisplay.text(pos));
                if (!person.jersey().isBlank()) subParts.add("#" + person.jersey());
            }
            String rawState = FootballLayout.value(entry, "状态");
            String badge = "";
            boolean badgePositive = false;
            if (rawState.equals("已换下")) {
                badge = "Subbed off";
            } else if (rawState.equals("替补登场")) {
                badge = "Subbed on";
                badgePositive = true;
            } else if (person != null && person.starter()) {
                badge = "Starting";
                badgePositive = true;
            } else if (person != null) {
                badge = "Bench";
            }
            ArrayList<Sheet.PlayerStat> highlights = new ArrayList<>();
            ArrayList<Sheet.PlayerStat> details = new ArrayList<>();
            java.util.HashSet<String> picked = new java.util.HashSet<>();
            for (String preferred : new String[]{"评分", "进球", "助攻", "黄牌", "红牌"}) {
                if (highlights.size() >= 4) break;
                String rawVal = FootballLayout.value(entry, preferred);
                if (FootballMetrics.missing(rawVal)) continue;
                if (!preferred.equals("评分") && DetailRows.number(rawVal) <= 0) continue;
                highlights.add(new Sheet.PlayerStat(column(preferred), EnglishDisplay.text(DetailParsers.label(rawVal))));
                picked.add(preferred);
            }
            for (int i = 1; i < entry.table().columns.size(); ++i) {
                String key = entry.table().columns.get(i);
                if (key.equals("站位") || key.equals("状态") || picked.contains(key)) continue;
                String val = EnglishDisplay.text(DetailParsers.label(DetailRows.cell(entry.values(), i)));
                if (val.isBlank()) val = "—";
                details.add(new Sheet.PlayerStat(column(key), val));
            }
            Sheet.player((Activity)this.ui.c, new Sheet.PlayerCard(
                name,
                String.join(" · ", subParts),
                badge,
                badgePositive,
                person == null ? "" : person.photo(),
                person == null ? "" : person.teamLogo(),
                person == null ? "" : person.team(),
                highlights,
                details
            ));
        });
    }

    private static String column(String key) {
        return switch (key) {
            case "进球" -> "Goals";
            case "助攻" -> "Assists";
            case "抢断" -> "Tackles";
            case "传球" -> "Passes";
            default -> EnglishDisplay.text(key);
        };
    }

    private final class Wrap
    extends ViewGroup {
        private final boolean centered;
        private int gapX;
        private int gapY;
        private int[] lineOf;
        private int[] lineWidth;
        private int[] lineHeight;
        private int lineCount;

        Wrap(boolean centered) {
            super(FootballLineupView.this.ui.c);
            this.lineOf = new int[0];
            this.lineWidth = new int[0];
            this.lineHeight = new int[0];
            this.centered = centered;
            this.setClipChildren(false);
        }

        void setGap(int x, int y) {
            this.gapX = x;
            this.gapY = y;
        }

        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = View.MeasureSpec.getSize((int)widthSpec);
            if (View.MeasureSpec.getMode((int)widthSpec) == View.MeasureSpec.UNSPECIFIED) {
                width = FootballLineupView.this.ui.c.getResources().getDisplayMetrics().widthPixels;
            }
            int available = Math.max(0, width - this.getPaddingLeft() - this.getPaddingRight());
            int count = this.getChildCount();
            this.ensure(count);
            int used = 0;
            int height = this.getPaddingTop() + this.getPaddingBottom();
            for (int i = 0; i < count; ++i) {
                View child = this.getChildAt(i);
                child.measure(View.MeasureSpec.makeMeasureSpec((int)available, (int)Integer.MIN_VALUE), View.MeasureSpec.makeMeasureSpec((int)0, (int)0));
                int cw = Math.min(child.getMeasuredWidth(), available);
                int ch = child.getMeasuredHeight();
                if (used > 0 && used + this.gapX + cw > available) {
                    height += this.lineHeight[this.lineCount - 1] + this.gapY;
                    used = 0;
                }
                if (used == 0) {
                    this.lineOf[i] = this.lineCount;
                    this.lineWidth[this.lineCount] = cw;
                    this.lineHeight[this.lineCount] = ch;
                    ++this.lineCount;
                } else {
                    this.lineOf[i] = this.lineCount - 1;
                    int n = this.lineCount - 1;
                    this.lineWidth[n] = this.lineWidth[n] + (this.gapX + cw);
                    this.lineHeight[this.lineCount - 1] = Math.max(this.lineHeight[this.lineCount - 1], ch);
                }
                used += used == 0 ? cw : this.gapX + cw;
            }
            if (this.lineCount > 0) {
                height += this.lineHeight[this.lineCount - 1];
            }
            int maxLine = 0;
            for (int line = 0; line < this.lineCount; ++line) {
                maxLine = Math.max(maxLine, this.lineWidth[line]);
            }
            int measuredWidth = View.MeasureSpec.getMode((int)widthSpec) == View.MeasureSpec.EXACTLY
                ? width
                : Math.min(width, maxLine + this.getPaddingLeft() + this.getPaddingRight());
            this.setMeasuredDimension(measuredWidth, height);
        }

        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int available = Math.max(0, this.getWidth() - this.getPaddingLeft() - this.getPaddingRight());
            int y = this.getPaddingTop();
            int index = 0;
            for (int line = 0; line < this.lineCount; ++line) {
                int x = this.centered ? this.getPaddingLeft() + Math.max(0, (available - this.lineWidth[line]) / 2) : this.getPaddingLeft();
                int first = index;
                while (index < this.getChildCount() && this.lineOf[index] == line) {
                    View child = this.getChildAt(index);
                    child.layout(x, y + Math.max(0, (this.lineHeight[line] - child.getMeasuredHeight()) / 2), x + child.getMeasuredWidth(), y + Math.max(0, (this.lineHeight[line] - child.getMeasuredHeight()) / 2) + child.getMeasuredHeight());
                    x += child.getMeasuredWidth() + this.gapX;
                    ++index;
                }
                if (index == first) break;
                y += this.lineHeight[line] + this.gapY;
            }
        }

        private void ensure(int count) {
            if (this.lineOf.length < count) {
                this.lineOf = new int[count];
                this.lineWidth = new int[count];
                this.lineHeight = new int[count];
            }
            this.lineCount = 0;
        }
    }

    private final class EventMark
    extends View {
        private final String kind;
        private final boolean onPitch;
        private final Paint paint;
        private final Path ball;

        EventMark(String kind, boolean onPitch) {
            super(FootballLineupView.this.ui.c);
            this.paint = new Paint(1);
            this.ball = new Path();
            this.kind = kind;
            this.onPitch = onPitch;
            this.setImportantForAccessibility(2);
            for (int i = 0; i < 5; ++i) {
                double a = Math.PI * 2 * (double)i / 5.0 - 1.5707963267948966;
                float x = 10.0f + (float)Math.cos(a) * 3.1f;
                float y = 10.0f + (float)Math.sin(a) * 3.1f;
                if (i == 0) {
                    this.ball.moveTo(x, y);
                    continue;
                }
                this.ball.lineTo(x, y);
            }
            this.ball.close();
        }

        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.scale((float)this.getWidth() / 20.0f, (float)this.getHeight() / 20.0f);
            this.paint.setStyle(Paint.Style.FILL);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            if (this.kind.equals("yellow") || this.kind.equals("red")) {
                this.paint.setColor(this.kind.equals("yellow") ? Color.rgb((int)244, (int)201, (int)64) : Color.rgb((int)217, (int)55, (int)66));
                canvas.drawRoundRect(5.2f, 2.2f, 14.8f, 17.8f, 2.4f, 2.4f, this.paint);
            } else if (this.kind.equals("goal")) {
                this.paint.setColor(this.onPitch ? Color.WHITE : FootballLineupView.this.ui.text);
                this.paint.setStyle(Paint.Style.STROKE);
                this.paint.setStrokeWidth(1.5f);
                canvas.drawCircle(10.0f, 10.0f, 7.2f, this.paint);
                this.paint.setStrokeWidth(1.1f);
                for (int i = 0; i < 5; ++i) {
                    double a = Math.PI * 2 * (double)i / 5.0 - 1.5707963267948966;
                    float cx = (float)Math.cos(a);
                    float cy = (float)Math.sin(a);
                    canvas.drawLine(10.0f + cx * 3.1f, 10.0f + cy * 3.1f, 10.0f + cx * 6.9f, 10.0f + cy * 6.9f, this.paint);
                }
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(this.ball, this.paint);
            } else {
                int arrowColor = this.kind.equals("out")
                    ? (this.onPitch ? Color.parseColor("#FF7A75") : FootballLineupView.this.ui.error)
                    : (this.onPitch ? Color.parseColor("#6EE7B7") : FootballLineupView.this.ui.primary);
                this.paint.setColor(arrowColor);
                this.paint.setStyle(Paint.Style.STROKE);
                this.paint.setStrokeWidth(2.0f);
                boolean out = this.kind.equals("out");
                canvas.drawLine(10.0f, 3.8f, 10.0f, 16.2f, this.paint);
                float tip = out ? 16.2f : 3.8f;
                float wing = out ? 12.0f : 8.0f;
                canvas.drawLine(6.2f, wing, 10.0f, tip, this.paint);
                canvas.drawLine(10.0f, tip, 13.8f, wing, this.paint);
            }
            canvas.restore();
        }
    }

    private final class Jersey
    extends View {
        private final boolean keeper;
        private final boolean onPitch;
        private final Paint ink;
        private final Path shirt;
        private final Path collar;

        Jersey(boolean keeper, boolean onPitch) {
            super(FootballLineupView.this.ui.c);
            this.ink = new Paint(1);
            this.shirt = new Path();
            this.collar = new Path();
            this.keeper = keeper;
            this.onPitch = onPitch;
            this.setImportantForAccessibility(2);
        }

        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = this.getWidth();
            float h = this.getHeight();
            float pad = Math.max(1, FootballLineupView.this.ui.dp(0.8f));
            this.shirt.reset();
            this.shirt.moveTo(w * 0.31f, pad + h * 0.02f);
            this.shirt.lineTo(w * 0.39f, pad);
            this.shirt.cubicTo(w * 0.44f, h * 0.14f, w * 0.56f, h * 0.14f, w * 0.61f, pad);
            this.shirt.lineTo(w * 0.69f, pad + h * 0.02f);
            this.shirt.lineTo(w * 0.96f - pad, h * 0.21f);
            this.shirt.lineTo(w * 0.85f, h * 0.39f);
            this.shirt.lineTo(w * 0.78f, h * 0.33f);
            this.shirt.lineTo(w * 0.78f, h - h * 0.06f);
            this.shirt.quadTo(w * 0.78f, h - pad, w * 0.71f, h - pad);
            this.shirt.lineTo(w * 0.29f, h - pad);
            this.shirt.quadTo(w * 0.22f, h - pad, w * 0.22f, h - h * 0.06f);
            this.shirt.lineTo(w * 0.22f, h * 0.33f);
            this.shirt.lineTo(w * 0.15f, h * 0.39f);
            this.shirt.lineTo(w * 0.04f + pad, h * 0.21f);
            this.shirt.close();
            this.collar.reset();
            this.collar.moveTo(w * 0.37f, pad + h * 0.01f);
            this.collar.cubicTo(w * 0.43f, h * 0.17f, w * 0.57f, h * 0.17f, w * 0.63f, pad + h * 0.01f);
            this.ink.setStyle(Paint.Style.FILL);
            if (this.onPitch) {
                this.ink.setColor(this.keeper ? Color.parseColor("#FBBF24") : Color.parseColor("#F4F8FA"));
            } else {
                this.ink.setColor(this.keeper ? FootballLineupView.this.ui.warnSoft : FootballLineupView.this.ui.tonal);
            }
            canvas.drawPath(this.shirt, this.ink);
            this.ink.setStyle(Paint.Style.STROKE);
            this.ink.setStrokeJoin(Paint.Join.ROUND);
            this.ink.setStrokeCap(Paint.Cap.ROUND);
            this.ink.setStrokeWidth((float)FootballLineupView.this.ui.dp(1.2f));
            this.ink.setColor(this.onPitch ? (this.keeper ? Color.parseColor("#D97706") : Color.parseColor("#D5E5DE")) : (this.keeper ? FootballLineupView.this.ui.warn : FootballLineupView.this.ui.borderStrong));
            canvas.drawPath(this.shirt, this.ink);
            this.ink.setStrokeWidth((float)FootballLineupView.this.ui.dp(0.8f));
            this.ink.setAlpha(140);
            canvas.drawPath(this.collar, this.ink);
            this.ink.setAlpha(255);
        }
    }
}
