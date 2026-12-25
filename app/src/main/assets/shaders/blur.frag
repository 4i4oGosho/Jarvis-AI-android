#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uDir;
out vec4 o;
void main() {
    vec4 c = texture(uTex, vUv) * 0.1964825501511404;
    c += (texture(uTex, vUv + uDir * 1.411764705882353) + texture(uTex, vUv - uDir * 1.411764705882353)) * 0.2969069646728344;
    c += (texture(uTex, vUv + uDir * 3.2941176470588234) + texture(uTex, vUv - uDir * 3.2941176470588234)) * 0.09447039785044732;
    c += (texture(uTex, vUv + uDir * 5.176470588235294) + texture(uTex, vUv - uDir * 5.176470588235294)) * 0.010381362401148057;
    o = c;
}
