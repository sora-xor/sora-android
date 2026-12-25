package jp.co.soramitsu.ui_core.lit

/**
 * The Wallet home's hero, drawn per pixel: the SORA mark, a disc of cut red glass with 天 let into it in white, on a
 * stack of discs of mother of pearl. Two of them are charts, with pieces of dyed shell let into their white: the outer
 * one shows what is held, the inner one the networks it is held on. Round them plain rings go on to the edges of the
 * header. The shell is the launch scene's.
 * Generated from the iOS app's Metal source (PearlChartShader.swift), so the two apps draw the same scene.
 * Do not edit by hand.
 */
internal const val PEARL_CHART_SHADER = """
uniform float4 view;
uniform float4 center;
uniform float4 pose;
uniform float4 state;
uniform float4 info;
uniform float4 bands;
uniform float4 discs;
uniform float4 ripples;
uniform float4 groupArcs[12];
uniform float4 groupInks[12];
uniform float4 networkArcs[4];
uniform float4 networkInks[4];

const float PI = 3.14159265;
const float TAU = 6.2831853;

// Lengths are in points. STEP is how far each disc stands above the one it lies on.
const float STEP = 3.4;
const float WIDTH = 25.0;
const float WIDENING = 1.0;
const float CORNER = 2.6;
const float GAP = 2.2;
// A disc the ripple lifts comes nearer, and looks that much wider.
const float SWELL = 0.032;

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
    float2 w = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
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
        // Turned from octave to octave, so the lattice under the noise never shows.
        p = float2(1.62 * p.x + 1.22 * p.y, 1.62 * p.y - 1.22 * p.x) + float2(17.1, 9.2);
        a *= 0.5;
    }
    return v;
}

float backOut(float x) {
    float y = x - 1.0;
    return 1.0 + 2.2 * y * y * y + 1.2 * y * y;
}

float angleFrom(float theta, float start) {
    return fract((theta - start) / TAU) * TAU;
}

float discRadius(float i, float4 radii) {
    if (i < 0.5) return radii.x;
    if (i < 1.5) return radii.y;
    if (i < 2.5) return radii.z;
    // From the base outwards the rings go on for as far as the header does, each a little wider than the last.
    float k = max(i - 3.0, 0.0);
    return radii.w + k * (WIDTH + WIDENING * k);
}

// How far disc i has come out from under the mark. The outer ones leave first, as a ripple does.
float discSpread(float i, float rise) {
    float start = 0.05 * max(5.0 - i, 0.0);
    float end = min(0.76 + 0.04 * i, 1.0);
    return backOut(sat((rise - start) / (end - start)));
}

// The pulse that runs out from the mark while balances are read. It dies away on the outer rings.
float pulseAt(float index, float clock) {
    if (clock < 0.0) return 0.0;
    float head = fract(clock / 1.9) * 14.0 - 2.5;
    float x = head - index;
    return exp(-x * x * 0.9) * ss(0.0, 0.2, clock) * ss(11.0, 7.0, index);
}

// A wave that runs out once, from the mark to the header's edge: how far it lifts what lies `at` this far out. The
// shell sinks a little behind the crest.
float rippleLift(float at, float4 waves) {
    float a = (waves.x - at) / 30.0;
    float b = (waves.z - at) / 30.0;
    return waves.y * (exp(-a * a) - 0.38 * exp(-(a - 1.7) * (a - 1.7)))
        + waves.w * (exp(-b * b) - 0.38 * exp(-(b - 1.7) * (b - 1.7)));
}

// x: the light on the crest, a narrow band of it; y: how steeply the shell rises there, outwards.
float2 rippleCrest(float at, float4 waves) {
    float a = (waves.x - at) / 15.0;
    float b = (waves.z - at) / 15.0;
    float ca = waves.y * exp(-a * a);
    float cb = waves.w * exp(-b * b);
    return float2(ca + cb, a * ca + b * cb);
}

// The shell's films at a point: the colours they send back (mean taken out) and how bright the silk is.
float4 films(float2 flow, float fibre, float2 glance, float which, float2 dirn, float wave) {
    float turnBy = 0.9 * which + 0.4;
    float grain = flow.x * cos(turnBy) + flow.y * sin(turnBy);
    float2 axis = float2(cos(1.7 * which + 0.6), sin(1.7 * which + 0.6));
    float slide = dot(glance, axis) + 0.3 * dot(glance, dirn);
    float depth = 0.5 * grain + 0.23 * which + 1.1 * slide + 0.25 * wave;
    float3 hue = 0.5 + 0.5 * cos(TAU * (depth + float3(0.0, 0.36, 0.58)));
    float mean = (hue.x + hue.y + hue.z) / 3.0;
    float band = 0.5 + 0.5 * sin(TAU * (0.75 * grain + 0.31 * which) + 5.0 * slide + 2.0 * wave);
    float lustre = band * (0.55 + 0.9 * fibre * band);
    return float4(hue - mean, min(lustre, 1.25));
}

// White shell, as the launch rings are. On a dark page it is the dark shell of the same family.
float3 whiteShell(float4 f, float dark) {
    float3 day = float3(0.945, 0.942, 0.938) * (0.984 + 0.052 * f.w) + f.xyz * (0.03 + 0.06 * min(f.w, 1.0));
    float3 night = float3(0.205, 0.205, 0.222) * (0.86 + 0.34 * f.w) + f.xyz * (0.05 + 0.10 * min(f.w, 1.0));
    return mix(day, night, dark);
}

// Dyed shell: the ink is what the eye reads from a distance, and the films play inside it.
float3 dyedShell(float3 ink, float4 f, float fibre) {
    float l = f.w;
    // Undyed grey (what is left over) keeps more of its own quiet colour than the dyed pieces do.
    float dye = max(ink.x, max(ink.y, ink.z)) - min(ink.x, min(ink.y, ink.z));
    float3 hue = f.xyz * (0.45 + 0.55 * sat(dye * 3.0));
    float3 white = float3(0.975, 0.968, 0.960) + hue * 0.09;
    float3 col = mix(ink, white, 0.07) * (0.93 + 0.14 * l);
    // Where the silk turns to the light it sends back white and the films' colours instead of the dye.
    float silk = 0.10 * l + 0.36 * l * l * (0.45 + 0.75 * fibre);
    col = mix(col, white, min(silk, 0.50));
    col += hue * (0.02 + 0.10 * l * l);
    return col;
}

float boxMask(float2 p, float2 c, float2 h, float aa) {
    float2 q = abs(p - c) - h;
    return ss(aa, -aa, max(q.x, q.y));
}

float legMask(float2 p, float2 through, float2 along, float aa) {
    float2 v = p - through;
    float across = abs(v.x * along.y - v.y * along.x) - 0.0857;
    float before = -(v.x * along.x + v.y * along.y) - 0.13;
    return ss(aa, -aa, max(across, before));
}

float tenMark(float2 p, float aa) {
    float m = boxMask(p, float2(0.0045, -0.418), float2(0.6135, 0.082), aa);
    m = max(m, boxMask(p, float2(0.0045, -0.082), float2(0.6135, 0.082), aa));
    m = max(m, boxMask(p, float2(0.0045, -0.25), float2(0.0865, 0.25), aa));
    m = max(m, legMask(p, float2(-0.036, 0.086), float2(-0.5547, 0.8321), aa));
    m = max(m, legMask(p, float2(0.05, 0.086), float2(0.5547, 0.8321), aa));
    return m * ss(1.0 + aa, 1.0 - aa, length(p));
}

// An arc of a ring as a piece of shell with rounded corners. x: distance to its edge (negative inside);
// y, z: which way its edge lies (outwards, and along the ring).
float3 piece(float r, float theta, float mid, float halfWidth, float start, float sweep) {
    float dr = abs(r - mid) - halfWidth;
    float side = r > mid ? 1.0 : -1.0;
    float dt = -1000.0;
    float way = 0.0;
    if (sweep < TAU - 0.001) {
        float off = angleFrom(theta - start + PI - 0.5 * sweep, 0.0) - PI;
        dt = (abs(off) - 0.5 * sweep) * r + 0.5 * GAP;
        way = off > 0.0 ? 1.0 : -1.0;
    }
    float qr = dr + CORNER;
    float qt = dt + CORNER;
    float outside = length(float2(max(qr, 0.0), max(qt, 0.0)));
    float d = outside + min(max(qr, qt), 0.0) - CORNER;
    float2 dirn = float2(max(qr, 0.001), max(qt, 0.001));
    if (max(qr, qt) < 0.0) dirn = qr > qt ? float2(1.0, 0.0) : float2(0.0, 1.0);
    dirn = normalize(dirn);
    return float3(d, dirn.x * side, dirn.y * way);
}

// One piece of the chart let into a ring's face. `arc`: start and sweep in radians, how much of its dye it keeps
// (1, or 0 when another piece is chosen), how far it stands up (1 when it is the chosen one).
float3 inlaid(float3 face, float4 arc, float4 ink, float2 off, float bandMid, float halfWidth, float which,
              float2 flow, float fibre, float2 look, float wave, float sheen, float bloom, float sweepIn,
              float2 fall, float3 light, float aa) {
    float dist = length(off);
    float2 dirn = off / max(dist, 0.001);
    float theta = atan(off.y, off.x);
    float away = abs(angleFrom(theta - arc.x + PI - 0.5 * arc.y, 0.0) - PI) - 0.5 * arc.y;
    if (arc.y < TAU - 0.001 && away * dist > 8.0) return face;
    float grow = arc.w;
    float wide = halfWidth + 1.3 * grow;
    float3 pc = piece(dist, theta, bandMid, wide, arc.x, arc.y);
    float2 offS = off - fall * (1.0 + 2.4 * grow);
    float3 ps = piece(length(offS), atan(offS.y, offS.x), bandMid, wide, arc.x, arc.y);
    // The pieces are laid one after the other, clockwise from the top.
    float come = angleFrom(theta, -0.5 * PI);
    float shown = sweepIn >= 1.0 ? 1.0 : ss(0.06, -0.06, come - sweepIn * (TAU + 0.12) + 0.06);
    float seat = ss(1.2 + 2.6 * grow, -1.2 - 2.0 * grow, ps.x) * ss(-aa, aa, pc.x) * shown;
    float3 under = face * (1.0 - (0.30 + 0.16 * grow) * seat * arc.z);
    float here = ss(aa, -aa, pc.x) * shown;
    if (here <= 0.0) return under;
    float4 g = films(flow * 1.15, fibre, look * 1.25, which, dirn, wave);
    g.w = min(g.w + 0.34 * sheen + 0.5 * bloom + 0.22 * grow, 1.4);
    float3 dyed = dyedShell(ink.xyz, g, fibre);
    // A cut edge all round, a faint swell over the face.
    float edge = ss(-1.5, 0.0, pc.x);
    float2 outward = normalize(dirn * pc.y + float2(-dirn.y, dirn.x) * pc.z + float2(0.0001, 0.0));
    float swell = 0.10 * (dist - bandMid) / halfWidth;
    float3 pn = normalize(float3(outward * 0.62 * edge * edge + dirn * swell, 1.0));
    float pl = dot(pn, light) - light.z;
    float spec = pow(sat(dot(pn, normalize(light + float3(0.0, 0.0, 1.0)))), 42.0);
    float3 gem = dyed * (1.0 + 0.55 * pl) + (0.30 * edge + 0.12) * spec * float3(1.0, 0.99, 0.97) + 0.05 * grow;
    // A piece that is not the chosen one gives its dye back and is plain shell.
    float3 plain = mix(under, dyed, 0.16) * (1.0 + 0.30 * pl);
    return mix(under, mix(plain, gem, arc.z), here);
}

// Nothing to chart: the place for the pieces is cut into the ring.
float3 groove(float3 face, float2 off, float bandMid, float halfWidth, float2 fall, float aa) {
    float dist = length(off);
    float2 dirn = off / max(dist, 0.001);
    float d = abs(dist - bandMid) - halfWidth;
    float cut = ss(aa, -aa, d);
    float lip = ss(-2.0, 0.0, d) * cut;
    float turned = sat(0.5 + 0.8 * dot(dirn, fall) * (dist < bandMid ? 1.0 : -1.0));
    return face * (1.0 - 0.045 * cut) * (1.0 - 0.10 * lip * turned);
}

half4 main(float2 fragCoord) {
    float scale = view.z;
    float2 frag = fragCoord / scale;
    float2 mid = center.xy;
    float unit = center.z;
    float widest = view.w;
    float dark = center.w;
    float rise = state.x;
    float sweepIn = state.y;
    float bloom = state.z;
    float clock = state.w;
    float sheenAngle = info.z;
    float sheenPower = info.w;
    float aa = 0.75 / scale;

    float2 lean = pose.xy;
    float3 light = normalize(float3(-0.44 + pose.z, -0.58 + pose.w, 0.70));
    float2 fall = -light.xy / light.z;
    float3 h = normalize(light + float3(0.0, 0.0, 1.0));

    float3 shade = mix(float3(0.36, 0.31, 0.29), float3(0.0, 0.0, 0.0), dark);
    float3 col = float3(0.0, 0.0, 0.0);
    float alpha = 0.0;
    float2 rel = frag - mid;

    // Nothing of the scene reaches past the widest disc and its shadow: it covers the header once it has spread.
    if (length(rel) < discRadius(widest, discs) * discSpread(widest, rise) + 60.0) {
        float markR = unit * (1.0 + 0.03 * pulseAt(0.0, clock));
        float markD = length(rel);
        float top = widest * STEP;

        // The disc on top here, if one covers this point whole: nothing under it needs working out.
        float uppermost = markD < markR - 1.0 ? -1.0 : 99.0;
        for (int n = 0; n < 24; n++) {
            float j = float(n);
            if (uppermost < 98.0 || j > widest + 0.5) break;
            float liftJ = rippleLift(discRadius(j, discs), ripples);
            float spreadJ = discSpread(j, rise) * (1.0 + SWELL * liftJ);
            float hereJ = (widest - j) * STEP * ss(0.0, 0.55, spreadJ) + 2.0 * pulseAt(j + 1.0, clock) + 3.0 * liftJ;
            if (length(frag - mid - lean * (hereJ - top)) < discRadius(j, discs) * spreadJ - 1.0) uppermost = j;
        }

        float2 at = rel / 46.0;
        float2 flow = float2(0.0, 0.0);
        float warp = 0.0;
        if (uppermost > -0.5) {
            float2 slant = float2(at.x * 0.89 + at.y * 0.45, at.y * 0.89 - at.x * 0.45);
            warp = fbm(float2(at.x * 0.8 - at.y * 0.4, at.y * 0.8 + at.x * 0.4) + float2(3.1, 1.7));
            flow = float2(fbm(float2(slant.x * 0.7, slant.y * 1.9) + 2.0 * warp),
                          fbm(float2(slant.x * 1.9 + 7.0, slant.y * 0.7 - 3.0) + 2.0 * warp)) * 2.8 - 1.4;
        }
        float2 glance = pose.zw * 2.0 + lean * 0.8;

        // From that disc up: the ones above it that end near here throw their shadows on it.
        float lowest = min(uppermost, widest);
        for (int n = 0; n < 5; n++) {
            float i = lowest - float(n);
            if (i < -0.5) break;
            float lift = rippleLift(discRadius(i, discs), ripples);
            float spread = discSpread(i, rise) * (1.0 + SWELL * lift);
            float wave = pulseAt(i + 1.0, clock);
            float here = (widest - i) * STEP * ss(0.0, 0.55, spread) + 2.0 * wave + 3.0 * lift;
            wave += 0.55 * lift;
            float radius = discRadius(i, discs) * spread;
            float2 off = frag - mid - lean * (here - top);
            float dist = length(off);
            // Too far inside this point to throw a shadow on it.
            if (dist > radius + 20.0) continue;
            float2 dirn = off / max(dist, 0.001);
            // Outside the chart's own discs the shell is thin and the page shows through it, more so the farther out.
            float body = i < 3.5 ? 1.0 : max(0.86 - 0.03 * (i - 4.0), 0.70);
            body *= step(0.002, spread);

            // The shadow it throws on what is under it: a soft one with the light, a tight one all round.
            float soft = i < 3.5 ? 5.7 : 4.9;
            float thrown = ss(soft, -soft, length(off - fall * (4.4 + 3.4 * lift)) - radius);
            float contact = exp(-max(dist - radius, 0.0) / 2.6);
            float sa = (0.26 * thrown + 0.10 * contact) * body;
            col = shade * sa + col * (1.0 - sa);
            alpha = sa + alpha * (1.0 - sa);

            float cover = ss(aa, -aa, dist - radius) * body;
            if (cover > 0.0) {
                float along = 0.7 * i + 0.5;
                float2 grainAt = float2(at.x * cos(along) + at.y * sin(along), at.y * cos(along) - at.x * sin(along));
                float fibre = noise2(float2(grainAt.x * 0.9 + 1.2 * warp, grainAt.y * 19.0 + 11.0 * warp) + 5.0 * i + 2.2 * flow);
                // The light that goes round the rings slides the silk with it.
                float turn = angleFrom(atan(off.y, off.x), sheenAngle);
                float ahead = (turn - PI) / 0.55;
                float behind = (turn - 0.35 * PI) / 0.4;
                float sheen = sheenPower * (exp(-ahead * ahead) + 0.45 * exp(-behind * behind));
                float2 crest = rippleCrest(dist, ripples);
                sheen += 1.1 * crest.x;
                float2 look = glance + 0.10 * sheen * dirn;
                float4 f = films(flow, fibre, look, i, dirn, wave);
                f.w = min(f.w + 0.28 * sheen + 0.5 * bloom, 1.35);
                // Lifted to the light, the shell's own colours come up.
                f.xyz *= 1.0 + 1.1 * crest.x;

                // A polished disc, very slightly domed, its rim rounded over.
                float rim = ss(2.4, 0.0, radius - dist);
                float dome = 0.11 * dist / max(radius, 1.0);
                float3 nrm = normalize(float3(dirn * (dome + 0.9 * rim * rim - 1.15 * crest.y), 1.0));
                float lit = dot(nrm, light) - light.z;
                float glint = pow(sat(dot(nrm, h)), 60.0) * rim;
                float3 face = whiteShell(f, dark) * (1.0 + mix(0.38, 0.8, dark) * lit) + mix(0.34, 0.5, dark) * glint;

                if (i > 1.5 && i < 2.5) {
                    float bandMid = bands.x * spread;
                    if (abs(dist - bandMid) < bands.y + 9.0) {
                        if (info.x < 0.5) face = groove(face, off, bandMid, bands.y, fall, aa);
                        for (int k = 0; k < 12; k++) {
                            if (float(k) > info.x - 0.5) break;
                            face = inlaid(face, groupArcs[k], groupInks[k], off, bandMid, bands.y, 6.0 + 1.31 * float(k),
                                          flow, fibre, look, wave, sheen, bloom, sweepIn, fall, light, aa);
                        }
                    }
                }
                if (i > 0.5 && i < 1.5) {
                    float bandMid = bands.z * spread;
                    if (abs(dist - bandMid) < bands.w + 9.0) {
                        if (info.y < 0.5) face = groove(face, off, bandMid, bands.w, fall, aa);
                        for (int k = 0; k < 4; k++) {
                            if (float(k) > info.y - 0.5) break;
                            face = inlaid(face, networkArcs[k], networkInks[k], off, bandMid, bands.w, 8.5 + 1.31 * float(k),
                                          flow, fibre, look, wave, sheen, bloom, sweepIn, fall, light, aa);
                        }
                    }
                }
                col = face * cover + col * (1.0 - cover);
                alpha = cover + alpha * (1.0 - cover);
            }
        }

        // ---- the mark, a disc of cut red glass with 天 let into it in white
        float thrownM = ss(6.0, -6.0, length(rel - fall * 5.0) - markR);
        float contactM = exp(-max(markD - markR, 0.0) / 2.2);
        float msa = (0.34 * thrownM + 0.14 * contactM) * alpha;
        col = mix(float3(0.42, 0.10, 0.09), float3(0.0, 0.0, 0.0), dark) * msa + col * (1.0 - msa);
        float2 q = rel / markR;
        float rad = length(q);
        float qaa = aa / markR;
        float inside = ss(qaa, -qaa, rad - 1.0);
        if (inside > 0.0) {
            float3 red = float3(0.890, 0.137, 0.173);
            float2 dirn = q / max(rad, 0.001);
            float cut = ss(0.875, 0.985, rad);
            float3 nrm = normalize(float3(dirn * (0.05 * rad + 1.0 * cut), 1.0));
            float lit = dot(nrm, light) - light.z;
            float2 toLight = normalize(light.xy);
            float across = dot(q, toLight);
            float3 glass = red * (1.0 + 0.55 * lit);
            glass += float3(0.075, 0.03, 0.03) * across * (1.0 - cut);
            glass += float3(0.16, 0.05, 0.03) * ss(0.45, 0.9, rad) * sat(-dot(dirn, toLight)) * (1.0 - cut);
            float rimLine = ss(0.035, 0.0, abs(rad - 0.885)) * sat(dot(dirn, toLight));
            glass += float3(1.0, 0.86, 0.84) * (0.34 * rimLine + 0.55 * pow(sat(dot(nrm, h)), 28.0) * cut);
            // A window's light on the polished table, sliding with the lamp.
            float2 wq = q - float2(-0.34 + 0.5 * pose.z, -0.46 + 0.5 * pose.w);
            float window = ss(0.62, 0.05, length(wq * float2(0.85, 1.5))) * ss(0.90, 0.78, rad);
            float mark = tenMark(q, qaa);
            float under = tenMark(q - fall * 0.02, qaa * 2.5 + 0.014);
            glass *= 1.0 - 0.18 * under * (1.0 - mark);
            glass += float3(1.0, 0.80, 0.78) * 0.16 * window;
            float3 inkw = float3(1.0, 1.0, 1.0) * (0.985 + 0.02 * across);
            float3 m = mix(glass, inkw, mark) + 0.10 * bloom;
            col = m * inside + col * (1.0 - inside);
            alpha = inside + alpha * (1.0 - inside);
        }
    }

    // A grain below one code value keeps the long gradients from banding.
    float grain = (hash21(fragCoord) - 0.5) / 255.0 * 1.4;
    col = clamp(col + grain * alpha, float3(0.0, 0.0, 0.0), float3(alpha, alpha, alpha));
    return half4(float4(col, alpha));
}
"""
