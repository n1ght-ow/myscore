package cn.myscore.app;

import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class CompetitionCapsule extends HorizontalScrollView {
    record Entry(String id, String scoreFilter, String label, int logo, int darkLogo) {
        int resource(boolean dark) { return dark && darkLogo != 0 ? darkLogo : logo; }
    }

    private static final List<Entry> COMPETITIONS = List.of(
        new Entry("epl", "epl", "Premier League", R.drawable.competition_epl, R.drawable.competition_epl_dark),
        new Entry("ucl", "ucl", "Champions League", R.drawable.competition_ucl, R.drawable.competition_ucl_dark),
        new Entry("fa", "fa", "FA Cup", R.drawable.competition_fa, 0),
        new Entry("efl", "efl", "Carabao Cup", R.drawable.competition_efl, 0),
        new Entry("nba", "NBA", "NBA", R.drawable.competition_nba, 0),
        new Entry("nfl", "NFL", "NFL", R.drawable.competition_nfl, 0),
        new Entry("f1", "F1", "Formula 1", R.drawable.competition_f1, 0),
        new Entry("cs2", "CS2", "Counter-Strike 2", R.drawable.competition_cs2, 0)
    );

    private final Ui ui;
    private final boolean scores;
    private final Consumer<String> onSelect;
    private final List<String> keys = new ArrayList<>();
    private final LiquidGlass.LensBar tabs;
    private List<String> currentOrder = List.of();
    private String selectedKey;
    private int selection = -1;

    CompetitionCapsule(Ui ui, boolean scores, Consumer<String> onSelect) {
        super(ui.c);
        this.ui = ui;
        this.scores = scores;
        this.onSelect = onSelect;
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setFillViewport(true);
        setBackground(ui.floatingBarBg());
        setClipToOutline(true);
        ui.elevateGlass(this, 8f);

        tabs = new LiquidGlass.LensBar(ui.c, ui.dark, LiquidGlass.LensBar.Kind.TAB_BAR, ui.scheduleAccent, ui.text);
        tabs.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8));
        addView(tabs, new LayoutParams(-2, -2));

        tabs.setHoverStyler((index, view, highlighted) -> view.setSelected(highlighted));
        tabs.setOnSelect(index -> {
            if (index >= 0 && index < keys.size()) onSelect.accept(keys.get(index));
        });
        applyOrder(CompetitionOrder.load(ui.c));
    }

    void applyOrder(List<String> order) {
        List<String> normalized = CompetitionOrder.normalize(order);
        if (normalized.equals(currentOrder) && tabs.getChildCount() > 0) return;
        String activeKey = selectedKey != null ? selectedKey
            : (selection >= 0 && selection < keys.size() ? keys.get(selection) : null);
        currentOrder = normalized;
        keys.clear();
        selection = -1;
        tabs.removeAllViews();
        tabs.resetSelection();

        if (scores) addTab(ui, "全部", "All", new Ui.Icon(ui.c, "layers", ui.scheduleMuted), null, onSelect);
        for (Entry entry : orderedEntries(normalized)) {
            Drawable logo = ui.c.getDrawable(entry.resource(ui.dark));
            addTab(ui, scores ? entry.scoreFilter : entry.id, entry.label, null, logo, onSelect);
        }
        if (activeKey != null) select(activeKey, false);
    }

    List<String> currentOrder() {
        return currentOrder;
    }

    private void addTab(Ui ui, String key, String fullLabel, View glyph, Drawable logo, Consumer<String> onSelect) {
        keys.add(key);
        FrameLayout item = new FrameLayout(ui.c);
        item.setMinimumWidth(ui.dp(48));
        item.setContentDescription(fullLabel);
        item.setTooltipText(fullLabel);
        item.setFocusable(true);
        if (glyph == null) {
            ImageView image = new ImageView(ui.c);
            image.setImageDrawable(logo);
            glyph = image;
        }
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        item.addView(glyph, new FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER));
        item.setOnClickListener(view -> onSelect.accept(key));
        tabs.addView(item, new LinearLayout.LayoutParams(-2, ui.dp(48), 1));
    }

    void setBackdropSource(View content, int color) {
        tabs.setBackdropSource(content, this, color);
    }

    void select(String value, boolean animate) {
        selectedKey = value;
        int index = keys.indexOf(value);
        if (index < 0 || index == selection) return;
        selection = index;
        tabs.setSelectedIndex(index, animate);
        View item = tabs.getChildAt(index);
        item.post(() -> {
            if (index != selection || !item.isShown()) return;
            Rect bounds = new Rect();
            item.getDrawingRect(bounds);
            item.requestRectangleOnScreen(bounds, !animate || !android.animation.ValueAnimator.areAnimatorsEnabled());
        });
    }

    static Entry entry(String id) {
        if (id == null) return null;
        for (Entry entry : COMPETITIONS) if (entry.id.equals(id)) return entry;
        return null;
    }

    static List<Entry> orderedEntries(List<String> order) {
        List<String> normalized = CompetitionOrder.normalize(order);
        List<Entry> result = new ArrayList<>(normalized.size());
        for (String id : normalized) {
            Entry entry = entry(id);
            if (entry != null) result.add(entry);
        }
        return result;
    }

    static String standingsFor(String filter) {
        return standingsFor(filter, CompetitionOrder.DEFAULT_ORDER);
    }

    static String standingsFor(String filter, List<String> order) {
        for (Entry entry : COMPETITIONS) if (entry.scoreFilter.equals(filter)) return entry.id;
        return CompetitionOrder.first(order);
    }

    static boolean isScoreFilter(String filter) {
        return "全部".equals(filter) || "足球".equals(filter)
            || COMPETITIONS.stream().anyMatch(entry -> entry.scoreFilter.equals(filter));
    }
}
