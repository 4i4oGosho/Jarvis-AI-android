#version 300 es
precision highp float;
// Unit annulus strip. aRing.x = angle, aRing.y = -1 inner edge / +1 outer edge
layout(location = 0) in vec2 aRing;
uniform mat4 uProj;
uniform mat3 uRot;
uniform float uRadius, uWidth, uScale;
out vec2 vUv;
out float vDepth;
void main() {
    float r = uRadius + aRing.y * uWidth * 0.5;
    vec3 p = uRot * vec3(cos(aRing.x) * r, sin(aRing.x) * r, 0.0) * uScale;
    gl_Position = uProj * vec4(p.xy, p.z - 5.0, 1.0);
    vUv = vec2(aRing.x, aRing.y);
    vDepth = p.z / (uScale * uRadius);
}
