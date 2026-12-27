#version 450
#extension GL_GOOGLE_include_directive : require
#include "common.glsl"
#include "paints.glsl"
layout(location = 0) in vec2 at;
layout(location = 1) in uvec2 style;
layout(location = 0) flat out vec4 color;
void main() {
    color = unpackUnorm4x8(paints[base + style.x].fill);
    color.rgb *= color.a;
    gl_Position = color.a > 0.0 ? matrix * vec4(at * scale, lift, 1.0) : vec4(2.0, 2.0, 2.0, 1.0);
}
