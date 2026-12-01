package cn.myscore.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ScrollView;

public final class PullRefreshInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Throwable[] failure = new Throwable[1];
        runOnMainSync(() -> {
            try {
                verifyGestures();
            } catch (Throwable caught) {
                failure[0] = caught;
            }
        });
        Bundle result = new Bundle();
        result.putString("stream", failure[0] == null
            ? "\nPASS: native pull, short release, gesture direction, cancellation, and accessibility refresh.\n"
            : "\nFAIL: " + android.util.Log.getStackTraceString(failure[0]));
        finish(failure[0] == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private void verifyGestures() {
        Ui ui = new Ui(getTargetContext(), true);
        ScrollView scroll = new ScrollView(getTargetContext());
        View content = new View(getTargetContext());
        content.setMinimumHeight(ui.dp(1200));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        int[] requests = {0};
        PullRefreshLayout layout = new PullRefreshLayout(ui, scroll, "Refresh", () -> requests[0]++);
        int width = ui.dp(320), height = ui.dp(480);
        layout.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        layout.layout(0, 0, width, height);

        float x = ui.dp(80), y = ui.dp(40);
        long down = SystemClock.uptimeMillis();
        touch(layout, down, MotionEvent.ACTION_DOWN, x, y);
        touch(layout, down, MotionEvent.ACTION_MOVE, x, y + ui.dp(50));
        check(scroll.getTranslationY() > 0, "short pull follows the finger");
        touch(layout, down, MotionEvent.ACTION_UP, x, y + ui.dp(50));
        check(requests[0] == 0 && !layout.isRefreshing(), "short release does not refresh");

        scroll.scrollTo(0, ui.dp(400));
        check(scroll.canScrollVertically(-1), "fixture has content above the viewport");
        pull(layout, ui, x, y, MotionEvent.ACTION_UP);
        check(requests[0] == 0, "a drag starting midway through content only scrolls");

        scroll.scrollTo(0, 0);
        down = SystemClock.uptimeMillis();
        touch(layout, down, MotionEvent.ACTION_DOWN, x, y);
        touch(layout, down, MotionEvent.ACTION_MOVE, x + ui.dp(100), y + ui.dp(20));
        touch(layout, down, MotionEvent.ACTION_MOVE, x + ui.dp(100), y + ui.dp(190));
        touch(layout, down, MotionEvent.ACTION_UP, x + ui.dp(100), y + ui.dp(190));
        check(requests[0] == 0, "a horizontal gesture cannot turn into a refresh");

        scroll.scrollTo(0, 0);
        pull(layout, ui, x, y, MotionEvent.ACTION_CANCEL);
        check(requests[0] == 0, "a cancelled pull does not refresh");
        pull(layout, ui, x, y, MotionEvent.ACTION_UP);
        check(requests[0] == 1 && layout.isRefreshing(), "crossing the threshold refreshes once on release");
        pull(layout, ui, x, y, MotionEvent.ACTION_UP);
        check(requests[0] == 1, "another pull cannot duplicate an in-flight refresh");

        layout.finishRefresh();
        check(!layout.isRefreshing(), "completion releases the refresh state");
        scroll.scrollTo(0, 0);
        layout.setRefreshEnabled(false);
        pull(layout, ui, x, y, MotionEvent.ACTION_UP);
        check(requests[0] == 1 && !layout.isRefreshing(), "a locked operation cannot be refreshed");
        check(scroll.createAccessibilityNodeInfo().getActionList().stream()
            .noneMatch(action -> "Refresh".equals(action.getLabel())), "the locked operation hides the refresh action");
        layout.setRefreshEnabled(true);
        scroll.scrollTo(0, 0);
        for (var action : scroll.createAccessibilityNodeInfo().getActionList()) {
            if ("Refresh".equals(action.getLabel())) {
                check(scroll.performAccessibilityAction(action.getId(), null) && requests[0] == 2,
                    "the scrollable surface exposes a working refresh action");
                layout.finishRefresh();
                return;
            }
        }
        throw new AssertionError("missing accessibility refresh action");
    }

    private static void pull(View layout, Ui ui, float x, float y, int release) {
        long down = SystemClock.uptimeMillis();
        touch(layout, down, MotionEvent.ACTION_DOWN, x, y);
        touch(layout, down, MotionEvent.ACTION_MOVE, x, y + ui.dp(65));
        touch(layout, down, MotionEvent.ACTION_MOVE, x, y + ui.dp(190));
        touch(layout, down, release, x, y + ui.dp(190));
    }

    private static void touch(View layout, long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        layout.dispatchTouchEvent(event);
        event.recycle();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
