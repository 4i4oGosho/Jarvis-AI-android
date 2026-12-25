#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uTex, uBloom, uBloom2;
uniform vec2 uRes, uCenter;
uniform float uBloomAmt, uOpaque, uTime, uRad;
uniform vec3 uBgTop, uBgBot, uColA;
out vec4 o;
float h(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
void main() {
    vec2 dir = (vUv * uRes - uCenter) / uRes.y;
    vec2 ca = dir * 0.0035;                                        // faint lens fringe
    vec4 s = texture(uTex, vUv);
    s.r = texture(uTex, vUv + ca).r;
    s.b = texture(uTex, vUv - ca).b;
    vec4 b = texture(uBloom, vUv) * 0.75 + texture(uBloom2, vUv) * 0.95;
    vec3 c = s.rgb + b.rgb * uBloomAmt;
    c = vec3(1.0) - exp(-c * 1.35);                                // soft shoulder, never clips to flat white
    float al = clamp(max(c.r, max(c.g, c.b)) * 1.05, 0.0, 1.0);
    if (uOpaque > 0.5) {
        float d = length((vUv * uRes - uCenter) / uRad);
        vec3 bg = mix(uBgBot, uBgTop, smoothstep(0.0, 1.0, vUv.y));
        bg += uColA * 0.055 * exp(-d * 0.62);
        bg += (h(vUv * uRes + fract(uTime)) - 0.5) / 160.0;        // dither: no banding on dark gradients
        float vig = smoothstep(1.25, 0.25, length(vUv - 0.5));
        o = vec4(bg * mix(0.65, 1.0, vig) + c, 1.0);
    } else {
        o = vec4(c, al);
    }
}
