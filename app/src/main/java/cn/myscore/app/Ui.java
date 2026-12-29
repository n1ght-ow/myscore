package cn.myscore.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Apple iOS 26 Liquid Glass design system inspired by 0kzh/glisse:
 * Translucent optical glass surfaces, directional Fresnel specular rims,
 * luminous ambient backdrops, and damped-spring interactive press feedback.
 */
final class Ui {
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    /** A window hint only: Android still owns power, thermal and user refresh policy. */
    static void highRefresh(android.view.Window window) {
        if (window == null) return;
        android.view.Display display = window.getDecorView().getDisplay();
        if (display == null) return;
        android.view.Display.Mode current = display.getMode();
        float best = current.getRefreshRate();
        for (android.view.Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                && mode.getPhysicalHeight() == current.getPhysicalHeight()) {
                best = Math.max(best, mode.getRefreshRate());
            }
        }
        android.view.WindowManager.LayoutParams params = window.getAttributes();
        if (params.preferredDisplayModeId == 0 && Math.abs(params.preferredRefreshRate - best) < 0.1f) return;
        params.preferredDisplayModeId = 0;
        params.preferredRefreshRate = best;
        window.setAttributes(params);
    }

    final Context c;
    final boolean dark;
    static final int CARD_RADIUS = 22, CONTROL_RADIUS = 16, PILL_RADIUS = 999, SHEET_RADIUS = 30;

    // Core surface & typography tokens (preserving existing public/package field names)
    final int bg, surface, elevated, text, muted, dim, primary, onPrimary, primarySoft;
    final int tonal, line, border, borderStrong, error, errorSoft, action, onAction;
    final int live, liveSoft, info, infoSoft, warn, warnSoft;
    // Glisse Liquid Glass optical tokens
    final int glassFill, fieldGlassFill, floatingFill, glassEdge, segmentTrackFill, glassShadow;
    final int scheduleBackground, scheduleSurface, scheduleControl, scheduleSelection, scheduleAccent, scheduleMuted;
    final float rimShine, fieldRimShine;

    private static Typeface interRegular, interMedium, interBold;
    final Typeface regular, medium, heavy;

    static boolean isDark(Context context) {
        String theme = context.getSharedPreferences("settings", 0).getString("theme", "dark");
        return "dark".equals(theme)
            || ("system".equals(theme)
            && (context.getResources().getConfiguration().uiMode
            & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES);
    }

    Ui(Context c, boolean dark) {
        this.c = c;
        this.dark = dark;
        if (interRegular == null) {
            try {
                interRegular = new Typeface.Builder(c.getAssets(), "fonts/Inter.ttf").setWeight(400).build();
                interMedium = new Typeface.Builder(c.getAssets(), "fonts/Inter.ttf").setWeight(600).build();
                interBold = new Typeface.Builder(c.getAssets(), "fonts/Inter.ttf").setWeight(700).build();
            } catch (RuntimeException ignored) {}
        }
        regular = interRegular == null ? REGULAR : interRegular;
        medium = interMedium == null ? MEDIUM : interMedium;
        heavy = interBold == null ? BOLD : interBold;
        scheduleBackground = dark ? 0xff10151e : 0xfff2f5f9;
        scheduleSurface = dark ? 0xff1a222f : Color.WHITE;
        scheduleControl = dark ? 0xff222d3d : 0xffe7edf5;
        scheduleSelection = dark ? 0xff294261 : 0xffd9e8fa;
        scheduleAccent = dark ? 0xff9accff : 0xff16548e;
        scheduleMuted = dark ? 0xffa2afc2 : 0xff526279;

        if (dark) {
            // Glisse dark tokens (styles.css [data-theme="dark"])
            bg = Color.parseColor("#070B14");
            glassFill = Color.argb(166, 36, 40, 50);          // --lg-glass ~65%
            fieldGlassFill = Color.argb(92, 114, 120, 136);   // --lg-field-glass ~36%
            floatingFill = Color.argb(214, 24, 28, 36);       // --lg-surface ~84%
            glassEdge = Color.argb(34, 255, 255, 255);        // --lg-edge
            segmentTrackFill = Color.argb(72, 12, 16, 24);    // --lg-tab-well
            glassShadow = Color.argb(115, 0, 0, 0);           // --lg-shadow
            rimShine = 0.24f;                                 // --lg-rim-shine (boosted subtly for OLED clarity)
            fieldRimShine = 0.36f;                            // --lg-field-shine

            surface = glassFill;
            elevated = Color.argb(204, 62, 68, 84);           // --lg-segment-thumb / lifted glass
            tonal = fieldGlassFill;
            line = Color.argb(36, 235, 235, 245);             // --lg-separator
            border = Color.argb(34, 255, 255, 255);
            borderStrong = Color.argb(60, 255, 255, 255);
            text = Color.parseColor("#FFFFFF");               // --lg-foreground
            muted = Color.argb(176, 235, 235, 245);           // --lg-muted
            dim = Color.argb(122, 235, 235, 245);
            primary = Color.parseColor("#30D158");            // --lg-on
            onPrimary = Color.parseColor("#052212");
            primarySoft = Color.argb(56, 48, 209, 88);
            live = Color.parseColor("#FF4245");               // --lg-destructive
            liveSoft = Color.argb(62, 255, 66, 69);
            info = Color.parseColor("#0091FF");               // --lg-fill
            infoSoft = Color.argb(56, 0, 145, 255);
            warn = Color.parseColor("#FFB340");
            warnSoft = Color.argb(56, 255, 179, 64);
            error = Color.parseColor("#FF453A");
            errorSoft = Color.argb(60, 255, 69, 58);
            action = Color.parseColor("#0091FF");             // --lg-fill
            onAction = Color.parseColor("#FFFFFF");
        } else {
            // Glisse light tokens (styles.css [data-theme="light"])
            bg = Color.parseColor("#EAF1FB");
            glassFill = Color.argb(172, 255, 255, 255);       // --lg-glass ~67%
            fieldGlassFill = Color.argb(148, 252, 252, 255);  // --lg-field-glass ~58%
            floatingFill = Color.argb(220, 250, 251, 255);    // --lg-surface ~86%
            glassEdge = Color.argb(24, 15, 25, 45);           // --lg-edge
            segmentTrackFill = Color.argb(32, 100, 112, 134); // --lg-segment-track
            glassShadow = Color.argb(38, 25, 35, 55);         // --lg-shadow
            rimShine = 0.42f;                                 // --lg-rim-shine
            fieldRimShine = 0.62f;                            // --lg-field-shine

            surface = glassFill;
            elevated = Color.argb(242, 255, 255, 255);        // --lg-segment-thumb
            tonal = fieldGlassFill;
            line = Color.argb(36, 60, 60, 67);                // --lg-separator
            border = Color.argb(24, 15, 25, 45);
            borderStrong = Color.argb(42, 15, 25, 45);
            text = Color.parseColor("#14181F");               // --lg-foreground ~88% black
            muted = Color.argb(168, 60, 60, 67);              // --lg-muted
            dim = Color.argb(122, 60, 60, 67);
            primary = Color.parseColor("#1CA849");            // high-contrast --lg-on on light glass
            onPrimary = Color.parseColor("#FFFFFF");
            primarySoft = Color.argb(44, 52, 199, 89);
            live = Color.parseColor("#FF383C");               // --lg-destructive
            liveSoft = Color.argb(42, 255, 56, 60);
            info = Color.parseColor("#0088FF");               // --lg-fill
            infoSoft = Color.argb(40, 0, 136, 255);
            warn = Color.parseColor("#D97706");
            warnSoft = Color.argb(42, 245, 158, 11);
            error = Color.parseColor("#E02424");
            errorSoft = Color.argb(40, 255, 56, 60);
            action = Color.parseColor("#0088FF");             // --lg-fill
            onAction = Color.parseColor("#FFFFFF");
        }
    }

    /** Atmospheric Liquid Glass wallpaper backdrop behind every Activity window. */
    Drawable windowBackdrop() {
        return new LiquidGlass.BackdropDrawable(dark);
    }

    /** Applies edge-to-edge transparent system bars and atmospheric Liquid Glass backdrop to an Activity. */
    void applyWindow(android.app.Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        android.view.Window window = activity.getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setBackgroundDrawable(windowBackdrop());
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        }
    }

    void applyScheduleWindow(android.app.Activity activity) {
        applyWindow(activity);
        android.view.Window window = activity.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(scheduleBackground));
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (android.os.Build.VERSION.SDK_INT < 30) {
            View decor = window.getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    /** Tasteful identity accent color per competition / sport. */
    int sportAccent(String leagueId, String sportGroup) {
        if (leagueId != null) {
            switch (leagueId) {
                case "epl": return Color.parseColor(dark ? "#A78BFA" : "#7C3AED");
                case "ucl": return Color.parseColor(dark ? "#60A5FA" : "#2563EB");
                case "fa": return Color.parseColor(dark ? "#F472B6" : "#DB2777");
                case "efl": return Color.parseColor(dark ? "#34D399" : "#059669");
                case "intl": return Color.parseColor(dark ? "#38BDF8" : "#0284C7");
                case "nba": return Color.parseColor(dark ? "#FB923C" : "#EA580C");
                case "nfl": return Color.parseColor(dark ? "#34D399" : "#0D9464");
                case "f1": return Color.parseColor(dark ? "#F87171" : "#DC2626");
                case "cs2": return Color.parseColor(dark ? "#FBBF24" : "#D97706");
            }
        }
        if (sportGroup != null) {
            if ("NBA".equals(sportGroup)) return Color.parseColor(dark ? "#FB923C" : "#EA580C");
            if ("NFL".equals(sportGroup)) return Color.parseColor(dark ? "#34D399" : "#0D9464");
            if ("F1".equals(sportGroup)) return Color.parseColor(dark ? "#F87171" : "#DC2626");
            if ("CS2".equals(sportGroup)) return Color.parseColor(dark ? "#FBBF24" : "#D97706");
            if ("足球".equals(sportGroup) || "Football".equals(sportGroup)) return Color.parseColor(dark ? "#60A5FA" : "#2563EB");
        }
        return primary;
    }

    int zoneColor(ScoreFeedOrganizer.Zone zone) {
        if (zone == null) return Color.TRANSPARENT;
        return switch (zone) {
            case CHAMPIONS -> info;
            case QUALIFY -> primary;
            case PLAY_IN -> warn;
            case RELEGATION -> error;
            case PODIUM_GOLD -> Color.parseColor(dark ? "#FBBF24" : "#D97706");
            case PODIUM_SILVER -> Color.parseColor(dark ? "#CBD5E1" : "#64748B");
            case PODIUM_BRONZE -> Color.parseColor(dark ? "#FB923C" : "#C2410C");
            default -> Color.TRANSPARENT;
        };
    }

    static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((Math.max(0, Math.min(255, a)) & 0xFF) << 24);
    }

    int dp(float n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }

    /** Scores and the last action share a center axis, including three digits at large font sizes. */
    int scoreColumnWidth(int sp) {
        return Math.max(dp(48), (int) Math.ceil(text("", sp, text, true).getPaint().measureText("888")) + dp(8));
    }

    /** The measured pane, rather than the device width, owns its column breakpoint. */
    LinearLayout columns(LinearLayout left, LinearLayout right, int minimumDp, int gapDp) {
        View gap = new View(c);
        LinearLayout pair = new LinearLayout(c) {
            private int mode = -1;
            @Override protected void onMeasure(int width, int height) {
                boolean hasLeft = left.getChildCount() > 0, hasRight = right.getChildCount() > 0;
                boolean wide = MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED
                    && MeasureSpec.getSize(width) >= dp(2 * minimumDp * Math.max(1, c.getResources().getConfiguration().fontScale) + gapDp);
                int next = (wide ? 4 : 0) + (hasLeft ? 2 : 0) + (hasRight ? 1 : 0);
                if (next != mode) {
                    mode = next;
                    setOrientation(wide ? HORIZONTAL : VERTICAL);
                    left.setVisibility(hasLeft ? VISIBLE : GONE);
                    right.setVisibility(hasRight ? VISIBLE : GONE);
                    gap.setVisibility(hasLeft && hasRight ? VISIBLE : GONE);
                    left.setLayoutParams(new LinearLayout.LayoutParams(wide && hasRight ? 0 : -1, -2, wide && hasRight ? 1 : 0));
                    right.setLayoutParams(new LinearLayout.LayoutParams(wide && hasLeft ? 0 : -1, -2, wide && hasLeft ? 1 : 0));
                    gap.setLayoutParams(new LinearLayout.LayoutParams(wide ? dp(gapDp) : 1, wide ? 1 : dp(gapDp)));
                }
                super.onMeasure(width, height);
            }
        };
        pair.setGravity(Gravity.TOP);
        pair.setTag("adaptive-columns");
        pair.addView(left);
        pair.addView(gap);
        pair.addView(right);
        return pair;
    }

    int contentWidthDp() {
        int width = c.getResources().getConfiguration().screenWidthDp;
        return Math.min(640, width);
    }

    int pageInset() { return dp(Math.max(0, (c.getResources().getConfiguration().screenWidthDp - 640) / 2f)); }

    static void revealPage(View content) {
        revealHorizontal(content, 0);
    }

    static void revealHorizontal(View content, int direction) {
        if (content == null) return;
        content.animate().cancel();
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            content.setAlpha(1f);
            content.setTranslationX(0f);
            content.setTranslationY(0f);
            return;
        }
        float d = content.getResources().getDisplayMetrics().density;
        if (direction != 0) {
            content.setAlpha(0.25f);
            content.setTranslationX(direction * 18f * d);
            content.setTranslationY(0f);
            content.animate().alpha(1f).translationX(0f).setDuration(220)
                .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start();
        } else {
            content.setAlpha(0.38f);
            content.setTranslationX(0f);
            content.setTranslationY(8f * d);
            content.animate().alpha(1f).translationY(0f).setDuration(210)
                .setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start();
        }
    }

    static void swapText(TextView view, String next) {
        if (view == null) return;
        CharSequence display = EnglishDisplay.text(next);
        if (display.toString().contentEquals(view.getText())) return;
        view.animate().cancel();
        view.setText(display);
        if (!view.isLaidOut() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1f);
            view.setTranslationY(0f);
            return;
        }
        float dy = 4f * view.getResources().getDisplayMetrics().density;
        view.setAlpha(0.15f);
        view.setTranslationY(dy);
        view.animate().alpha(1f).translationY(0f).setDuration(220)
            .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f))
            .start();
    }

    LinearLayout column() { LinearLayout v = new LinearLayout(c); v.setOrientation(LinearLayout.VERTICAL); return v; }
    LinearLayout row() { LinearLayout v = new LinearLayout(c); v.setOrientation(LinearLayout.HORIZONTAL); v.setGravity(Gravity.CENTER_VERTICAL); return v; }

    private static class DisplayText extends TextView {
        DisplayText(Context context) { super(context); }
        @Override public void setText(CharSequence value, BufferType type) { super.setText(EnglishDisplay.text(value), type); }
        @Override public void setContentDescription(CharSequence value) { super.setContentDescription(value == null ? null : EnglishDisplay.text(value)); }
    }

    TextView text(String s, int sp, int color, boolean bold) {
        if ("null".equals(s)) s = "";
        TextView v = new DisplayText(c);
        v.setText(s);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setFontFeatureSettings("tnum");
        v.setIncludeFontPadding(true);
        v.setFallbackLineSpacing(true);
        v.setTypeface(bold ? medium : regular);
        v.setLineSpacing(dp(2), 1f);
        return v;
    }

    TextView display(String s, int sp, int color) {
        TextView v = text(s, sp, color, true);
        v.setTypeface(heavy);
        v.setLetterSpacing(-0.02f);
        return v;
    }

    TextView eyebrow(String s, int color) {
        TextView v = text(s, 11, color, true);
        v.setAllCaps(true);
        v.setLetterSpacing(0.08f);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return v;
    }

    static TextView singleLine(TextView v) {
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return v;
    }

    ScoreText score(String home, String away, boolean available, int maxSp) { return new ScoreText(home, away, available, maxSp); }
    int scoreColor(Match match, boolean home) { int result = match.outcome(home); return result > 0 ? primary : result < 0 ? muted : text; }
    int scoreColor(String own, String other, boolean finished) { int result = DetailFormat.outcome(own, other, finished); return result > 0 ? primary : result < 0 ? error : text; }

    final class ScoreText extends TextView {
        private final Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int maxSp;
        private String home = "", away = "", single = "VS";
        private boolean available;
        private int homeColor = text, awayColor = text;
        private int ceiling;

        ScoreText(String home, String away, boolean available, int maxSp) {
            super(Ui.this.c);
            this.maxSp = maxSp;
            setTypeface(heavy);
            setFontFeatureSettings("tnum");
            setLetterSpacing(-0.02f);
            setIncludeFontPadding(true);
            setFallbackLineSpacing(true);
            setTextColor(text);
            setGravity(Gravity.CENTER);
            setScore(home, away, available);
        }

        void setScore(String home, String away, boolean available) {
            if (ceiling != 0 && this.available == available && this.home.equals(home) && this.away.equals(away)) return;
            this.home = home;
            this.away = away;
            this.available = available;
            single = available ? home + " – " + away : "VS";
            int next = available ? maxSp : Math.min(22, maxSp);
            ceiling = next;
            setContentDescription(available ? "Score: " + home + " to " + away : "Score not available");
            if (!single.contentEquals(getText())) paintScore(single);
        }

        void setResultColors(int home, int away) {
            if (homeColor == home && awayColor == away && getText() instanceof android.text.Spanned) return;
            homeColor = home;
            awayColor = away;
            paintScore(getText().toString());
        }

        private void paintScore(String display) {
            android.text.SpannableString colored = new android.text.SpannableString(display);
            if (available && display.length() >= home.length() + away.length()) {
                colored.setSpan(new android.text.style.ForegroundColorSpan(homeColor), 0, home.length(), 0);
                colored.setSpan(new android.text.style.ForegroundColorSpan(awayColor), display.length() - away.length(), display.length(), 0);
            } else if (!available) {
                colored.setSpan(new android.text.style.ForegroundColorSpan(dim), 0, display.length(), 0);
            }
            setText(colored);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
            measure.set(getPaint());
            measure.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 22, c.getResources().getDisplayMetrics()));
            boolean stack = available && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && width > 0 && measure.measureText(single) > width;
            String display = stack ? home + "\n" + away : single;
            int lines = stack ? 2 : 1;
            if (getMaxLines() != lines) setMaxLines(lines);
            if (!display.contentEquals(getText())) paintScore(display);
            int size = ceiling;
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && width > 0) {
                for (; size > 22; size--) {
                    measure.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, size, c.getResources().getDisplayMetrics()));
                    if ((stack ? Math.max(measure.measureText(home), measure.measureText(away)) : measure.measureText(single)) <= width) break;
                }
            }
            float pixels = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, size, c.getResources().getDisplayMetrics());
            if (Math.abs(getTextSize() - pixels) > 0.1f) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size);
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    GradientDrawable outlined(int fill, int strokeColor, int radius) {
        GradientDrawable g = shape(fill, radius);
        g.setStroke(Math.max(1, dp(1)), strokeColor);
        return g;
    }

    float density() {
        return c.getResources().getDisplayMetrics().density;
    }

    /** Primary Liquid Glass card surface with directional diagonal Fresnel specular rim (glisse rimMap). */
    Drawable panel() {
        return new LiquidGlass.GlassDrawable(
            density(), dark, glassFill, Color.TRANSPARENT, glassEdge, rimShine,
            LiquidGlass.RimStyle.DIAGONAL, dp(CARD_RADIUS));
    }

    /** Competition-tinted Liquid Glass hero panel for Match Center, Team Hub, and Featured Cards. */
    Drawable heroPanel(int accentColor) {
        int tint = alpha(accentColor, dark ? 74 : 44);
        int edge = blend(glassEdge, accentColor, dark ? 0.30f : 0.22f);
        return new LiquidGlass.GlassDrawable(
            density(), dark, glassFill, tint, alpha(edge, dark ? 76 : 48), rimShine * 1.18f,
            LiquidGlass.RimStyle.DIAGONAL, dp(CARD_RADIUS + 4));
    }

    /** Live-highlighted Liquid Glass card surface with subtle coral optical refraction tint. */
    Drawable liveCardBg() {
        int tint = alpha(live, dark ? 52 : 28);
        return new LiquidGlass.GlassDrawable(
            density(), dark, glassFill, tint, alpha(live, dark ? 115 : 80), rimShine * 1.12f,
            LiquidGlass.RimStyle.DIAGONAL, dp(CARD_RADIUS));
    }

    /** Field/control Liquid Glass surface with top & bottom specular bezel (glisse alongRimMap). */
    Drawable glassField(int radius) {
        return new LiquidGlass.GlassDrawable(
            density(), dark, fieldGlassFill, Color.TRANSPARENT, glassEdge, fieldRimShine,
            LiquidGlass.RimStyle.ALONG, dp(radius));
    }

    /** Tinted / filled Liquid Glass capsule or button (glisse [data-tint] / [data-variant="filled"]). */
    Drawable glassTinted(int tintColor, int radius) {
        int fill = alpha(tintColor, dark ? 216 : 226);
        int edge = alpha(Color.WHITE, dark ? 44 : 64);
        return new LiquidGlass.GlassDrawable(
            density(), dark, fill, alpha(tintColor, 180), edge, fieldRimShine * 0.92f,
            LiquidGlass.RimStyle.ALONG, dp(radius));
    }

    /** Floating iOS 26 Liquid Glass capsule background for the bottom tab bar. */
    Drawable floatingBarBg() {
        int fill = dark ? alpha(floatingFill, 198) : Color.argb(208, 237, 243, 251);
        int edge = dark ? glassEdge : alpha(scheduleMuted, 74);
        return new LiquidGlass.GlassDrawable(
            density(), dark, fill, Color.TRANSPARENT, edge,
            fieldRimShine * 0.8f, LiquidGlass.RimStyle.ALONG, dp(PILL_RADIUS));
    }

    /** Active lens pill inside the floating Liquid Glass tab bar or segmented control. */
    Drawable glassLensBg(int radius) {
        return new LiquidGlass.GlassDrawable(
            density(), dark, elevated, Color.TRANSPARENT, glassEdge, fieldRimShine * 1.08f,
            LiquidGlass.RimStyle.ALONG, dp(radius));
    }

    Drawable scheduleCard(boolean live, boolean selected) {
        int fill = selected ? scheduleSelection : scheduleSurface;
        int base = live ? blend(fill, this.live, dark ? 0.09f : 0.05f) : fill;
        int stroke = live
            ? alpha(this.live, dark ? 92 : 68)
            : (dark ? alpha(Color.WHITE, 22) : alpha(scheduleMuted, 30));
        return outlined(base, stroke, CARD_RADIUS);
    }

    /** Floating modal / bottom sheet Liquid Glass surface (glisse .lg-sheet / .lg-dialog). */
    Drawable sheetGlassBg() {
        float r = dp(SHEET_RADIUS);
        return new LiquidGlass.GlassDrawable(
            density(), dark, alpha(floatingFill, dark ? 232 : 238), Color.TRANSPARENT, borderStrong,
            rimShine * 1.25f, LiquidGlass.RimStyle.DIAGONAL,
            r);
    }

    /** Circular / rounded Liquid Glass icon button surface for top bars and date picker triggers. */
    Drawable glassIconBg(int radius) {
        return glassField(radius);
    }

    /** Applies soft optical elevation shadow to floating Liquid Glass containers (tab bar, cards, modals). */
    void elevateGlass(View v, float elevationDp) {
        v.setElevation(dp(elevationDp));
        v.setOutlineAmbientShadowColor(glassShadow);
        v.setOutlineSpotShadowColor(glassShadow);
    }

    static int blend(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.rgb(Math.min(255, Math.max(0, r)), Math.min(255, Math.max(0, g)), Math.min(255, Math.max(0, b)));
    }

    void clickable(View v, int fill, int radius) {
        Drawable background = (fill == surface && radius > 0)
            ? new LiquidGlass.GlassDrawable(density(), dark, glassFill, Color.TRANSPARENT, glassEdge, rimShine, LiquidGlass.RimStyle.DIAGONAL, dp(radius))
            : shape(fill, radius);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(alpha(text, dark ? 34 : 22)), background, shape(Color.WHITE, radius)));
        if (background instanceof LiquidGlass.GlassDrawable) {
            LiquidGlass.attachPress(v, radius >= PILL_RADIUS);
        }
    }

    void clickableDrawable(View v, Drawable background, int radius) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(alpha(text, dark ? 34 : 22)), background, shape(Color.WHITE, radius)));
        if (background instanceof LiquidGlass.GlassDrawable) {
            LiquidGlass.attachPress(v, radius >= PILL_RADIUS || radius <= CONTROL_RADIUS);
        }
    }

    /** Crisp translucent Liquid Glass status/category badge pill. */
    TextView badge(String label, int fill, int ink) {
        TextView b = singleLine(text(label, 11, ink, true));
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(9), dp(3.5f), dp(9), dp(3.5f));
        b.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, fill, Color.TRANSPARENT, alpha(ink, dark ? 52 : 34), fieldRimShine * 0.55f,
            LiquidGlass.RimStyle.ALONG, dp(PILL_RADIUS)));
        return b;
    }

    /** Live status Liquid Glass pill with softly pulsing coral indicator dot. */
    LinearLayout liveBadge(String label) {
        LinearLayout pill = row();
        pill.setPadding(dp(8), dp(3.5f), dp(9), dp(3.5f));
        pill.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, liveSoft, alpha(live, dark ? 44 : 24), alpha(live, dark ? 110 : 82),
            fieldRimShine * 0.72f, LiquidGlass.RimStyle.ALONG, dp(PILL_RADIUS)));
        LiveDot dot = new LiveDot(c, live);
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dpLp.setMarginEnd(dp(3));
        pill.addView(dot, dpLp);
        TextView t = singleLine(text(label, 11, live, true));
        t.setLetterSpacing(0.03f);
        pill.addView(t);
        return pill;
    }

    /** Compact live indicator dot with a gentle breathing halo (static when animators are disabled). */
    static final class LiveDot extends View {
        private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float phase;
        private android.animation.ValueAnimator animator;

        LiveDot(Context context, int color) {
            super(context);
            core.setColor(color);
            core.setStyle(Paint.Style.FILL);
            halo.setColor(color);
            halo.setStyle(Paint.Style.FILL);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private void startPulse() {
            if (animator != null || getVisibility() != VISIBLE || !isAttachedToWindow()) return;
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return;
            animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(1800L);
            animator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            animator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            animator.addUpdateListener(anim -> {
                phase = (float) anim.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        private void stopPulse() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            phase = 0f;
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startPulse();
        }

        @Override protected void onDetachedFromWindow() {
            stopPulse();
            super.onDetachedFromWindow();
        }

        @Override public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            if (visibility == VISIBLE) startPulse();
            else stopPulse();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.min(cx, cy);
            float coreR = maxR * 0.56f;
            if (animator != null) {
                float haloR = coreR + (maxR - coreR) * phase;
                int haloAlpha = Math.round(115f * (1f - phase));
                halo.setAlpha(Math.max(0, haloAlpha));
                canvas.drawCircle(cx, cy, haloR, halo);
            }
            canvas.drawCircle(cx, cy, coreR, core);
        }
    }

    /** Subtle diagonal shimmer overlay for loading skeleton cards. */
    static final class ShimmerBox extends LinearLayout {
        private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Matrix matrix = new android.graphics.Matrix();
        private android.graphics.LinearGradient gradient;
        private float shift;
        private android.animation.ValueAnimator animator;
        private final boolean dark;

        ShimmerBox(Context context, boolean dark) {
            super(context);
            this.dark = dark;
            setOrientation(VERTICAL);
            setWillNotDraw(false);
        }

        private void startShimmer() {
            if (animator != null || !isAttachedToWindow()) return;
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return;
            animator = android.animation.ValueAnimator.ofFloat(-0.4f, 1.4f);
            animator.setDuration(1400L);
            animator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            animator.addUpdateListener(anim -> {
                shift = (float) anim.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        private void stopShimmer() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startShimmer();
        }

        @Override protected void onDetachedFromWindow() {
            stopShimmer();
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            int sheen = dark ? Color.argb(26, 255, 255, 255) : Color.argb(120, 255, 255, 255);
            gradient = new android.graphics.LinearGradient(
                0f, 0f, Math.max(1, w * 0.45f), 0f,
                new int[]{Color.TRANSPARENT, sheen, Color.TRANSPARENT},
                new float[]{0f, 0.5f, 1f},
                android.graphics.Shader.TileMode.CLAMP);
            shimmerPaint.setShader(gradient);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (animator != null && gradient != null && getWidth() > 0) {
                matrix.setTranslate(shift * getWidth(), 0f);
                gradient.setLocalMatrix(matrix);
                canvas.drawRect(0f, 0f, getWidth(), getHeight(), shimmerPaint);
            }
        }
    }

    /** W/D/L compact rounded-square Liquid Glass form badge. */
    TextView formPill(String result) {
        int fill = tonal, ink = muted;
        if ("W".equals(result)) { fill = primarySoft; ink = primary; }
        else if ("L".equals(result)) { fill = errorSoft; ink = error; }
        else if ("D".equals(result)) { fill = warnSoft; ink = warn; }
        TextView v = singleLine(text(result, 12, ink, true));
        v.setGravity(Gravity.CENTER);
        v.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, fill, Color.TRANSPARENT, alpha(ink, 68), fieldRimShine * 0.55f,
            LiquidGlass.RimStyle.ALONG, dp(9)));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(26)));
        return v;
    }

    /** Circular/rounded tinted Liquid Glass icon badge used in settings, section headers, and hero strips. */
    FrameLayout iconBadge(String kind, int tint, int fill, int boxDp, int iconDp) {
        FrameLayout box = new FrameLayout(c);
        box.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, fill, alpha(tint, dark ? 28 : 16), alpha(tint, dark ? 64 : 42),
            fieldRimShine * 0.65f, LiquidGlass.RimStyle.DIAGONAL, dp(boxDp / 2.6f)));
        Icon ic = new Icon(c, kind, tint);
        box.addView(ic, new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        return box;
    }

    /** Liquid Glass pill filter chip with directional specular bezel & active glass tint. */
    TextView chip(String label, boolean selected, Runnable action) {
        return chip(label, selected, this.action, this.onAction, action);
    }

    TextView chip(String label, boolean selected, int activeFill, int activeInk, Runnable action) {
        TextView chip = singleLine(text(label, 13, selected ? activeInk : text, selected));
        chip.setGravity(Gravity.CENTER);
        chip.setMinHeight(dp(40));
        chip.setPadding(dp(15), dp(8), dp(15), dp(8));
        styleChip(chip, selected, activeFill, activeInk);
        chip.setFocusable(true);
        chip.setOnClickListener(v -> action.run());
        return chip;
    }

    void styleChip(TextView chip, boolean selected, int activeFill, int activeInk) {
        chip.setSelected(selected);
        chip.setTextColor(selected ? activeInk : muted);
        chip.setTypeface(selected ? medium : regular);
        Drawable bg = selected ? glassTinted(activeFill, PILL_RADIUS) : glassField(PILL_RADIUS);
        clickableDrawable(chip, bg, PILL_RADIUS);
    }

    /** Draggable Liquid Glass segmented control track with top-layer refracting clear lens (glisse .lg-segmented). */
    LiquidGlass.LensBar segmentedTrack() {
        LiquidGlass.LensBar bar = new LiquidGlass.LensBar(c, dark, LiquidGlass.LensBar.Kind.SEGMENTED, text, muted);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, segmentTrackFill, Color.TRANSPARENT, glassEdge, fieldRimShine * 0.72f,
            LiquidGlass.RimStyle.ALONG, dp(PILL_RADIUS)));
        return bar;
    }

    /** Seven-day rail styled with Glass-HQ Liquid Glass capsule and draggable clear lens. */
    LiquidGlass.LensBar dateRailTrack() {
        LiquidGlass.LensBar bar = new LiquidGlass.LensBar(c, dark, LiquidGlass.LensBar.Kind.DATE_RAIL, scheduleAccent, scheduleMuted);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setCornerRadiusDp(12f);
        bar.setRestingInsetY(0.5f);
        bar.setBackground(new LiquidGlass.GlassDrawable(
            density(), dark, segmentTrackFill, Color.TRANSPARENT, glassEdge, fieldRimShine * 0.78f,
            LiquidGlass.RimStyle.ALONG, dp(16)));
        bar.setRestingWellColor(dark ? Color.argb(66, 154, 204, 255) : Color.argb(232, 255, 255, 255));
        return bar;
    }

    /**
     * Shared floating iOS 26 / Glisse Liquid Glass capsule bottom navigation bar ("顶层透明罩子").
     * Used identically in MainActivity (Scores / Settings) and StandingsActivity (Standings).
     */
    LiquidGlass.LensBar bottomNavBar(int activeIndex, java.util.function.IntConsumer onSelect) {
        LiquidGlass.LensBar bar = new LiquidGlass.LensBar(c, dark, LiquidGlass.LensBar.Kind.TAB_BAR, action, text);
        bar.setBackground(floatingBarBg());
        elevateGlass(bar, 14f);
        bar.setPadding(dp(6), dp(5), dp(6), dp(5));

        String[] labels = new String[]{"Scores", "Standings", "Settings"};
        String[] icons = new String[]{"matches", "standings", "preferences"};
        Icon[] iconViews = new Icon[labels.length];
        TextView[] labelViews = new TextView[labels.length];

        for (int i = 0; i < labels.length; i++) {
            boolean selected = i == activeIndex;
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(52));
            item.setPadding(dp(8), dp(6), dp(8), dp(6));
            item.setFocusable(true);
            item.setSelected(selected);
            item.setContentDescription(labels[i]);

            Icon glyph = new Icon(c, icons[i], selected ? action : muted);
            item.addView(glyph, new LinearLayout.LayoutParams(dp(20), dp(20)));
            iconViews[i] = glyph;

            TextView lbl = text(labels[i], 11, selected ? action : muted, selected);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(3);
            item.addView(lbl, lp);
            labelViews[i] = lbl;

            int idx = i;
            item.setOnClickListener(v -> {
                bar.setSelectedIndex(idx, true);
                if (onSelect != null) onSelect.accept(idx);
            });

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) itemLp.setMarginStart(dp(4));
            bar.addView(item, itemLp);
        }

        bar.setHoverStyler((index, child, highlighted) -> {
            if (index >= 0 && index < iconViews.length) {
                iconViews[index].set(icons[index], highlighted ? action : muted);
                labelViews[index].setTextColor(highlighted ? action : muted);
                labelViews[index].setTypeface(highlighted ? medium : regular);
                child.setSelected(highlighted);
            }
        });
        bar.setSelectedIndex(activeIndex, false);
        bar.setOnSelect(index -> {
            if (onSelect != null) onSelect.accept(index);
        });
        return bar;
    }

    /** Fits both glass capsules to the viewport and keeps the end of the page reachable. */
    void placeBottomNavigation(FrameLayout host, View page, LiquidGlass.LensBar navigation,
                               View filters, java.util.function.IntConsumer reserve) {
        int bottomMargin = dp(10);
        LinearLayout dock = new LinearLayout(c) {
            private boolean separateFromPage;
            private int lastReserve = -1;

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec);
                int capsuleWidth = Math.min(dp(352), Math.round(available * 0.82f));
                boolean hasFilters = filters != null && filters.getVisibility() == View.VISIBLE;
                int gap = dp(8);
                separateFromPage = available >= 2 * capsuleWidth + gap
                    && MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(heightSpec) < dp(440);
                boolean sideBySide = hasFilters && separateFromPage;
                setOrientation(sideBySide ? HORIZONTAL : VERTICAL);
                setGravity(sideBySide ? Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM : Gravity.CENTER_HORIZONTAL);
                navigation.getLayoutParams().width = capsuleWidth;
                if (filters != null) filters.getLayoutParams().width = capsuleWidth;
                LinearLayout.LayoutParams navigationParams = (LinearLayout.LayoutParams) navigation.getLayoutParams();
                navigationParams.topMargin = hasFilters && !sideBySide ? gap : 0;
                boolean rtl = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                navigationParams.leftMargin = sideBySide && !rtl ? gap : 0;
                navigationParams.rightMargin = sideBySide && rtl ? gap : 0;
                super.onMeasure(widthSpec, heightSpec);
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                int dockSpace = bottom - top + bottomMargin + dp(8);
                FrameLayout.LayoutParams pageParams = (FrameLayout.LayoutParams) page.getLayoutParams();
                int margin = separateFromPage ? dockSpace : 0;
                if (pageParams.bottomMargin != margin) {
                    pageParams.bottomMargin = margin;
                    page.setLayoutParams(pageParams);
                }
                int contentReserve = separateFromPage ? dp(8) : dockSpace;
                if (lastReserve != contentReserve) {
                    lastReserve = contentReserve;
                    reserve.accept(contentReserve);
                }
            }
        };
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER_HORIZONTAL);
        dock.setClipChildren(false);
        dock.setClipToPadding(false);
        if (filters != null) dock.addView(filters, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(-2, -2);
        dock.addView(navigation, barParams);

        FrameLayout.LayoutParams dockParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        dockParams.setMargins(dp(12), 0, dp(12), bottomMargin);
        host.addView(dock, dockParams);
    }

    HorizontalScrollView scrollableSegments(LinearLayout track) {
        HorizontalScrollView scroll = new HorizontalScrollView(c);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.addView(track, new HorizontalScrollView.LayoutParams(-2, -2));
        return scroll;
    }

    /** Liquid Glass pill tab — works inside both horizontal scrolling rows and draggable LensBar tracks. */
    TextView tab(String label, boolean selected, Runnable action) {
        String display = EnglishDisplay.text(label);
        TextView tab = new DisplayText(c);
        tab.setText(display);
        tab.setTextSize(13);
        tab.setTextColor(selected ? text : muted);
        tab.setTypeface(selected ? medium : regular);
        tab.setIncludeFontPadding(true);
        tab.setFallbackLineSpacing(true);
        tab.setSingleLine(true);
        tab.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tab.setGravity(Gravity.CENTER);
        tab.setMinHeight(dp(38));
        tab.setPadding(dp(13), dp(8), dp(13), dp(8));
        applyTabStyle(tab, selected);
        tab.setSelected(selected);
        tab.setFocusable(true);
        tab.setOnClickListener(v -> action.run());
        return tab;
    }

    void selectTab(TextView tab, boolean selected) {
        tab.setSelected(selected);
        tab.setTextColor(selected ? text : muted);
        tab.setTypeface(selected ? medium : regular);
        if (tab.getParent() instanceof LiquidGlass.LensBar bar) {
            tab.setBackground(null);
            tab.setElevation(0f);
            if (selected) {
                int idx = bar.indexOfChild(tab);
                if (idx >= 0) bar.setSelectedIndex(idx, true);
            }
            bar.markSnapshotDirty();
        } else {
            applyTabStyle(tab, selected);
        }
    }

    private void applyTabStyle(TextView tab, boolean selected) {
        if (tab.getParent() instanceof LiquidGlass.LensBar) {
            tab.setBackground(null);
            tab.setElevation(0f);
            return;
        }
        if (selected) {
            clickableDrawable(tab, glassLensBg(PILL_RADIUS), PILL_RADIUS);
            elevateGlass(tab, dark ? 2f : 3f);
        } else {
            clickable(tab, Color.TRANSPARENT, PILL_RADIUS);
            tab.setElevation(0f);
        }
    }

    /** Liquid Glass pill button (filled azure glass or frosted field glass per glisse Button). */
    TextView button(String label, boolean filled, Runnable action) {
        TextView b = singleLine(text(label, 14, filled ? onAction : text, true));
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        b.setPadding(dp(20), dp(12), dp(20), dp(12));
        Drawable bg = filled ? glassTinted(this.action, PILL_RADIUS) : glassField(PILL_RADIUS);
        clickableDrawable(b, bg, PILL_RADIUS);
        elevateGlass(b, filled ? 4f : 1.5f);
        b.setFocusable(true);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    TextView accentButton(String label, int fill, int ink, Runnable action) {
        TextView b = singleLine(text(label, 13, ink, true));
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(42));
        b.setPadding(dp(15), dp(9), dp(15), dp(9));
        boolean isTonal = fill == tonal || fill == fieldGlassFill;
        Drawable bg = isTonal ? glassField(PILL_RADIUS) : glassTinted(fill, PILL_RADIUS);
        clickableDrawable(b, bg, PILL_RADIUS);
        b.setFocusable(true);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    TextView textButton(String label, Runnable action) {
        TextView b = singleLine(text(label, 14, info, true));
        b.setMinHeight(dp(44));
        b.setPadding(dp(4), dp(10), dp(12), dp(10));
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        clickable(b, Color.TRANSPARENT, PILL_RADIUS);
        b.setFocusable(true);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    /** Opposing horizontal comparison bar for Head-to-Head Match Stats. */
    LinearLayout statComparisonRow(String label, String homeVal, String awayVal) {
        LinearLayout box = column();
        box.setPadding(0, dp(8), 0, dp(8));

        double h = ScoreFeedOrganizer.statMagnitude(homeVal);
        double a = ScoreFeedOrganizer.statMagnitude(awayVal);
        boolean numeric = !Double.isNaN(h) && !Double.isNaN(a) && (h > 0 || a > 0);
        boolean inverse = ScoreFeedOrganizer.isInverseStat(label);
        boolean homeLeads = !inverse && numeric && h > a;
        boolean awayLeads = !inverse && numeric && a > h;

        LinearLayout header = row();
        TextView left = singleLine(text(homeVal, 13, homeLeads ? primary : text, homeLeads));
        left.setMinWidth(dp(54));
        TextView mid = singleLine(text(label, 12, muted, false));
        mid.setGravity(Gravity.CENTER);
        TextView right = singleLine(text(awayVal, 13, awayLeads ? info : text, awayLeads));
        right.setMinWidth(dp(54));
        right.setGravity(Gravity.END);

        header.addView(left, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -2, 1f);
        mp.setMarginStart(dp(8));
        mp.setMarginEnd(dp(8));
        header.addView(mid, mp);
        header.addView(right, new LinearLayout.LayoutParams(-2, -2));
        box.addView(header, new LinearLayout.LayoutParams(-1, -2));

        if (numeric) {
            gap(box, 6);
            double total = Math.max(0.0001, Math.abs(h) + Math.abs(a));
            float homeRatio = (float) Math.max(0.04, Math.min(0.96, Math.abs(h) / total));
            float awayRatio = 1f - homeRatio;
            LinearLayout track = row();
            track.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(6)));

            int homeBarColor = inverse ? alpha(muted, dark ? 115 : 95)
                : (homeLeads ? primary : alpha(primary, dark ? 110 : 90));
            int awayBarColor = inverse ? alpha(muted, dark ? 75 : 65)
                : (awayLeads ? info : alpha(info, dark ? 110 : 90));

            View homeBar = new View(c);
            homeBar.setBackground(shape(homeBarColor, 4));
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, dp(6), homeRatio);
            hp.setMarginEnd(dp(3));
            track.addView(homeBar, hp);

            View awayBar = new View(c);
            awayBar.setBackground(shape(awayBarColor, 4));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(6), awayRatio);
            track.addView(awayBar, ap);
            box.addView(track);
        }
        return box;
    }

    /** Sleek 2-column football goal scorers & red cards strip for Match Center heroes. */
    LinearLayout goalScorersStrip(Match match, java.util.List<MatchDetail.Goal> goals) {
        if (match == null || goals == null || goals.isEmpty()) return null;
        java.util.LinkedHashMap<String, java.util.List<String>> homeMap = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, java.util.List<String>> awayMap = new java.util.LinkedHashMap<>();
        for (MatchDetail.Goal g : goals) {
            boolean isHome = !match.homeId.isEmpty() && match.homeId.equals(g.teamId());
            boolean isAway = !match.awayId.isEmpty() && match.awayId.equals(g.teamId());
            if (!isHome && !isAway) continue;
            String key = g.player() + (g.redCard() ? "|RC" : "");
            StringBuilder stamp = new StringBuilder();
            if (!g.clock().isEmpty()) stamp.append(g.clock());
            if (g.penalty()) stamp.append(stamp.length() > 0 ? " P" : "P");
            else if (g.ownGoal()) stamp.append(stamp.length() > 0 ? " OG" : "OG");
            (isHome ? homeMap : awayMap).computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(stamp.toString());
        }
        if (homeMap.isEmpty() && awayMap.isEmpty()) return null;
        LinearLayout wrap = column();
        wrap.addView(divider());
        gap(wrap, 10);
        LinearLayout cols = row();
        cols.setGravity(Gravity.TOP);
        LinearLayout left = column();
        for (java.util.Map.Entry<String, java.util.List<String>> e : homeMap.entrySet()) {
            left.addView(scorerLine(e.getKey(), e.getValue(), false));
        }
        LinearLayout right = column();
        for (java.util.Map.Entry<String, java.util.List<String>> e : awayMap.entrySet()) {
            right.addView(scorerLine(e.getKey(), e.getValue(), true));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginEnd(dp(10));
        cols.addView(left, lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -2, 1f);
        rp.setMarginStart(dp(10));
        cols.addView(right, rp);
        wrap.addView(cols, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private LinearLayout scorerLine(String key, java.util.List<String> clocks, boolean alignEnd) {
        boolean red = key.endsWith("|RC");
        String player = red ? key.substring(0, key.length() - 3) : key;
        java.util.List<String> clean = new java.util.ArrayList<>();
        for (String s : clocks) if (s != null && !s.isBlank()) clean.add(s);
        String suffix = String.join(", ", clean);
        LinearLayout line = row();
        line.setGravity((alignEnd ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(1.5f), 0, dp(1.5f));
        View marker = new View(c);
        marker.setBackground(shape(red ? error : primary, red ? 2 : PILL_RADIUS));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(red ? 6 : 5), dp(red ? 9 : 5));
        TextView tv = singleLine(text(suffix.isEmpty() ? player : (alignEnd ? suffix + "  " + player : player + "  " + suffix), 11, red ? error : muted, false));
        tv.setGravity(alignEnd ? Gravity.END : Gravity.START);
        if (alignEnd) {
            line.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
            mp.setMarginStart(dp(6));
            line.addView(marker, mp);
        } else {
            mp.setMarginEnd(dp(6));
            line.addView(marker, mp);
            line.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        return line;
    }

    /** Modern Liquid Glass media banner control for Match Center. */
    final class WatchRow extends LinearLayout {
        private final TextView provider;
        private final TextView state;
        private final Icon play;
        private final FrameLayout badge;

        WatchRow() {
            super(c);
            setOrientation(LinearLayout.HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(50));
            setPadding(dp(14), dp(10), dp(14), dp(10));
            badge = new FrameLayout(c);
            badge.setBackground(shape(primarySoft, PILL_RADIUS));
            play = new Icon(c, "play", primary);
            badge.addView(play, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            addView(badge, new LinearLayout.LayoutParams(dp(34), dp(34)));
            provider = singleLine(text("", 14, text, true));
            provider.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, -2, 1f);
            pp.setMarginStart(dp(12));
            addView(provider, pp);
            state = singleLine(text("", 12, primary, true));
            state.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
            sp.setMarginStart(dp(10));
            addView(state, sp);
            clickableDrawable(this, glassField(CONTROL_RADIUS), CONTROL_RADIUS);
            setFocusable(true);
            setTag("watch-control");
        }

        void bind(WatchLinks.Link link, boolean live, Runnable action) {
            if (link == null) { setVisibility(GONE); return; }
            boolean activeLive = live && link.kind != WatchLinks.Kind.PENDING && link.kind != WatchLinks.Kind.REPLAY;
            provider.setText(link.provider);
            state.setText(link.kind.label);
            int tint = activeLive ? Ui.this.live : primary;
            int soft = activeLive ? liveSoft : primarySoft;
            state.setTextColor(tint);
            play.set(link.kind.icon, tint);
            badge.setBackground(shape(soft, PILL_RADIUS));
            setContentDescription(EnglishDisplay.watchTitle(link) + ". Open with " + EnglishDisplay.text(link.provider) + ".");
            setTooltipText(EnglishDisplay.watchTitle(link));
            setOnClickListener(v -> action.run());
            setVisibility(VISIBLE);
        }
    }

    WatchRow watchRow() { return new WatchRow(); }

    /** Empty schedule card with crisp icon badge and clear recovery action. */
    final class ScheduleEmpty extends LinearLayout {
        final TextView title, message, action;

        ScheduleEmpty(Runnable next) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dp(24), dp(36), dp(24), dp(36));
            setBackground(panel());
            FrameLayout iconBox = iconBadge("calendar", muted, tonal, 52, 24);
            iconBox.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(iconBox);
            gap(this, 16);
            title = text("", 18, text, true);
            title.setGravity(Gravity.CENTER);
            addView(title, new LinearLayout.LayoutParams(-1, -2));
            gap(this, 8);
            message = text("", 13, muted, false);
            message.setGravity(Gravity.CENTER);
            message.setLineSpacing(dp(4), 1);
            addView(message, new LinearLayout.LayoutParams(-1, -2));
            gap(this, 20);
            action = accentButton("", tonal, text, next);
            addView(action, new LinearLayout.LayoutParams(-2, -2));
        }

        void bind(ScoreRow row) {
            title.setText(row.title);
            message.setText(row.message);
            action.setText(row.text == null ? "Refresh scores" : row.text);
        }
    }

    View divider() { View d = new View(c); d.setBackgroundColor(line); d.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(1))); return d; }
    void gap(LinearLayout into, int h) { View space = new View(c); into.addView(space, new LinearLayout.LayoutParams(1, dp(h))); }

    static final class Icon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String kind;
        private int color;
        private final Path refreshArrow = new Path(), playPath = new Path();
        private Drawable glyph;
        private Path appPath;
        private Path basePath;
        private Path accentPath;
        private final Path partialAccent = new Path();
        private final android.graphics.PathMeasure measure = new android.graphics.PathMeasure();
        private float accentProgress = 1f;
        private android.animation.ValueAnimator strokeAnimator;

        Icon(Context c, String kind, int color) {
            super(c);
            this.kind = kind;
            this.color = color;
            loadGlyph();
            refreshArrow.moveTo(18.2f, 3.8f);
            refreshArrow.lineTo(18.2f, 7.8f);
            refreshArrow.lineTo(14.2f, 7.8f);
            playPath.moveTo(8.6f, 5.5f);
            playPath.lineTo(18.6f, 12f);
            playPath.lineTo(8.6f, 18.5f);
            playPath.close();
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private void loadGlyph() {
            appPath = AppIcons.path(kind);
            accentPath = AppIcons.accentPath(kind);
            basePath = accentPath != null ? AppIcons.basePath(kind) : appPath;
            int resource = kind.equals("mark") ? R.drawable.brand_s : 0;
            glyph = resource == 0 ? null : getContext().getDrawable(resource).mutate();
        }

        void set(String kind, int color) {
            if (kind.equals(this.kind) && color == this.color) return;
            cancelStroke();
            boolean changed = !kind.equals(this.kind);
            this.kind = kind;
            this.color = color;
            if (changed) loadGlyph();
            accentProgress = 1f;
            invalidate();
        }

        void setAnimated(String kind, int color, boolean drawStroke) {
            if (kind.equals(this.kind) && color == this.color) return;
            cancelStroke();
            animate().cancel();
            boolean changed = !kind.equals(this.kind);
            this.kind = kind;
            this.color = color;
            if (changed) loadGlyph();
            if (!isLaidOut() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                accentProgress = 1f;
                setAlpha(1f);
                setTranslationY(0f);
                setScaleX(1f);
                setScaleY(1f);
                invalidate();
                return;
            }
            if (drawStroke && accentPath != null) {
                accentProgress = 0f;
                invalidate();
                strokeAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f);
                strokeAnimator.setDuration(360);
                strokeAnimator.setInterpolator(new android.view.animation.PathInterpolator(0.65f, 0f, 0.35f, 1f));
                strokeAnimator.addUpdateListener(anim -> {
                    accentProgress = (float) anim.getAnimatedValue();
                    invalidate();
                });
                strokeAnimator.start();
                setScaleX(0.88f);
                setScaleY(0.88f);
                animate().scaleX(1f).scaleY(1f).setDuration(240)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.2f)).start();
            } else {
                accentProgress = 1f;
                invalidate();
                float dy = 3f * getResources().getDisplayMetrics().density;
                setAlpha(0.2f);
                setTranslationY(dy);
                animate().alpha(1f).translationY(0f).setDuration(200)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)).start();
            }
        }

        private void cancelStroke() {
            if (strokeAnimator != null) {
                strokeAnimator.cancel();
                strokeAnimator = null;
            }
        }

        @Override protected void onDetachedFromWindow() {
            cancelStroke();
            animate().cancel();
            accentProgress = 1f;
            super.onDetachedFromWindow();
        }

        int color() { return color; }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (glyph != null) {
                float fit = Math.min(getWidth() / (float) glyph.getIntrinsicWidth(), getHeight() / (float) glyph.getIntrinsicHeight());
                int width = Math.round(glyph.getIntrinsicWidth() * fit), height = Math.round(glyph.getIntrinsicHeight() * fit);
                int left = (getWidth() - width) / 2, top = (getHeight() - height) / 2;
                glyph.setBounds(left, top, left + width, top + height);
                glyph.draw(canvas);
                return;
            }
            canvas.save();
            float scale = Math.min(getWidth(), getHeight()) / 24f;
            canvas.translate((getWidth() - 24 * scale) / 2, (getHeight() - 24 * scale) / 2);
            canvas.scale(scale, scale);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.85f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            if (accentPath != null && basePath != null && accentProgress < 1f) {
                canvas.drawPath(basePath, p);
                measure.setPath(accentPath, false);
                partialAccent.reset();
                float len = measure.getLength();
                if (len > 0f && accentProgress > 0f) {
                    measure.getSegment(0f, len * accentProgress, partialAccent, true);
                    canvas.drawPath(partialAccent, p);
                }
            } else if (appPath != null) { canvas.drawPath(appPath, p); }
            else if (kind.equals("back")) { canvas.drawLine(19f, 12f, 5f, 12f, p); canvas.drawLine(5f, 12f, 11.5f, 5.5f, p); canvas.drawLine(5f, 12f, 11.5f, 18.5f, p); }
            else if (kind.equals("check")) { canvas.drawLine(5.5f, 12.5f, 10f, 17f, p); canvas.drawLine(10f, 17f, 18.5f, 7.5f, p); }
            else if (kind.equals("play")) { p.setStyle(Paint.Style.FILL_AND_STROKE); canvas.drawPath(playPath, p); }
            else if (kind.equals("chevron")) { canvas.drawLine(9.5f, 6.5f, 15f, 12f, p); canvas.drawLine(15f, 12f, 9.5f, 17.5f, p); }
            else if (kind.equals("refresh")) { canvas.drawArc(4.5f, 4.5f, 19.5f, 19.5f, 45, 280, false, p); canvas.drawPath(refreshArrow, p); }
            else if (kind.equals("calendar")) {
                canvas.drawRoundRect(4.5f, 5.5f, 19.5f, 20.5f, 2.5f, 2.5f, p);
                canvas.drawLine(8.5f, 3.2f, 8.5f, 6.8f, p);
                canvas.drawLine(15.5f, 3.2f, 15.5f, 6.8f, p);
                canvas.drawLine(4.5f, 9.8f, 19.5f, 9.8f, p);
                canvas.drawLine(8.5f, 13.5f, 10.5f, 13.5f, p);
                canvas.drawLine(13.5f, 13.5f, 15.5f, 13.5f, p);
                canvas.drawLine(8.5f, 16.8f, 10.5f, 16.8f, p);
                canvas.drawLine(13.5f, 16.8f, 15.5f, 16.8f, p);
            } else if (kind.equals("calendar-add") || kind.equals("calendar-check")) {
                canvas.drawRoundRect(4.5f, 5.5f, 19.5f, 20.5f, 2.5f, 2.5f, p);
                canvas.drawLine(8.5f, 3.2f, 8.5f, 6.8f, p);
                canvas.drawLine(15.5f, 3.2f, 15.5f, 6.8f, p);
                canvas.drawLine(4.5f, 9.8f, 19.5f, 9.8f, p);
                if (kind.equals("calendar-add")) {
                    canvas.drawLine(9.2f, 15.1f, 14.8f, 15.1f, p);
                    canvas.drawLine(12f, 12.3f, 12f, 17.9f, p);
                } else {
                    canvas.drawLine(8.8f, 15.2f, 11f, 17.4f, p);
                    canvas.drawLine(11f, 17.4f, 15.2f, 13.2f, p);
                }
            } else if (kind.equals("clock")) {
                canvas.drawCircle(12f, 12f, 8.2f, p);
                canvas.drawLine(12f, 7.5f, 12f, 12f, p);
                canvas.drawLine(12f, 12f, 15.5f, 14f, p);
            } else if (kind.equals("info")) {
                canvas.drawCircle(12f, 12f, 8.2f, p);
                canvas.drawLine(12f, 11.2f, 12f, 16f, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12f, 8.1f, 0.9f, p);
            } else {
                canvas.drawRoundRect(3, 5, 21, 20, 2, 2, p);
                canvas.drawLine(6, 10, 12, 10, p);
                canvas.drawLine(6, 15, 12, 15, p);
                canvas.drawLine(17, 9, 17, 11, p);
                canvas.drawLine(17, 14, 17, 16, p);
            }
            canvas.restore();
        }
    }
}
