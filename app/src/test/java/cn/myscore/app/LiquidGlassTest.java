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
    public void rimFacingMatchesGlisseDiagonalBezelSymmetry() {
        float diag = (float) (1.0 / Math.sqrt(2.0));
        // Top-left (-diag, -diag) and bottom-right (+diag, +diag) face the diagonal specular axis
        float topLeft = LiquidGlass.SpringMath.rimFacing(-diag, -diag);
        float bottomRight = LiquidGlass.SpringMath.rimFacing(diag, diag);
        float topRight = LiquidGlass.SpringMath.rimFacing(diag, -diag);
        float bottomLeft = LiquidGlass.SpringMath.rimFacing(-diag, diag);

        assertEquals(Math.sqrt(2.0), topLeft, 1e-4);
        assertEquals(Math.sqrt(2.0), bottomRight, 1e-4);
        assertEquals(0f, topRight, 1e-4f);
        assertEquals(0f, bottomLeft, 1e-4f);
    }

    @Test
    public void rimLightAndAlongRimGlowObeyPhysicalBounds() {
        float diag = (float) (1.0 / Math.sqrt(2.0));
        float atOuterEdge = LiquidGlass.SpringMath.rimLight(0f, -diag, -diag, 0.62f);
        float deeperIn = LiquidGlass.SpringMath.rimLight(0.8f, -diag, -diag, 0.62f);
        float beyondBezel = LiquidGlass.SpringMath.rimLight(3.0f, -diag, -diag, 0.62f);

        assertTrue(atOuterEdge > deeperIn);
        assertTrue(deeperIn > 0f);
        assertEquals(0f, beyondBezel, 1e-6f);
        assertTrue(atOuterEdge <= 1f);

        float topEdgeGlow = LiquidGlass.SpringMath.alongRimGlow(0f, -1f, 0.62f);
        float midEdgeGlow = LiquidGlass.SpringMath.alongRimGlow(2f, -1f, 0.62f);
        float sideEdgeGlow = LiquidGlass.SpringMath.alongRimGlow(0f, 0f, 0.62f);
        float pastReach = LiquidGlass.SpringMath.alongRimGlow(7.5f, -1f, 0.62f);
        assertTrue(topEdgeGlow > midEdgeGlow);
        assertTrue(midEdgeGlow > 0f);
        assertEquals(0f, sideEdgeGlow, 1e-6f);
        assertEquals(0f, pastReach, 1e-6f);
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
}
