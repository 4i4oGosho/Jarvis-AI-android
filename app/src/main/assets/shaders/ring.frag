#version 300 es
precision highp float;
in vec2 vUv;
in float vDepth;
uniform vec3 uColA, uColB;
uniform float uTime, uAlpha, uSweep, uLevel, uWidth, uRadius;
uniform int uStyle;
out vec4 o;
const float TAU = 6.2831853;

float box(float x, float w, float s) { return 1.0 - smoothstep(w, w + s, abs(x)); }

void main() {
    float a = mod(vUv.x + TAU, TAU);
    float t = a / TAU;
    float y = vUv.y;                       // across the band, -1..1
    float vis = smoothstep(0.0, 0.02, uSweep - t);
    float v = 0.0, hot = 0.0;
    if (uStyle == 0) {                     // hairline with two comet arcs
        float line = box(y, 0.10, 0.12);
        float c1 = pow(fract(t - uTime * 0.11), 9.0);
        float c2 = pow(fract(t + 0.47 - uTime * 0.11), 14.0);
        v = line * 0.42 + box(y, 0.26, 0.24) * (c1 + c2 * 0.8) * 1.7;
        hot = c1 + c2;
    } else if (uStyle == 1) {              // measuring ticks
        float k = fract(t * 120.0) - 0.5;
        float major = step(fract(t * 12.0 + 0.5 / 120.0), 0.1);
        float len = mix(0.35, 0.95, major);
        v = box(k, 0.09, 0.07) * step(-len, y) * step(y, len) * mix(0.35, 0.95, major);
        float scan = pow(fract(t + uTime * 0.07), 6.0);
        v *= 0.55 + 1.3 * scan;
        hot = scan * major;
    } else if (uStyle == 2) {              // broken armour segments
        float seg = fract(t * 9.0 + 0.13);
        float id = floor(t * 9.0 + 0.13);
        float gap = smoothstep(0.03, 0.045, seg) * (1.0 - smoothstep(0.80, 0.815, seg));
        float on = step(0.32, fract(sin(id * 12.9898) * 43758.5453));
        float edge = max(box(abs(y) - 0.86, 0.10, 0.06), 0.20);
        float hatch = 0.6 + 0.4 * step(0.5, fract(t * 260.0 + y * 1.5));
        v = gap * on * edge * mix(1.0, hatch, 0.6) * 0.85;
        hot = on * step(0.86, fract(sin(id * 78.233 + floor(uTime * 0.6)) * 4375.85)) * 0.7;
        v *= 1.0 + hot * 1.4;
    } else {                               // audio meter around the rim
        float n = 96.0;
        float k = fract(t * n) - 0.5;
        float id = floor(t * n);
        float w = 0.5 + 0.5 * sin(id * 0.37 + uTime * 3.1) * sin(id * 0.11 - uTime * 2.2);
        float h = mix(0.05, 1.0, clamp(uLevel * (0.35 + 1.1 * w), 0.0, 1.0));
        float yy = (y + 1.0) * 0.5;
        v = box(k, 0.20, 0.10) * step(yy, h) * (0.25 + 0.95 * uLevel);
        hot = uLevel * yy;
    }
    float depth = mix(0.30, 1.0, smoothstep(-1.0, 0.9, vDepth));
    vec3 col = mix(uColA, uColB, clamp(hot, 0.0, 1.0));
    float al = v * vis * uAlpha * depth;
    o = vec4(col * al, al);
}
