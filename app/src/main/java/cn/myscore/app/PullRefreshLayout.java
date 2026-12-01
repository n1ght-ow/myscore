package cn.myscore.app;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ProgressBar;

/** Lets the page yield at its top edge and keeps the navigation dock outside the gesture. */
final class PullRefreshLayout extends FrameLayout {
    private final View scrolling;
    private final FrameLayout indicator;
    private final View arrow;
    private final ProgressBar progress;
    private final Runnable refresh;
    private final int touchSlop, threshold, maxOffset, indicatorSize;
    private float downX, downY, offset;
    private boolean eligible, dragging, refreshing;
    private boolean refreshEnabled = true;
    private ValueAnimator settle;

    PullRefreshLayout(Ui ui, View scrolling, String label, Runnable refresh) {
        super(ui.c);
        this.scrolling = scrolling;
        this.refresh = refresh;
        touchSlop = ViewConfiguration.get(ui.c).getScaledTouchSlop();
        threshold = ui.dp(64);
        maxOffset = ui.dp(104);
        indicatorSize = ui.dp(40);
        scrolling.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(scrolling, new LayoutParams(-1, -1));

        indicator = new FrameLayout(ui.c);
        indicator.setBackground(ui.shape(ui.scheduleSurface, Ui.PILL_RADIUS));
        indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        arrow = new Ui.Icon(ui.c, "refresh", ui.action);
        progress = new ProgressBar(ui.c, null, android.R.attr.progressBarStyleSmall);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ui.action));
        int size = ui.dp(22);
        indicator.addView(arrow, new LayoutParams(size, size, Gravity.CENTER));
        indicator.addView(progress, new LayoutParams(size, size, Gravity.CENTER));
        addView(indicator, new LayoutParams(indicatorSize, indicatorSize, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        showOffset(0);

        int actionId = View.generateViewId();
        scrolling.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (canStartPull()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(actionId, label));
                }
            }

            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == actionId && canStartPull()) {
                    startRefresh();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                eligible = canStartPull();
                if (eligible && settle != null && settle.isRunning()) {
                    settle.cancel();
                    showOffset(0);
                }
                downX = event.getX();
                downY = event.getY();
                dragging = false;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!eligible) return false;
                float dx = Math.abs(event.getX() - downX);
                float dy = event.getY() - downY;
                boolean sideways = dx > touchSlop && dx >= Math.abs(dy);
                if (sideways || dy < -touchSlop || scrolling.canScrollVertically(-1)) {
                    eligible = false;
                } else if (dy > touchSlop && dy > dx) {
                    dragging = true;
                    updateDrag(event.getY());
                    return true;
                }
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> eligible = false;
            default -> {}
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE -> {
                if (dragging) updateDrag(event.getY());
            }
            case MotionEvent.ACTION_UP -> {
                if (dragging) {
                    updateDrag(event.getY());
                    if (refreshEnabled && offset >= threshold) startRefresh();
                    else animateTo(0);
                }
                dragging = false;
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (dragging) animateTo(0);
                dragging = false;
            }
            default -> {}
        }
        return true;
    }

    private void updateDrag(float y) {
        float pull = Math.max(0, y - downY - touchSlop) / 2f;
        if (pull > threshold) pull = threshold + (pull - threshold) / 2f;
        showOffset(Math.min(maxOffset, pull));
    }

    private void startRefresh() {
        refreshing = true;
        arrow.setVisibility(GONE);
        progress.setVisibility(VISIBLE);
        announceForAccessibility("Refreshing");
        animateTo(threshold);
        refresh.run();
    }

    boolean isRefreshing() {
        return refreshing;
    }

    void setRefreshEnabled(boolean enabled) {
        refreshEnabled = enabled;
    }

    private boolean canStartPull() {
        return refreshEnabled && !refreshing && !scrolling.canScrollVertically(-1);
    }

    void finishRefresh() {
        if (!refreshing) return;
        refreshing = false;
        animateTo(0);
    }

    private void showOffset(float value) {
        offset = value;
        scrolling.setTranslationY(offset);
        indicator.setVisibility(offset > 0 ? VISIBLE : INVISIBLE);
        indicator.setTranslationY((offset - indicatorSize) / 2f);
        indicator.setAlpha(Math.min(1f, offset / threshold));
        arrow.setRotation(Math.min(1f, offset / threshold) * 270f);
        if (offset == 0 && !refreshing) {
            arrow.setVisibility(VISIBLE);
            progress.setVisibility(GONE);
        }
    }

    private void animateTo(int target) {
        if (settle != null) settle.cancel();
        if (!ValueAnimator.areAnimatorsEnabled() || offset == target) {
            showOffset(target);
            return;
        }
        settle = ValueAnimator.ofFloat(offset, target);
        settle.setDuration(target == 0 ? 210 : 240);
        settle.setInterpolator(target == 0 ? new DecelerateInterpolator(1.7f) : new OvershootInterpolator(0.8f));
        settle.addUpdateListener(animation -> showOffset((float) animation.getAnimatedValue()));
        settle.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (settle != null) settle.cancel();
        super.onDetachedFromWindow();
    }
}
