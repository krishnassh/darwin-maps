#version 450
#extension GL_GOOGLE_include_directive : require
#include "common.glsl"
#include "paints.glsl"
// Each piece of a line is a box with round ends, so that pieces join without a gap. Widths are
// in dp on the ground, which makes roads narrow into the distance.
layout(location = 0) in vec2 from;
layout(location = 1) in vec2 to;
layout(location = 2) in uint style;
layout(location = 3) in float start;
layout(location = 0) flat out vec4 color;
layout(location = 1) out vec2 at;
/** Length, half of the width, and how far along its line this piece begins. */
layout(location = 2) flat out vec3 size;
layout(location = 3) flat out uint paint;
void main() {
    Paint p = paints[base + style];
    color = unpackUnorm4x8(pass == 0 ? p.casing : p.fill);
    float width = pass == 0 ? p.casingWidth : p.width;
    if (color.a <= 0.0 || width <= 0.0 || (pass == 0 && p.casingWidth <= p.width)) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        at = vec2(0.0); size = vec3(0.0); paint = 0;
        return;
    }
    // Thinner than a pixel it would break up, so it gets fainter instead.
    color.a *= min(1.0, width / 0.5);
    width = max(width, 0.5);
    color.rgb *= color.a;
    vec2 a = from * scale, way = to * scale - a;
    float l = length(way);
    way = l > 0.0 ? way / l : vec2(1.0, 0.0);
    float reach = width * 0.5 + 1.0;
    float side = (gl_VertexIndex & 1) == 0 ? -1.0 : 1.0, end = gl_VertexIndex < 2 ? -1.0 : 1.0;
    size = vec3(l / units, width * 0.5, start / units);
    at = vec2(end < 0.0 ? -reach : size.x + reach, side * reach);
    gl_Position = matrix * vec4(a + (way * at.x + vec2(-way.y, way.x) * at.y) * units, lift, 1.0);
    paint = pass == 1 && p.dashes > 0 ? base + style : 0xffffffffu;
}
