#version 450
layout(location = 0) flat in vec4 color;
layout(location = 1) in vec2 at;
layout(location = 2) flat in vec3 size;
layout(location = 0) out vec4 result;
void main() {
    float away = length(vec2(at.x - clamp(at.x, 0.0, size.x), at.y));
    result = color * clamp((size.y - away) / fwidth(at.y) + 0.5, 0.0, 1.0);
}
