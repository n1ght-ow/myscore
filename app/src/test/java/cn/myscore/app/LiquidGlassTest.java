package cn.myscore.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for the pure optical and spring physics ported from 0kzh/glisse. */
public final class LiquidGlassTest {

    @Test
    public void lensSettlesAtScreenCoordinatesOnHighRefreshDisplays() {
        for (int fps : new int[]{60, 90, 120, 144}) {
            LiquidGlass.SpringMath.State lens = new LiquidGlass.SpringMath.State(64f, LiquidGlass.LensMath.SETTLE_PIXELS);
            lens.target = 1392.5f;
            for (int frame = 0; frame < fps; frame++) {
                LiquidGlass.SpringMath.advance(lens, 1f / fps,
                    LiquidGlass.LensMath.REST_SLIDE_K, LiquidGlass.LensMath.REST_SLIDE_C);
            }
            assertTrue("lens settled at " + fps + " Hz", lens.settled());
            assertEquals(lens.target, lens.value, 0f);
        }
    }

    @Test
    public void pressSpringOvershootsAndConverges() {
        LiquidGlass.SpringMath.State state = new LiquidGlass.SpringMath.State(0f);
        state.target = 1f;
        float peak = 0f;
        for (int i = 0; i < 60; i++) {
            LiquidGlass.SpringMath.advance(
                state,
                1f / 60f,
                LiquidGlass.SpringMath.PRESS_STIFFNESS,
                LiquidGlass.SpringMath.PRESS_DAMPING);
            peak = Math.max(peak, state.value);
        }
        assertTrue("Underdamped glisse press spring should overshoot target slightly", peak > 1.0f);
        assertEquals(1.0f, state.value, 0.01f);
        assertTrue(Math.abs(state.velocity) < 0.05f);
    }

    @Test
    public void releaseSpringReturnsSmoothlyToRest() {
        LiquidGlass.SpringMath.State state = new LiquidGlass.SpringMath.State(1f);
        state.target = 0f;
        for (int i = 0; i < 120; i++) {
            LiquidGlass.SpringMath.advance(
                state,
                1f / 60f,
                LiquidGlass.SpringMath.RELEASE_STIFFNESS,
                LiquidGlass.SpringMath.RELEASE_DAMPING);
        }
        assertEquals(0f, state.value, 0.01f);
        assertTrue(state.settled());
    }

    @Test
    public void criticallyAndOverdampedSpringsConvergeWithoutOvershoot() {
        // Critical damping: c = 2 * sqrt(k) -> for k=100, c=20
        LiquidGlass.SpringMath.State critical = new LiquidGlass.SpringMath.State(0f);
        critical.target = 1f;
        float maxCritical = 0f;
        for (int i = 0; i < 90; i++) {
            LiquidGlass.SpringMath.advance(critical, 1f / 60f, 100f, 20f);
            maxCritical = Math.max(maxCritical, critical.value);
        }
        assertTrue(maxCritical <= 1.001f);
        assertEquals(1f, critical.value, 0.01f);

        // Overdamped: c > 2 * sqrt(k) -> for k=100, c=30
        LiquidGlass.SpringMath.State over = new LiquidGlass.SpringMath.State(0f);
        over.target = 1f;
        float maxOver = 0f;
        for (int i = 0; i < 180; i++) {
            LiquidGlass.SpringMath.advance(over, 1f / 60f, 100f, 30f);
            maxOver = Math.max(maxOver, over.value);
        }
        assertTrue(maxOver <= 1.001f);
        assertEquals(1f, over.value, 0.01f);
    }

    @Test
    public void pressScaleStaysWithinGlisseLensBounds() {
        assertEquals(1f, LiquidGlass.SpringMath.pressScale(120f, 44f, 0f), 1e-6f);
        float smallChip = LiquidGlass.SpringMath.pressScale(80f, 40f, 8f);
        float wideCard = LiquidGlass.SpringMath.pressScale(400f, 120f, 8f);
        assertTrue(smallChip > 1f && smallChip <= 1.06f);
        assertTrue(wideCard > 1f && wideCard < smallChip);
        assertFalse(Float.isNaN(LiquidGlass.SpringMath.pressScale(0f, 0f, 4f)));
    }

    @Test
    public void lensNearestIndexSnapsToClosestItemCenter() {
        float[] centers = new float[]{40f, 130f, 260f, 380f};
        assertEquals(0, LiquidGlass.LensMath.nearestIndex(-10f, centers));
        assertEquals(0, LiquidGlass.LensMath.nearestIndex(84f, centers));
        assertEquals(1, LiquidGlass.LensMath.nearestIndex(86f, centers));
        assertEquals(2, LiquidGlass.LensMath.nearestIndex(200f, centers));
        assertEquals(3, LiquidGlass.LensMath.nearestIndex(999f, centers));
        assertEquals(-1, LiquidGlass.LensMath.nearestIndex(50f, new float[0]));
    }

    @Test
    public void lensClampCenterAppliesElasticRubberBandPastEdges() {
        assertEquals(150f, LiquidGlass.LensMath.clampCenter(150f, 50f, 300f, 24f), 1e-4f);
        float pastLeft = LiquidGlass.LensMath.clampCenter(-50f, 50f, 300f, 24f);
        assertTrue("Left overscroll should stay slightly left of minCenter", pastLeft < 50f);
        assertTrue("Left overscroll should stay bounded by maxRubberPx", pastLeft > 50f - 24f);

        float pastRight = LiquidGlass.LensMath.clampCenter(500f, 50f, 300f, 24f);
        assertTrue("Right overscroll should stay slightly right of maxCenter", pastRight > 300f);
        assertTrue("Right overscroll should stay bounded by maxRubberPx", pastRight < 300f + 24f);
    }

    @Test
    public void lensInterpolateWidthMorphsSmoothlyBetweenVariableChips() {
        float[] centers = new float[]{50f, 150f, 290f};
        float[] widths = new float[]{60f, 120f, 80f};
        assertEquals(60f, LiquidGlass.LensMath.interpolateWidth(20f, centers, widths), 1e-4f);
        assertEquals(90f, LiquidGlass.LensMath.interpolateWidth(100f, centers, widths), 1e-4f);
        assertEquals(100f, LiquidGlass.LensMath.interpolateWidth(220f, centers, widths), 1e-4f);
        assertEquals(80f, LiquidGlass.LensMath.interpolateWidth(400f, centers, widths), 1e-4f);
    }

    @Test
    public void lensDragAndRestSpringsConvergeCleanly() {
        LiquidGlass.SpringMath.State slide = new LiquidGlass.SpringMath.State(40f);
        slide.target = 280f;
        for (int i = 0; i < 60; i++) {
            LiquidGlass.SpringMath.advance(slide, 1f / 60f,
                LiquidGlass.LensMath.DRAG_SLIDE_K, LiquidGlass.LensMath.DRAG_SLIDE_C);
        }
        assertEquals(280f, slide.value, 0.5f);

        LiquidGlass.SpringMath.State lift = new LiquidGlass.SpringMath.State(1f);
        lift.target = 0f;
        for (int i = 0; i < 90; i++) {
            LiquidGlass.SpringMath.advance(lift, 1f / 60f,
                LiquidGlass.LensMath.REST_LIFT_K, LiquidGlass.LensMath.REST_LIFT_C);
        }
        assertEquals(0f, lift.value, 0.01f);
        assertTrue(lift.settled());
    }

    @Test
    public void backdropCaptureScaleClampsToCrispBalancedRange() {
        assertEquals(1.0f, LiquidGlass.BackdropMath.captureScale(1.0f), 1e-5f);
        assertEquals(1.0f, LiquidGlass.BackdropMath.captureScale(2.0f), 1e-5f);
        assertEquals(2.0f / 3.0f, LiquidGlass.BackdropMath.captureScale(3.0f), 1e-5f);
        assertEquals(2.0f / 3.75f, LiquidGlass.BackdropMath.captureScale(3.75f), 1e-5f);
        assertEquals(0.5f, LiquidGlass.BackdropMath.captureScale(4.5f), 1e-5f);
        assertEquals(1.0f, LiquidGlass.BackdropMath.captureScale(0f), 1e-5f);
    }

    @Test
    public void backdropScaledDimensionStaysPositiveAndProportional() {
        assertEquals(1, LiquidGlass.BackdropMath.scaledDimension(0, 0.5f));
        assertEquals(1, LiquidGlass.BackdropMath.scaledDimension(1, 0.5f));
        assertEquals(500, LiquidGlass.BackdropMath.scaledDimension(1000, 0.5f));
        assertEquals(1000, LiquidGlass.BackdropMath.scaledDimension(1000, 1.5f));
        assertEquals(250, LiquidGlass.BackdropMath.scaledDimension(1000, 0.1f));
        assertEquals(667, LiquidGlass.BackdropMath.scaledDimension(1000, 2.0f / 3.0f));
    }

    @Test
    public void backdropOutsetScalesWithDensity() {
        assertEquals(16, LiquidGlass.BackdropMath.outsetPx(1.0f));
        assertEquals(48, LiquidGlass.BackdropMath.outsetPx(3.0f));
        assertEquals(60, LiquidGlass.BackdropMath.outsetPx(3.75f));
        assertEquals(16, LiquidGlass.BackdropMath.outsetPx(0f));
    }

    @Test
    public void hqSpringSolvesUnderdampedAndCriticalAndJump() {
        LiquidGlass.HqSpring under = new LiquidGlass.HqSpring(0f, 0.35f, 0.55f);
        under.to(1f, 0.35f, 0.55f);
        float peak = 0f;
        for (int i = 0; i < 120; i++) {
            under.step(1f / 120f, 1e-4f);
            peak = Math.max(peak, under.value);
        }
        assertTrue("Underdamped HqSpring should overshoot slightly", peak > 1.0f);
        assertEquals(1f, under.value, 0.01f);

        LiquidGlass.HqSpring crit = new LiquidGlass.HqSpring(0f, 0.3f, 1.0f);
        crit.to(1f, 0.3f, 1.0f);
        float maxCrit = 0f;
        for (int i = 0; i < 180; i++) {
            crit.step(1f / 120f, 1e-4f);
            maxCrit = Math.max(maxCrit, crit.value);
        }
        assertTrue("Critically damped HqSpring should not overshoot", maxCrit <= 1.001f);
        assertEquals(1f, crit.value, 0.005f);

        crit.jump(0.25f);
        assertEquals(0.25f, crit.value, 0f);
        assertEquals(0.25f, crit.target, 0f);
        assertEquals(0f, crit.velocity, 0f);
    }

    @Test
    public void toneMatrixIdentityAndVeilBlend() {
        float[] id = LiquidGlass.ToneMath.toneMatrix(1f, 0f, 1f, 0f);
        assertEquals(12, id.length);
        assertEquals(1f, id[0], 1e-5f);
        assertEquals(0f, id[1], 1e-5f);
        assertEquals(0f, id[3], 1e-5f);
        assertEquals(1f, id[5], 1e-5f);
        assertEquals(1f, id[10], 1e-5f);
        assertEquals(0f, id[11], 1e-5f);

        // With veil=1, output maps strictly to white (bias=1, gains=0)
        float[] veiled = LiquidGlass.ToneMath.toneMatrix(1.08f, 0.1f, 1.06f, 1f);
        assertEquals(0f, veiled[0], 1e-5f);
        assertEquals(1f, veiled[3], 1e-5f);
        assertEquals(1f, veiled[7], 1e-5f);
        assertEquals(1f, veiled[11], 1e-5f);
    }

    @Test
    public void flexStateSwellsStretchesAndReturnsToRest() {
        LiquidGlass.FlexState flex = new LiquidGlass.FlexState();
        flex.press(100f, 60f, 360f, 64f, 3f);
        for (int i = 0; i < 40; i++) flex.step(1f / 120f);
        assertTrue("Press should swell bar slightly", flex.scaleX.value > 1f && flex.scaleY.value > 1f);
        assertTrue("Glow should brighten under press", flex.glowFill() > 0f || flex.glowAmount() > 0f);

        // Drag far past right edge
        flex.move(1200f, 60f);
        for (int i = 0; i < 60; i++) flex.step(1f / 120f);
        assertTrue("Horizontal pull stretches scaleX above scaleY", flex.scaleX.value > flex.scaleY.value);
        assertTrue("Right pull shifts tx positive", flex.tx.value > 0f);
        assertTrue("Scales stay bounded", flex.scaleX.value <= 1.09f && flex.scaleY.value >= 0.93f);

        flex.release();
        for (int i = 0; i < 240; i++) flex.step(1f / 120f);
        assertEquals(1f, flex.scaleX.value, 0.005f);
        assertEquals(1f, flex.scaleY.value, 0.005f);
        assertEquals(0f, flex.tx.value, 0.1f);
        assertEquals(0f, flex.ty.value, 0.1f);
    }

    @Test
    public void driftStateStretchesOnMotionAndSettles() {
        LiquidGlass.DriftState drift = new LiquidGlass.DriftState();
        float x = 50f;
        for (int i = 0; i < 40; i++) {
            x += 12f + i * 2f;
            drift.follow(x, 30f, 96f, 52f, true, 1f / 120f);
            drift.step(1f / 120f);
        }
        assertTrue("Fast acceleration produces bounded scaleX target", drift.scaleX.target >= 0.86f && drift.scaleX.target <= 1.14f);
        assertTrue("Fast acceleration keeps scaleX finite and bounded", drift.scaleX.value >= 0.82f && drift.scaleX.value <= 1.18f);
        // Hold steady until settled
        for (int i = 0; i < 360; i++) {
            drift.follow(x, 30f, 96f, 52f, false, 1f / 120f);
            drift.step(1f / 120f);
        }
        assertEquals(1f, drift.scaleX.value, 0.01f);
        assertEquals(1f, drift.scaleY.value, 0.01f);
        assertEquals(0f, drift.dx.value, 0.2f);
    }

    @Test
    public void flexStateRubberBandsPastBarEndsAndRecovers() {
        LiquidGlass.FlexState flex = new LiquidGlass.FlexState();
        flex.press(320f, 30f, 352f, 60f, 3f);
        flex.move(320f, 30f, 90f);
        for (int i = 0; i < 60; i++) flex.step(1f / 120f);
        assertTrue("Overscroll past right end stretches scaleX visibly", flex.scaleX.value > 1.04f);
        assertTrue("Overscroll past right end squashes scaleY", flex.scaleY.value < 0.99f);
        assertTrue("Overscroll past right end shifts tx positively", flex.tx.value > 8f);

        flex.release();
        for (int i = 0; i < 240; i++) flex.step(1f / 120f);
        assertEquals(1f, flex.scaleX.value, 0.005f);
        assertEquals(1f, flex.scaleY.value, 0.005f);
        assertEquals(0f, flex.tx.value, 0.1f);
        assertEquals(0f, flex.ty.value, 0.1f);
    }
}
