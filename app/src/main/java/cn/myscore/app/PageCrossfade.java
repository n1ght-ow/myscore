package cn.myscore.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

/** Keeps the outgoing page underneath while both pages cross-glide cleanly. */
final class PageCrossfade extends FrameLayout {
    private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private View outgoing;
    private View incoming;

    PageCrossfade(Context context) {
        super(context);
    }

    void show(View page) {
        show(page, 0);
    }

    void show(View page, int direction) {
        finishFade();
        View previous = getChildAt(0);
        if (previous == page) return;
        boolean animate = previous != null && previous.isLaidOut() && ValueAnimator.areAnimatorsEnabled();
        if (previous != null && !animate) {
            removeView(previous);
        }
        if (page.getParent() == this) {
            bringChildToFront(page);
        } else {
            addView(page, new LayoutParams(-1, -1));
        }
        if (animate && previous != null) {
            outgoing = previous;
            incoming = page;
            previous.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            float travel = 24f * getResources().getDisplayMetrics().density;
            if (direction != 0) {
                previous.animate().alpha(0f).translationX(-direction * travel * 0.65f).setDuration(220)
                    .setInterpolator(EASE).withLayer().withEndAction(this::finishFade).start();
                page.setAlpha(0f);
                page.setTranslationX(direction * travel);
                page.setTranslationY(0f);
                page.animate().alpha(1f).translationX(0f).setDuration(240)
                    .setInterpolator(EASE).withLayer().withEndAction(() -> {
                        if (incoming == page) incoming = null;
                    }).start();
            } else {
                previous.animate().alpha(0f).scaleX(0.985f).scaleY(0.985f).setDuration(200)
                    .setInterpolator(EASE).withLayer().withEndAction(this::finishFade).start();
                page.setAlpha(0.55f);
                page.setTranslationX(0f);
                page.setTranslationY(8f * getResources().getDisplayMetrics().density);
                page.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setInterpolator(EASE).withLayer().withEndAction(() -> {
                        if (incoming == page) incoming = null;
                    }).start();
            }
        } else {
            page.setAlpha(1f);
            page.setTranslationX(0f);
            page.setTranslationY(0f);
        }
    }

    private void finishFade() {
        View previous = outgoing;
        if (previous != null) {
            outgoing = null;
            previous.animate().cancel();
            previous.setAlpha(1f);
            previous.setTranslationX(0f);
            previous.setTranslationY(0f);
            previous.setScaleX(1f);
            previous.setScaleY(1f);
            previous.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            removeView(previous);
        }
        View current = incoming;
        if (current != null) {
            incoming = null;
            current.animate().cancel();
            current.setAlpha(1f);
            current.setTranslationX(0f);
            current.setTranslationY(0f);
        }
    }

    @Override protected void onDetachedFromWindow() {
        finishFade();
        super.onDetachedFromWindow();
    }
}
