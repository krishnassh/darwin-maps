#version 450
#extension GL_GOOGLE_include_directive : require
#include "common.glsl"
layout(location = 0) in vec2 at;
layout(location = 1) in vec2 where;
layout(location = 2) in float opacity;
layout(location = 0) out vec2 place;
layout(location = 1) out float alpha;
void main() {
    // In pixels of the screen, whose size is in the scale and units.
    gl_Position = vec4(at / vec2(scale, units) * 2.0 - 1.0, 0.0, 1.0);
    place = where;
    alpha = opacity;
}
