package cn.myscore.app;

/**
 * AGSL shader sources for the Apple iOS Liquid Glass optical renderer and dual-layer refracting lens.
 */
final class GlassShaders {
    private GlassShaders() {}

    static final String AGSL_GLASS = ""
        + "uniform float2 uSize;\n"
        + "uniform float4 uRadii;\n" // tl, tr, br, bl
        + "uniform float uDensity;\n"
        + "uniform float4 uFill;\n"
        + "uniform float4 uTint;\n"
        + "uniform float4 uEdge;\n"
        + "uniform float uRimShine;\n"
        + "uniform float uRimMode;\n" // 0=DIAGONAL, 1=ALONG, 2=BOTTOM_EDGE, 3=SUBTLE
        + "uniform float uDark;\n"
        + "uniform float4 uGlow;\n" // x, y, amount, fill
        + "uniform float uGlowRadius;\n"
        + "\n"
        + "const float EXPANSION = 1.516390;\n"
        + "const float3 LUMA = float3(0.2126, 0.7152, 0.0722);\n"
        + "\n"
        + "float3 appleCorner(float2 p, float2 halfSize, float radius) {\n"
        + "    float rad = max(radius, 0.001);\n"
        + "    float extent = rad * EXPANSION;\n"
        + "    float2 circle = clamp((EXPANSION - halfSize / rad) / (EXPANSION - 1.0), 0.0, 1.0);\n"
        + "    float inset = mix(extent, rad, max(circle.x, circle.y));\n"
        + "    float2 q = p - halfSize + inset;\n"
        + "    float2 u = max(float2(0.0), (p - halfSize + extent) / extent);\n"
        + "    float along = length(u);\n"
        + "    float high = max(u.x, u.y);\n"
        + "    float t = high > 0.0 ? min(u.x, u.y) / high : 0.0;\n"
        + "    float ease = (((-0.5398552 * t + 1.8142069) * t - 1.9336953) * t + 0.3369532) * t + 0.4460091;\n"
        + "    float smoothC = along + 1.0 - 1.0 / max(0.001, 1.0 - t * t * clamp(along, 0.0, 1.0) * ease);\n"
        + "    float roundC = length(max(EXPANSION * u - (EXPANSION - 1.0), 0.0)) / EXPANSION + 1.0 - 1.0 / EXPANSION;\n"
        + "    float2 mixed = mix(float2(smoothC), float2(roundC), circle);\n"
        + "    float turn = u.y > u.x ? 1.0 : -1.0;\n"
        + "    float contour = mix(mixed.x, mixed.y, clamp(0.5 - turn + turn * t, 0.0, 1.0)) - 1.0;\n"
        + "    float2 outside = max(float2(0.0), q);\n"
        + "    float2 normal = dot(outside, outside) > 0.0 ? normalize(outside) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));\n"
        + "    return float3(min(max(q.x, q.y), 0.0) + extent * contour, normal);\n"
        + "}\n"
        + "\n"
        + "float lobe(float depth, float height, float cosine, float facing, bool hard, float pxDp) {\n"
        + "    float t = clamp(depth / max(0.001, height), 0.0, 1.0);\n"
        + "    float band = hard ? mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, 0.75) : 1.0 - t;\n"
        + "    band *= clamp(depth / pxDp + 0.5, 0.0, 1.0) * clamp((height - depth) / pxDp + 0.5, 0.0, 1.0);\n"
        + "    return band * clamp((facing - cosine) / max(1.0 - cosine, 0.0001), 0.0, 1.0);\n"
        + "}\n"
        + "\n"
        + "float shine(float value, float amount) {\n"
        + "    return value / max(0.0001, (1.0 - value) * (1.0 / amount - 2.0) + 1.0);\n"
        + "}\n"
        + "\n"
        + "half4 main(float2 fragCoord) {\n"
        + "    float invD = 1.0 / max(1.0, uDensity);\n"
        + "    float2 sizeDp = uSize * invD;\n"
        + "    float2 halfDp = sizeDp * 0.5;\n"
        + "    float2 localDp = fragCoord * invD - halfDp;\n"
        + "    float2 side = float2(localDp.x < 0.0 ? -1.0 : 1.0, localDp.y < 0.0 ? -1.0 : 1.0);\n"
        + "    float4 rDp = min(uRadii * invD, float4(min(halfDp.x, halfDp.y)));\n"
        + "    float rad = side.y < 0.0 ? (side.x < 0.0 ? rDp.x : rDp.y) : (side.x < 0.0 ? rDp.w : rDp.z);\n"
        + "    float3 shape = appleCorner(abs(localDp), halfDp, rad);\n"
        + "    float d = shape.x;\n"
        + "    float2 normal = shape.yz * side;\n"
        + "    float aa = clamp(0.5 - d / invD, 0.0, 1.0);\n"
        + "    if (aa <= 0.001) return half4(0.0);\n"
        + "    float depth = max(0.0, -d);\n"
        + "\n"
        + "    float vNorm = clamp(fragCoord.y / max(1.0, uSize.y), 0.0, 1.0);\n"
        + "    float hNorm = clamp(fragCoord.x / max(1.0, uSize.x), 0.0, 1.0);\n"
        + "    float3 rgb = uFill.rgb;\n"
        + "    float alpha = uFill.a;\n"
        + "    if (uTint.a > 0.001) {\n"
        + "        float tintMix = uTint.a * (1.0 - 0.32 * vNorm) * (1.0 - 0.18 * hNorm);\n"
        + "        rgb = mix(rgb, uTint.rgb, clamp(tintMix, 0.0, 0.88));\n"
        + "        alpha = max(alpha, clamp(uFill.a + uTint.a * 0.25, 0.0, 0.96));\n"
        + "    }\n"
        + "\n"
        + "    // Clear QuartzCore top sweep & bounce\n"
        + "    float topSweep = exp(-vNorm * 3.8) * (uDark > 0.5 ? 0.06 : 0.14);\n"
        + "    float botBounce = exp(-(1.0 - vNorm) * 5.8) * (uDark > 0.5 ? 0.03 : 0.06);\n"
        + "    rgb += float3(topSweep + botBounce);\n"
        + "\n"
        + "    // Apple QuartzCore color-preserving highlight lobes\n"
        + "    float hSpread = mix(1.39626, 1.5708, clamp((min(sizeDp.x, sizeDp.y) - 96.0) / 96.0, 0.0, 1.0));\n"
        + "    float cosHard = cos(hSpread);\n"
        + "    float cosSoft = cos(hSpread * 0.65);\n"
        + "    float spec = 0.0;\n"
        + "    if (uRimMode < 1.5) {\n"
        + "        float lUp = shine(lobe(depth, 1.0, cosHard, -normal.y, true, invD), 0.5)\n"
        + "            + shine(lobe(depth, 7.5, cosSoft, -normal.y, false, invD), 0.5) * 0.16;\n"
        + "        float lDn = shine(lobe(depth, 1.0, cosHard, normal.y, true, invD), 0.5)\n"
        + "            + shine(lobe(depth, 7.5, cosSoft, normal.y, false, invD), 0.5) * 0.16;\n"
        + "        spec = clamp((lUp + lDn) * (uRimMode < 0.5 ? uRimShine * 1.15 : uRimShine * 1.35), 0.0, 0.9);\n"
        + "    } else if (uRimMode < 2.5) {\n"
        + "        float fromBottom = (uSize.y - fragCoord.y) * invD;\n"
        + "        if (fromBottom < 1.4) spec = uRimShine * 0.65 * (1.0 - fromBottom / 1.4);\n"
        + "    } else if (depth < 1.0) {\n"
        + "        spec = uRimShine * 0.35 * (1.0 - depth);\n"
        + "    }\n"
        + "    float luma = dot(rgb, LUMA);\n"
        + "    float3 vivid = 1.3333 * (rgb - luma) + 1.2667 * luma + (uDark > 0.5 ? 0.22 : 0.26);\n"
        + "    rgb = mix(rgb, clamp(vivid, 0.0, 1.0), spec);\n"
        + "\n"
        + "    // Side hairline rim\n"
        + "    float edgeLine = (depth < 0.75) ? uEdge.a * (1.0 - depth / 0.75) : 0.0;\n"
        + "    float edgeContrib = edgeLine * (1.0 - spec);\n"
        + "    rgb = mix(rgb, uEdge.rgb, clamp(edgeContrib, 0.0, 1.0));\n"
        + "\n"
        + "    // Apple finger glow (glass.frag lines 287-294)\n"
        + "    float gFill = uGlow.w;\n"
        + "    float gAmt = uGlow.z;\n"
        + "    float glowSpec = 0.0;\n"
        + "    if (gFill + gAmt > 0.004) {\n"
        + "        float gl = dot(rgb, LUMA);\n"
        + "        rgb = mix(rgb, float3(gl + 1.2 * (rgb - gl) + 0.05), clamp(gFill * 0.55, 0.0, 0.6));\n"
        + "        float dist = length(fragCoord - uGlow.xy) / max(1.0, uGlowRadius);\n"
        + "        float gGain = uDark > 0.5 ? 3.2 : 1.67;\n"
        + "        float3 lit = (gl + 1.5 * (rgb - gl)) * gGain;\n"
        + "        float gWeight = gAmt * 0.393 * exp(-1.2 * dist * dist);\n"
        + "        rgb = mix(rgb, clamp(lit, 0.0, 1.0), clamp(gWeight, 0.0, 0.85));\n"
        + "        glowSpec = clamp(gWeight * 0.45 + gFill * 0.14, 0.0, 0.45);\n"
        + "    }\n"
        + "    float outAlpha = clamp(alpha + spec * (1.0 - alpha) + edgeContrib * (1.0 - alpha) + glowSpec * (1.0 - alpha), 0.0, 1.0) * aa;\n"
        + "    return half4(clamp(rgb, 0.0, 1.0) * outAlpha, outAlpha);\n"
        + "}\n";

    static final String AGSL_CLEAR_BACKDROP = ""
        + "uniform shader uBackdrop;\n"
        + "uniform float2 uSize;\n"
        + "uniform float2 uBackdropSize;\n"
        + "uniform float4 uBackdropMap;\n" // scaleX, scaleY, padX*scaleX, padY*scaleY
        + "uniform float4 uRadii;\n" // tl, tr, br, bl
        + "uniform float uDensity;\n"
        + "uniform float4 uFace0;\n"
        + "uniform float4 uFace1;\n"
        + "uniform float4 uFace2;\n"
        + "uniform float4 uFill;\n"
        + "uniform float uDark;\n"
        + "uniform float4 uGlow;\n" // x, y, amount, fill
        + "uniform float uGlowRadius;\n"
        + "\n"
        + "const float EXPANSION = 1.516390;\n"
        + "const float3 LUMA = float3(0.2126, 0.7152, 0.0722);\n"
        + "\n"
        + "float3 appleCorner(float2 p, float2 halfSize, float radius) {\n"
        + "    float rad = max(radius, 0.001);\n"
        + "    float extent = rad * EXPANSION;\n"
        + "    float2 circle = clamp((EXPANSION - halfSize / rad) / (EXPANSION - 1.0), 0.0, 1.0);\n"
        + "    float inset = mix(extent, rad, max(circle.x, circle.y));\n"
        + "    float2 q = p - halfSize + inset;\n"
        + "    float2 u = max(float2(0.0), (p - halfSize + extent) / extent);\n"
        + "    float along = length(u);\n"
        + "    float high = max(u.x, u.y);\n"
        + "    float t = high > 0.0 ? min(u.x, u.y) / high : 0.0;\n"
        + "    float ease = (((-0.5398552 * t + 1.8142069) * t - 1.9336953) * t + 0.3369532) * t + 0.4460091;\n"
        + "    float smoothC = along + 1.0 - 1.0 / max(0.001, 1.0 - t * t * clamp(along, 0.0, 1.0) * ease);\n"
        + "    float roundC = length(max(EXPANSION * u - (EXPANSION - 1.0), 0.0)) / EXPANSION + 1.0 - 1.0 / EXPANSION;\n"
        + "    float2 mixed = mix(float2(smoothC), float2(roundC), circle);\n"
        + "    float turn = u.y > u.x ? 1.0 : -1.0;\n"
        + "    float contour = mix(mixed.x, mixed.y, clamp(0.5 - turn + turn * t, 0.0, 1.0)) - 1.0;\n"
        + "    float2 outside = max(float2(0.0), q);\n"
        + "    float2 normal = dot(outside, outside) > 0.0 ? normalize(outside) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));\n"
        + "    return float3(min(max(q.x, q.y), 0.0) + extent * contour, normal);\n"
        + "}\n"
        + "\n"
        + "float bendArc(float depth, float amount, float height) {\n"
        + "    float s = clamp(depth / max(0.001, height), 0.0, 1.0);\n"
        + "    float t = 1.0 - s;\n"
        + "    return amount * mix(t * t, 1.0 - sqrt(max(0.0, (2.0 - s) * s)), smoothstep(0.0, 0.35, s));\n"
        + "}\n"
        + "\n"
        + "float3 samplePage(float2 pDp, float softDp) {\n"
        + "    float2 uvMax = max(float2(0.5), uBackdropSize - float2(0.5));\n"
        + "    float2 uv = pDp * uDensity * uBackdropMap.xy + uBackdropMap.zw;\n"
        + "    float2 off = float2(softDp * uDensity) * uBackdropMap.xy;\n"
        + "    half4 c0 = uBackdrop.eval(clamp(uv, float2(0.5), uvMax));\n"
        + "    half4 c1 = uBackdrop.eval(clamp(uv + float2(off.x, 0.0), float2(0.5), uvMax));\n"
        + "    half4 c2 = uBackdrop.eval(clamp(uv - float2(off.x, 0.0), float2(0.5), uvMax));\n"
        + "    half4 c3 = uBackdrop.eval(clamp(uv + float2(0.0, off.y), float2(0.5), uvMax));\n"
        + "    half4 c4 = uBackdrop.eval(clamp(uv - float2(0.0, off.y), float2(0.5), uvMax));\n"
        + "    return float3(c0.rgb * 0.44 + (c1.rgb + c2.rgb + c3.rgb + c4.rgb) * 0.14);\n"
        + "}\n"
        + "\n"
        + "float3 applyTone(float3 c) {\n"
        + "    float4 v = float4(c, 1.0);\n"
        + "    return clamp(float3(dot(uFace0, v), dot(uFace1, v), dot(uFace2, v)), 0.0, 1.0);\n"
        + "}\n"
        + "\n"
        + "float lobe(float depth, float height, float cosine, float facing, bool hard, float pxDp) {\n"
        + "    float t = clamp(depth / max(0.001, height), 0.0, 1.0);\n"
        + "    float band = hard ? mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, 0.75) : 1.0 - t;\n"
        + "    band *= clamp(depth / pxDp + 0.5, 0.0, 1.0) * clamp((height - depth) / pxDp + 0.5, 0.0, 1.0);\n"
        + "    return band * clamp((facing - cosine) / max(1.0 - cosine, 0.0001), 0.0, 1.0);\n"
        + "}\n"
        + "\n"
        + "float shine(float value, float amount) {\n"
        + "    return value / max(0.0001, (1.0 - value) * (1.0 / amount - 2.0) + 1.0);\n"
        + "}\n"
        + "\n"
        + "half4 main(float2 fragCoord) {\n"
        + "    float invD = 1.0 / max(1.0, uDensity);\n"
        + "    float2 sizeDp = uSize * invD;\n"
        + "    float2 halfDp = sizeDp * 0.5;\n"
        + "    float2 pDp = fragCoord * invD;\n"
        + "    float2 localDp = pDp - halfDp;\n"
        + "    float2 sideSign = float2(localDp.x < 0.0 ? -1.0 : 1.0, localDp.y < 0.0 ? -1.0 : 1.0);\n"
        + "    float4 rDp = min(uRadii * invD, float4(min(halfDp.x, halfDp.y)));\n"
        + "    float rad = sideSign.y < 0.0 ? (sideSign.x < 0.0 ? rDp.x : rDp.y) : (sideSign.x < 0.0 ? rDp.w : rDp.z);\n"
        + "    float3 shape = appleCorner(abs(localDp), halfDp, rad);\n"
        + "    float d = shape.x;\n"
        + "    float2 normal = shape.yz * sideSign;\n"
        + "    float aa = clamp(0.5 - d / invD, 0.0, 1.0);\n"
        + "    if (aa <= 0.001) return half4(0.0);\n"
        + "\n"
        + "    float shortSide = min(sizeDp.x, sizeDp.y);\n"
        + "    float depth = max(0.0, -d);\n"
        + "    float innerH = min(0.36 * shortSide, 20.0);\n"
        + "    float innerA = -min(0.42 * shortSide, 22.0);\n"
        + "    float inner = bendArc(depth, innerA, innerH);\n"
        + "    float softDp = 0.72 * mix(0.65, 1.15, clamp(depth / max(1.0, innerH), 0.0, 1.0));\n"
        + "    float3 rgb = samplePage(pDp + inner * normal, softDp);\n"
        + "\n"
        + "    // Secondary QuartzCore outer lip ray pulling pixels from the 16dp outset margin\n"
        + "    float edgeLip = clamp(1.0 - depth / 1.3, 0.0, 1.0);\n"
        + "    if (edgeLip > 0.001) {\n"
        + "        float outer = bendArc(depth, 0.16 * shortSide, 0.125 * shortSide);\n"
        + "        float3 lipCol = samplePage(pDp + outer * normal, 0.6);\n"
        + "        rgb = mix(rgb, lipCol, 0.32 * edgeLip);\n"
        + "    }\n"
        + "\n"
        + "    // Subtle tangential edge prism inside outer curved bevel\n"
        + "    float bezel = clamp(depth / max(1.0, innerH), 0.0, 1.0);\n"
        + "    if (bezel < 0.75) {\n"
        + "        float splitDp = (1.0 - bezel) * (1.0 - bezel) * 0.42;\n"
        + "        float3 redS = samplePage(pDp + (inner - splitDp) * normal, softDp * 0.7);\n"
        + "        float3 blueS = samplePage(pDp + (inner + splitDp) * normal, softDp * 0.7);\n"
        + "        float pm = (1.0 - bezel) * (1.0 - bezel) * 0.45;\n"
        + "        rgb = float3(mix(rgb.r, redS.r, pm), rgb.g, mix(rgb.b, blueS.b, pm));\n"
        + "    }\n"
        + "\n"
        + "    // QuartzCore clear tone matrix + whisper of theme tint\n"
        + "    rgb = applyTone(rgb);\n"
        + "    rgb = mix(rgb, uFill.rgb, uDark > 0.5 ? 0.12 : 0.16);\n"
        + "\n"
        + "    // Side hairline rim defining left/right arcs\n"
        + "    float rimH = invD < 0.5 ? 1.6 * invD : invD;\n"
        + "    float rimBand = (depth < rimH * 1.4) ? (1.0 - depth / (rimH * 1.4)) : 0.0;\n"
        + "    float cosRim = cos(1.85);\n"
        + "    float sideLobe = max(clamp((normal.x - cosRim) / (1.0 - cosRim), 0.0, 1.0),\n"
        + "                         clamp((-normal.x - cosRim) / (1.0 - cosRim), 0.0, 1.0));\n"
        + "    float hairline = rimBand * sideLobe * 0.42;\n"
        + "    rgb = rgb * (1.0 + (uDark > 0.5 ? 0.35 : -0.22) * hairline * (3.0 - 2.0 * rgb));\n"
        + "\n"
        + "    // Apple QuartzCore color-preserving highlight lobes\n"
        + "    float hSpread = mix(1.39626, 1.5708, clamp((shortSide - 96.0) / 96.0, 0.0, 1.0));\n"
        + "    float cosHard = cos(hSpread);\n"
        + "    float cosSoft = cos(hSpread * 0.65);\n"
        + "    float light = shine(lobe(depth, 1.0, cosHard, -normal.y, true, invD), 0.5)\n"
        + "        + shine(lobe(depth, 8.0, cosSoft, -normal.y, false, invD), 0.5) * 0.15\n"
        + "        + shine(lobe(depth, 1.0, cosHard, normal.y, true, invD), 0.5)\n"
        + "        + shine(lobe(depth, 8.0, cosSoft, normal.y, false, invD), 0.5) * 0.15;\n"
        + "    light = clamp(light, 0.0, 0.88);\n"
        + "    float luma = dot(rgb, LUMA);\n"
        + "    float3 vivid = 1.3333 * (rgb - luma) + 1.2667 * luma + (uDark > 0.5 ? 0.19 : 0.24);\n"
        + "    rgb = mix(rgb, clamp(vivid, 0.0, 1.0), light);\n"
        + "\n"
        + "    // Apple finger press glow (glass.frag lines 287-294)\n"
        + "    if (uGlow.w + uGlow.z > 0.004) {\n"
        + "        float gl = dot(rgb, LUMA);\n"
        + "        rgb = mix(rgb, float3(gl + 1.2 * (rgb - gl) + 0.05), clamp(uGlow.w * 0.5, 0.0, 0.55));\n"
        + "        float gd = length(fragCoord - uGlow.xy) / max(1.0, uGlowRadius);\n"
        + "        float gGain = uDark > 0.5 ? 3.2 : 1.67;\n"
        + "        float3 lit = (gl + 1.5 * (rgb - gl)) * gGain;\n"
        + "        rgb = mix(rgb, clamp(lit, 0.0, 1.0), clamp(uGlow.z * 0.393 * exp(-1.2 * gd * gd), 0.0, 0.85));\n"
        + "    }\n"
        + "    return half4(clamp(rgb, 0.0, 1.0) * aa, aa);\n"
        + "}\n";

    static final String HQ_LENS_AGSL = """
        uniform shader uContent;
        uniform shader uBackdrop;
        uniform float4 uLensRect;
        uniform float2 uBackdropSize;
        uniform float4 uBackdropOffset; // offsetX, offsetY, hasBackdrop, dark
        uniform float4 uParams;         // corner radius, density, lift, tint strength
        uniform float4 uTouch;          // x, y, glowAmount, glowFill
        uniform float4 uTint;

        const float EXPANSION = 1.516390;
        const float3 LUMA = float3(0.2126, 0.7152, 0.0722);

        float3 appleCorner(float2 p, float2 halfSize, float radius) {
            float rad = max(radius, 0.001);
            float extent = rad * EXPANSION;
            float2 circle = clamp((EXPANSION - halfSize / rad) / (EXPANSION - 1.0), 0.0, 1.0);
            float inset = mix(extent, rad, max(circle.x, circle.y));
            float2 q = p - halfSize + inset;
            float2 u = max(float2(0.0), (p - halfSize + extent) / extent);
            float along = length(u);
            float high = max(u.x, u.y);
            float t = high > 0.0 ? min(u.x, u.y) / high : 0.0;
            float ease = (((-0.5398552 * t + 1.8142069) * t - 1.9336953) * t + 0.3369532) * t + 0.4460091;
            float smoothC = along + 1.0 - 1.0 / max(0.001, 1.0 - t * t * clamp(along, 0.0, 1.0) * ease);
            float roundC = length(max(EXPANSION * u - (EXPANSION - 1.0), 0.0)) / EXPANSION + 1.0 - 1.0 / EXPANSION;
            float2 mixed = mix(float2(smoothC), float2(roundC), circle);
            float turn = u.y > u.x ? 1.0 : -1.0;
            float contour = mix(mixed.x, mixed.y, clamp(0.5 - turn + turn * t, 0.0, 1.0)) - 1.0;
            float2 outside = max(float2(0.0), q);
            float2 normal = dot(outside, outside) > 0.0 ? normalize(outside) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
            return float3(min(max(q.x, q.y), 0.0) + extent * contour, normal);
        }

        float bendArc(float depth, float amount, float height) {
            float s = clamp(depth / max(0.001, height), 0.0, 1.0);
            float t = 1.0 - s;
            return amount * mix(t * t, 1.0 - sqrt(max(0.0, (2.0 - s) * s)), smoothstep(0.0, 0.3, s));
        }

        float lobe(float depth, float height, float cosine, float facing, bool hard, float pxDp) {
            float t = clamp(depth / max(0.001, height), 0.0, 1.0);
            float band = hard ? mix(t < 1.0 ? 1.0 : 0.0, 1.0 - t, 0.75) : 1.0 - t;
            band *= clamp(depth / pxDp + 0.5, 0.0, 1.0) * clamp((height - depth) / pxDp + 0.5, 0.0, 1.0);
            return band * clamp((facing - cosine) / max(1.0 - cosine, 0.0001), 0.0, 1.0);
        }

        float shine(float value, float amount) {
            return value / max(0.0001, (1.0 - value) * (1.0 / amount - 2.0) + 1.0);
        }

        float4 sampleLensLayer(float2 ptDp, float2 centerDp, float2 halfDp, float radDp, float invD, float lift, float hasBd) {
            float2 local = ptDp - centerDp;
            float2 sideSign = float2(local.x < 0.0 ? -1.0 : 1.0, local.y < 0.0 ? -1.0 : 1.0);
            float3 shp = appleCorner(abs(local), halfDp, radDp);
            float2 normal = shp.yz * sideSign;
            float depth = max(0.0, -shp.x);
            float shortSide = min(halfDp.x, halfDp.y) * 2.0;

            float2 ell = float2(local.x, halfDp.x * local.y / max(0.001, halfDp.y));
            float ellLen = length(ell);
            float2 lean = ellLen > 0.0001 ? normalize(mix(normal, ell / ellLen, 0.5)) : normal;

            // Background ray (pulled from around lens, clamped inside lens box)
            float inner = bendArc(depth, -0.15 * shortSide * lift, 0.10 * shortSide);
            float warp = bendArc(depth - inner, 9.0 * lift, 36.0);
            float2 clampHalf = max(float2(0.0), halfDp - float2(0.5 * invD));
            float2 fromDp = clamp(local + inner * normal + warp * lean, -clampHalf, clampHalf);
            float2 bgPx = (centerDp + fromDp) / invD;

            float4 bg = float4(0.0);
            if (hasBd > 0.5) {
                float2 uvMax = max(float2(0.5), uBackdropSize - float2(0.5));
                half4 b = uBackdrop.eval(clamp(bgPx - uBackdropOffset.xy, float2(0.5), uvMax));
                bg = float4(b.rgb, b.a);
            }

            // Foreground labels/icons ray (exact measured iOS 27 values from measured.md)
            float outer = bendArc(depth, -0.20 * shortSide * lift, 0.16 * shortSide);
            float label = bendArc(depth - outer, -17.5 * lift, 11.2);
            float2 fgPx = (ptDp + outer * normal + label * lean) / invD;
            half4 fg = uContent.eval(fgPx);

            return float4(bg.rgb * (1.0 - float(fg.a)) + float3(fg.rgb), max(bg.a, float(fg.a)));
        }

        half4 main(float2 point) {
            float density = max(1.0, uParams.y);
            float invD = 1.0 / density;
            float lift = clamp(uParams.z, 0.0, 1.0);
            float hasBd = uBackdropOffset.z;
            float dark = uBackdropOffset.w;

            float2 centerPx = (uLensRect.xy + uLensRect.zw) * 0.5;
            float2 halfPx = (uLensRect.zw - uLensRect.xy) * 0.5;
            float2 centerDp = centerPx * invD;
            float2 halfDp = halfPx * invD;
            float2 ptDp = point * invD;
            float2 localDp = ptDp - centerDp;
            float radDp = min(uParams.x * invD, min(halfDp.x, halfDp.y));

            float2 sideSign = float2(localDp.x < 0.0 ? -1.0 : 1.0, localDp.y < 0.0 ? -1.0 : 1.0);
            float3 shp = appleCorner(abs(localDp), halfDp, radDp);
            float dist = shp.x;
            float2 normal = shp.yz * sideSign;
            float mask = clamp(0.5 - dist / invD, 0.0, 1.0);
            if (mask <= 0.001) return half4(0.0);

            float depth = max(0.0, -dist);
            float shortSide = min(halfDp.x, halfDp.y) * 2.0;

            float4 c = sampleLensLayer(ptDp, centerDp, halfDp, radDp, invD, lift, hasBd);

            // 7-tap tangential chromatic fringe over outer 14dp band (glass.frag: fringed())
            float fringeBand = clamp(1.0 + dist / 14.0, 0.0, 1.0) * lift;
            if (fringeBand > 0.01) {
                float fAmt = (shortSide / 19.0) * lift;
                float fa = -0.261799; // -PI / 12
                float2 spread = fAmt * float2(sin(fa) * normal.x + cos(fa) * normal.y, cos(fa) * normal.x - sin(fa) * normal.y);
                float3 accRgb = float3(0.0);
                float accA = 0.0;
                for (int i = -3; i <= 3; i++) {
                    float s = float(i) / 3.0;
                    float4 samp = (i == 0) ? c : sampleLensLayer(ptDp + s * spread, centerDp, halfDp, radDp, invD, lift, hasBd);
                    float3 w = float3(max(0.0, s), 1.0 - abs(s), max(0.0, -s));
                    accRgb += samp.rgb * w;
                    accA = max(accA, samp.a);
                }
                float3 fringedRgb = accRgb * float3(0.5, 0.333333, 0.5);
                c = float4(mix(c.rgb, fringedRgb, fringeBand), max(c.a, accA));
            }

            // Clear luminous film tint in center
            float top = clamp(0.5 - localDp.y / max(1.0, halfDp.y) * 0.5, 0.0, 1.0);
            float filmA = (mix(0.11, 0.055, dark) + top * top * 0.045) * lift;
            float3 filmCol = mix(float3(0.94, 0.97, 1.0), uTint.rgb, uParams.w);
            float3 baseRgb = c.rgb + (1.0 - c.a) * filmCol * filmA;
            float baseA = clamp(c.a + (1.0 - c.a) * filmA, 0.0, 1.0);

            // Apple QuartzCore color-preserving highlight lobes
            float hSpread = mix(1.39626, 1.5708, clamp((shortSide - 96.0) / 96.0, 0.0, 1.0));
            float cosHard = cos(hSpread);
            float cosSoft = cos(hSpread * 0.65);
            float light = shine(lobe(depth, 1.0, cosHard, -normal.y, true, invD), 0.5)
                + shine(lobe(depth, 8.0, cosSoft, -normal.y, false, invD), 0.5) * 0.15
                + shine(lobe(depth, 1.0, cosHard, normal.y, true, invD), 0.5)
                + shine(lobe(depth, 8.0, cosSoft, normal.y, false, invD), 0.5) * 0.15;
            light = clamp(light * lift, 0.0, 0.85);
            float luma = dot(baseRgb, LUMA);
            float3 vivid = 1.1765 * (baseRgb - luma) + 0.9118 * luma + 0.16 * baseA;
            baseRgb = mix(baseRgb, clamp(vivid, 0.0, 1.0), light);

            // Subtle rim defining top-left & bottom-right glass curvature
            float key = max(0.0, dot(normal, float2(-0.707, -0.707)));
            float fill = max(0.0, dot(normal, float2(0.707, 0.707)));
            float rimLine = (1.0 - smoothstep(0.0, 1.15, depth)) * (0.14 + 0.55 * key + 0.38 * fill) * lift;
            baseRgb = mix(baseRgb, float3(1.0), clamp(rimLine * 0.62, 0.0, 0.62));
            baseA = clamp(baseA + rimLine * 0.5 * (1.0 - baseA), 0.0, 1.0);

            // Finger glow
            if (uTouch.z + uTouch.w > 0.004) {
                float gl = dot(baseRgb, LUMA);
                baseRgb = mix(baseRgb, float3(gl + 1.2 * (baseRgb - gl) + 0.04), clamp(uTouch.w * 0.25 * lift, 0.0, 0.28));
                float gd = length(point - uTouch.xy) / max(1.0, max(halfPx.x, halfPx.y) * 1.4);
                float gWeight = uTouch.z * 0.22 * exp(-1.2 * gd * gd) * lift;
                baseRgb = mix(baseRgb, float3(1.0), clamp(gWeight, 0.0, 0.35));
                baseA = clamp(baseA + gWeight * (1.0 - baseA), 0.0, 1.0);
            }

            return half4(clamp(baseRgb, 0.0, 1.0) * mask, clamp(baseA, 0.0, 1.0) * mask);
        }
        """;
}
