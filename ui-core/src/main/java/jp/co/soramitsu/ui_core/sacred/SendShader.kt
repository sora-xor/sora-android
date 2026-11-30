package jp.co.soramitsu.ui_core.sacred

/**
 * The send status scene, drawn per pixel: three discs of mother of pearl, each with a channel that fills with
 * cut red glass as its step is done, under a token that lifts, lands and sends a ripple through them.
 * Generated from the same Metal source as the iOS app's SacredSendShader.swift. Do not edit by hand.
 */
internal const val SEND_SHADER = """
uniform float4 view;
uniform float4 lamp;
uniform float4 ring0;
uniform float4 ring1;
uniform float4 ring2;
uniform float4 flash;
uniform float4 token;
uniform float4 tint;

const float PI = 3.14159265;
const float TAU = 6.2831853;

// Heights and radii are in units of the token's radius.
const float STEP = 0.10;
const float TOKEN_THICK = 0.07;
const float INSET = 0.19;
const float HALF_WIDTH = 0.066;

float sat(float x) { return clamp(x, 0.0, 1.0); }

float ss(float a, float b, float x) {
    float t = clamp((x - a) / (b - a), 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

float hash21(float2 p) {
    float3 q = fract(float3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise2(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 w = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + float2(1.0, 0.0));
    float c = hash21(i + float2(0.0, 1.0));
    float d = hash21(i + float2(1.0, 1.0));
    return mix(mix(a, b, w.x), mix(c, d, w.x), w.y);
}

float fbm(float2 p) {
    float v = 0.0;
    float a = 0.5;
    for (int k = 0; k < 3; k++) {
        v += a * noise2(p);
        p = p * 2.03 + float2(17.1, 9.2);
        a *= 0.5;
    }
    return v;
}

float ringRadius(float i) {
    return 1.55 + 0.64 * i + 0.015 * i * i;
}

// The channel's parameters of ring i: x where the arc's head is (turns, clockwise from the top), y how much of
// the ring it fills, z how bright its bead burns, w whether its tail runs out to a point (1) or is cut round (0).
float4 channelOf(float i, float4 a, float4 b, float4 c) {
    return i < 0.5 ? a : (i < 1.5 ? b : c);
}

float backOut(float x) {
    float y = x - 1.0;
    return 1.0 + 2.2 * y * y * y + 1.2 * y * y;
}

float spreadOf(float i, float spread) {
    float start = 0.16 * (2.0 - i);
    return backOut(sat((spread - start) / (1.0 - 0.32)));
}

float discShadow(float2 p, float2 centre, float radius, float rise, float2 fall, float unit) {
    float soft = (0.02 + 1.15 * rise) * unit;
    return ss(soft, -soft, length(p - centre - fall * rise * unit) - radius);
}

// Mother of pearl, as in the launch scene: films whose depth wanders across the shell send back different
// colours, and looking or lighting it from another side is the same as another depth.
float3 pearl(float2 flow, float fibre, float2 glance, float which, float2 dirn, float wave) {
    float turnBy = 0.9 * which + 0.4;
    float grain = flow.x * cos(turnBy) + flow.y * sin(turnBy);
    float2 axis = float2(cos(1.7 * which + 0.6), sin(1.7 * which + 0.6));
    float slide = dot(glance, axis) + 0.3 * dot(glance, dirn);
    float film = 0.5 * grain + 0.23 * which + 1.1 * slide + 0.55 * wave;
    float3 hue = 0.5 + 0.5 * cos(TAU * (film + float3(0.0, 0.36, 0.58)));
    float mean = (hue.x + hue.y + hue.z) / 3.0;
    float band = 0.5 + 0.5 * sin(TAU * (0.75 * grain + 0.31 * which) + 5.0 * slide + 2.0 * wave);
    float lustre = band * (0.55 + 0.9 * fibre * band);
    float3 body = float3(0.945, 0.942, 0.938) * (0.984 + 0.052 * lustre);
    return body + (hue - mean) * (0.035 + 0.06 * min(lustre, 1.0) + 0.16 * wave);
}

float3 ringFace(float2 p, float2 centre, float radius, float3 light, float3 base, float unit) {
    float2 v = p - centre;
    float dist = length(v);
    float2 dirn = v / max(dist, 0.001);
    float rim = ss(0.06 * unit, 0.0, radius - dist);
    float dome = 0.11 * dist / max(radius, 1.0);
    float3 n = normalize(float3(dirn * (dome + 0.9 * rim * rim), 1.0));
    float lit = dot(n, light) - light.z;
    float3 h = normalize(light + float3(0.0, 0.0, 1.0));
    float glint = pow(sat(dot(n, h)), 60.0) * rim;
    return base * (1.0 + 0.38 * lit) + 0.34 * glint;
}

half4 main(float2 fragCoord) {
    float2 p = fragCoord;
    float unit = max(token.w, 1.0);
    float2 mid = view.xy * 0.5;
    float aa = 0.75;
    float lift = token.x;
    float shock = token.y;
    float3 light = normalize(float3(-0.44 + lamp.x, -0.58 + lamp.y, 0.70));
    float2 fall = -light.xy / light.z;
    float2 lean = lamp.zw;
    float3 shade = float3(0.70, 0.675, 0.66);
    float3 red = mix(float3(0.890, 0.137, 0.173), float3(0.64, 0.62, 0.605), tint.w);
    float3 glow = mix(tint.xyz, float3(0.70, 0.68, 0.66), tint.w);

    float2 at = (p - mid) / unit;
    float warp = fbm(at * 0.6 + float2(3.1, 1.7));
    float2 flow = float2(fbm(float2(at.x * 0.4, at.y * 1.3) + 2.0 * warp),
                         fbm(float2(at.x * 1.3 + 7.0, at.y * 0.4 - 3.0) + 2.0 * warp)) * 2.8 - 1.4;
    float2 glance = lamp.xy * 2.0 + lean * 0.8;

    // The ripple that runs out from where the token lands.
    float away = length(at);
    float ripple = 0.0;
    if (shock > 0.0 && shock < 1.0) {
        float eased = 1.0 - (1.0 - shock) * (1.0 - shock);
        float x = (away - 4.1 * eased) / (0.22 + 0.34 * eased);
        ripple = exp(-x * x) * (1.0 - shock);
    }

    float top = 3.0 * STEP * ss(0.0, 0.55, token.z);
    float tokenRise = TOKEN_THICK + 1.15 * lift;
    float3 col = float3(0.0, 0.0, 0.0);
    float alpha = 0.0;

    // The page, then each disc from the outermost in.
    for (int n = 0; n < 4; n++) {
        float i = 3.0 - float(n);
        float here = 0.0;
        float2 centre = mid;
        float radius = 0.0;
        float cover = 1.0;
        float3 surface = float3(0.0, 0.0, 0.0);
        if (n > 0) {
            float spread = spreadOf(i, token.z);
            here = (3.0 - i) * STEP * ss(0.0, 0.55, spread);
            centre = mid + lean * (here - top) * unit;
            radius = ringRadius(i) * spread * unit;
            cover = ss(aa, -aa, length(p - centre) - radius) * step(0.002, spread);
            if (cover > 0.0) {
                float2 off = p - centre;
                float dist = length(off);
                float2 dirn = off / max(dist, 0.001);
                float along = 0.7 * i + 0.5;
                float2 grainAt = float2(at.x * cos(along) + at.y * sin(along), at.y * cos(along) - at.x * sin(along));
                float fibre = noise2(float2(grainAt.x * 0.9, grainAt.y * 16.0) + 5.0 * i + 1.5 * flow);
                float3 shell = pearl(flow, fibre, glance, i, dirn, ripple);
                surface = ringFace(p, centre, radius, light, shell, unit);
                surface += 0.10 * ripple;

                // The channel let into the disc near its rim: in shadow under its upper-left bank, catching
                // the lamp on the other, and filled with cut red glass as far as its step has come.
                float4 channel = channelOf(i, ring0, ring1, ring2);
                float shine = channelOf(i, float4(flash.x), float4(flash.y), float4(flash.z)).x;
                float middle = radius - INSET * spread * unit;
                float across = (dist - middle) / (HALF_WIDTH * unit);
                float soft = aa / (HALF_WIDTH * unit);
                float inside = ss(1.0 + soft, 1.0 - soft, abs(across));
                float bank = dot(dirn, normalize(light.xy));
                float3 bed = surface * (0.90 - 0.10 * ss(0.2, 1.0, across * -bank) + 0.05 * ss(0.2, 1.0, across * bank));
                surface = mix(surface, bed, inside);
                surface += 0.16 * exp(-abs(abs(across) - 1.25) * 3.5) * sat(-bank * across) * (1.0 - inside);
                surface *= 1.0 - 0.05 * exp(-abs(abs(across) - 1.2) * 4.0) * sat(bank * across) * (1.0 - inside);

                // Turns clockwise from the top; the arc ends at its head.
                float turn = fract(atan(dirn.x, -dirn.y) / TAU + 1.0);
                float head = channel.x;
                float span = channel.y;
                float back = fract(head - turn + 1.0);
                float closed = ss(0.94, 1.0, span);
                float drawn = step(0.001, span);
                // The tail runs out to a point, it does not fade: red thinned over white would be pink.
                float along2 = back / max(span, 0.001);
                float taper = mix(1.0, pow(sat(1.0 - along2), 0.6), channel.w * (1.0 - closed));
                float thin = ss(1.0 + soft, 1.0 - soft, abs(across) / max(taper, 0.02));
                float onArc = max(step(back, span) * thin, closed * inside) * drawn;
                float cap = ss(HALF_WIDTH + aa / unit, HALF_WIDTH - aa / unit, length(p - (centre + float2(sin(TAU * (head - span)), -cos(TAU * (head - span))) * middle)) / unit);
                onArc = max(onArc, cap * (1.0 - channel.w) * drawn);
                // Ahead of the head the arc ends in a round cap.
                float2 headAt = centre + float2(sin(TAU * head), -cos(TAU * head)) * middle;
                float fromHead = length(p - headAt) / unit;
                onArc = max(onArc, ss(HALF_WIDTH + aa / unit, HALF_WIDTH - aa / unit, fromHead) * drawn);
                float curve = sqrt(max(1.0 - across * across * 0.85, 0.0));
                float3 stain = mix(red, glow, flash.w * (1.0 - closed));
                float3 glass = stain * (0.78 + 0.26 * curve + 0.20 * bank * across);
                float streak = (across - 0.42 * sign(bank)) * 4.5;
                glass += float3(1.0, 0.82, 0.80) * 0.36 * exp(-streak * streak) * sat(abs(bank) * 1.1 - 0.15);
                glass += float3(0.22, 0.06, 0.04) * sat(-across * bank) * 0.8;
                // A ring that has just closed burns white along its middle and stays red at its banks.
                glass = mix(glass, float3(1.0, 0.975, 0.955), shine * exp(-across * across * 5.5));
                surface = mix(surface, glass, inside * onArc);

                // The bead's own light, on the glass and on the shell round it.
                float bead = channel.z;
                surface += glow * bead * (0.55 * exp(-fromHead * fromHead * 60.0) + 0.16 * exp(-fromHead * fromHead * 9.0));
                surface += float3(1.0, 0.93, 0.90) * bead * 0.75 * exp(-fromHead * fromHead * 420.0);
                surface += float3(0.10, 0.075, 0.06) * shine * exp(-abs(across) * 0.45) * (1.0 - inside);
                // A closed channel throws a little of its red on the shell.
                surface = mix(surface, surface * float3(1.0, 0.93, 0.925), 0.5 * closed * (1.0 - tint.w) * exp(-max(abs(across) - 1.0, 0.0) * 1.6) * (1.0 - inside));
            }
        }
        if (cover <= 0.0) { continue; }

        float dark = 0.0;
        float bounce = 0.0;
        float contact = 0.0;
        float j = i - 1.0;
        if (j >= -0.5) {
            float spreadJ = spreadOf(j, token.z);
            float above = (3.0 - j) * STEP * ss(0.0, 0.55, spreadJ);
            float2 centreJ = mid + lean * (above - top) * unit;
            float radiusJ = ringRadius(j) * spreadJ * unit;
            float rise = max(above - here, 0.0);
            float grown = step(0.002, spreadJ);
            dark = discShadow(p, centreJ, radiusJ, rise, fall, unit) * sat(rise / STEP) * grown;
            bounce = discShadow(p, centreJ, radiusJ, rise, -fall, unit) * sat(rise / STEP) * grown;
            contact = exp(-max(length(p - centreJ) - radiusJ, 0.0) / (0.07 * unit)) * sat(rise / STEP) * grown;
        }
        // The token's shadow, as narrow as the token is while it turns over.
        float shadowRise = max(top - here, 0.0) + tokenRise;
        float2 inShadow = p - mid - fall * shadowRise * unit;
        inShadow.x /= max(view.w, 0.06);
        float shadowSoft = (0.02 + 1.15 * shadowRise) * unit;
        float tokenDark = ss(shadowSoft, -shadowSoft, length(inShadow) - unit)
            / (1.0 + 1.4 * lift) * ss(0.2, 0.7, token.z) * ss(0.0, 0.25, view.w);

        if (n == 0) {
            // The page is not drawn here: only the shadow on it is.
            float shadow = 0.34 * dark + 0.10 * contact * (1.0 - dark);
            alpha = shadow;
            col = float3(0.23, 0.185, 0.17) * shadow;
        } else {
            surface += 0.05 * bounce * (1.0 - dark);
            surface *= mix(float3(1.0, 1.0, 1.0), shade, 0.78 * dark);
            surface *= 1.0 - 0.05 * contact;
            surface *= mix(float3(1.0, 1.0, 1.0), float3(0.80, 0.63, 0.61), 0.62 * tokenDark);
            surface = clamp(surface, 0.0, 1.0);
            col = mix(col, surface, cover);
            alpha = mix(alpha, 1.0, cover);
        }
    }

    // Flecks of shell thrown up by the landing.
    if (shock > 0.0 && shock < 1.0) {
        float t = sat(shock * 0.78);
        float flying = 1.0 - (1.0 - t) * (1.0 - t) * (1.0 - t);
        for (int k = 0; k < 16; k++) {
            float seed = float(k);
            float angle = TAU * (seed / 16.0 + 0.05 * hash21(float2(seed, 3.0)));
            float reach = 1.1 + (1.2 + 1.5 * hash21(float2(seed, 7.0))) * flying;
            float2 place = mid + float2(sin(angle), -cos(angle)) * reach * unit + float2(0.0, 0.55 * t * t) * unit;
            float spin = 9.0 * hash21(float2(seed, 11.0)) * t + seed;
            float2 q = (p - place) / unit;
            q = float2(q.x * cos(spin) + q.y * sin(spin), q.y * cos(spin) - q.x * sin(spin));
            float size = (0.07 + 0.07 * hash21(float2(seed, 13.0))) * (1.0 - 0.45 * t);
            float flake = ss(size, size * 0.6, abs(q.x) * 0.8 + abs(q.y) * (1.3 + 0.6 * sin(spin * 1.7)));
            float3 hue = 0.5 + 0.5 * cos(TAU * (0.13 * seed + 0.5 * t + float3(0.0, 0.36, 0.58)));
            float3 body = mod(seed, 4.0) < 0.5 ? red : float3(0.97, 0.965, 0.96) + (hue - 0.5) * 0.14;
            float a = flake * ss(1.0, 0.55, shock) * ss(0.0, 0.06, shock);
            col = mix(col, body, a);
            alpha = mix(alpha, 1.0, a);
        }
    }

    col += (hash21(p + fract(view.z) * 61.0) - 0.5) / 255.0 * alpha;
    return half4(float4(clamp(col, float3(0.0), float3(alpha)), alpha));
}
"""
