package com.talkpoint;

import android.annotation.TargetApi;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;

/**
 * A piece of clear glass, as on the iPhone since iOS 26: inside it's the page itself that's seen, with as much haze over it as the person
 * likes, the same everywhere. Its edge bends what's behind it, and a fine line of light runs around it. Android 13 and later.
 *
 * How the edge bends the page, the width of that edge and of the light on it, and the slight lift of the whole come from two open
 * projects: arya3d/liquid-glass-webgpu (MIT License, Copyright (c) 2026 arya3d), where the lens was worked out, and
 * kagantemizkan/expo-android-glass-view (Apache License 2.0), which measured Apple's own clear glass. See docs/licences.md.
 * It's written anew here for one rounded shape, with the softer middle, the shadow and two pictures that turn into each other.
 *
 * [feature: glass island]
 */
@TargetApi(33)
final class Lens {

    /** at, mid and half_ are in screen pixels, like everything the island draws. */
    static final String GLASS = String.join("\n",
            "uniform shader page;                 // the page behind, nearly sharp",
            "uniform shader haze;                 // the same, softened and very small, and as bright or dark as the letters need it",
            "uniform float2 origin;               // where the softened one begins on the screen, and how large one dot of it is there",
            "uniform float2 cell;",
            "uniform float2 mid;                  // the middle of the glass",
            "uniform float2 half_;                // half its width and height",
            "uniform float corner;                // how round its corners are",
            "uniform float dp;",
            "uniform float there;                 // how much of the picture is there yet, 0 to 1",
            "uniform float pale;                  // how much of the haze lies over the page, 0 to 1",
            "uniform float lit;                   // the light on the edge, 0 to 1",
            "uniform float dark;                  // the shadow around it, 0 to 1",
            "uniform float plain;                 // how much of one plain colour there is instead when there's no picture, 0 to 1",
            "uniform float white;                 // 1: the letters are white, 0: they're dark",
            "",
            "const float QUARTER = 1.5707963;",
            "",
            "float edge(float2 p) {",
            "    float2 q = abs(p) - half_ + corner;",
            "    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - corner;",
            "}",
            "",
            "// The softened page is tiny. Four looks between its dots, weighed as a curve, make it as smooth as if it were large.",
            "half3 hazy(float2 at) {",
            "    float2 q = (at - origin) / cell - 0.5, f = fract(q), i = floor(q) + 0.5;",
            "    float2 f2 = f * f, f3 = f2 * f, r = 1.0 - f;",
            "    float2 a = r * r * r / 6.0, b = (4.0 - 6.0 * f2 + 3.0 * f3) / 6.0, c = (1.0 + 3.0 * f + 3.0 * f2 - 3.0 * f3) / 6.0, d = f3 / 6.0;",
            "    float2 g = a + b, h = c + d, u = origin + (i - 1.0 + b / g) * cell, v = origin + (i + 1.0 + d / h) * cell;",
            "    return mix(mix(haze.eval(v).rgb, haze.eval(float2(u.x, v.y)).rgb, half(g.x)), mix(haze.eval(float2(v.x, u.y)).rgb, haze.eval(u).rgb, half(g.x)), half(g.y));",
            "}",
            "",
            "half4 main(float2 at) {",
            "    float2 p = at - mid;",
            "    float d = edge(p);",
            "    float cover = clamp(0.5 - d, 0.0, 1.0);",
            "    half4 out_ = half4(0.0);",
            "    if (cover < 1.0 && dark > 0.0) {",
            "        // Outside: a soft shadow that falls a little downwards, and a hairline, so that it has an edge on a white page.",
            "        float far = edge(p - float2(0.0, 3.0 * dp));",
            "        float hair = clamp(1.0 - abs(d - 0.5 * dp) / (0.75 * dp), 0.0, 1.0);",
            "        out_ = half4(0.0, 0.0, 0.0, half((0.17 / (1.0 + exp(clamp(1.702 * far / (8.0 * dp), -20.0, 20.0))) + 0.13 * hair) * dark * (1.0 - cover)));",
            "    }",
            "    if (cover <= 0.0) return out_;",
            "    float in_ = max(-d, 0.0);",
            "",
            "    half4 glass = half4(0.0);",
            "    if (there > 0.0) {",
            "        // Flat in the middle, where the page itself is seen. Towards the edge it turns the page over, as a drop of water does.",
            "        float band = min(20.0 * dp, min(half_.x, half_.y) * 0.6);",
            "        if (in_ < band) {",
            "            float up = sin(sqrt(clamp(in_ / band, 0.0, 1.0)) * QUARTER) * 2.0 - 1.0;",
            "            float side = sin(pow(clamp(in_ / (band * 0.25), 0.0, 1.0), 0.25) * QUARTER);",
            "            float2 look = mid + p * float2(side, up);",
            "            half4 c = page.eval(look);          // on the home screen there's nothing where the wallpaper is, and that's seen as it is",
            "            // Right at the edge the whole page is squeezed into a few dots, so there it's the soft one.",
            "            float rim = 1.0 - smoothstep(0.0, 3.0 * dp, in_);",
            "            if (rim > 0.0) c = mix(c, half4(hazy(look), 1.0) * c.a, half(rim * 0.85));",
            "            glass = c * half(1.0 - smoothstep(0.72 * band, band, in_));",
            "        }",
            "        if (pale > 0.003) glass = half4(hazy(at), 1.0) * half(pale) + glass * half(1.0 - pale);",
            "        glass = (glass * 0.982 + half4(0.018)) * half(there);      // the slightest lift, so that it's glass and not a hole",
            "    }",
            "    if (plain > 0.003) glass = half4(half3(half(mix(0.985, 0.065, white))), 1.0) * half(plain) + glass * half(1.0 - plain);",
            "",
            "    // The light: strongest where it comes in, at the top left, and where it leaves again.",
            "    float2 e = float2(1.0, 0.0);",
            "    float2 n = float2(edge(p + e) - edge(p - e), edge(p + e.yx) - edge(p - e.yx)) * 0.5;",
            "    float faces = dot(n, float2(-0.548, -0.837));",
            "    float hair = clamp(1.0 - in_ / (1.15 * dp), 0.0, 1.0);",
            "    float glow = 1.0 - smoothstep(0.0, 7.0 * dp, in_);",
            "    half light = half(lit * (hair * (0.20 + 0.62 * pow(abs(faces), 2.2)) + glow * glow * (0.05 + 0.07 * max(faces, 0.0))));",
            "    glass = half4(glass.rgb + light * (half3(1.0) - glass.rgb), glass.a + light * (1.0 - glass.a));",
            "    return glass * half(cover) + out_;",
            "}");

    private final RuntimeShader glass = new RuntimeShader(GLASS);
    private final Paint paint = new Paint();

    /** A picture of the page, already where it belongs on the screen. */
    static final class Pictures {
        final BitmapShader page, haze;
        final float x, y, cellX, cellY;
        Pictures(BitmapShader page, BitmapShader haze, float x, float y, float cellX, float cellY) { this.page = page; this.haze = haze; this.x = x; this.y = y; this.cellX = cellX; this.cellY = cellY; }
    }

    /** pic may be null: then only the light and the shadow are drawn, and something plain when that's asked for. seen: all of it, 0 to 1. */
    void draw(Canvas c, RectF s, float corner, float dp, Pictures pic, float there, float pale, float plain, boolean white, float lit, float dark, float seen) {
        if (seen <= 0) return;
        boolean picture = pic != null && there > 0;
        if (picture) { glass.setInputShader("page", pic.page); glass.setInputShader("haze", pic.haze); glass.setFloatUniform("origin", pic.x, pic.y); glass.setFloatUniform("cell", pic.cellX, pic.cellY); }
        glass.setFloatUniform("mid", s.centerX(), s.centerY());
        glass.setFloatUniform("half_", s.width() / 2, s.height() / 2);
        glass.setFloatUniform("corner", corner);
        glass.setFloatUniform("dp", dp);
        glass.setFloatUniform("there", picture ? there : 0);
        glass.setFloatUniform("pale", pale);
        glass.setFloatUniform("plain", plain);
        glass.setFloatUniform("white", white ? 1 : 0);
        glass.setFloatUniform("lit", lit);
        glass.setFloatUniform("dark", dark);
        paint.setShader(glass);
        paint.setAlpha(Math.round(255 * Math.min(1, seen)));
        float out = dark > 0 ? 26 * dp : 1;
        c.drawRect(s.left - out, s.top - out, s.right + out, s.bottom + out, paint);
    }
}
