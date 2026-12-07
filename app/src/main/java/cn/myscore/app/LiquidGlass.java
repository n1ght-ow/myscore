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
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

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
    private LiquidGlass() {}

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
        static final float RIM_WIDTH_DP = 1.22f;
        static final float GLOW_FACTOR = 0.31f;
        static final float GLOW_FALL_DP = 2.1f;
        static final float GLOW_REACH_DP = 7.0f;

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

        /**
         * Glisse rimMap directional facing factor:
         * 1.0 along top/left/bottom/right edges, sqrt(2) on top-left and bottom-right corners,
         * 0.0 on top-right and bottom-left corners.
         */
        static float rimFacing(float nx, float ny) {
            return Math.abs(nx + ny);
        }

        /** Glisse rimMap specular light intensity at inward edge depth (in dp). */
        static float rimLight(float depthDp, float nx, float ny, float shine) {
            if (depthDp < 0f || shine <= 0f) return 0f;
            float facing = rimFacing(nx, ny);
            float width = RIM_WIDTH_DP * (float) Math.sqrt(Math.max(1.0f, facing));
            float along = depthDp / width;
            if (along >= 1.0f) return 0f;
            float clampedFacing = Math.min(1.0f, facing);
            return (float) (shine * Math.pow(clampedFacing, 1.5) * (1.0 - Math.pow(along, 1.5)));
        }

        /** Glisse alongRimMap top/bottom specular light + 7dp inner refraction glow. */
        static float alongRimGlow(float depthDp, float ny, float shine) {
            if (depthDp < 0f || depthDp > GLOW_REACH_DP || shine <= 0f) return 0f;
            float vertical = Math.min(1.0f, Math.abs(ny));
            float edge = depthDp < RIM_WIDTH_DP
                ? (float) (1.0 - Math.pow(depthDp / RIM_WIDTH_DP, 1.5))
                : 0f;
            float inner = (float) (GLOW_FACTOR * Math.exp(-depthDp / GLOW_FALL_DP));
            return Math.min(1.0f, shine * vertical * (edge + inner));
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
        // AGSL shader computing exact 0kzh/glisse SDF rounded-rect normals, rimMap / alongRimMap specular light,
        // subtle curved-bezel chromatic micro-dispersion, inner top refraction band, and pointer specular bloom.
        private static final String AGSL_GLASS = ""
            + "uniform float2 uSize;\n"
            + "uniform float4 uRadii;\n" // tl, tr, br, bl
            + "uniform float uDensity;\n"
            + "uniform float4 uFill;\n"
            + "uniform float4 uTint;\n"
            + "uniform float4 uEdge;\n"
            + "uniform float uRimShine;\n"
            + "uniform float uRimMode;\n" // 0=DIAGONAL, 1=ALONG, 2=BOTTOM_EDGE, 3=SUBTLE
            + "uniform float uDark;\n"
            + "uniform float3 uTouch;\n" // x, y, press [0..1]
            + "\n"
            + "float sdRoundBox(float2 p, float2 b, float4 r) {\n"
            + "    float2 rr = (p.x > 0.0) ? r.yz : r.xw;\n"
            + "    float rad = (p.y > 0.0) ? rr.y : rr.x;\n"
            + "    float2 q = abs(p) - b + rad;\n"
            + "    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rad;\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 halfSize = uSize * 0.5;\n"
            + "    float2 p = fragCoord - halfSize;\n"
            + "    float maxR = min(halfSize.x, halfSize.y);\n"
            + "    float4 r = min(uRadii, float4(maxR));\n"
            + "    float d = sdRoundBox(p, halfSize, r);\n"
            + "    float aa = smoothstep(0.6, -0.6, d);\n"
            + "    if (aa <= 0.001) return half4(0.0);\n"
            + "    float depthPx = max(0.0, -d);\n"
            + "    float depthDp = depthPx / max(1.0, uDensity);\n"
            + "\n"
            + "    // Outward SDF normal\n"
            + "    float eps = 0.75;\n"
            + "    float nx = sdRoundBox(p + float2(eps, 0.0), halfSize, r) - sdRoundBox(p - float2(eps, 0.0), halfSize, r);\n"
            + "    float ny = sdRoundBox(p + float2(0.0, eps), halfSize, r) - sdRoundBox(p - float2(0.0, eps), halfSize, r);\n"
            + "    float nLen = max(0.0001, length(float2(nx, ny)));\n"
            + "    float2 n = float2(nx, ny) / nLen;\n"
            + "\n"
            + "    // Base translucent glass + subtle vertical optical refraction gradient\n"
            + "    float vNorm = clamp(fragCoord.y / max(1.0, uSize.y), 0.0, 1.0);\n"
            + "    float hNorm = clamp(fragCoord.x / max(1.0, uSize.x), 0.0, 1.0);\n"
            + "    float3 rgb = uFill.rgb;\n"
            + "    float alpha = uFill.a;\n"
            + "\n"
            + "    // Optional competition/status glass tint (glisse data-tint blend)\n"
            + "    if (uTint.a > 0.001) {\n"
            + "        float tintMix = uTint.a * (1.0 - 0.35 * vNorm) * (1.0 - 0.20 * hNorm);\n"
            + "        rgb = mix(rgb, uTint.rgb, clamp(tintMix, 0.0, 0.88));\n"
            + "        alpha = max(alpha, clamp(uFill.a + uTint.a * 0.25, 0.0, 0.96));\n"
            + "    }\n"
            + "\n"
            + "    // Soft internal top-down glass luminosity (refraction depth)\n"
            + "    float topSweep = exp(-vNorm * 3.8) * (uDark > 0.5 ? 0.065 : 0.14);\n"
            + "    float bottomBounce = exp(-(1.0 - vNorm) * 6.0) * (uDark > 0.5 ? 0.035 : 0.06);\n"
            + "    rgb += float3(topSweep + bottomBounce);\n"
            + "\n"
            + "    // Specular Fresnel rim light (exact 0kzh/glisse rimMap & alongRimMap math)\n"
            + "    float rimLight = 0.0;\n"
            + "    float3 dispersion = float3(0.0);\n"
            + "    if (uRimMode < 0.5) {\n"
            + "        // DIAGONAL: glisse rimMap\n"
            + "        float facing = abs(n.x + n.y);\n"
            + "        float rimW = 1.35 * sqrt(max(1.0, facing));\n"
            + "        float along = depthDp / rimW;\n"
            + "        if (along < 1.0) {\n"
            + "            rimLight = uRimShine * pow(min(1.0, facing), 1.5) * (1.0 - pow(along, 1.5));\n"
            + "        }\n"
            + "        // Subtle soft bevel refraction glow just inside top-left & bottom-right corners\n"
            + "        float innerGlow = exp(-depthDp / 3.4) * pow(min(1.0, facing), 1.8) * uRimShine * 0.22;\n"
            + "        rimLight = min(1.0, rimLight + innerGlow);\n"
            + "        // Subtle optical dispersion prism along curved bezel (glisse dispersion 0.6)\n"
            + "        float prism = exp(-depthDp / 2.6) * pow(min(1.0, facing), 2.0) * (uDark > 0.5 ? 0.055 : 0.045);\n"
            + "        dispersion = (n.y < 0.0) ? float3(-0.3, 0.55, 1.0) * prism : float3(0.9, 0.45, 0.85) * (prism * 0.75);\n"
            + "    } else if (uRimMode < 1.5) {\n"
            + "        // ALONG: glisse alongRimMap for buttons, chips, tab bars, segmented controls\n"
            + "        float vertical = min(1.0, abs(n.y));\n"
            + "        float edgeBand = (depthDp < 1.25) ? (1.0 - pow(depthDp / 1.25, 1.5)) : 0.0;\n"
            + "        float innerGlow = 0.31 * exp(-depthDp / 2.1) * step(depthDp, 7.2);\n"
            + "        rimLight = min(1.0, uRimShine * vertical * (edgeBand + innerGlow));\n"
            + "        // Subtle side shading where edge stands upright\n"
            + "        float sideShade = (1.0 - vertical) * exp(-depthDp / 1.8) * (uDark > 0.5 ? 0.06 : 0.045);\n"
            + "        rgb -= float3(sideShade);\n"
            + "        float prism = exp(-depthDp / 2.2) * vertical * (uDark > 0.5 ? 0.04 : 0.035);\n"
            + "        dispersion = (n.y < 0.0) ? float3(0.2, 0.7, 1.0) * prism : float3(0.85, 0.6, 1.0) * (prism * 0.6);\n"
            + "    } else if (uRimMode < 2.5) {\n"
            + "        // BOTTOM_EDGE: header glass bar with crisp bottom specular lip\n"
            + "        float fromBottom = (uSize.y - fragCoord.y) / max(1.0, uDensity);\n"
            + "        if (fromBottom < 1.4) {\n"
            + "            rimLight = uRimShine * 0.65 * (1.0 - fromBottom / 1.4);\n"
            + "        }\n"
            + "    } else {\n"
            + "        // SUBTLE\n"
            + "        if (depthDp < 1.0) rimLight = uRimShine * 0.35 * (1.0 - depthDp);\n"
            + "    }\n"
            + "\n"
            + "    // Crisp 0.65dp outer edge hairline under the specular rim (glisse --lg-edge)\n"
            + "    float edgeLine = (depthDp < 0.75) ? uEdge.a * (1.0 - depthDp / 0.75) : 0.0;\n"
            + "    float edgeContrib = edgeLine * (1.0 - rimLight);\n"
            + "\n"
            + "    // Touch-following radial specular glow (glisse .lg-glass[data-interactive]::after)\n"
            + "    float touchGlow = 0.0;\n"
            + "    if (uTouch.z > 0.005) {\n"
            + "        float dist = length(fragCoord - uTouch.xy);\n"
            + "        float glowR = max(140.0 * uDensity, max(uSize.x, uSize.y) * 0.75);\n"
            + "        touchGlow = exp(-pow(dist / glowR, 1.6)) * uTouch.z * (uDark > 0.5 ? 0.22 : 0.32);\n"
            + "    }\n"
            + "\n"
            + "    rgb = clamp(rgb + dispersion, 0.0, 1.0);\n"
            + "    // Composite edge hairline + white specular rim + touch bloom over glass fill\n"
            + "    float3 litColor = mix(rgb, uEdge.rgb, clamp(edgeContrib, 0.0, 1.0));\n"
            + "    float spec = clamp(rimLight + touchGlow, 0.0, 0.92);\n"
            + "    litColor = mix(litColor, float3(1.0), spec);\n"
            + "    float outAlpha = clamp(alpha + spec * (1.0 - alpha) + edgeContrib * (1.0 - alpha), 0.0, 1.0) * aa;\n"
            + "    return half4(litColor * outAlpha, outAlpha);\n"
            + "}\n";

        private final float density;
        private final boolean dark;
        private final int fillColor;
        private final int tintColor;
        private final int edgeColor;
        private final float rimShine;
        private final RimStyle rimStyle;
        private final float[] cornerRadiiPx; // 8 values for Canvas Path, 4 unique corners
        private final float tl, tr, br, bl;

        private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        private boolean shaderAvailable;
        private float touchX = -1f, touchY = -1f, touchPress = 0f;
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
            this.cornerRadiiPx = new float[]{tl, tl, tr, tr, br, br, bl, bl};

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

        void setTouchLight(float x, float y, float press) {
            float clamped = Math.max(0f, Math.min(1f, press));
            if (Math.abs(touchX - x) < 0.5f && Math.abs(touchY - y) < 0.5f && Math.abs(touchPress - clamped) < 0.005f) {
                return;
            }
            touchX = x;
            touchY = y;
            touchPress = clamped;
            invalidateSelf();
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

            if (shaderAvailable && Build.VERSION.SDK_INT >= 33 && runtimeShader != null) {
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
                runtimeShader.setFloatUniform("uTouch", tx, ty, touchPress);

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
            if (touchPress > 0.01f) {
                float tx = touchX >= 0f ? b.left + touchX : b.exactCenterX();
                float ty = touchY >= 0f ? b.top + touchY : b.exactCenterY();
                float radius = Math.max(120f * density, Math.max(w, h) * 0.7f);
                int a = Math.round(touchPress * (dark ? 56 : 84));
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

        // Glisse's optic separates bezel displacement from directional rim lighting.
        private static final String LENS_REFRACT_AGSL = """
            uniform shader uContent;
            uniform float4 uLensRect;
            uniform float4 uParams;  // corner radius, density, lift, dark
            uniform float4 uTouch;   // x, y, pressure, tint strength
            uniform float4 uTint;

            half4 main(float2 point) {
                float2 center = (uLensRect.xy + uLensRect.zw) * 0.5;
                float2 size = (uLensRect.zw - uLensRect.xy) * 0.5;
                float2 p = point - center;
                float density = uParams.y;
                float lift = uParams.z;
                float dark = uParams.w;
                float2 corner = abs(p) - size + min(uParams.x, min(size.x, size.y));
                float distance = length(max(corner, 0.0)) + min(max(corner.x, corner.y), 0.0)
                    - min(uParams.x, min(size.x, size.y));
                float mask = 1.0 - smoothstep(-0.65, 0.65, distance);
                if (mask <= 0.0) return half4(0.0);

                float2 outward = max(corner.x, corner.y) > 0.0
                    ? normalize(max(corner, 0.0))
                    : (corner.x > corner.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
                outward *= float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
                float depth = max(-distance, 0.0) / density;
                float bezel = clamp(depth / 11.0, 0.0, 1.0);
                float bend = 9.5 * density * lift * (1.0 - sqrt(bezel * (2.0 - bezel)));
                float2 samplePoint = center + p * (1.0 - 0.034 * lift) - outward * bend;
                float2 split = outward * bend * 0.12;
                half4 red = uContent.eval(samplePoint - split);
                half4 green = uContent.eval(samplePoint);
                half4 blue = uContent.eval(samplePoint + split);
                half alpha = max(red.a, max(green.a, blue.a));
                half3 color = min(half3(red.r, green.g, blue.b), half3(alpha));

                // The clear center carries little tint. A separate key and fill give the bevel depth.
                float top = clamp(0.5 - p.y / max(1.0, size.y) * 0.5, 0.0, 1.0);
                half filmAlpha = half((mix(0.11, 0.055, dark) + top * top * 0.045) * lift);
                half3 filmTone = mix(half3(0.93, 0.96, 1.0), half3(uTint.rgb), half(uTouch.w));
                half4 base = half4(color, alpha) + (1.0 - alpha) * half4(filmTone * filmAlpha, filmAlpha);

                float key = max(0.0, dot(outward, float2(-0.707, -0.707)));
                float fill = max(0.0, dot(outward, float2(0.707, 0.707)));
                float line = 1.0 - smoothstep(0.0, 1.2, depth);
                float glow = 1.0 - smoothstep(0.0, 4.4, depth);
                float specular = (0.12 + 0.62 * key + 0.45 * fill)
                    * (line * 0.68 + glow * glow * 0.26);
                float pointer = 1.0 - smoothstep(0.0, max(size.x, size.y) * 1.3, length(point - uTouch.xy));
                half light = half(clamp((specular + pointer * uTouch.z * glow * 0.06) * lift, 0.0, 0.84));
                half3 rimColor = mix(half3(1.0, 0.98, 0.95), half3(0.84, 0.93, 1.0), half(fill));
                return (base * (1.0 - light) + half4(rimColor * light, light)) * half(mask);
            }
            """;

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
        private float slideK = LensMath.REST_SLIDE_K;
        private float slideC = LensMath.REST_SLIDE_C;
        private float liftK = LensMath.REST_LIFT_K;
        private float liftC = LensMath.REST_LIFT_C;

        private boolean gestureActive = false;
        private boolean dragging = false;
        private float downRawX = 0f;
        private float downLocalX = 0f;
        private float downLocalY = 0f;
        private float anchorCenterX = 0f;
        private int pressedIndex = -1;
        private float touchLocalX = 0f;
        private float touchLocalY = 0f;
        private float lastRawX = 0f;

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
            if (backdropContent != content || backdropViewport != viewport || backdropColor != color) {
                backdropCaptured = false;
                backdropVisible = false;
                markSnapshotDirty();
            }
            backdropContent = content;
            backdropViewport = viewport;
            backdropColor = color;
            backdropPaint.setAlpha(88);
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
            updateBackgroundTouch(0f, 0f, 0f);
            releaseSnapshot();
            backdropPixels = null;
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
                    downLocalX = localX;
                    downLocalY = localY;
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
                    updateBackgroundTouch(localX, localY, 1f);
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
                    if (dragging) updateDraggedLens();
                    lastRawX = rawX;
                    updateBackgroundTouch(localX, localY, 1f);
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
                    updateBackgroundTouch(localX, localY, 0f);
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
            float center = LensMath.clampCenter(anchorCenterX + touchLocalX - downLocalX,
                centers[0], centers[centers.length - 1], 10f * density);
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

        private void updateBackgroundTouch(float x, float y, float active) {
            Drawable bg = getBackground();
            if (bg instanceof GlassDrawable gd) {
                gd.setTouchLight(x, y, active);
            }
        }

        private void startFrames() {
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                slideX.value = slideX.target;
                slideX.velocity = 0f;
                lensW.value = lensW.target;
                lensW.velocity = 0f;
                lift.value = lift.target = lift.velocity = 0f;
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

            // Auto-scroll smoothly while holding finger near HorizontalScrollView edge
            boolean autoScrolling = gestureActive && dragging && autoScrollParentIfNeeded(dt);

            invalidate();
            if (!isLensSettled() || autoScrolling) {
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
            float velStretch = Math.min(12f * density, Math.abs(slideX.velocity) * 0.0045f) * liftVal;
            float w = Math.max(24f * density, lensW.value) + growXDp * density * liftVal + velStretch;
            float lh = h + growYDp * density * liftVal;
            out.set(slideX.value - w * 0.5f, cy - lh * 0.5f, slideX.value + w * 0.5f, cy + lh * 0.5f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!initialized || selectedIndex < 0 || getChildCount() == 0) return;

            float liftVal = Math.max(0f, Math.min(1f, lift.value));
            if (kind == Kind.DATE_RAIL) {
                // One capsule follows the finger and settles back under the same date labels.
                computeLensRect(wellRect, liftVal);
                float radius = Math.min(cornerRadiusDp * density, wellRect.width() * 0.5f);
                wellPaint.setColor(restingWellColor);
                canvas.drawRoundRect(wellRect, radius, radius, wellPaint);
                return;
            }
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
                        Color.argb(Math.round(Color.alpha(rimBase) * 0.16f * restAlpha), 255, 255, 255),
                        Color.argb(Math.round(Color.alpha(rimBase) * 0.65f * restAlpha), 255, 255, 255)
                    },
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
                canvas.drawRoundRect(wellRect, r, r, wellRimPaint);
            }
        }

        private void captureBackdrop() {
            // Capture only the strip covered by the dock. Keep it fixed in window coordinates as the tabs scroll.
            backdropCaptured = true;
            backdropVisible = false;
            if (backdropContent == null || !backdropContent.isAttachedToWindow()) return;
            int width = backdropViewport.getWidth();
            int height = backdropViewport.getHeight();
            if (width == 0 || height == 0) return;
            if (backdropPixels == null || backdropPixels.getWidth() != width || backdropPixels.getHeight() != height) {
                backdropPixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            backdropPixels.eraseColor(backdropColor);
            backdropViewport.getLocationInWindow(viewportLocation);
            backdropContent.getLocationInWindow(contentLocation);
            Canvas capture = new Canvas(backdropPixels);
            capture.translate(contentLocation[0] - viewportLocation[0], contentLocation[1] - viewportLocation[1]);
            capture.clipRect(0, 0, backdropContent.getWidth(), backdropContent.getHeight());
            capture.translate(-backdropContent.getScrollX(), -backdropContent.getScrollY());
            try {
                backdropContent.draw(capture);
                backdropVisible = true;
            } catch (RuntimeException ignored) {
                // Some drawable types cannot be drawn into a software bitmap. Keep the icon lens in that case.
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
                snapshotDirty = true;
            }
            if (backdropVisible) {
                getLocationInWindow(lensLocation);
                int left = viewportLocation[0] - lensLocation[0];
                int top = viewportLocation[1] - lensLocation[1];
                snapshotDirty |= snapshotBackdropLeft != left || snapshotBackdropTop != top;
                snapshotBackdropLeft = left;
                snapshotBackdropTop = top;
            }
            if (snapshotDirty) {
                snapshotDirty = false;
                childSnapshot.eraseColor(Color.TRANSPARENT);
                if (backdropVisible) {
                    snapshotCanvas.drawBitmap(backdropPixels, snapshotBackdropLeft, snapshotBackdropTop, backdropPaint);
                }
                super.dispatchDraw(snapshotCanvas);
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (kind == Kind.DATE_RAIL || !initialized || selectedIndex < 0 || getChildCount() == 0) {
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
            // 1) Capture children into lightweight bitmap for optical refraction & RGB dispersion
            ensureChildSnapshot();

            // 2) Compute expanded lens capsule (protrudes above & below bar edges just like glisse!)
            computeLensRect(lensRect, liftVal);
            float r = Math.min(cornerRadiusDp * density, Math.min(lensRect.width(), lensRect.height()) * 0.5f);
            lensPath.reset();
            lensPath.addRoundRect(lensRect, r, r, Path.Direction.CW);

            // 3) Draw children OUTSIDE the lens capsule so there is zero double-vision under the refracted glass
            canvas.save();
            canvas.clipOutPath(lensPath);
            super.dispatchDraw(canvas);
            canvas.restore();

            // 4) Soft floating drop shadow underneath the lifted glass droplet
            shadowPaint.setColor(Color.argb(Math.round((dark ? 30 : 20) * liftVal), 0, 0, 0));
            shadowPaint.setShadowLayer(
                11f * density * liftVal,
                0f,
                6f * density * liftVal,
                Color.argb(Math.round((dark ? 88 : 58) * liftVal), 0, 0, 0));
            canvas.drawRoundRect(lensRect, r, r, shadowPaint);

            // 5) Draw top-layer transparent refracting optical glass droplet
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
                    runtimeShader = new RuntimeShader(LENS_REFRACT_AGSL);
                }
                RuntimeShader sh = (RuntimeShader) runtimeShader;
                sh.setInputShader("uContent", snapshotShader);
                sh.setFloatUniform("uLensRect", rect.left, rect.top, rect.right, rect.bottom);
                sh.setFloatUniform("uParams", radius, density, liftVal, dark ? 1f : 0f);
                float tintStrength = tonalSelection && Color.alpha(restingWellColor) > 0 ? 0.2f : 0f;
                sh.setFloatUniform("uTouch", touchLocalX, touchLocalY, gestureActive ? 1f : liftVal, tintStrength);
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
}
