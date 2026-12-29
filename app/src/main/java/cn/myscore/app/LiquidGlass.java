package cn.myscore.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.BooleanSupplier;

/**
 * Apple iOS 26 Liquid Glass optical renderer and spring press physics,
 * ported from 0kzh/glisse (optics.ts, refraction.ts, spring.ts, press.ts, styles.css).
 *
 * Implements:
 * - Directional diagonal Fresnel specular rim (glisse rimMap: top-left key light + bottom-right reflection)
 * - Horizontal along-bezel specular rim with inner refraction glow (glisse alongRimMap for buttons/tab bars/pills)
 * - Subtle chromatic edge dispersion & touch-tracking radial specular bloom
 * - GPU AGSL RuntimeShader on Android 13+ (API 33+) with high-craft Canvas gradient fallback on API 28-32
 * - Closed-form damped harmonic oscillator spring press/lens lift physics
 * - Luminous ambient backdrop canvas so translucent glass surfaces refract color depth
 */
final class LiquidGlass {
    private static boolean capturingBackdrop = false;

    private LiquidGlass() {}

    static final class BackdropMath {
        private BackdropMath() {}

        static float captureScale(float density) {
            return Math.max(0.5f, Math.min(1.0f, 2.0f / Math.max(1f, density)));
        }

        static int scaledDimension(int sizePx, float scale) {
            float clamped = Math.max(0.25f, Math.min(1f, scale));
            return Math.max(1, Math.round(Math.max(0, sizePx) * clamped));
        }

        static int outsetPx(float density) {
            return Math.round(16f * Math.max(1f, density));
        }
    }

    /** Exact analytic iOS response + damping spring solver ported from Glass-HQ/liquid-glass (motion/spring.ts). */
    static final class HqSpring {
        float value;
        float target;
        float velocity;
        float response;
        float damping;

        HqSpring(float initial, float response, float damping) {
            this.value = initial;
            this.target = initial;
            this.response = Math.max(0.01f, response);
            this.damping = Math.max(0.01f, damping);
        }

        void to(float nextTarget, float nextResponse, float nextDamping) {
            this.target = nextTarget;
            this.response = Math.max(0.01f, nextResponse);
            this.damping = Math.max(0.01f, nextDamping);
        }

        void jump(float nextValue) {
            this.value = nextValue;
            this.target = nextValue;
            this.velocity = 0f;
        }

        boolean settled(float rest) {
            return Math.abs(value - target) <= rest && Math.abs(velocity) <= rest * 10f;
        }

        boolean step(float dt, float rest) {
            if (dt <= 0f) return !settled(rest);
            double w = (2.0 * Math.PI) / response;
            double k = damping * w;
            double x = value - target;
            double b = velocity + k * x;
            double fall = Math.exp(-k * dt);
            if (damping < 1f) {
                double d = w * Math.sqrt(1.0 - damping * damping);
                double c = Math.cos(d * dt);
                double s = Math.sin(d * dt);
                double at = x * c + (b / d) * s;
                value = (float) (target + fall * at);
                velocity = (float) (fall * (b * c - d * x * s - k * at));
            } else {
                double at = x + b * dt;
                value = (float) (target + fall * at);
                velocity = (float) (fall * (b - k * at));
            }
            if (settled(rest)) {
                jump(target);
                return false;
            }
            return true;
        }

        static float clamp(float v, float lo, float hi) {
            return Math.min(hi, Math.max(lo, v));
        }

        static float mix(float a, float b, float t) {
            return a + (b - a) * t;
        }

        static float soft(float v, float lo, float hi) {
            if (hi <= lo) return lo;
            float give = (hi - lo) / 3f;
            if (v < lo) return lo + give * (float) Math.tanh((0.55f * (v - lo)) / give);
            if (v > hi) return hi + give * (float) Math.tanh((0.55f * (v - hi)) / give);
            return v;
        }
    }

    /** QuartzCore glass tone matrix ported from Glass-HQ/liquid-glass (optics/color.ts). */
    static final class ToneMath {
        private static final float[] LUMA = {0.2126f, 0.7152f, 0.0722f};

        private ToneMath() {}

        static float[] toneMatrix(float white, float black, float saturation, float veil) {
            float keep = 1f - veil;
            float[] matrix = new float[12];
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    matrix[row * 4 + col] = keep
                        * (LUMA[col] * (white - black - saturation) + (row == col ? saturation : 0f));
                }
                matrix[row * 4 + 3] = keep * black + veil;
            }
            return matrix;
        }
    }

    /** Whole-bar elastic stretch, press swell, and finger glow ported from Glass-HQ/liquid-glass (motion/flex.ts). */
    static final class FlexState {
        final HqSpring scaleX = new HqSpring(1f, 0.3f, 1f);
        final HqSpring scaleY = new HqSpring(1f, 0.3f, 1f);
        final HqSpring tx = new HqSpring(0f, 0.3f, 1f);
        final HqSpring ty = new HqSpring(0f, 0.3f, 1f);
        private final HqSpring glow = new HqSpring(0f, 0.1f, 1f);
        private final HqSpring around = new HqSpring(0f, 0.1f, 1f);
        private final HqSpring spread = new HqSpring(1f, 0.5f, 1f);
        private final HqSpring glowX = new HqSpring(0f, 0.15f, 1f);
        private final HqSpring glowY = new HqSpring(0f, 0.15f, 1f);

        private float density = 1f;
        private float widthDp = 44f, heightDp = 44f;
        private float fromXdp, fromYdp;
        private float liftDp, stiffness, insideShare = 0.25f;
        private float heldResp = 0.3f, heldDamp = 0.625f;
        private float freeResp = 0.38f, freeDamp = 0.5f;
        private float glowWeight = 1f, glowAroundWeight = 0.3f;
        private boolean held = false;

        void press(float xPx, float yPx, float widthPx, float heightPx, float density) {
            this.density = Math.max(1f, density);
            widthDp = Math.max(1f, widthPx / this.density);
            heightDp = Math.max(1f, heightPx / this.density);
            float t = HqSpring.clamp((Math.min(widthDp, heightDp) - 44f) / 116f, 0f, 1f);
            float u = HqSpring.clamp((Math.max(widthDp, heightDp) - 44f) / 116f, 0f, 1f);
            boolean small = Math.max(widthDp, heightDp) < 120f;
            liftDp = small ? 12f : HqSpring.mix(10f, 4f, t);
            stiffness = small ? 2200f : HqSpring.mix(5200f, 14000f, t);
            insideShare = 0.25f;
            heldResp = HqSpring.mix(0.262f, 0.314f, u);
            heldDamp = 0.625f;
            freeResp = HqSpring.mix(0.4f, 0.36f, u);
            freeDamp = HqSpring.mix(0.375f, 0.6f, u);
            glowWeight = small ? 1f : HqSpring.mix(1f, 0f, t);
            glowAroundWeight = small ? 1f : HqSpring.mix(0.3f, 0.2f, t);

            float xDp = xPx / this.density;
            float yDp = yPx / this.density;
            fromXdp = xDp;
            fromYdp = yDp;
            held = true;
            if (around.value < 0.01f) {
                glowX.jump(xDp);
                glowY.jump(yDp);
            }
            spread.jump(1f);
            glow.to(1f, 0.1f, 1f);
            around.to(1f, 0.1f, 1f);
            move(xPx, yPx);
        }

        void move(float xPx, float yPx) {
            move(xPx, yPx, 0f);
        }

        void move(float xPx, float yPx, float overScrollDp) {
            if (!held) return;
            float xDp = xPx / density;
            float yDp = yPx / density;
            float inX = HqSpring.clamp(xDp, 0f, widthDp);
            float inY = HqSpring.clamp(yDp, 0f, heightDp);
            float dx = xDp - fromXdp;
            float dy = yDp - fromYdp;
            glowX.to(inX, 0.15f, 1f);
            glowY.to(inY, 0.15f, 1f);
            if (Math.hypot(dx, dy) > 50.0) {
                around.to(0.5f, 0.5f, 1f);
                spread.to(2f, 0.5f, 1f);
            }
            float edgeOver = xDp < 0f ? xDp : (xDp > widthDp ? xDp - widthDp : 0f);
            float effectiveOver = Math.abs(overScrollDp) >= Math.abs(edgeOver) ? overScrollDp : edgeOver;
            float extraSx = 0f;
            float extraSy = 0f;
            float extraShiftX = 0f;
            if (Math.abs(effectiveOver) > 0.1f) {
                float rubber = (float) Math.tanh(Math.abs(effectiveOver) / 85.0);
                extraSx = rubber * 0.068f;
                extraSy = -rubber * 0.095f;
                extraShiftX = Math.signum(effectiveOver) * rubber * 14f * density;
            }
            float pullX = (Math.abs(dx) - (1f - insideShare) * Math.abs(inX - fromXdp)) / stiffness;
            float pullY = (Math.abs(dy) - (1f - insideShare) * Math.abs(inY - fromYdp)) / stiffness;
            float grown = Math.min(1.055f, 1f + liftDp / Math.max(widthDp, heightDp));
            float sx = HqSpring.clamp(grown + pullX - pullY + extraSx, 0.94f, 1.09f);
            float sy = HqSpring.clamp(grown + pullY - pullX + extraSy, 0.93f, 1.08f);
            float maxShift = 16f * density;
            float maxShiftY = 10f * density;
            float shiftX = HqSpring.clamp(widthDp * Math.signum(dx) * pullX * density + extraShiftX, -maxShift, maxShift);
            float shiftY = HqSpring.clamp(heightDp * Math.signum(dy) * pullY * density, -maxShiftY, maxShiftY);
            scaleX.to(sx, heldResp, heldDamp);
            scaleY.to(sy, heldResp, heldDamp);
            tx.to(shiftX, heldResp, heldDamp);
            ty.to(shiftY, heldResp, heldDamp);
        }

        void release() {
            held = false;
            scaleX.to(1f, freeResp, freeDamp);
            scaleY.to(1f, freeResp, freeDamp);
            tx.to(0f, freeResp, freeDamp);
            ty.to(0f, freeResp, freeDamp);
            glow.to(0f, 0.5f, 1f);
            around.to(0f, 0.5f, 1f);
            spread.to(4f, 0.5f, 1f);
        }

        boolean step(float dt) {
            boolean moving = scaleX.step(dt, 1e-4f);
            moving |= scaleY.step(dt, 1e-4f);
            moving |= tx.step(dt, 0.05f);
            moving |= ty.step(dt, 0.05f);
            moving |= glow.step(dt, 0.002f);
            moving |= around.step(dt, 0.002f);
            moving |= spread.step(dt, 0.002f);
            moving |= glowX.step(dt, 0.05f);
            moving |= glowY.step(dt, 0.05f);
            return moving;
        }

        boolean isActive() {
            return held || !scaleX.settled(1e-4f) || !scaleY.settled(1e-4f)
                || !tx.settled(0.05f) || !ty.settled(0.05f)
                || glow.value > 0.002f || around.value > 0.002f;
        }

        float glowAmount() { return glowAroundWeight * around.value; }
        float glowFill() { return glowWeight * glow.value; }
        float glowXpx() { return glowX.value * density; }
        float glowYpx() { return glowY.value * density; }
        float glowRadiusPx() { return (Math.min(160f, 1.5f * Math.min(widthDp, heightDp)) * 0.5f) * spread.value * density; }

        void reset() {
            held = false;
            scaleX.jump(1f);
            scaleY.jump(1f);
            tx.jump(0f);
            ty.jump(0f);
            glow.jump(0f);
            around.jump(0f);
            spread.jump(1f);
        }
    }

    /** Velocity-driven lens squash & stretch ported from Glass-HQ/liquid-glass (motion/flex.ts Drift). */
    static final class DriftState {
        final HqSpring scaleX = new HqSpring(1f, 0.45f, 0.8f);
        final HqSpring scaleY = new HqSpring(1f, 0.45f, 0.8f);
        final HqSpring dx = new HqSpring(0f, 0.45f, 0.8f);
        final HqSpring dy = new HqSpring(0f, 0.45f, 0.8f);

        private boolean hasSample;
        private float lastX, lastY;
        private boolean hasVelocity;
        private float velX, velY;
        private float accX, accY;
        private float accumDt;

        void follow(float cxDp, float cyDp, float wDp, float hDp, boolean held, float dt) {
            accumDt += dt;
            if (accumDt < 0.0033f) return;
            float sampleDt = accumDt;
            accumDt = 0f;
            if (sampleDt > 0.05f || !hasSample) {
                hasSample = true;
                lastX = cxDp;
                lastY = cyDp;
                hasVelocity = false;
                velX = velY = accX = accY = 0f;
                return;
            }
            float nextX = HqSpring.mix(lastX, cxDp, 0.3f);
            float nextY = HqSpring.mix(lastY, cyDp, 0.3f);
            float rawVx = (nextX - lastX) / sampleDt;
            float rawVy = (nextY - lastY) / sampleDt;
            lastX = nextX;
            lastY = nextY;
            float prevVx = velX, prevVy = velY;
            if (hasVelocity) {
                velX = HqSpring.mix(prevVx, rawVx, 0.3f);
                velY = HqSpring.mix(prevVy, rawVy, 0.3f);
            } else {
                velX = rawVx;
                velY = rawVy;
                hasVelocity = true;
            }
            float rawAx = (Math.abs(velX) - Math.abs(prevVx)) / sampleDt;
            float rawAy = (Math.abs(velY) - Math.abs(prevVy)) / sampleDt;
            accX = HqSpring.mix(accX, rawAx, 0.3f);
            accY = HqSpring.mix(accY, rawAy, 0.3f);

            float t = HqSpring.clamp((Math.min(wDp, hDp) - 37f) / 33f, 0f, 1f);
            float strength = HqSpring.mix(2000f, 2500f, t);
            float movement = HqSpring.mix(10f, 100f, t);
            float least = HqSpring.mix(0.92f, 0.88f, t);
            float most = HqSpring.mix(1.08f, 1.12f, t);
            float lowX = Math.max(least, 1f - movement / Math.max(1f, wDp));
            float highX = Math.min(most, 1f + movement / Math.max(1f, wDp));
            float lowY = Math.max(least, 1f - movement / Math.max(1f, hDp));
            float highY = Math.min(most, 1f + movement / Math.max(1f, hDp));
            float a = accX / strength;
            float b = accY / strength;
            float xx = HqSpring.soft(1f + a * (highX - 1f), lowX, highX);
            float xy = HqSpring.soft(1f + a * (lowY - 1f), lowY, highY);
            float yy = HqSpring.soft(1f + b * (highY - 1f), lowY, highY);
            float yx = HqSpring.soft(1f + b * (lowX - 1f), lowX, highX);
            float resp = HqSpring.mix(0.444f, 0.5f, t);
            float damp = held ? HqSpring.mix(0.56f, 0.9f, t) : HqSpring.mix(0.56f, 1f, t);
            scaleX.to(HqSpring.clamp(xx + yx - 1f, 0.86f, 1.14f), resp, damp);
            scaleY.to(HqSpring.clamp(xy + yy - 1f, 0.86f, 1.14f), resp, damp);
            dx.to(((1f - xx) * wDp * (velX < 0f ? -1f : 1f)) * 0.5f, resp, damp);
            dy.to(((1f - yy) * hDp * (velY < 0f ? -1f : 1f)) * 0.5f, resp, damp);
        }

        boolean step(float dt) {
            boolean moving = scaleX.step(dt, 1e-4f);
            moving |= scaleY.step(dt, 1e-4f);
            moving |= dx.step(dt, 0.01f);
            moving |= dy.step(dt, 0.01f);
            return moving;
        }

        boolean isActive() {
            return !scaleX.settled(1e-4f) || !scaleY.settled(1e-4f)
                || !dx.settled(0.01f) || !dy.settled(0.01f);
        }

        void reset() {
            hasSample = false;
            hasVelocity = false;
            velX = velY = accX = accY = accumDt = 0f;
            scaleX.jump(1f);
            scaleY.jump(1f);
            dx.jump(0f);
            dy.jump(0f);
        }
    }

    enum RimStyle {
        /** Diagonal top-left + bottom-right Fresnel specular rim (cards, panels, sheets, sidebars). */
        DIAGONAL,
        /** Top & bottom horizontal specular rim + 7dp inner refraction glow (buttons, chips, tab bar, segmented control). */
        ALONG,
        /** Bottom-edge specular hairline only (floating top headers). */
        BOTTOM_EDGE,
        /** Subtle edge without directional shine. */
        SUBTLE
    }

    /**
     * Pure mathematical core ported directly from 0kzh/glisse (refraction.ts, spring.ts, press.ts).
     * Decoupled from Android views so it can be deterministically verified by JVM unit tests.
     */
    static final class SpringMath {
        // Touch spring constants from glisse press.ts (TOUCH feel)
        static final float PRESS_STIFFNESS = 515.0f;
        static final float PRESS_DAMPING = 27.3f;
        static final float RELEASE_STIFFNESS = 250.0f;
        static final float RELEASE_DAMPING = 15.8f;

        private SpringMath() {}

        static final class State {
            float value;
            float target;
            float velocity;
            private final float settleDistance;

            State(float initial) {
                this(initial, 1e-4f);
            }

            State(float initial, float settleDistance) {
                this.value = initial;
                this.target = initial;
                this.settleDistance = settleDistance;
            }

            boolean settled() {
                return Math.abs(value - target) < settleDistance && Math.abs(velocity) < 10f * settleDistance;
            }
        }

        /** Closed-form analytic damped harmonic oscillator step (glisse spring.ts advance()). */
        static void advance(State s, float dt, float stiffness, float damping) {
            if (dt <= 0f) return;
            double x = s.value - s.target;
            double v = s.velocity;
            double half = damping * 0.5;
            double disc = half * half - stiffness;
            if (Math.abs(disc) < 1e-4) {
                double decay = Math.exp(-half * dt);
                double b = v + half * x;
                s.value = (float) (s.target + decay * (x + b * dt));
                s.velocity = (float) (decay * (v - half * b * dt));
            } else if (disc > 0) {
                double root = Math.sqrt(disc);
                double r1 = -half + root;
                double r2 = -half - root;
                double a = (v - r2 * x) / (r1 - r2);
                double b = x - a;
                s.value = (float) (s.target + a * Math.exp(r1 * dt) + b * Math.exp(r2 * dt));
                s.velocity = (float) (a * r1 * Math.exp(r1 * dt) + b * r2 * Math.exp(r2 * dt));
            } else {
                double omega = Math.sqrt(-disc);
                double decay = Math.exp(-half * dt);
                double cos = Math.cos(omega * dt);
                double sin = Math.sin(omega * dt);
                s.value = (float) (s.target + decay * (x * cos + ((v + half * x) / omega) * sin));
                s.velocity = (float) (decay * (v * cos - ((half * v + stiffness * x) / omega) * sin));
            }
            if (s.settled()) {
                s.value = s.target;
                s.velocity = 0f;
            }
        }

        /** Tactile press scale for interactive Liquid Glass buttons/pills (bounded so layout never clips). */
        static float pressScale(float widthPx, float heightPx, float growPx) {
            float major = Math.max(1f, Math.max(widthPx, heightPx));
            return Math.min(1.06f, 1.0f + growPx / major);
        }
    }

    /**
     * Luminous atmospheric ambient wallpaper mesh behind translucent Liquid Glass layers.
     * Subtle, low-contrast, zero visual noise — gives frosted/clear glass real color depth to refract.
     */
    static final class BackdropDrawable extends Drawable {
        private final boolean dark;
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbPaint1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbPaint2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbPaint3 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastW = -1, lastH = -1;

        BackdropDrawable(boolean dark) {
            this.dark = dark;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rebuildShaders(bounds.width(), bounds.height());
        }

        private void rebuildShaders(int w, int h) {
            if (w <= 0 || h <= 0 || (w == lastW && h == lastH)) return;
            lastW = w;
            lastH = h;
            if (dark) {
                basePaint.setShader(new LinearGradient(
                    0, 0, w * 0.4f, h,
                    new int[]{0xFF070B14, 0xFF0A101D, 0xFF06080F},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Top-left luminous sapphire-cobalt atmospheric pocket
                orbPaint1.setShader(new RadialGradient(
                    w * 0.14f, h * 0.08f, Math.max(w, h) * 0.58f,
                    new int[]{0x52164688, 0x220E2D5A, 0x00000000},
                    new float[]{0f, 0.48f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Mid-right cool cyan-emerald refraction pocket
                orbPaint2.setShader(new RadialGradient(
                    w * 0.88f, h * 0.36f, Math.max(w, h) * 0.52f,
                    new int[]{0x3A0C5A64, 0x18093842, 0x00000000},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Bottom-center indigo-violet ambient lift behind floating tab bar
                orbPaint3.setShader(new RadialGradient(
                    w * 0.42f, h * 0.92f, Math.max(w, h) * 0.56f,
                    new int[]{0x42242264, 0x1A161742, 0x00000000},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
            } else {
                basePaint.setShader(new LinearGradient(
                    0, 0, w * 0.35f, h,
                    new int[]{0xFFE8F0FC, 0xFFF1F5FB, 0xFFEBF2FA},
                    new float[]{0f, 0.50f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Top-left alpine sky azure glow
                orbPaint1.setShader(new RadialGradient(
                    w * 0.12f, h * 0.07f, Math.max(w, h) * 0.58f,
                    new int[]{0x7599CBFF, 0x35C2E0FF, 0x00FFFFFF},
                    new float[]{0f, 0.48f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Mid-right soft mint-aqua prism light
                orbPaint2.setShader(new RadialGradient(
                    w * 0.90f, h * 0.38f, Math.max(w, h) * 0.52f,
                    new int[]{0x55A7E9DB, 0x24C8F2E8, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                // Bottom-left soft periwinkle-lilac glow behind floating tab bar
                orbPaint3.setShader(new RadialGradient(
                    w * 0.32f, h * 0.94f, Math.max(w, h) * 0.55f,
                    new int[]{0x58B6C8FF, 0x26D6E0FF, 0x00FFFFFF},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            rebuildShaders(b.width(), b.height());
            canvas.drawRect(b, basePaint);
            canvas.drawRect(b, orbPaint1);
            canvas.drawRect(b, orbPaint2);
            canvas.drawRect(b, orbPaint3);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /**
     * Optical Liquid Glass surface Drawable with GPU AGSL shader (API 33+) and crisp vector fallback (API 28-32).
     */
    static final class GlassDrawable extends Drawable {
        private static final String AGSL_GLASS = GlassShaders.AGSL_GLASS;
        private static final String AGSL_CLEAR_BACKDROP = GlassShaders.AGSL_CLEAR_BACKDROP;

        private final float density;
        private final boolean dark;
        private final int fillColor;
        private final int tintColor;
        private final int edgeColor;
        private final float rimShine;
        private final RimStyle rimStyle;
        private final float tl, tr, br, bl;

        private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint touchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF strokeRect = new RectF();
        private final Path clipPath = new Path();
        private final Path strokePath = new Path();

        private RuntimeShader runtimeShader;
        private RuntimeShader backdropRuntimeShader;
        private BitmapShader backdropShader;
        private int backdropW, backdropH, backdropPadPx;
        private final float[] clearFaceMatrix;
        private boolean backdropShaderUnavailable;
        private boolean shaderAvailable;
        private float touchX = -1f, touchY = -1f, glowAmount = 0f, glowFill = 0f, glowRadiusPx = 0f;
        private int lastW = -1, lastH = -1;

        GlassDrawable(float density, boolean dark, int fillColor, int tintColor, int edgeColor,
                      float rimShine, RimStyle rimStyle, float radiusPx) {
            this(density, dark, fillColor, tintColor, edgeColor, rimShine, rimStyle,
                radiusPx, radiusPx, radiusPx, radiusPx);
        }

        GlassDrawable(float density, boolean dark, int fillColor, int tintColor, int edgeColor,
                      float rimShine, RimStyle rimStyle, float tl, float tr, float br, float bl) {
            this.density = Math.max(1f, density);
            this.dark = dark;
            this.fillColor = fillColor;
            this.tintColor = tintColor;
            this.edgeColor = edgeColor;
            this.rimShine = rimShine;
            this.rimStyle = rimStyle;
            this.tl = tl;
            this.tr = tr;
            this.br = br;
            this.bl = bl;
            this.clearFaceMatrix = dark
                ? ToneMath.toneMatrix(1.08f, 0.055f, 1.08f, 0.04f)
                : ToneMath.toneMatrix(1.06f, 0.12f, 1.06f, 0.14f);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(fillColor);
            sheenPaint.setStyle(Paint.Style.FILL);
            edgePaint.setStyle(Paint.Style.STROKE);
            edgePaint.setColor(edgeColor);
            edgePaint.setStrokeWidth(Math.max(1f, 0.75f * this.density));
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Math.max(1.2f, 1.25f * this.density));
            touchPaint.setStyle(Paint.Style.FILL);

            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    runtimeShader = new RuntimeShader(AGSL_GLASS);
                    shaderPaint.setShader(runtimeShader);
                    shaderAvailable = true;
                } catch (RuntimeException ignored) {
                    shaderAvailable = false;
                }
            }
        }

        void setBackdropShader(BitmapShader shader, int width, int height, int padPx) {
            if (backdropShader == shader && backdropW == width && backdropH == height && backdropPadPx == padPx) return;
            backdropShader = shader;
            backdropW = width;
            backdropH = height;
            backdropPadPx = padPx;
            invalidateSelf();
        }

        void setFingerGlow(float x, float y, float amount, float fill, float radiusPx) {
            float ca = Math.max(0f, Math.min(1f, amount));
            float cf = Math.max(0f, Math.min(1f, fill));
            float cr = Math.max(1f, radiusPx);
            if (Math.abs(touchX - x) < 0.5f && Math.abs(touchY - y) < 0.5f
                && Math.abs(glowAmount - ca) < 0.004f && Math.abs(glowFill - cf) < 0.004f
                && Math.abs(glowRadiusPx - cr) < 0.5f) {
                return;
            }
            touchX = x;
            touchY = y;
            glowAmount = ca;
            glowFill = cf;
            glowRadiusPx = cr;
            invalidateSelf();
        }

        void setTouchLight(float x, float y, float press) {
            float clamped = Math.max(0f, Math.min(1f, press));
            float r = Math.max(120f * density, Math.max(rect.width(), rect.height()) * 0.6f);
            setFingerGlow(x, y, clamped, clamped * 0.4f, r);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rect.set(bounds);
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) return;

            float maxR = Math.min(w, h) * 0.5f;
            float[] clamped = new float[]{
                Math.min(tl, maxR), Math.min(tl, maxR),
                Math.min(tr, maxR), Math.min(tr, maxR),
                Math.min(br, maxR), Math.min(br, maxR),
                Math.min(bl, maxR), Math.min(bl, maxR)
            };
            clipPath.reset();
            clipPath.addRoundRect(rect, clamped, Path.Direction.CW);

            float inset = Math.max(0.6f, 0.65f * density);
            strokeRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
            strokePath.reset();
            float[] strokeRadii = new float[8];
            for (int i = 0; i < 8; i++) strokeRadii[i] = Math.max(0f, clamped[i] - inset);
            strokePath.addRoundRect(strokeRect, strokeRadii, Path.Direction.CW);

            if (!shaderAvailable && (w != lastW || h != lastH)) {
                lastW = w;
                lastH = h;
                rebuildFallbackShaders(w, h);
            }
        }

        private void rebuildFallbackShaders(int w, int h) {
            int topSheen = Color.argb(dark ? 22 : 68, 255, 255, 255);
            int midSheen = Color.argb(0, 255, 255, 255);
            int botSheen = Color.argb(dark ? 12 : 24, 255, 255, 255);
            if (Color.alpha(tintColor) > 0) {
                int tintedTop = Ui.alpha(tintColor, Math.min(220, Color.alpha(tintColor)));
                int tintedBot = Ui.alpha(tintColor, Color.alpha(tintColor) / 5);
                sheenPaint.setShader(new LinearGradient(
                    0, 0, w * 0.85f, h,
                    new int[]{tintedTop, tintedBot, botSheen},
                    new float[]{0f, 0.58f, 1f},
                    Shader.TileMode.CLAMP
                ));
            } else {
                sheenPaint.setShader(new LinearGradient(
                    0, 0, 0, h,
                    new int[]{topSheen, midSheen, botSheen},
                    new float[]{0f, 0.42f, 1f},
                    Shader.TileMode.CLAMP
                ));
            }

            int peak = Math.min(255, Math.round(255 * Math.min(0.85f, rimShine * 1.45f)));
            int soft = Math.min(255, Math.round(255 * Math.min(0.45f, rimShine * 0.55f)));
            int low = Math.min(255, Math.round(255 * Math.min(0.18f, rimShine * 0.14f)));
            if (rimStyle == RimStyle.ALONG) {
                rimPaint.setShader(new LinearGradient(
                    0, 0, 0, h,
                    new int[]{Color.argb(peak, 255, 255, 255), Color.argb(low, 255, 255, 255),
                        Color.argb(low, 255, 255, 255), Color.argb(soft, 255, 255, 255)},
                    new float[]{0f, 0.22f, 0.78f, 1f},
                    Shader.TileMode.CLAMP
                ));
            } else {
                // Diagonal top-left key light + bottom-right reflection (glisse rimMap)
                rimPaint.setShader(new LinearGradient(
                    0, 0, w, h,
                    new int[]{Color.argb(peak, 255, 255, 255), Color.argb(low, 200, 230, 255),
                        Color.argb(low, 255, 255, 255), Color.argb(soft, 255, 240, 255)},
                    new float[]{0f, 0.36f, 0.66f, 1f},
                    Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            int w = b.width();
            int h = b.height();

            if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated() && !capturingBackdrop
                && backdropShader != null && backdropW > 0 && backdropH > 0 && !backdropShaderUnavailable) {
                try {
                    if (backdropRuntimeShader == null) {
                        backdropRuntimeShader = new RuntimeShader(AGSL_CLEAR_BACKDROP);
                    }
                    float capW = Math.max(1f, w + 2f * backdropPadPx);
                    float capH = Math.max(1f, h + 2f * backdropPadPx);
                    float mapSx = backdropW / capW;
                    float mapSy = backdropH / capH;
                    backdropRuntimeShader.setInputShader("uBackdrop", backdropShader);
                    backdropRuntimeShader.setFloatUniform("uSize", w, h);
                    backdropRuntimeShader.setFloatUniform("uBackdropSize", backdropW, backdropH);
                    backdropRuntimeShader.setFloatUniform("uBackdropMap", mapSx, mapSy, backdropPadPx * mapSx, backdropPadPx * mapSy);
                    backdropRuntimeShader.setFloatUniform("uRadii", tl, tr, br, bl);
                    backdropRuntimeShader.setFloatUniform("uDensity", density);
                    backdropRuntimeShader.setFloatUniform("uFace0", clearFaceMatrix[0], clearFaceMatrix[1], clearFaceMatrix[2], clearFaceMatrix[3]);
                    backdropRuntimeShader.setFloatUniform("uFace1", clearFaceMatrix[4], clearFaceMatrix[5], clearFaceMatrix[6], clearFaceMatrix[7]);
                    backdropRuntimeShader.setFloatUniform("uFace2", clearFaceMatrix[8], clearFaceMatrix[9], clearFaceMatrix[10], clearFaceMatrix[11]);
                    backdropRuntimeShader.setFloatUniform("uFill",
                        Color.red(fillColor) / 255f, Color.green(fillColor) / 255f,
                        Color.blue(fillColor) / 255f, Color.alpha(fillColor) / 255f);
                    backdropRuntimeShader.setFloatUniform("uDark", dark ? 1f : 0f);
                    float tx = touchX >= 0f ? touchX : w * 0.5f;
                    float ty = touchY >= 0f ? touchY : h * 0.5f;
                    float gr = glowRadiusPx > 0f ? glowRadiusPx : Math.max(80f * density, Math.min(w, h) * 0.75f);
                    backdropRuntimeShader.setFloatUniform("uGlow", tx, ty, glowAmount, glowFill);
                    backdropRuntimeShader.setFloatUniform("uGlowRadius", gr);
                    backdropPaint.setShader(backdropRuntimeShader);

                    canvas.save();
                    canvas.translate(b.left, b.top);
                    canvas.drawRect(0, 0, w, h, backdropPaint);
                    canvas.restore();
                    return;
                } catch (RuntimeException error) {
                    backdropShaderUnavailable = true;
                    if (BuildConfig.DEBUG) {
                        android.util.Log.w("MyScoreGlass", "Using flat glass shader for floating base", error);
                    }
                }
            }

            if (shaderAvailable && Build.VERSION.SDK_INT >= 33 && runtimeShader != null && canvas.isHardwareAccelerated()) {
                runtimeShader.setFloatUniform("uSize", w, h);
                runtimeShader.setFloatUniform("uRadii", tl, tr, br, bl);
                runtimeShader.setFloatUniform("uDensity", density);
                runtimeShader.setFloatUniform("uFill",
                    Color.red(fillColor) / 255f, Color.green(fillColor) / 255f,
                    Color.blue(fillColor) / 255f, Color.alpha(fillColor) / 255f);
                runtimeShader.setFloatUniform("uTint",
                    Color.red(tintColor) / 255f, Color.green(tintColor) / 255f,
                    Color.blue(tintColor) / 255f, Color.alpha(tintColor) / 255f);
                runtimeShader.setFloatUniform("uEdge",
                    Color.red(edgeColor) / 255f, Color.green(edgeColor) / 255f,
                    Color.blue(edgeColor) / 255f, Color.alpha(edgeColor) / 255f);
                runtimeShader.setFloatUniform("uRimShine", rimShine);
                float mode = rimStyle == RimStyle.DIAGONAL ? 0f
                    : rimStyle == RimStyle.ALONG ? 1f
                    : rimStyle == RimStyle.BOTTOM_EDGE ? 2f : 3f;
                runtimeShader.setFloatUniform("uRimMode", mode);
                runtimeShader.setFloatUniform("uDark", dark ? 1f : 0f);
                float tx = touchX >= 0f ? touchX : w * 0.5f;
                float ty = touchY >= 0f ? touchY : h * 0.5f;
                float gr = glowRadiusPx > 0f ? glowRadiusPx : Math.max(80f * density, Math.min(w, h) * 0.75f);
                runtimeShader.setFloatUniform("uGlow", tx, ty, glowAmount, glowFill);
                runtimeShader.setFloatUniform("uGlowRadius", gr);

                canvas.save();
                canvas.translate(b.left, b.top);
                canvas.drawRect(0, 0, w, h, shaderPaint);
                canvas.restore();
                return;
            }

            // High-craft Canvas vector fallback for API 28-32
            if (w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                rebuildFallbackShaders(w, h);
            }
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawPath(clipPath, fillPaint);
            canvas.drawRect(rect, sheenPaint);
            if (glowAmount > 0.01f || glowFill > 0.01f) {
                float tx = touchX >= 0f ? b.left + touchX : b.exactCenterX();
                float ty = touchY >= 0f ? b.top + touchY : b.exactCenterY();
                float radius = glowRadiusPx > 0f ? glowRadiusPx : Math.max(120f * density, Math.max(w, h) * 0.7f);
                int a = Math.round(Math.max(glowAmount, glowFill) * (dark ? 56 : 84));
                touchPaint.setShader(new RadialGradient(
                    tx, ty, radius,
                    new int[]{Color.argb(a, 255, 255, 255), Color.argb(a / 3, 255, 255, 255), 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                canvas.drawRect(rect, touchPaint);
            }
            if (rimStyle == RimStyle.BOTTOM_EDGE) {
                float y = rect.bottom - Math.max(1f, 0.75f * density);
                canvas.drawLine(rect.left, y, rect.right, y, edgePaint);
            } else {
                canvas.drawPath(strokePath, edgePaint);
                if (rimStyle != RimStyle.SUBTLE && rimShine > 0.01f) {
                    canvas.drawPath(strokePath, rimPaint);
                }
            }
            canvas.restore();
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float maxR = Math.min(b.width(), b.height()) * 0.5f;
            if (tl == tr && tr == br && br == bl) {
                outline.setRoundRect(b, Math.min(tl, maxR));
            } else if (Build.VERSION.SDK_INT >= 30) {
                outline.setPath(clipPath);
            } else {
                outline.setRoundRect(b, Math.min(Math.max(tl, tr), maxR));
            }
            outline.setAlpha(Math.min(1f, Color.alpha(fillColor) / 255f));
        }

        @Override public void setAlpha(int alpha) { fillPaint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter colorFilter) { fillPaint.setColorFilter(colorFilter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Extract the underlying GlassDrawable from a View's background (even when wrapped in RippleDrawable). */
    static GlassDrawable findGlass(View view) {
        Drawable bg = view == null ? null : view.getBackground();
        if (bg instanceof GlassDrawable) return (GlassDrawable) bg;
        if (bg instanceof RippleDrawable) {
            RippleDrawable ripple = (RippleDrawable) bg;
            int count = ripple.getNumberOfLayers();
            for (int i = 0; i < count; i++) {
                Drawable layer = ripple.getDrawable(i);
                if (layer instanceof GlassDrawable) return (GlassDrawable) layer;
            }
        }
        return null;
    }

    /**
     * Attaches iOS 26 / glisse spring press physics and touch-following specular bloom to an interactive view.
     * Never consumes touch events, so OnClickListener and scrolling containers continue to work identically.
     */
    @SuppressLint("ClickableViewAccessibility")
    static void attachPress(View view, boolean liftScale) {
        if (view == null) return;
        Object existing = view.getTag(R.id.brand_s_press_tag);
        if (existing instanceof PressController) {
            ((PressController) existing).liftScale = liftScale;
            return;
        }
        PressController controller = new PressController(view, liftScale);
        view.setTag(R.id.brand_s_press_tag, controller);
        view.setOnTouchListener(controller);
        view.addOnAttachStateChangeListener(controller);
    }

    /** Jelly spring press bounce (ζ = 0.42 on release) with finger glow mapped onto visualPill, zero ripple shadow. */
    @SuppressLint("ClickableViewAccessibility")
    static void attachJellyPress(View hitTarget, View visualPill) {
        if (hitTarget == null || visualPill == null) return;
        if (hitTarget instanceof ViewGroup vg) {
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
        }
        Object existing = hitTarget.getTag(R.id.brand_s_press_tag);
        if (existing instanceof JellyPressController jpc && jpc.visual == visualPill) return;
        JellyPressController controller = new JellyPressController(hitTarget, visualPill);
        hitTarget.setTag(R.id.brand_s_press_tag, controller);
        hitTarget.setOnTouchListener(controller);
        hitTarget.addOnAttachStateChangeListener(controller);
    }

    private static final class JellyPressController implements View.OnTouchListener, View.OnAttachStateChangeListener, Choreographer.FrameCallback {
        private final View hit;
        final View visual;
        private final HqSpring scaleX = new HqSpring(1f, 0.34f, 0.42f);
        private final HqSpring scaleY = new HqSpring(1f, 0.34f, 0.42f);
        private final HqSpring glow = new HqSpring(0f, 0.14f, 1f);
        private float glowX = -1f, glowY = -1f;
        private boolean scheduled;
        private long lastFrameNanos;

        JellyPressController(View hit, View visual) {
            this.hit = hit;
            this.visual = visual;
        }

        private void mapTouch(float x, float y) {
            glowX = x - visual.getLeft();
            glowY = y - visual.getTop();
        }

        @Override
        @SuppressLint("ClickableViewAccessibility")
        public boolean onTouch(View v, MotionEvent event) {
            if (!v.isEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mapTouch(event.getX(), event.getY());
                scaleX.to(1.10f, 0.22f, 0.55f);
                scaleY.to(1.07f, 0.22f, 0.55f);
                glow.to(1f, 0.12f, 1f);
                startFrames();
            } else if (action == MotionEvent.ACTION_MOVE) {
                mapTouch(event.getX(), event.getY());
                GlassDrawable gd = findGlass(visual);
                if (gd != null) {
                    float r = Math.max(visual.getWidth(), visual.getHeight()) * 0.7f;
                    gd.setFingerGlow(glowX, glowY, glow.value, glow.value * 0.45f, r);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                scaleX.to(1f, 0.34f, 0.42f);
                scaleY.to(1f, 0.34f, 0.42f);
                glow.to(0f, 0.35f, 1f);
                startFrames();
            }
            return false;
        }

        private void startFrames() {
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                scaleX.jump(1f);
                scaleY.jump(1f);
                glow.jump(0f);
                visual.setScaleX(1f);
                visual.setScaleY(1f);
                GlassDrawable gd = findGlass(visual);
                if (gd != null) gd.setFingerGlow(glowX, glowY, 0f, 0f, 1f);
                return;
            }
            if (!scheduled && hit.isAttachedToWindow()) {
                scheduled = true;
                lastFrameNanos = System.nanoTime();
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            scheduled = false;
            if (!hit.isAttachedToWindow()) return;
            float dt = Math.min(0.05f, Math.max(0.001f, (frameTimeNanos - lastFrameNanos) / 1_000_000_000f));
            lastFrameNanos = frameTimeNanos;
            boolean mx = scaleX.step(dt, 1e-4f);
            boolean my = scaleY.step(dt, 1e-4f);
            boolean mg = glow.step(dt, 0.004f);
            visual.setScaleX(scaleX.value);
            visual.setScaleY(scaleY.value);
            GlassDrawable gd = findGlass(visual);
            if (gd != null) {
                float r = Math.max(visual.getWidth(), visual.getHeight()) * 0.7f;
                gd.setFingerGlow(glowX, glowY, glow.value, glow.value * 0.45f, r);
            }
            if (mx || my || mg) {
                scheduled = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override public void onViewAttachedToWindow(View v) {}

        @Override
        public void onViewDetachedFromWindow(View v) {
            if (scheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                scheduled = false;
            }
            scaleX.jump(1f);
            scaleY.jump(1f);
            glow.jump(0f);
            visual.setScaleX(1f);
            visual.setScaleY(1f);
            GlassDrawable gd = findGlass(visual);
            if (gd != null) gd.setFingerGlow(glowX, glowY, 0f, 0f, 1f);
        }
    }

    private static final class PressController implements View.OnTouchListener, View.OnAttachStateChangeListener, Choreographer.FrameCallback {
        private final View view;
        boolean liftScale;
        private final SpringMath.State scale = new SpringMath.State(1f);
        private final SpringMath.State glow = new SpringMath.State(0f);
        private float stiffness = SpringMath.RELEASE_STIFFNESS;
        private float damping = SpringMath.RELEASE_DAMPING;
        private float touchX = -1f, touchY = -1f;
        private boolean scheduled;
        private long lastFrameNanos;

        PressController(View view, boolean liftScale) {
            this.view = view;
            this.liftScale = liftScale;
        }

        @Override
        @SuppressLint("ClickableViewAccessibility")
        public boolean onTouch(View v, MotionEvent event) {
            if (!v.isEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchX = event.getX();
                touchY = event.getY();
                stiffness = SpringMath.PRESS_STIFFNESS;
                damping = SpringMath.PRESS_DAMPING;
                if (liftScale) {
                    float growPx = 7f * v.getResources().getDisplayMetrics().density;
                    scale.target = SpringMath.pressScale(v.getWidth(), v.getHeight(), growPx);
                } else {
                    scale.target = 0.985f;
                }
                glow.target = 1f;
                startFrames();
            } else if (action == MotionEvent.ACTION_MOVE) {
                touchX = event.getX();
                touchY = event.getY();
                GlassDrawable gd = findGlass(v);
                if (gd != null) gd.setTouchLight(touchX, touchY, glow.value);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                stiffness = SpringMath.RELEASE_STIFFNESS;
                damping = SpringMath.RELEASE_DAMPING;
                scale.target = 1f;
                glow.target = 0f;
                startFrames();
            }
            return false;
        }

        private void startFrames() {
            if (!scheduled && view.isAttachedToWindow()) {
                scheduled = true;
                lastFrameNanos = System.nanoTime();
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            scheduled = false;
            if (!view.isAttachedToWindow()) return;
            float dt = Math.min(0.05f, Math.max(0.001f, (frameTimeNanos - lastFrameNanos) / 1_000_000_000f));
            lastFrameNanos = frameTimeNanos;

            SpringMath.advance(scale, dt, stiffness, damping);
            SpringMath.advance(glow, dt, 420f, 34f);

            view.setScaleX(scale.value);
            view.setScaleY(scale.value);
            GlassDrawable gd = findGlass(view);
            if (gd != null) {
                gd.setTouchLight(touchX, touchY, glow.value);
            }
            if (!scale.settled() || !glow.settled()) {
                scheduled = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override public void onViewAttachedToWindow(View v) {}

        @Override
        public void onViewDetachedFromWindow(View v) {
            if (scheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                scheduled = false;
            }
            scale.value = 1f;
            scale.target = 1f;
            scale.velocity = 0f;
            glow.value = 0f;
            glow.target = 0f;
            glow.velocity = 0f;
            v.setScaleX(1f);
            v.setScaleY(1f);
        }
    }

    /**
     * Pure draggable-lens geometry & spring parameters ported from 0kzh/glisse (src/internal/segments.tsx).
     * Decoupled from Android Views so JVM unit tests can verify nearest-item snap, edge rubber-banding,
     * and variable-width lens interpolation deterministically.
     */
    static final class LensMath {
        static final float SETTLE_PIXELS = 0.05f;
        // Exact spring parameters from glisse src/internal/segments.tsx (REST & DRAG)
        static final float REST_SLIDE_K = 1024.0f;
        static final float REST_SLIDE_C = 58.9f;
        static final float REST_LIFT_K = 676.0f;
        static final float REST_LIFT_C = 47.8f;

        static final float DRAG_SLIDE_K = 2500.0f;
        static final float DRAG_SLIDE_C = 94.0f;
        static final float DRAG_LIFT_K = 576.0f;
        static final float DRAG_LIFT_C = 44.2f;

        static final float WIDTH_K = 900.0f;
        static final float WIDTH_C = 56.0f;

        static final float UNDER_THRESHOLD = 0.5f;

        private LensMath() {}

        /** Finds the item index whose horizontal center is closest to the lens center. */
        static int nearestIndex(float lensCenterX, float[] centers) {
            if (centers == null || centers.length == 0) return -1;
            int best = 0;
            float bestDist = Math.abs(lensCenterX - centers[0]);
            for (int i = 1; i < centers.length; i++) {
                float dist = Math.abs(lensCenterX - centers[i]);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = i;
                }
            }
            return best;
        }

        /** Clamps a dragged lens center between first and last item centers, with optional elastic edge resistance. */
        static float clampCenter(float targetX, float minCenter, float maxCenter, float maxRubberPx) {
            if (maxCenter <= minCenter) return minCenter;
            if (targetX < minCenter) {
                float over = minCenter - targetX;
                return minCenter - (maxRubberPx * over) / (over + Math.max(1f, maxRubberPx * 2.5f));
            }
            if (targetX > maxCenter) {
                float over = targetX - maxCenter;
                return maxCenter + (maxRubberPx * over) / (over + Math.max(1f, maxRubberPx * 2.5f));
            }
            return targetX;
        }

        /** Smoothly interpolates lens width across variable-width items as the lens glides between them. */
        static float interpolateWidth(float lensCenterX, float[] centers, float[] widths) {
            if (centers == null || widths == null || centers.length == 0 || centers.length != widths.length) return 0f;
            if (centers.length == 1 || lensCenterX <= centers[0]) return widths[0];
            int last = centers.length - 1;
            if (lensCenterX >= centers[last]) return widths[last];
            for (int i = 0; i < last; i++) {
                float c0 = centers[i];
                float c1 = centers[i + 1];
                if (lensCenterX >= c0 && lensCenterX <= c1) {
                    float span = Math.max(1e-4f, c1 - c0);
                    float t = (lensCenterX - c0) / span;
                    return widths[i] + (widths[i + 1] - widths[i]) * t;
                }
            }
            return widths[last];
        }
    }

    /**
     * Interactive Apple iOS 26 / Glisse Liquid Glass draggable lens switcher ("顶层透明罩子").
     *
     * Renders a top-layer transparent optical glass droplet over a horizontal strip of items:
     * - Touching or dragging lifts the clear glass hood above the bar edges (clipChildren=false)
     * - Optically refracts and splits underlying icons/text with chromatic RGB dispersion along the curved rim
     * - Follows finger drag freely with glisse spring physics (and auto-scrolls inside HorizontalScrollView)
     * - Dynamically highlights the item underneath and snaps smoothly to the nearest item on release
     */
    static final class LensBar extends LinearLayout implements Choreographer.FrameCallback {
        enum Kind { TAB_BAR, SEGMENTED, PILL_STRIP, DATE_RAIL }

        interface OnSelectListener { void onSelect(int index); }
        interface HoverStyler { void style(int index, View child, boolean highlighted); }

        private static final String HQ_LENS_AGSL = GlassShaders.HQ_LENS_AGSL;

        private final float density;
        private final boolean dark;
        private final Kind kind;
        private final int activeInk;
        private final int inactiveInk;

        private float growXDp;
        private float growYDp;
        private float cornerRadiusDp = 999f;
        private int restingWellColor;
        private boolean tonalSelection;
        private float restingInsetY;

        private OnSelectListener onSelect;
        private HoverStyler hoverStyler;

        private int selectedIndex = -1;
        private int hoverIndex = -1;
        private int pendingDateIndex = -1;
        private boolean initialized = false;
        private boolean scheduled = false;
        private long lastFrameNanos = 0L;

        // At high refresh rates, rounding a float at screen-sized coordinates can stop it
        // advancing before it reaches the tighter tolerance used by normalized springs.
        private final SpringMath.State slideX;
        private final SpringMath.State lensW;
        private final SpringMath.State lift;
        private final FlexState flex = new FlexState();
        private final DriftState drift = new DriftState();
        private float slideK = LensMath.REST_SLIDE_K;
        private float slideC = LensMath.REST_SLIDE_C;
        private float liftK = LensMath.REST_LIFT_K;
        private float liftC = LensMath.REST_LIFT_C;

        private boolean gestureActive = false;
        private boolean dragging = false;
        private float downRawX = 0f;
        private float downLocalX = 0f;
        private float anchorCenterX = 0f;
        private int pressedIndex = -1;
        private float touchLocalX = 0f;
        private float touchLocalY = 0f;
        private float lastRawX = 0f;
        private float lastOverScrollPx = 0f;

        private float[] centers = new float[0];
        private float[] widths = new float[0];

        private final RectF wellRect = new RectF();
        private final RectF lensRect = new RectF();
        private final Path lensPath = new Path();
        private final Paint wellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wellRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fallbackGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fallbackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chromaRedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chromaCyanPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private Bitmap childSnapshot;
        private Canvas snapshotCanvas;
        private BitmapShader snapshotShader;
        private BitmapShader lensBackdropShader;
        private View backdropContent;
        private View backdropViewport;
        private int backdropColor;
        private Bitmap backdropPixels;
        private final Paint backdropPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int[] viewportLocation = new int[2];
        private final int[] contentLocation = new int[2];
        private final int[] lensLocation = new int[2];
        private final int[] scrollerLocation = new int[2];
        private int snapshotBackdropLeft, snapshotBackdropTop;
        private boolean backdropCaptured;
        private boolean backdropVisible;
        private boolean snapshotDirty = true;
        private Object runtimeShader;
        private boolean lensShaderUnavailable;
        private View tooltipAnchor;
        private final Runnable dispatchSettledDate = () -> {
            if (gestureActive || pendingDateIndex < 0 || !isLensSettled()) return;
            int index = pendingDateIndex;
            pendingDateIndex = -1;
            dispatchSelection(index);
        };
        private final Runnable showPressedTooltip = () -> {
            if (gestureActive && !dragging && pressedIndex >= 0 && pressedIndex < getChildCount()) {
                View item = getChildAt(pressedIndex);
                if (item.performLongClick()) tooltipAnchor = item;
            }
        };

        private void dismissPressedTooltip() {
            removeCallbacks(showPressedTooltip);
            if (tooltipAnchor == null) return;
            CharSequence label = tooltipAnchor.getTooltipText();
            tooltipAnchor.setTooltipText(null);
            tooltipAnchor.setTooltipText(label);
            tooltipAnchor = null;
        }

        LensBar(Context context, boolean dark, Kind kind, int activeInk, int inactiveInk) {
            super(context);
            this.density = context.getResources().getDisplayMetrics().density;
            this.dark = dark;
            this.kind = kind;
            this.activeInk = activeInk;
            this.inactiveInk = inactiveInk;
            float settlePixels = kind == Kind.DATE_RAIL ? 0.25f : LensMath.SETTLE_PIXELS;
            slideX = new SpringMath.State(0f, settlePixels);
            lensW = new SpringMath.State(0f, settlePixels);
            lift = kind == Kind.DATE_RAIL ? new SpringMath.State(0f, 0.01f) : new SpringMath.State(0f);

            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);

            switch (kind) {
                case TAB_BAR -> {
                    growXDp = 22f;
                    growYDp = 14f;
                    restingWellColor = dark ? Color.argb(46, 255, 255, 255) : Color.argb(25, 28, 60, 107);
                }
                case DATE_RAIL -> {
                    growXDp = 10f;
                    growYDp = 9f;
                    cornerRadiusDp = 15f;
                    restingWellColor = dark ? Color.argb(214, 0, 145, 255) : Color.argb(226, 0, 136, 255);
                }
                case PILL_STRIP -> {
                    growXDp = 14f;
                    growYDp = 10f;
                    restingWellColor = dark ? Color.argb(214, 0, 145, 255) : Color.argb(226, 0, 136, 255);
                }
                default -> { // SEGMENTED
                    growXDp = 14f;
                    growYDp = 10f;
                    restingWellColor = dark ? Color.argb(56, 255, 255, 255) : Color.argb(242, 255, 255, 255);
                }
            }

            wellRimPaint.setStyle(Paint.Style.STROKE);
            wellRimPaint.setStrokeWidth(Math.max(1f, 1.15f * density));
            fallbackRimPaint.setStyle(Paint.Style.STROKE);
            fallbackRimPaint.setStrokeWidth(Math.max(1f, 1.35f * density));
            chromaRedPaint.setColorFilter(new PorterDuffColorFilter(Color.argb(115, 255, 70, 90), PorterDuff.Mode.SRC_ATOP));
            chromaCyanPaint.setColorFilter(new PorterDuffColorFilter(Color.argb(115, 55, 215, 255), PorterDuff.Mode.SRC_ATOP));
        }

        void setBackdropSource(View content, View viewport, int color) {
            if (backdropViewport != null && backdropViewport != viewport) {
                LiquidGlass.unbindLiveBackdrop(backdropViewport);
            }
            if (backdropContent != content || backdropViewport != viewport || backdropColor != color) {
                backdropCaptured = false;
                backdropVisible = false;
                markSnapshotDirty();
            }
            backdropContent = content;
            backdropViewport = viewport;
            backdropColor = color;
            backdropPaint.setAlpha(88);
            if (viewport != null && content != null) {
                LiquidGlass.bindLiveBackdrop(viewport, content, color, this::isAnimating);
            } else if (viewport != null) {
                LiquidGlass.unbindLiveBackdrop(viewport);
            }
        }

        boolean isAnimating() {
            return gestureActive || scheduled;
        }

        void setOnSelect(OnSelectListener listener) { this.onSelect = listener; }
        void setHoverStyler(HoverStyler styler) { this.hoverStyler = styler; }
        void setCornerRadiusDp(float dp) { this.cornerRadiusDp = dp; invalidate(); }

        void setTonalSelection(int fillColor, float verticalInsetDp) {
            this.restingWellColor = fillColor;
            this.tonalSelection = true;
            this.restingInsetY = verticalInsetDp * density;
            invalidate();
        }

        void setRestingWellColor(int fillColor) {
            this.restingWellColor = fillColor;
            this.tonalSelection = false;
            invalidate();
        }

        void setRestingInsetY(float dp) {
            this.restingInsetY = dp * density;
            invalidate();
        }

        void setSelectedIndex(int index, boolean animate) {
            pendingDateIndex = -1;
            if (index < 0) {
                selectedIndex = -1;
                hoverIndex = -1;
                invalidate();
                return;
            }
            selectedIndex = index;
            if (!gestureActive) {
                setHoverIndex(index, false);
                syncGeometry();
                if (index < centers.length && widths[index] > 1f) {
                    if (!animate || !initialized) {
                        slideX.value = slideX.target = centers[index];
                        slideX.velocity = 0f;
                        lensW.value = lensW.target = widths[index];
                        lensW.velocity = 0f;
                        initialized = true;
                        invalidate();
                    } else {
                        slideK = LensMath.REST_SLIDE_K;
                        slideC = LensMath.REST_SLIDE_C;
                        slideX.target = centers[index];
                        lensW.target = widths[index];
                        startFrames();
                    }
                }
            }
        }

        void resetSelection() {
            selectedIndex = -1;
            hoverIndex = -1;
            pendingDateIndex = -1;
            initialized = false;
            snapshotDirty = true;
            invalidate();
        }

        void markSnapshotDirty() {
            snapshotDirty = true;
            invalidate();
        }

        boolean isSettlingDateSelection() {
            return pendingDateIndex >= 0;
        }

        @Override
        public void addView(View child, int index, ViewGroup.LayoutParams params) {
            super.addView(child, index, params);
            if (kind == Kind.SEGMENTED) {
                child.setBackground(null);
                child.setElevation(0f);
            }
            snapshotDirty = true;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (kind == Kind.TAB_BAR) return;
            ViewParent p = getParent();
            for (int depth = 0; depth < 2 && p instanceof ViewGroup vg; depth++) {
                vg.setClipChildren(false);
                vg.setClipToPadding(false);
                if (depth == 0 && vg instanceof android.widget.HorizontalScrollView) {
                    int minV = Math.round(6f * density);
                    if (vg.getPaddingTop() < minV || vg.getPaddingBottom() < minV) {
                        vg.setPadding(
                            vg.getPaddingLeft(),
                            Math.max(minV, vg.getPaddingTop()),
                            vg.getPaddingRight(),
                            Math.max(minV, vg.getPaddingBottom()));
                    }
                }
                p = vg.getParent();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            dismissPressedTooltip();
            removeCallbacks(dispatchSettledDate);
            pendingDateIndex = -1;
            if (scheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                scheduled = false;
            }
            gestureActive = dragging = false;
            if (selectedIndex >= 0 && selectedIndex < centers.length) {
                slideX.value = slideX.target = centers[selectedIndex];
                lensW.value = lensW.target = widths[selectedIndex];
                setHoverIndex(selectedIndex, false);
            }
            slideX.velocity = lensW.velocity = 0f;
            lift.value = lift.target = lift.velocity = 0f;
            flex.reset();
            drift.reset();
            applyFlexTransform();
            updateBackgroundGlow();
            releaseSnapshot();
            backdropPixels = null;
            lensBackdropShader = null;
            backdropCaptured = false;
            backdropVisible = false;
            super.onDetachedFromWindow();
        }

        private void releaseSnapshot() {
            if (childSnapshot != null) {
                childSnapshot.recycle();
                childSnapshot = null;
            }
            snapshotCanvas = null;
            snapshotShader = null;
            snapshotDirty = true;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w != oldw || h != oldh) {
                releaseSnapshot();
                backdropCaptured = false;
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            syncGeometry();
            if (selectedIndex < 0) {
                // Auto-detect initial selected child for callers using ui.segmentedTrack() + ui.tab()
                for (int i = 0; i < getChildCount(); i++) {
                    if (getChildAt(i).isSelected()) {
                        selectedIndex = i;
                        break;
                    }
                }
            }
            if (selectedIndex >= 0 && selectedIndex < centers.length && !gestureActive) {
                if (!initialized) {
                    slideX.value = slideX.target = centers[selectedIndex];
                    slideX.velocity = 0f;
                    lensW.value = lensW.target = widths[selectedIndex];
                    lensW.velocity = 0f;
                    initialized = true;
                    hoverIndex = selectedIndex;
                } else {
                    if (slideX.settled() && lensW.settled()) {
                        slideX.value = centers[selectedIndex];
                        lensW.value = widths[selectedIndex];
                    }
                    slideX.target = centers[selectedIndex];
                    lensW.target = widths[selectedIndex];
                }
            }
            snapshotDirty = true;
        }

        private void syncGeometry() {
            int count = getChildCount();
            if (centers.length != count) {
                centers = new float[count];
                widths = new float[count];
            }
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                centers[i] = (child.getLeft() + child.getRight()) * 0.5f;
                widths[i] = Math.max(1f, child.getWidth());
            }
        }

        private int indexAt(float x) {
            syncGeometry();
            int count = getChildCount();
            if (count == 0) return -1;
            for (int i = 0; i < count; i++) {
                View c = getChildAt(i);
                if (x >= c.getLeft() && x <= c.getRight()) return i;
            }
            return LensMath.nearestIndex(x, centers);
        }

        private void setHoverIndex(int next, boolean haptic) {
            if (next == hoverIndex || next < 0 || next >= getChildCount()) return;
            int prev = hoverIndex;
            hoverIndex = next;
            if (haptic) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            if (hoverStyler != null) {
                if (prev >= 0 && prev < getChildCount()) hoverStyler.style(prev, getChildAt(prev), false);
                hoverStyler.style(next, getChildAt(next), true);
            } else {
                // Default styler for ui.segmentedTrack() + ui.tab()
                for (int i = 0; i < getChildCount(); i++) {
                    View c = getChildAt(i);
                    if (c instanceof TextView tv) {
                        boolean on = i == next;
                        tv.setTextColor(on ? activeInk : inactiveInk);
                        tv.setTypeface(tv.getTypeface(), on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                    }
                }
            }
            snapshotDirty = true;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            // Intercept touches so dragging freely anywhere across the bar moves the top-layer glass lens.
            // TalkBack / programmatic child.performClick() still work directly on child views.
            return getChildCount() > 0;
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getChildCount() == 0) return false;
            syncGeometry();
            if (centers.length == 0) return false;

            int action = ev.getActionMasked();
            float localX = ev.getX();
            float localY = ev.getY();
            float rawX = ev.getRawX();

            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    dismissPressedTooltip();
                    gestureActive = true;
                    backdropCaptured = false;
                    dragging = false;
                    downRawX = rawX;
                    lastRawX = rawX;
                    lastOverScrollPx = 0f;
                    downLocalX = localX;
                    touchLocalX = localX;
                    touchLocalY = localY;
                    pressedIndex = indexAt(localX);
                    if (pressedIndex < 0) pressedIndex = Math.max(0, selectedIndex);

                    anchorCenterX = centers[pressedIndex];
                    if (getChildAt(pressedIndex).getTooltipText() != null) {
                        postDelayed(showPressedTooltip, android.view.ViewConfiguration.getLongPressTimeout());
                    }
                    // Prevent ScrollView / HorizontalScrollView from stealing the glass hood drag
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);

                    slideK = LensMath.DRAG_SLIDE_K;
                    slideC = LensMath.DRAG_SLIDE_C;
                    liftK = LensMath.DRAG_LIFT_K;
                    liftC = LensMath.DRAG_LIFT_C;

                    if (!initialized) {
                        slideX.value = anchorCenterX;
                        lensW.value = widths[pressedIndex];
                        initialized = true;
                    }
                    slideX.target = anchorCenterX;
                    lensW.target = widths[pressedIndex];
                    // Date taps move the resting selection. Refraction is reserved for dragging.
                    lift.target = kind == Kind.DATE_RAIL ? 0f : 1f;
                    setHoverIndex(pressedIndex, false);
                    View target = flexTarget();
                    float tx = localX + target.getScrollX() - (target == this ? 0f : getLeft());
                    float ty = localY + target.getScrollY() - (target == this ? 0f : getTop());
                    if (target != this) {
                        getLocationInWindow(lensLocation);
                        target.getLocationInWindow(viewportLocation);
                        tx = localX + (lensLocation[0] - viewportLocation[0]);
                        ty = localY + (lensLocation[1] - viewportLocation[1]);
                    }
                    flex.press(tx, ty, target.getWidth(), target.getHeight(), density);
                    updateBackgroundGlow();
                    startFrames();
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (!gestureActive) return false;
                    float dxRaw = rawX - downRawX;
                    if (!dragging && Math.abs(dxRaw) > 6f * density) {
                        dragging = true;
                        lift.target = 1f;
                        dismissPressedTooltip();
                    }
                    touchLocalX = localX;
                    touchLocalY = localY;
                    if (dragging) {
                        updateDraggedLens();
                    } else if (centers.length > 0 && Math.abs(dxRaw) > 4f * density) {
                        if ((pressedIndex == 0 && dxRaw < 0f) || (pressedIndex == centers.length - 1 && dxRaw > 0f)) {
                            lastOverScrollPx = dxRaw;
                        } else {
                            lastOverScrollPx = 0f;
                        }
                    }
                    lastRawX = rawX;
                    View target = flexTarget();
                    float tx = localX;
                    float ty = localY;
                    if (target != this) {
                        getLocationInWindow(lensLocation);
                        target.getLocationInWindow(viewportLocation);
                        tx = localX + (lensLocation[0] - viewportLocation[0]);
                        ty = localY + (lensLocation[1] - viewportLocation[1]);
                    }
                    flex.move(tx, ty, lastOverScrollPx / density);
                    updateBackgroundGlow();
                    startFrames();
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!gestureActive) return false;
                    removeCallbacks(showPressedTooltip);
                    boolean up = action == MotionEvent.ACTION_UP;
                    boolean wasDragging = dragging;
                    gestureActive = false;
                    dragging = false;
                    lastOverScrollPx = 0f;

                    float finalCenter = wasDragging
                        ? LensMath.clampCenter(anchorCenterX + (localX - downLocalX), centers[0], centers[centers.length - 1], 0f)
                        : (pressedIndex >= 0 && pressedIndex < centers.length ? centers[pressedIndex] : slideX.value);
                    int targetIdx = wasDragging ? LensMath.nearestIndex(finalCenter, centers) : pressedIndex;
                    if (targetIdx < 0 || targetIdx >= centers.length) targetIdx = Math.max(0, selectedIndex);

                    boolean nearVertically = localY >= -28f * density && localY <= getHeight() + 28f * density;
                    boolean commit = up && (wasDragging || nearVertically);
                    int snapIdx = commit ? targetIdx : Math.max(0, selectedIndex);

                    slideK = LensMath.REST_SLIDE_K;
                    slideC = LensMath.REST_SLIDE_C;
                    liftK = LensMath.REST_LIFT_K;
                    liftC = LensMath.REST_LIFT_C;
                    slideX.target = centers[snapIdx];
                    lensW.target = widths[snapIdx];
                    lift.target = 0f;
                    setHoverIndex(snapIdx, false);
                    flex.release();
                    updateBackgroundGlow();
                    startFrames();

                    if (commit) {
                        selectedIndex = snapIdx;
                        performClick();
                        if (kind == Kind.DATE_RAIL && wasDragging && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                            // Let the settling frame draw before selection rebinds the score list.
                            pendingDateIndex = snapIdx;
                        } else {
                            pendingDateIndex = -1;
                            dispatchSelection(snapIdx);
                        }
                    }
                    return true;
                }
            }
            return super.onTouchEvent(ev);
        }

        private void dispatchSelection(int index) {
            if (onSelect != null) onSelect.onSelect(index);
            else getChildAt(index).performClick();
        }

        private void updateDraggedLens() {
            float rawCenter = anchorCenterX + touchLocalX - downLocalX;
            float minC = centers[0];
            float maxC = centers[centers.length - 1];
            float rawOver = rawCenter < minC ? rawCenter - minC : (rawCenter > maxC ? rawCenter - maxC : 0f);
            if (getParent() instanceof HorizontalScrollView scroller) {
                int viewportW = scroller.getWidth() - scroller.getPaddingLeft() - scroller.getPaddingRight();
                int maxScroll = Math.max(0, getWidth() - viewportW);
                boolean atEnd = (rawOver < 0f && scroller.getScrollX() <= 0)
                    || (rawOver > 0f && scroller.getScrollX() >= maxScroll);
                lastOverScrollPx = atEnd ? rawOver : 0f;
            } else {
                lastOverScrollPx = rawOver;
            }
            float center = LensMath.clampCenter(rawCenter, minC, maxC, 10f * density);
            slideX.target = center;
            lensW.target = LensMath.interpolateWidth(center, centers, widths);
            setHoverIndex(LensMath.nearestIndex(center, centers), true);
        }

        private boolean autoScrollParentIfNeeded(float dt) {
            if (!(getParent() instanceof HorizontalScrollView scroller)) return false;
            scroller.getLocationOnScreen(scrollerLocation);
            float x = lastRawX - scrollerLocation[0];
            float edge = 32f * density;
            int step = Math.max(1, Math.round(dt * 420f * density));
            int previous = scroller.getScrollX();
            if (x < edge) {
                scroller.scrollBy(-step, 0);
            } else if (x > scroller.getWidth() - edge) {
                scroller.scrollBy(step, 0);
            }
            int delta = scroller.getScrollX() - previous;
            if (delta == 0) return false;
            touchLocalX += delta;
            updateDraggedLens();
            return true;
        }

        private View flexTarget() {
            return backdropViewport != null ? backdropViewport : this;
        }

        private void applyFlexTransform() {
            View target = flexTarget();
            target.setScaleX(flex.scaleX.value);
            target.setScaleY(flex.scaleY.value);
            target.setTranslationX(flex.tx.value);
            target.setTranslationY(flex.ty.value);
        }

        private void updateBackgroundGlow() {
            View target = flexTarget();
            GlassDrawable gd = findGlass(target);
            if (gd != null) {
                gd.setFingerGlow(flex.glowXpx(), flex.glowYpx(), flex.glowAmount(), flex.glowFill(), flex.glowRadiusPx());
            }
        }

        private void startFrames() {
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                slideX.value = slideX.target;
                slideX.velocity = 0f;
                lensW.value = lensW.target;
                lensW.velocity = 0f;
                lift.value = lift.target = lift.velocity = 0f;
                flex.reset();
                drift.reset();
                applyFlexTransform();
                updateBackgroundGlow();
                invalidate();
                if (!gestureActive && pendingDateIndex >= 0) post(dispatchSettledDate);
                return;
            }
            if (!scheduled && isAttachedToWindow()) {
                scheduled = true;
                lastFrameNanos = System.nanoTime();
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            scheduled = false;
            if (!isAttachedToWindow()) return;
            float dt = Math.min(0.05f, Math.max(0.001f, (frameTimeNanos - lastFrameNanos) / 1_000_000_000f));
            lastFrameNanos = frameTimeNanos;

            SpringMath.advance(slideX, dt, slideK, slideC);
            SpringMath.advance(lensW, dt, LensMath.WIDTH_K, LensMath.WIDTH_C);
            SpringMath.advance(lift, dt, liftK, liftC);
            boolean flexing = flex.step(dt);
            float h = Math.max(1f, getHeight() - getPaddingTop() - getPaddingBottom());
            float cy = getPaddingTop() + h * 0.5f;
            drift.follow(slideX.value / density, cy / density, lensW.value / density, h / density, gestureActive, dt);
            boolean drifting = drift.step(dt);
            applyFlexTransform();
            updateBackgroundGlow();

            // Auto-scroll smoothly while holding finger near HorizontalScrollView edge
            boolean autoScrolling = gestureActive && dragging && autoScrollParentIfNeeded(dt);

            invalidate();
            if (!isLensSettled() || flexing || drifting || autoScrolling) {
                scheduled = true;
                Choreographer.getInstance().postFrameCallback(this);
            } else if (!gestureActive && pendingDateIndex >= 0) {
                post(dispatchSettledDate);
            }
        }

        private boolean isLensSettled() {
            return slideX.settled() && lensW.settled() && lift.settled();
        }

        private void computeLensRect(RectF out, float liftVal) {
            float h = Math.max(1f, getHeight() - getPaddingTop() - getPaddingBottom());
            float cy = getPaddingTop() + h * 0.5f;
            float dSx = HqSpring.clamp(1f + (drift.scaleX.value - 1f) * liftVal, 0.85f, 1.15f);
            float dSy = HqSpring.clamp(1f + (drift.scaleY.value - 1f) * liftVal, 0.85f, 1.15f);
            float w = (Math.max(24f * density, lensW.value) + growXDp * density * liftVal) * dSx;
            float lh = (h + growYDp * density * liftVal) * dSy;
            float cx = slideX.value + drift.dx.value * density * liftVal;
            float shiftY = cy + drift.dy.value * density * liftVal;
            out.set(cx - w * 0.5f, shiftY - lh * 0.5f, cx + w * 0.5f, shiftY + lh * 0.5f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!initialized || selectedIndex < 0 || getChildCount() == 0) return;

            float liftVal = Math.max(0f, Math.min(1f, lift.value));
            // Resting selection well behind items (fades smoothly into top-layer clear lens as lift -> UNDER_THRESHOLD)
            float restAlpha = Math.max(0f, Math.min(1f, 1f - liftVal / LensMath.UNDER_THRESHOLD));
            if (restAlpha > 0.01f) {
                computeLensRect(wellRect, liftVal * 0.25f);
                wellRect.inset(0, restingInsetY);
                float r = Math.min(cornerRadiusDp * density, Math.min(wellRect.width(), wellRect.height()) * 0.5f);
                wellPaint.setColor(restingWellColor);
                wellPaint.setAlpha(Math.round(Color.alpha(restingWellColor) * restAlpha));
                canvas.drawRoundRect(wellRect, r, r, wellPaint);
                if (tonalSelection) return;

                int rimBase = dark ? Color.argb(92, 255, 255, 255) : Color.argb(170, 255, 255, 255);
                wellRimPaint.setShader(new LinearGradient(
                    wellRect.left, wellRect.top, wellRect.left, wellRect.bottom,
                    new int[]{
                        Color.argb(Math.round(Color.alpha(rimBase) * restAlpha), 255, 255, 255),
                        Color.argb(Math.round(Color.alpha(rimBase) * 0.42f * restAlpha), 255, 255, 255),
                        Color.argb(Math.round(Color.alpha(rimBase) * 0.72f * restAlpha), 255, 255, 255)
                    },
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
                float strokeInset = wellRimPaint.getStrokeWidth() * 0.5f;
                wellRect.inset(strokeInset, strokeInset);
                float rimR = Math.max(0f, r - strokeInset);
                canvas.drawRoundRect(wellRect, rimR, rimR, wellRimPaint);
            }
        }

        private void captureBackdrop() {
            // Capture only the strip covered by the dock. Keep it fixed in window coordinates as the tabs scroll.
            if (capturingBackdrop) return;
            backdropCaptured = true;
            backdropVisible = false;
            if (backdropContent == null || !backdropContent.isAttachedToWindow()) return;
            int width = backdropViewport.getWidth();
            int height = backdropViewport.getHeight();
            if (width == 0 || height == 0) return;
            if (backdropPixels == null || backdropPixels.getWidth() != width || backdropPixels.getHeight() != height) {
                backdropPixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                lensBackdropShader = new BitmapShader(backdropPixels, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            backdropPixels.eraseColor(backdropColor);
            backdropViewport.getLocationInWindow(viewportLocation);
            backdropContent.getLocationInWindow(contentLocation);
            Canvas capture = new Canvas(backdropPixels);
            capture.translate(contentLocation[0] - viewportLocation[0], contentLocation[1] - viewportLocation[1]);
            capture.clipRect(0, 0, backdropContent.getWidth(), backdropContent.getHeight());
            capture.translate(-backdropContent.getScrollX(), -backdropContent.getScrollY());
            capturingBackdrop = true;
            try {
                backdropContent.draw(capture);
                backdropVisible = true;
                lensBackdropShader = new BitmapShader(backdropPixels, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            } catch (RuntimeException ignored) {
                // Some drawable types cannot be drawn into a software bitmap. Keep the icon lens in that case.
            } finally {
                capturingBackdrop = false;
            }
        }

        private void ensureChildSnapshot() {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (childSnapshot == null || childSnapshot.getWidth() != w || childSnapshot.getHeight() != h) {
                releaseSnapshot();
                childSnapshot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                snapshotCanvas = new Canvas(childSnapshot);
                snapshotShader = new BitmapShader(childSnapshot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                snapshotDirty = true;
            }
            if (!backdropCaptured && backdropViewport != null) {
                captureBackdrop();
            }
            if (backdropVisible) {
                getLocationInWindow(lensLocation);
                snapshotBackdropLeft = viewportLocation[0] - lensLocation[0];
                snapshotBackdropTop = viewportLocation[1] - lensLocation[1];
            }
            if (snapshotDirty) {
                snapshotDirty = false;
                childSnapshot.eraseColor(Color.TRANSPARENT);
                super.dispatchDraw(snapshotCanvas);
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (!initialized || selectedIndex < 0 || getChildCount() == 0) {
                super.dispatchDraw(canvas);
                return;
            }

            float liftVal = Math.max(0f, Math.min(1f, lift.value));
            if (liftVal <= 0.015f) {
                // At rest: draw children normally, no offscreen bitmap work needed
                super.dispatchDraw(canvas);
                return;
            }

            // Lifted clear Liquid Glass lens ("顶层透明罩子"):
            ensureChildSnapshot();

            computeLensRect(lensRect, liftVal);
            float r = Math.min(cornerRadiusDp * density, Math.min(lensRect.width(), lensRect.height()) * 0.5f);
            lensPath.reset();
            lensPath.addRoundRect(lensRect, r, r, Path.Direction.CW);

            // Draw children OUTSIDE the lens capsule so there is zero double-vision under the refracted glass
            canvas.save();
            canvas.clipOutPath(lensPath);
            super.dispatchDraw(canvas);
            canvas.restore();

            // Soft floating drop shadow underneath the lifted glass droplet
            shadowPaint.setColor(Color.argb(Math.round((dark ? 30 : 20) * liftVal), 0, 0, 0));
            shadowPaint.setShadowLayer(
                11f * density * liftVal,
                0f,
                6f * density * liftVal,
                Color.argb(Math.round((dark ? 88 : 58) * liftVal), 0, 0, 0));
            canvas.drawRoundRect(lensRect, r, r, shadowPaint);

            if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated() && snapshotShader != null
                && !lensShaderUnavailable) {
                drawAgslLens(canvas, lensRect, r, liftVal);
            } else {
                drawFallbackLens(canvas, lensRect, r, liftVal);
            }
        }

        private void drawAgslLens(Canvas canvas, RectF rect, float radius, float liftVal) {
            if (Build.VERSION.SDK_INT < 33) return;
            try {
                if (runtimeShader == null) {
                    runtimeShader = new RuntimeShader(HQ_LENS_AGSL);
                }
                RuntimeShader sh = (RuntimeShader) runtimeShader;
                sh.setInputShader("uContent", snapshotShader);
                boolean hasBd = backdropVisible && lensBackdropShader != null && backdropPixels != null;
                sh.setInputShader("uBackdrop", hasBd ? lensBackdropShader : snapshotShader);
                sh.setFloatUniform("uLensRect", rect.left, rect.top, rect.right, rect.bottom);
                sh.setFloatUniform("uBackdropSize",
                    hasBd ? backdropPixels.getWidth() : getWidth(),
                    hasBd ? backdropPixels.getHeight() : getHeight());
                sh.setFloatUniform("uBackdropOffset", snapshotBackdropLeft, snapshotBackdropTop, hasBd ? 1f : 0f, dark ? 1f : 0f);
                float tintStrength = tonalSelection && Color.alpha(restingWellColor) > 0 ? 0.2f : 0f;
                sh.setFloatUniform("uParams", radius, density, liftVal, tintStrength);
                sh.setFloatUniform("uTouch", touchLocalX, touchLocalY, flex.glowAmount(), flex.glowFill());
                int t = restingWellColor;
                sh.setFloatUniform("uTint", Color.red(t) / 255f, Color.green(t) / 255f, Color.blue(t) / 255f, Color.alpha(t) / 255f);
                lensPaint.setShader(sh);
                canvas.drawRect(
                    rect.left - 2f * density,
                    rect.top - 2f * density,
                    rect.right + 2f * density,
                    rect.bottom + 2f * density,
                    lensPaint);
            } catch (RuntimeException error) {
                lensShaderUnavailable = true;
                if (BuildConfig.DEBUG) android.util.Log.w("MyScoreGlass", "Using Canvas for the glass lens", error);
                drawFallbackLens(canvas, rect, radius, liftVal);
            }
        }

        private void drawFallbackLens(Canvas canvas, RectF rect, float radius, float liftVal) {
            canvas.save();
            canvas.clipPath(lensPath);
            if (childSnapshot != null) {
                float cx = rect.centerX();
                float cy = rect.centerY();
                float zoom = 1f + 0.034f * liftVal;
                float chromaOffset = 0.7f * density * liftVal;

                // Subtle chromatic RGB rim dispersion passes
                canvas.save();
                canvas.scale(zoom, zoom, cx, cy);
                canvas.drawBitmap(childSnapshot, -chromaOffset, 0f, chromaRedPaint);
                canvas.drawBitmap(childSnapshot, chromaOffset, 0f, chromaCyanPaint);
                canvas.drawBitmap(childSnapshot, 0f, 0f, null);
                canvas.restore();
            }

            // Clear optical dome gradient sheen
            fallbackGlassPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                new int[]{
                    Color.argb(Math.round((dark ? 27 : 45) * liftVal), 255, 255, 255),
                    Color.argb(Math.round((dark ? 9 : 15) * liftVal), 255, 255, 255),
                    Color.argb(Math.round((dark ? 22 : 34) * liftVal), 240, 248, 255)
                },
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, fallbackGlassPaint);
            canvas.restore();

            // Crisp Fresnel specular glass rim
            fallbackRimPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                new int[]{
                    Color.argb(Math.round((dark ? 159 : 188) * liftVal), 255, 255, 255),
                    Color.argb(Math.round((dark ? 28 : 44) * liftVal), 255, 255, 255),
                    Color.argb(Math.round((dark ? 123 : 152) * liftVal), 227, 242, 255)
                },
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, fallbackRimPaint);
        }
    }

    static void bindLiveBackdrop(View viewport, View content, int backdropColor, BooleanSupplier isAnimating) {
        if (Build.VERSION.SDK_INT < 33 || viewport == null || content == null) return;
        Object existing = viewport.getTag(R.id.brand_s_backdrop_tag);
        LiveBackdrop controller;
        if (existing instanceof LiveBackdrop lb) {
            controller = lb;
        } else {
            controller = new LiveBackdrop(viewport);
            viewport.setTag(R.id.brand_s_backdrop_tag, controller);
        }
        controller.bind(content, backdropColor, isAnimating);
    }

    static void unbindLiveBackdrop(View viewport) {
        if (viewport == null) return;
        Object existing = viewport.getTag(R.id.brand_s_backdrop_tag);
        if (existing instanceof LiveBackdrop lb) {
            lb.unbind();
        }
    }

    private static final class LiveBackdrop implements View.OnAttachStateChangeListener,
        View.OnLayoutChangeListener, ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnPreDrawListener {
        private final View viewport;
        private final float density;
        private final int[] viewportLoc = new int[2];
        private final int[] contentLoc = new int[2];
        private final Runnable contentObserver = this::scheduleRefresh;

        private View content;
        private int backdropColor;
        private BooleanSupplier isAnimating;
        private GlassDrawable lastGlass;
        private ViewTreeObserver observedTree;
        private Bitmap backdropBitmap;
        private BitmapShader cachedBackdropShader;
        private Canvas captureCanvas;

        private boolean dirty = true;
        private boolean selfInvalidated = false;
        private long lastCaptureMs = 0L;
        private int lastVpX, lastVpY, lastCtX, lastCtY, lastScrollX, lastScrollY, lastW, lastH;
        private int lastListFirst = -1, lastListTop = Integer.MIN_VALUE, lastListCount = -1;

        LiveBackdrop(View viewport) {
            this.viewport = viewport;
            this.density = Math.max(1f, viewport.getResources().getDisplayMetrics().density);
            viewport.addOnAttachStateChangeListener(this);
            viewport.addOnLayoutChangeListener(this);
        }

        void bind(View nextContent, int color, BooleanSupplier animating) {
            if (content != nextContent) {
                detachContent();
                content = nextContent;
                if (content != null) {
                    content.addOnLayoutChangeListener(this);
                    if (content instanceof ScoreList sl) {
                        sl.addBackdropObserver(contentObserver);
                    }
                }
            }
            backdropColor = color;
            isAnimating = animating;
            lastGlass = findGlass(viewport);
            dirty = true;
            lastCaptureMs = 0L;
            if (viewport.isAttachedToWindow()) {
                attachTreeObserver();
                viewport.invalidate();
            }
        }

        private void detachContent() {
            if (content == null) return;
            content.removeOnLayoutChangeListener(this);
            if (content instanceof ScoreList sl) {
                sl.removeBackdropObserver(contentObserver);
            }
            content = null;
        }

        private void attachTreeObserver() {
            ViewTreeObserver vto = viewport.getViewTreeObserver();
            if (!vto.isAlive()) return;
            if (observedTree == vto) return;
            detachTreeObserver();
            observedTree = vto;
            vto.addOnScrollChangedListener(this);
            vto.addOnPreDrawListener(this);
        }

        private void detachTreeObserver() {
            if (observedTree != null) {
                if (observedTree.isAlive()) {
                    observedTree.removeOnScrollChangedListener(this);
                    observedTree.removeOnPreDrawListener(this);
                }
                observedTree = null;
            }
        }

        private void releaseBitmap(GlassDrawable targetGlass) {
            if (targetGlass != null) targetGlass.setBackdropShader(null, 0, 0, 0);
            if (lastGlass != null && lastGlass != targetGlass) lastGlass.setBackdropShader(null, 0, 0, 0);
            if (backdropBitmap != null) {
                backdropBitmap.recycle();
                backdropBitmap = null;
            }
            cachedBackdropShader = null;
            captureCanvas = null;
        }

        void unbind() {
            detachTreeObserver();
            detachContent();
            viewport.removeOnLayoutChangeListener(this);
            viewport.removeOnAttachStateChangeListener(this);
            releaseBitmap(findGlass(viewport));
            lastGlass = null;
            viewport.setTag(R.id.brand_s_backdrop_tag, null);
        }

        private void scheduleRefresh() {
            if (!viewport.isShown()) return;
            dirty = true;
            viewport.invalidate();
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            attachTreeObserver();
            dirty = true;
            lastCaptureMs = 0L;
            viewport.invalidate();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            detachTreeObserver();
            releaseBitmap(findGlass(viewport));
        }

        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            scheduleRefresh();
        }

        @Override
        public void onScrollChanged() {
            scheduleRefresh();
        }

        @Override
        public boolean onPreDraw() {
            if (capturingBackdrop || content == null || !viewport.isAttachedToWindow()
                || !content.isAttachedToWindow() || !viewport.isShown() || !content.isShown()) {
                return true;
            }
            GlassDrawable currentGlass = findGlass(viewport);
            if (currentGlass == null) return true;
            if (lastGlass != currentGlass) {
                if (lastGlass != null) lastGlass.setBackdropShader(null, 0, 0, 0);
                lastGlass = currentGlass;
                dirty = true;
            }

            int w = viewport.getWidth();
            int h = viewport.getHeight();
            if (w <= 0 || h <= 0) return true;

            viewport.getLocationInWindow(viewportLoc);
            content.getLocationInWindow(contentLoc);
            int sx = content.getScrollX();
            int sy = content.getScrollY();
            int listFirst = -1;
            int listTop = Integer.MIN_VALUE;
            int listCount = -1;
            if (content instanceof AbsListView lv) {
                listFirst = lv.getFirstVisiblePosition();
                listCount = lv.getChildCount();
                View firstChild = listCount > 0 ? lv.getChildAt(0) : null;
                listTop = firstChild != null ? firstChild.getTop() : Integer.MIN_VALUE;
            }

            boolean geomChanged = backdropBitmap == null
                || viewportLoc[0] != lastVpX || viewportLoc[1] != lastVpY
                || contentLoc[0] != lastCtX || contentLoc[1] != lastCtY
                || sx != lastScrollX || sy != lastScrollY
                || w != lastW || h != lastH
                || listFirst != lastListFirst || listTop != lastListTop || listCount != lastListCount;

            boolean animating = isAnimating != null && isAnimating.getAsBoolean();
            long nowMs = SystemClock.uptimeMillis();
            boolean flingThrottled = content instanceof ScoreList sl && sl.isInteracting() && (nowMs - lastCaptureMs < 24L);
            boolean asyncCatchup = !selfInvalidated && !animating && (nowMs - lastCaptureMs >= 120L);
            boolean wasSelf = selfInvalidated;
            selfInvalidated = false;

            if (!flingThrottled && (dirty || geomChanged || asyncCatchup)) {
                captureNow(currentGlass, w, h, sx, sy);
                dirty = false;
                lastVpX = viewportLoc[0];
                lastVpY = viewportLoc[1];
                lastCtX = contentLoc[0];
                lastCtY = contentLoc[1];
                lastScrollX = sx;
                lastScrollY = sy;
                lastW = w;
                lastH = h;
                lastListFirst = listFirst;
                lastListTop = listTop;
                lastListCount = listCount;
                lastCaptureMs = nowMs;
                if (!wasSelf) {
                    selfInvalidated = true;
                }
            }
            return true;
        }

        private void captureNow(GlassDrawable targetGlass, int w, int h, int scrollX, int scrollY) {
            int padPx = BackdropMath.outsetPx(density);
            int capW = w + 2 * padPx;
            int capH = h + 2 * padPx;
            float scale = BackdropMath.captureScale(density);
            int bmpW = BackdropMath.scaledDimension(capW, scale);
            int bmpH = BackdropMath.scaledDimension(capH, scale);
            if (backdropBitmap == null || backdropBitmap.getWidth() != bmpW || backdropPixelsReusable(bmpW, bmpH)) {
                if (backdropBitmap != null) backdropBitmap.recycle();
                backdropBitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
                cachedBackdropShader = new BitmapShader(backdropBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                captureCanvas = new Canvas(backdropBitmap);
            }
            if (cachedBackdropShader == null) {
                cachedBackdropShader = new BitmapShader(backdropBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            float scaleX = (float) bmpW / capW;
            float scaleY = (float) bmpH / capH;

            capturingBackdrop = true;
            try {
                View root = viewport.getRootView();
                if (root != null && root.getBackground() instanceof BackdropDrawable rootBackdrop) {
                    try {
                        backdropBitmap.eraseColor(backdropColor);
                        captureCanvas.save();
                        captureCanvas.scale(scaleX, scaleY);
                        captureCanvas.translate(padPx - viewportLoc[0], padPx - viewportLoc[1]);
                        rootBackdrop.draw(captureCanvas);
                        captureCanvas.restore();
                    } catch (RuntimeException ignored) {
                        backdropBitmap.eraseColor(backdropColor);
                    }
                } else {
                    backdropBitmap.eraseColor(backdropColor);
                }

                captureCanvas.save();
                captureCanvas.scale(scaleX, scaleY);
                captureCanvas.translate(padPx + contentLoc[0] - viewportLoc[0], padPx + contentLoc[1] - viewportLoc[1]);
                float clipTop = viewportLoc[1] - contentLoc[1] - padPx;
                float clipBottom = clipTop + capH;
                if (content instanceof AbsListView lv && lv.getChildCount() > 0) {
                    captureCanvas.clipRect(0, Math.max(0f, clipTop), content.getWidth(), Math.min(content.getHeight(), clipBottom));
                    for (int i = 0; i < lv.getChildCount(); i++) {
                        View child = lv.getChildAt(i);
                        if (child == null || child.getVisibility() != View.VISIBLE) continue;
                        if (child.getBottom() < clipTop || child.getTop() > clipBottom) continue;
                        captureCanvas.save();
                        captureCanvas.translate(child.getLeft(), child.getTop());
                        child.draw(captureCanvas);
                        captureCanvas.restore();
                    }
                } else {
                    captureCanvas.clipRect(0, 0, content.getWidth(), content.getHeight());
                    captureCanvas.translate(-scrollX, -scrollY);
                    content.draw(captureCanvas);
                }
                captureCanvas.restore();

                targetGlass.setBackdropShader(cachedBackdropShader, bmpW, bmpH, padPx);
            } catch (RuntimeException error) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.w("MyScoreGlass", "Skipping live backdrop capture", error);
                }
            } finally {
                capturingBackdrop = false;
            }
        }

        private boolean backdropPixelsReusable(int bmpW, int bmpH) {
            return backdropBitmap.getHeight() != bmpH;
        }
    }
}
