#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 o;
void main() {
    vec4 c = texture(uTex, vUv);
    float l = max(c.r, max(c.g, c.b));
    o = c * smoothstep(0.10, 0.75, l);
}
