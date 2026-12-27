struct Paint { uint fill, casing; float width, casingWidth; uint dash0, dash1, dashes; float dashScale; };
layout(std430, set = 0, binding = 0) readonly buffer Paints { Paint paints[]; };
