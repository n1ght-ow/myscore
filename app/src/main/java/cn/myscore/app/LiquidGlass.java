package cn.myscore.app;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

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
        static final float EDGE_WIDTH_DP = 0.5f;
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

            State(float initial) {
                this.value = initial;
                this.target = initial;
                this.velocity = 0f;
            }

            boolean settled() {
                return Math.abs(value - target) < 1e-4f && Math.abs(velocity) < 1e-3f;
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
}
