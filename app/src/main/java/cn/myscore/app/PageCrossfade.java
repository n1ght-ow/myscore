package cn.myscore.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;

/** Keeps the outgoing page above the incoming page until it fades away. */
final class PageCrossfade extends FrameLayout {
    private View outgoing;

    PageCrossfade(Context context) {
        super(context);
    }

    void show(View page) {
        finishFade();
        View previous = getChildAt(0);
        if (previous == page) return;
        if (previous != null) {
            if (previous.isLaidOut() && ValueAnimator.areAnimatorsEnabled()) {
                outgoing = previous;
                // Overlay views are drawn without receiving touch or accessibility events.
                getOverlay().add(previous);
            } else {
                removeView(previous);
            }
        }
        addView(page, new LayoutParams(-1, -1));
        if (outgoing != null) {
            outgoing.animate().alpha(0f).setDuration(220)
                .setInterpolator(new AccelerateDecelerateInterpolator())
                .withLayer().withEndAction(this::finishFade).start();
        }
    }

    private void finishFade() {
        View previous = outgoing;
        if (previous == null) return;
        outgoing = null;
        previous.animate().cancel();
        getOverlay().remove(previous);
        previous.setAlpha(1f);
    }

    @Override protected void onDetachedFromWindow() {
        finishFade();
        super.onDetachedFromWindow();
    }
}
