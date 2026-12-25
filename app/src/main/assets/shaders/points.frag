#version 300 es
precision mediump float;
in float vA;
in float vMix;
uniform vec3 uColA, uColB;
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float d = dot(c, c);
    if (d > 1.0) discard;
    float g = exp(-d * 3.2);
    vec3 col = mix(uColA, uColB, vMix);
    o = vec4((col + vec3(0.35) * exp(-d * 9.0)) * g * vA, g * vA);
}
