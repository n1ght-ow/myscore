package cn.myscore.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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

        });

        verifyLanding(activity, rail, dates, 3, 5);
        verifyLanding(activity, rail, dates, 5, 2);
        onMain(() -> {
            long down = SystemClock.uptimeMillis();
            touch(rail, down, MotionEvent.ACTION_DOWN, 2);
            touch(rail, down, MotionEvent.ACTION_MOVE, 5);
            touch(rail, down, MotionEvent.ACTION_UP, 5);
            tap(rail, 3);
            assertSelection(activity, rail, dates, 3);
        });
        SystemClock.sleep(400);
        onMain(() -> assertSelection(activity, rail, dates, 3));
    }

    private void verifyLanding(MainActivity activity, LiquidGlass.LensBar rail, List<?> dates, int from, int to) {
        var slide = (LiquidGlass.SpringMath.State) field(rail, "slideX");
        var width = (LiquidGlass.SpringMath.State) field(rail, "lensW");
        var lift = (LiquidGlass.SpringMath.State) field(rail, "lift");
        long down = SystemClock.uptimeMillis();
        int direction = Integer.signum(to - from);
        float releaseX = childCenter(rail, to) - direction * rail.getChildAt(to).getWidth() * 0.3f;
        onMain(() -> {
            touch(rail, down, MotionEvent.ACTION_DOWN, from);
            touchAt(rail, down, MotionEvent.ACTION_MOVE, (childCenter(rail, from) + releaseX) / 2f);
        });
        SystemClock.sleep(80);
        onMain(() -> touchAt(rail, down, MotionEvent.ACTION_MOVE, releaseX));
        SystemClock.sleep(250);
        float[] lastCenter = {0f};
        int[] liftedColor = {0};
        onMain(() -> {
            float centerAtRelease = slide.value;
            float widthAtRelease = width.value;
            float liftAtRelease = lift.value;
            check(liftAtRelease > 0.9f, "a drag has visibly expanded the capsule before release");
            check(Math.abs(centerAtRelease - childCenter(rail, to)) > 2f, "release occurs between date centers");
            liftedColor[0] = fillAt(rail, centerAtRelease);
            touchAt(rail, down, MotionEvent.ACTION_UP, releaseX);
            check(selectedDate(activity).equals(dates.get(from)), "release lets the capsule land before rebinding the scores");
            check(slide.value == centerAtRelease && width.value == widthAtRelease && lift.value == liftAtRelease,
                "release preserves the displayed position and size");
            lastCenter[0] = centerAtRelease;
        });

        boolean[] landed = {false};
        int[] motionSamples = {0};
        long until = SystemClock.uptimeMillis() + 1200;
        while (!landed[0] && SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(16);
            onMain(() -> {
                float delta = (slide.value - lastCenter[0]) * direction;
                check(delta >= -0.75f, "the capsule continues toward its selected date");
                if (delta > 0.5f) motionSamples[0]++;
                lastCenter[0] = slide.value;
                landed[0] = selectedDate(activity).equals(dates.get(to));
                if (landed[0]) {
                    check(lift.value == 0f && Math.abs(slide.value - childCenter(rail, to)) < 1f,
                        "the capsule is at rest when the schedule changes");
                    check(fillAt(rail, slide.value) == liftedColor[0], "one selection fill is used while dragging and at rest");
                }
            });
        }
        check(motionSamples[0] >= 2, "settling travels over multiple rendered motion samples");
        check(landed[0], "the date commits by the end of the settling animation");
        onMain(() -> assertSelection(activity, rail, dates, to));
    }

    private static int fillAt(LiquidGlass.LensBar rail, float x) {
        Bitmap frame = Bitmap.createBitmap(rail.getWidth(), rail.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            rail.draw(new Canvas(frame));
            return frame.getPixel(Math.round(x), rail.getPaddingTop() + 2);
        } finally {
            frame.recycle();
        }
    }

    private void assertSelection(MainActivity activity, LiquidGlass.LensBar rail, List<?> dates, int selected) {
        for (int index = 0; index < dates.size(); index++) {
            check(rail.getChildAt(index).isSelected() == (index == selected), "only the expected date is selected");
        }
        check(selectedDate(activity).equals(dates.get(selected)), "the score selection and the rail agree");
    }

    private static LocalDate selectedDate(MainActivity activity) {
        return Match.today(System.currentTimeMillis()).plusDays((int) field(activity, "dayOffset"));
    }

    private static void tap(LiquidGlass.LensBar rail, int index) {
        long down = SystemClock.uptimeMillis();
        touch(rail, down, MotionEvent.ACTION_DOWN, index);
        touch(rail, down, MotionEvent.ACTION_UP, index);
    }

    private static void touch(LiquidGlass.LensBar rail, long down, int action, int index) {
        touchAt(rail, down, action, childCenter(rail, index));
    }

    private static float childCenter(LiquidGlass.LensBar rail, int index) {
        View child = rail.getChildAt(index);
        return (child.getLeft() + child.getRight()) * 0.5f;
    }

    private static void touchAt(LiquidGlass.LensBar rail, long down, int action, float x) {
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
