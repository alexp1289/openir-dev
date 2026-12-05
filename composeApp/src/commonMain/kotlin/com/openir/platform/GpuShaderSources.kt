package com.openir.platform

/**
 * GPU shader sources shared by Android (AGSL `RuntimeShader`) and desktop (Skiko `RuntimeEffect`): AGSL and SkSL accept the
 * same text. All four are sensor-size agnostic; sizes arrive as uniforms.
 */
object GpuShaderSources {
    /** FSR 1 EASU (FidelityFX, MIT). Taps: b c / e f g h / i j k l / n o around the 2x2 quad whose top-left texel is f. */
    const val EASU = """
            uniform shader src;
            uniform float scale;
            float3 texel(float2 fp, float2 o) { return src.eval(fp + o + float2(0.5, 0.5)).rgb; }
            float lum(float3 c) { return c.b * 0.5 + (c.r * 0.5 + c.g); }
            void easuSet(inout float2 dir, inout float len, float w, float lA, float lB, float lC, float lD, float lE) {
                float lenX = max(abs(lD - lC), abs(lC - lB));
                lenX = 1.0 / max(lenX, 0.0000153);
                float dirX = lD - lB;
                dir.x += dirX * w;
                lenX = clamp(abs(dirX) * lenX, 0.0, 1.0);
                lenX *= lenX;
                len += lenX * w;
                float lenY = max(abs(lE - lC), abs(lC - lA));
                lenY = 1.0 / max(lenY, 0.0000153);
                float dirY = lE - lA;
                dir.y += dirY * w;
                lenY = clamp(abs(dirY) * lenY, 0.0, 1.0);
                lenY *= lenY;
                len += lenY * w;
            }
            void easuTap(inout float3 aC, inout float aW, float2 off, float2 dir, float2 len, float lob, float clp, float3 c) {
                float2 v = float2(off.x * dir.x + off.y * dir.y, off.x * (-dir.y) + off.y * dir.x);
                v *= len;
                float d2 = min(v.x * v.x + v.y * v.y, clp);
                float wB = 0.4 * d2 - 1.0;
                float wA = lob * d2 - 1.0;
                wB *= wB;
                wA *= wA;
                wB = 1.5625 * wB - 0.5625;
                float w = wB * wA;
                aC += c * w;
                aW += w;
            }
            half4 main(float2 p) {
                float2 pp = p / scale - float2(0.5, 0.5);
                float2 fp = floor(pp);
                pp -= fp;
                float3 b = texel(fp, float2(0.0, -1.0)); float3 c = texel(fp, float2(1.0, -1.0));
                float3 e = texel(fp, float2(-1.0, 0.0)); float3 f = texel(fp, float2(0.0, 0.0));
                float3 g = texel(fp, float2(1.0, 0.0));  float3 h = texel(fp, float2(2.0, 0.0));
                float3 i = texel(fp, float2(-1.0, 1.0)); float3 j = texel(fp, float2(0.0, 1.0));
                float3 k = texel(fp, float2(1.0, 1.0));  float3 l = texel(fp, float2(2.0, 1.0));
                float3 n = texel(fp, float2(0.0, 2.0));  float3 o = texel(fp, float2(1.0, 2.0));
                float bL = lum(b); float cL = lum(c); float eL = lum(e); float fL = lum(f); float gL = lum(g); float hL = lum(h);
                float iL = lum(i); float jL = lum(j); float kL = lum(k); float lL = lum(l); float nL = lum(n); float oL = lum(o);
                float2 dir = float2(0.0, 0.0);
                float len = 0.0;
                easuSet(dir, len, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);
                easuSet(dir, len, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);
                easuSet(dir, len, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);
                easuSet(dir, len, pp.x * pp.y, gL, jL, kL, lL, oL);
                float dirR = dir.x * dir.x + dir.y * dir.y;
                bool zro = dirR < (1.0 / 32768.0);
                dirR = inversesqrt(max(dirR, 0.00001));
                dirR = zro ? 1.0 : dirR;
                dir.x = zro ? 1.0 : dir.x;
                dir *= dirR;
                len = len * 0.5;
                len *= len;
                float stretch = (dir.x * dir.x + dir.y * dir.y) / max(abs(dir.x), abs(dir.y));
                float2 len2 = float2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
                float lob = 0.5 + ((0.25 - 0.04) - 0.5) * len;
                float clp = 1.0 / lob;
                float3 min4 = min(min(f, g), min(j, k));
                float3 max4 = max(max(f, g), max(j, k));
                float3 aC = float3(0.0, 0.0, 0.0);
                float aW = 0.0;
                easuTap(aC, aW, float2(0.0, -1.0) - pp, dir, len2, lob, clp, b);
                easuTap(aC, aW, float2(1.0, -1.0) - pp, dir, len2, lob, clp, c);
                easuTap(aC, aW, float2(-1.0, 1.0) - pp, dir, len2, lob, clp, i);
                easuTap(aC, aW, float2(0.0, 1.0) - pp, dir, len2, lob, clp, j);
                easuTap(aC, aW, float2(0.0, 0.0) - pp, dir, len2, lob, clp, f);
                easuTap(aC, aW, float2(-1.0, 0.0) - pp, dir, len2, lob, clp, e);
                easuTap(aC, aW, float2(1.0, 1.0) - pp, dir, len2, lob, clp, k);
                easuTap(aC, aW, float2(2.0, 1.0) - pp, dir, len2, lob, clp, l);
                easuTap(aC, aW, float2(2.0, 0.0) - pp, dir, len2, lob, clp, h);
                easuTap(aC, aW, float2(1.0, 0.0) - pp, dir, len2, lob, clp, g);
                easuTap(aC, aW, float2(1.0, 2.0) - pp, dir, len2, lob, clp, o);
                easuTap(aC, aW, float2(0.0, 2.0) - pp, dir, len2, lob, clp, n);
                float3 pix = min(max4, max(min4, aC / aW));
                return half4(half3(clamp(pix, 0.0, 1.0)), 1.0);
            }
        """

    /**
     * Detail Enhancement: `base` is a 3x3 range-weighted (bilateral) local mean of luminance; the pixel's luminance is
     * moved to `clamp(base + (1 + gain) * (l - base), 0, 1)` and the shift is applied to RGB. Strong edges get a tiny
     * weight so hot spots do not ring. `gain` = 3 * strength matches the CPU path (`DetailEnhance.GAIN`).
     */
    const val DDE = """
            uniform shader src;
            uniform float gain;
            float lum(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }
            half4 main(float2 p) {
                float3 c = src.eval(p).rgb;
                float l = lum(c);
                float sum = 0.0;
                float wsum = 0.0;
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) {
                        float ln = lum(src.eval(p + float2(float(i), float(j))).rgb);
                        float d = (ln - l) / 0.12;
                        float w = 1.0 / (1.0 + d * d);
                        sum += ln * w;
                        wsum += w;
                    }
                }
                float base = sum / wsum;
                float e = clamp(base + (1.0 + gain) * (l - base), 0.0, 1.0);
                return half4(half3(clamp(c + float3(e - l), 0.0, 1.0)), 1.0);
            }
        """

    /** Maps the display rect onto source texel coordinates for [detailBrush]. */
    const val PRESENT = """
            uniform shader src;
            uniform float2 origin;
            uniform float scale;
            half4 main(float2 p) { return src.eval((p - origin) / scale); }
        """

    /** FSR 1 RCAS with the reference 0.1875 lobe limit; runs on the EASU output (pixel coordinates, 1 px neighbours). */
    const val RCAS = """
            uniform shader src;
            uniform float strength;
            float3 tap(float2 p) { return src.eval(p).rgb; }
            half4 main(float2 p) {
                float3 e = tap(p);
                float3 b = tap(p + float2(0.0, -1.0));
                float3 d = tap(p + float2(-1.0, 0.0));
                float3 f = tap(p + float2(1.0, 0.0));
                float3 h = tap(p + float2(0.0, 1.0));
                float3 mn4 = min(min(b, d), min(f, h));
                float3 mx4 = max(max(b, d), max(f, h));
                float3 hitMin = mn4 / (4.0 * mx4 + 0.0001);
                float3 hitMax = (1.0 - mx4) / min(4.0 * mn4 - 4.0, -0.0001);
                float3 lobeRGB = max(-hitMin, hitMax);
                float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * strength * 2.0;
                float3 c = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
                return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
            }
        """

}
