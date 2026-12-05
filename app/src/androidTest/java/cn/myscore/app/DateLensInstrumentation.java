package cn.myscore.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.List;

/** Exercises the real date rail with animations enabled and the score screen attached. */
public final class DateLensInstrumentation extends Instrumentation {
    private int checks;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            check(ValueAnimator.areAnimatorsEnabled(), "system animations enabled");
            MainActivity activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            waitForIdleSync();
            onMain(() -> check(field(activity, "dateLensBar") != null, "schedule shows the date rail"));
            verifyRail(activity);
            report.putString("stream", "\nPASS: " + checks + " date rail assertions.\n");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable error) {
            report.putString("stream", "\nFAIL after " + checks + ": " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void verifyRail(MainActivity activity) {
        LiquidGlass.LensBar rail = (LiquidGlass.LensBar) field(activity, "dateLensBar");
        List<?> dates = (List<?>) field(activity, "dateRailDates");
        onMain(() -> {
            check(rail.isAttachedToWindow() && rail.getChildCount() == 7 && rail.getWidth() > 0, "date rail is laid out");
            View stage = (View) field(activity, "stage");
            float density = stage.getResources().getDisplayMetrics().density;
            if (stage.getWidth() >= 760 * density && stage.getHeight() < 400 * density) {
                View page = (View) field(activity, "pages");
                View nav = (View) field(activity, "nav");
                LinearLayout dock = (LinearLayout) nav.getParent();
                check(dock.getOrientation() == LinearLayout.HORIZONTAL, "capsules share a row in a short wide window");
                check(page.getBottom() < dock.getTop(), "the short window separates content from the dock");
            }
            LiquidGlass.SpringMath.State lift = (LiquidGlass.SpringMath.State) field(rail, "lift");
            long down = SystemClock.uptimeMillis();
            touch(rail, down, MotionEvent.ACTION_DOWN, 2);
            check(lift.target == 0f && lift.value == 0f, "a tap does not enter the refracting state");
            touch(rail, down, MotionEvent.ACTION_UP, 2);
            assertSelection(activity, rail, dates, 2);

            tap(rail, 4);
            tap(rail, 3);
            assertSelection(activity, rail, dates, 3);

            down = SystemClock.uptimeMillis();
            touch(rail, down, MotionEvent.ACTION_DOWN, 3);
            touch(rail, down, MotionEvent.ACTION_MOVE, 5);
            check(lift.target == 1f, "a horizontal drag lifts the glass");
            touch(rail, down, MotionEvent.ACTION_CANCEL, 5);
            check(lift.target == 0f, "cancelling a drag returns the glass to rest");
            assertSelection(activity, rail, dates, 3);

            down = SystemClock.uptimeMillis();
            touch(rail, down, MotionEvent.ACTION_DOWN, 3);
            touch(rail, down, MotionEvent.ACTION_MOVE, 5);
            touch(rail, down, MotionEvent.ACTION_UP, 5);
            assertSelection(activity, rail, dates, 5);
        });

        SystemClock.sleep(1200);
        onMain(() -> {
            assertSelection(activity, rail, dates, 5);
            LiquidGlass.SpringMath.State center = (LiquidGlass.SpringMath.State) field(rail, "slideX");
            LiquidGlass.SpringMath.State lift = (LiquidGlass.SpringMath.State) field(rail, "lift");
            View selected = rail.getChildAt(5);
            check(Math.abs(center.value - (selected.getLeft() + selected.getRight()) * 0.5f) < 1f,
                "the resting glass aligns with the last date");
            check(lift.value < 0.015f && !(boolean) field(rail, "scheduled"), "the rail stops drawing animation frames");
        });
    }

    private void assertSelection(MainActivity activity, LiquidGlass.LensBar rail, List<?> dates, int selected) {
        for (int index = 0; index < dates.size(); index++) {
            check(rail.getChildAt(index).isSelected() == (index == selected), "only the expected date is selected");
        }
        LocalDate date = Match.today(System.currentTimeMillis()).plusDays((int) field(activity, "dayOffset"));
        check(date.equals(dates.get(selected)), "the score selection and the rail agree");
    }

    private static void tap(LiquidGlass.LensBar rail, int index) {
        long down = SystemClock.uptimeMillis();
        touch(rail, down, MotionEvent.ACTION_DOWN, index);
        touch(rail, down, MotionEvent.ACTION_UP, index);
    }

    private static void touch(LiquidGlass.LensBar rail, long down, int action, int index) {
        View child = rail.getChildAt(index);
        float x = (child.getLeft() + child.getRight()) * 0.5f;
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, rail.getHeight() * 0.5f, 0);
        try {
            rail.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private void onMain(Runnable action) {
        Throwable[] failure = {null};
        runOnMainSync(() -> {
            try {
                action.run();
            } catch (Throwable error) {
                failure[0] = error;
            }
        });
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }

    private static Object field(Object instance, String name) {
        try {
            Field field = instance.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
