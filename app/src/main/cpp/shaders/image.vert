#version 450
#extension GL_GOOGLE_include_directive : require
#include "common.glsl"
layout(location = 0) in vec2 at;
layout(location = 0) out vec2 place;
void main() {
    place = at * scale / 8192.0;
    gl_Position = matrix * vec4(at * scale, 0.0, 1.0);
}
