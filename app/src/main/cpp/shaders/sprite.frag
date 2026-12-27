#version 450
layout(set = 1, binding = 0) uniform sampler2D picture;
layout(location = 0) in vec2 place;
layout(location = 1) in float alpha;
layout(location = 0) out vec4 result;
void main() { result = texture(picture, place) * alpha; }
