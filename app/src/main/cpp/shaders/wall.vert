#version 450
#extension GL_GOOGLE_include_directive : require
#include "common.glsl"
#include "paints.glsl"
// One wall of a building: a strip from the ground to the roof along one side of its outline. The outline runs so
// that the outside is to the right of it, seen on the map.
layout(location = 0) in vec2 from;
layout(location = 1) in vec2 to;
layout(location = 2) in uint style;
layout(location = 0) out vec4 color;
// Where the light comes from, on the map: the south-west, as x to the east and y to the south.
const vec2 LIGHT = vec2(-0.45, 0.89);
void main() {
    color = unpackUnorm4x8(paints[base + style].casing);
    vec2 way = to - from;
    if (color.a <= 0.0 || way == vec2(0.0)) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
    vec2 outward = normalize(vec2(way.y, -way.x));
    bool top = gl_VertexIndex >= 2;
    // Sides turned from the light are darker, and all of them darken towards the ground.
    float shade = (0.94 + 0.12 * dot(outward, LIGHT)) * (top ? 1.02 : 0.9);
    color = vec4(min(color.rgb * shade, vec3(1.0)), 1.0);
    vec2 corner = (gl_VertexIndex & 1) == 0 ? from : to;
    gl_Position = matrix * vec4(corner * scale, top ? lift : 0.0, 1.0);
}
