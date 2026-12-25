#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aSeed;
uniform mat4 uProj;
uniform vec2 uTilt;
uniform float uTime, uPx, uBoot;
out float vA;
out float vMix;
void main() {
    vec3 p = vec3(aSeed.x * 2.0 - 1.0, aSeed.y * 2.0 - 1.0, aSeed.z);
    p.y = fract(p.y * 0.5 + 0.5 + uTime * 0.006 * (0.4 + aSeed.w)) * 2.0 - 1.0;
    float z = -2.2 - p.z * 9.0;
    vec3 q = vec3(p.x * -z * 0.55, p.y * -z * 0.95, z);
    q.xy += uTilt * (3.2 / -z) * 0.55;
    gl_Position = uProj * vec4(q, 1.0);
    gl_PointSize = max(1.0, uPx * (1.0 + 2.6 * aSeed.w) * 3.0 / -z);
    vMix = 0.25;
    vA = (0.22 + 0.65 * aSeed.w * aSeed.w) * (0.6 + 0.4 * sin(uTime * (0.5 + aSeed.w) + aSeed.x * 30.0)) * uBoot;
}
