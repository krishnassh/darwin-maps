layout(push_constant) uniform Push {
    mat4 matrix;
    /** What to multiply positions by, and how many of their units a dp on the ground is. */
    float scale, units;
    /** Where in the list of paints this tile's begin. */
    uint base;
    /** 0 for the edges of lines, 1 for the lines. */
    uint pass;
    /** How far above the ground to draw, in the units of the positions. */
    float lift;
};
