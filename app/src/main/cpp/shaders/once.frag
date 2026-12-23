#version 450
#extension GL_GOOGLE_include_directive : require
#include "paints.glsl"
// For see-through lines. They are drawn once per sample, so that their pieces do not darken
// where they overlap, and need sharp edges for that: the soft edge comes from the samples.
layout(location = 0) flat in vec4 color;
layout(location = 1) in vec2 at;
layout(location = 2) flat in vec3 size;
layout(location = 3) flat in uint paint;
layout(location = 0) out vec4 result;
const vec2 SAMPLES[4] = vec2[](vec2(-0.125, -0.375), vec2(0.375, -0.125), vec2(-0.375, 0.125), vec2(0.125, 0.375));
bool inside(vec2 p) {
    float along = clamp(p.x, 0.0, size.x);
    if (length(vec2(p.x - along, p.y)) > size.y) return false;
    if (paint == 0xffffffffu) return true;
    Paint d = paints[paint];
    float whole = 0.0;
    for (uint i = 0u; i < d.dashes; i++) whole += float(((i < 4u ? d.dash0 : d.dash1) >> (8u * (i & 3u))) & 255u);
    float left = mod((size.z + along) / d.dashScale, max(whole, 1.0));
    for (uint i = 0u; i < d.dashes; i++) {
        left -= float(((i < 4u ? d.dash0 : d.dash1) >> (8u * (i & 3u))) & 255u);
        if (left < 0.0) return (i & 1u) == 0u;
    }
    return true;
}
void main() {
    vec2 dx = dFdx(at), dy = dFdy(at);
    int mask = 0;
    for (int i = 0; i < 4; i++) if (inside(at + dx * SAMPLES[i].x + dy * SAMPLES[i].y)) mask |= 1 << i;
    if (mask == 0) discard;
    gl_SampleMask[0] = mask;
    result = color;
}
