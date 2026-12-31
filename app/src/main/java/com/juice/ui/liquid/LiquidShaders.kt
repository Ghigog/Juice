package com.juice.ui.liquid

/**
 * AGSL shader that turns the particle field into liquid.
 *
 * The field is drawn first: every particle stamps a soft blob into a RenderNode with additive
 * blending. Red = juice, blue = foam. This shader runs as a RenderEffect on that node: it thresholds
 * the field into a surface and shades it as fresh juice: an even body that deepens towards the bottom,
 * a faint play of light inside, and a thin bright line where the surface catches the light.
 */
internal object LiquidShaders {
    const val COMPOSITE = """
uniform shader field;
uniform float2 size;     // view size in px
uniform float px;        // px per dp
uniform float corner;    // glass corner radius in dp
uniform float loose;     // 1 for juice in the air: no glass around it, and solid enough to read as drops; 0 in the glass
uniform float2 down;     // the way gravity pulls, a unit vector (y is down)
uniform float shimmer;   // where the light playing in the juice has got to
uniform float3 acc;      // flavour accent
uniform float3 deep;     // flavour deep tone
uniform float3 cream;

float T(float2 p) { half4 q = field.eval(p); return float(q.r + q.b); }

half4 main(float2 p) {
    half4 s = field.eval(p);
    float t = float(s.r + s.b);
    const float th = 0.3;

    // the field over its own slope is a distance, so the edge is equally crisp however tightly the juice is packed
    float G = 2.5 * px;
    float2 slope = float2(T(p + float2(G, 0.0)) - T(p - float2(G, 0.0)), T(p + float2(0.0, G)) - T(p - float2(0.0, G))) / 5.0;
    float steep = length(slope);
    float inside = (t - th) / max(steep, 0.012);   // dp from the surface
    float e = smoothstep(-0.7, 0.7, inside);
    if (e < 0.003) { return half4(0.0); }
    float ff = smoothstep(0.2, 0.5, float(s.b) / max(t, 0.001));

    // where the juice meets the glass there is no surface to light
    float cr = corner * px;
    float2 q = abs(p - size * 0.5) - (size * 0.5 - cr);
    float wd = -(length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - cr) / px;
    float open = max(smoothstep(7.0, 16.0, wd), loose);
    float edge = smoothstep(0.012, 0.03, steep) * open;

    // light the moving surface bends into the juice
    float2 u = p / px * 0.032;
    u += 0.55 * float2(sin(u.y * 1.7 + shimmer * 1.1), sin(u.x * 1.9 - shimmer * 0.9));
    u += 0.35 * float2(sin(u.y * 3.1 - shimmer * 1.6), cos(u.x * 2.7 + shimmer * 1.3));
    float c1 = 1.0 - abs(sin(u.x * 1.3 + u.y * 0.6));
    float c2 = 1.0 - abs(sin(u.y * 1.5 - u.x * 0.5 + shimmer * 0.4));
    float glow = 0.7 * (c1 * c1 * c1 * (0.3 + c2) + c2 * c2 * c2 * (0.3 + c1)) * (1.0 - loose);

    // -1 at the top of the glass, 1 at the bottom; juice in the air has the colour of the top
    float along = mix(dot(p - size * 0.5, down) / (size.y * 0.5), -1.0, loose);
    float lit = 1.0 - smoothstep(-0.6, 0.75, along);
    float shallow = (1.0 - smoothstep(0.0, 26.0, inside)) * edge;
    float3 body = mix(acc, deep, 0.12 + 0.5 * smoothstep(-0.7, 1.0, along));
    body = mix(body, mix(acc, cream, 0.18), shallow * 0.45);
    body = mix(body, mix(acc, cream, 0.45), min(1.0, glow * 0.1 * (0.35 + 0.65 * lit)));

    // the surface: a thin bright line, brightest facing the light, and a soft dark one just under it
    float face = 0.5 + 0.5 * dot(-slope / max(steep, 0.0001), float2(-0.507, -0.862));
    float line = (1.0 - smoothstep(0.8, 2.4, inside)) * edge;
    float under = smoothstep(1.5, 3.5, inside) * (1.0 - smoothstep(4.0, 11.0, inside)) * edge;
    body = mix(body, deep, under * 0.3 * (1.0 - 0.6 * face));
    body = mix(body, float3(1.0, 0.98, 0.93), line * (0.25 + 0.7 * face * face));

    float3 froth = mix(cream, acc, 0.2) * (0.9 + 0.12 * face * edge);
    float3 col = min(mix(body, froth, ff), float3(1.0));
    float solid = max(clamp(1.0 - shallow * 0.6 - 0.4 * lit + line, 0.0, 1.0), loose);
    float a = e * mix(mix(0.86, 0.95, solid), 0.97, ff);
    return half4(half3(col * a), half(a));
}
"""
}
