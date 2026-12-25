#version 300 es
precision highp float;
// Particle shell. aPos: point on the unit sphere, aSeed: 4 random numbers.
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aSeed;
uniform mat4 uProj;
uniform mat3 uRot;
uniform float uTime, uLevel, uBoot, uSpeed, uTurb, uPx, uBurst, uScale, uSwirl;
out float vA;
out float vMix;

float field(vec3 p, float t) {
    float a = sin(p.x * 3.1 + t * 1.1) * cos(p.y * 2.7 - t * 0.9) + sin(p.z * 3.7 + t * 0.7);
    float b = sin(p.y * 6.3 - t * 1.7 + a) * cos(p.z * 5.9 + t * 1.3);
    float c = sin((p.x + p.z) * 9.0 + t * 2.3 + b * 1.6);
    return a * 0.5 + b * 0.32 + c * 0.18;
}

void main() {
    vec3 p = aPos;
    // differential rotation: the equator runs ahead of the poles while thinking
    float s = uSwirl * (1.0 - abs(p.y)) * 1.4;
    float cs = cos(s), sn = sin(s);
    p.xz = mat2(cs, -sn, sn, cs) * p.xz;
    float n = field(p * 1.15, uTime * uSpeed);
    float amp = uTurb + uLevel * 0.34;
    float r = 1.0 + n * amp + uLevel * 0.10;
    // a few particles drift off the shell
    float loose = step(0.93, aSeed.x);
    r += loose * (0.10 + 0.55 * aSeed.y) * (0.6 + 0.4 * sin(uTime * (0.4 + aSeed.z) + aSeed.w * 6.28));
    // inner shell gives the ball volume
    float inner = step(0.72, aSeed.y) * (1.0 - loose);
    r = mix(r, r * (0.52 + 0.25 * aSeed.z), inner);
    // wake ripple
    float wave = uBurst * 3.2;
    r += 0.20 * exp(-pow((wave - (p.y + 1.0) * 0.9) * 3.2, 2.0)) * step(0.001, uBurst) * (1.0 - uBurst);
    // start-up: particles condense out of space
    float bt = clamp(uBoot * 1.7 - aSeed.w * 0.7, 0.0, 1.0);
    bt = 1.0 - pow(1.0 - bt, 3.0);
    r = mix(3.2 + aSeed.y * 4.0, r, bt);
    vec3 q = uRot * (p * r) * uScale;
    vec4 pos = uProj * vec4(q.xy, q.z - 5.0, 1.0);
    gl_Position = pos;
    float front = smoothstep(-1.15, 1.1, q.z / uScale);
    float size = mix(1.25, 3.1, front) * (0.75 + 0.6 * aSeed.z) * (1.0 + uLevel * 0.55);
    gl_PointSize = max(1.0, size * uPx * 5.0 / pos.w);
    float tw = 0.75 + 0.25 * sin(uTime * (1.5 + 3.0 * aSeed.z) + aSeed.x * 40.0);
    float rim = 1.0 - abs(q.z / uScale);                       // brighter silhouette
    vA = (0.10 + 0.62 * front * front + 0.30 * rim * rim) * tw * bt * mix(1.0, 0.55, inner);
    vMix = clamp(0.5 + n * 0.55 + uLevel * 0.35, 0.0, 1.0);
}
