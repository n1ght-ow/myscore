package cn.myscore.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.FrameLayout;

/** Standalone standings opened from a match, team or competition link. */
public final class StandingsActivity extends Activity {
    private static final String EXTRA_COMPETITION = "competition";
    private StandingsPage page;

    static String competitionLinkLabel(String competition) {
        return StandingsPage.competitionLinkLabel(competition);
    }

    static Intent forCompetition(Context context, String competition) {
        return new Intent(context, StandingsActivity.class).putExtra(EXTRA_COMPETITION, competition);
    }

    @Override protected void onCreate(Bundle saved) {
        boolean dark = Ui.isDark(this);
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(saved);
        Ui ui = new Ui(this, dark);
        ui.applyScheduleWindow(this);
        String competition = getIntent().getStringExtra(EXTRA_COMPETITION);
        if (competition == null || competition.isBlank()) competition = getIntent().getStringExtra("league");
        String initial = competitionLinkLabel(competition).isBlank()
            ? CompetitionCapsule.standingsFor(getIntent().getStringExtra("group"), CompetitionOrder.load(this)) : competition;
        page = new StandingsPage(this, ui, initial, saved);
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        root.addView(page.view(), new FrameLayout.LayoutParams(-1, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        LiquidGlass.LensBar nav = ui.bottomNavBar(1, index -> {
            if (index != 1) openMainTab(index == 0 ? 0 : 1);
        });
        nav.setBackdropSource(page.scrollView(), nav, ui.scheduleBackground);
        ui.placeBottomNavigation(root, page.view(), nav, page.filters(), page::reserveBottom);
        setContentView(root);
        root.requestApplyInsets();
    }

    @Override protected void onResume() {
        super.onResume();
        if (page != null) page.applyCompetitionOrder(CompetitionOrder.load(this));
    }

    private void openMainTab(int mainTab) {
        Intent intent = new Intent(this, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("tab", mainTab);
        startActivity(intent);
        finish();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        page.saveState(state);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) Ui.highRefresh(getWindow());
    }

    @Override protected void onDestroy() {
        if (page != null) page.close();
        super.onDestroy();
    }
}
