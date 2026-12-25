#version 300 es
precision highp float;
// Soft plasma heart of the sphere plus the energy veil around it.
in vec2 vUv;
uniform vec2 uRes, uCenter;
uniform float uTime, uLevel, uRad, uAlpha, uSpeed;
uniform vec3 uColA, uColB;
out vec4 o;
float h21(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float vn(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h21(i), h21(i + vec2(1, 0)), f.x), mix(h21(i + vec2(0, 1)), h21(i + vec2(1, 1)), f.x), f.y);
}
float fbm(vec2 p) { float s = 0.0, a = 0.5; for (int i = 0; i < 4; i++) { s += a * vn(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p; a *= 0.5; } return s; }
void main() {
    vec2 p = (vUv * uRes - uCenter) / uRad;
    float d = length(p);
    if (d > 2.6) { o = vec4(0.0); return; }
    float a = atan(p.y, p.x);
    float t = uTime * uSpeed;
    float n = fbm(vec2(a * 1.2 + t * 0.35, d * 2.2 - t * 0.6)) * 0.6 + fbm(p * 2.4 + vec2(t * 0.22, -t * 0.17)) * 0.6;
    float heart = exp(-d * d * (9.0 - 3.0 * uLevel)) * (0.46 + 0.34 * uLevel) * (0.72 + 0.5 * n);
    float veil = exp(-pow((d - 0.98) * 5.0, 2.0)) * (0.10 + 0.16 * n + 0.22 * uLevel);
    float haze = exp(-d * 1.7) * 0.16 * (0.6 + n);
    float fil = pow(max(0.0, 1.0 - abs(n - 0.62) * 7.0), 3.0) * exp(-d * d * 2.1) * (0.24 + 0.5 * uLevel);
    vec3 c = uColB * (heart + fil) + uColA * (veil + haze);
    float al = clamp(max(c.r, max(c.g, c.b)), 0.0, 1.0) * uAlpha;
    o = vec4(c * uAlpha, al);
}
