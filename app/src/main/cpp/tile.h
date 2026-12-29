// What one of Apple's tiles holds, once read: see tile.cpp.
#pragma once
#include <cmath>
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <tuple>
#include <vector>

/** The width of a tile in its own units. */
constexpr int EXTENT = 8192;

enum Kind : uint8_t { LAND, ROAD, PLACE, BUILDING, SATELLITE };

/** A tile's name in one number. */
struct Key {
    Kind kind;
    bool dark;
    int z, x, y;

    uint64_t packed() const {
        return uint64_t(kind) << 46 | uint64_t(dark) << 45 | uint64_t(z) << 40 | uint64_t(x) << 20 | uint64_t(y);
    }
};

/** A colour as four bytes, red lowest. */
using Color = uint32_t;

constexpr Color rgba(uint32_t rgb, uint32_t a = 255) {
    return (rgb >> 16 & 0xff) | (rgb & 0xff00) | (rgb & 0xff) << 16 | a << 24;
}

/** What kind of road a line is to a driver. */
constexpr uint8_t ROAD_NONE = 0, ROAD_STREET = 1, ROAD_MAIN = 2, ROAD_HIGHWAY = 3, ROAD_FERRY = 4;

/** How a road, border or area looks at one zoom. */
struct Look {
    int zoom = 0;
    bool shown = false;
    Color fill = 0, casing = 0;
    float width = 0, casingWidth = 0;
    /** Roads are drawn by layer, and in a layer by order. */
    int layer = 0, order = 0;
    uint8_t road = ROAD_NONE;
    /** Lengths of strokes and gaps in dp, by turns. Empty for a whole line. */
    std::vector<float> dash;
};

/** How tall buildings stand on a tilted map, in metres. Apple's tiles don't say how tall each one is. */
constexpr double BUILDING_HEIGHT = 9;

/** How much of a building's walls shows beside its roof, in dp: more the closer it is. */
inline float wallWidth(float zoom) {
    return std::clamp(1.2f * std::exp2(zoom - 16), .9f, 5.f);
}

struct Style {
    std::vector<Look> looks;
    /** The look for a zoom, and with [next] the one after it, to go between them. */
    const Look& at(int zoom) const;
};

struct AreaCorner {
    int16_t x, y;
    uint16_t style, none;
};

struct Segment {
    int16_t x0, y0, x1, y1;
    uint32_t style;
    float along;
};

/** Segments that share a style. */
struct Run {
    uint32_t style, first, count;
};

/** How a name looks at one zoom. */
struct NameLook {
    int zoom = 0;
    /** Height of the writing, width of the pale edge and space between letters, in dp. */
    float size = 10, halo = 0, spacing = 0;
    Color color = 0, haloColor = 0;
    /** Whether it is written in the colour of its icon, and whether someone driving looks for it. */
    bool tinted = false, forDrivers = true;
    bool bold = false, italic = false, narrow = false;
    /** The size of a town's dot in dp, or 0 for none. */
    float dot = 0;
    /** The name of the picture beside it, or empty. */
    std::string icon;
};

struct Sprite;
struct Painted;

struct Name {
    std::u16string text;
    /** One point, or more for writing along a line: x and y in tile units. */
    std::vector<float> line;
    /** The zoom from which it is shown. Apple's fraction puts names of one zoom in order. */
    float from = 0;
    bool ranked = false;
    std::vector<NameLook> looks;
    const NameLook& at(int zoom) const;
    /** Used by the label thread alone. */
    mutable std::shared_ptr<Painted> painted;
};

struct Shield {
    /** The number of the road. */
    std::u16string text;
    float x, y;
};

/** The middle of a block of a one-way street, the way to go, and how long the block is. */
struct OneWay {
    float x, y, dx, dy, length;
};

/** A tile's shapes, before they are handed to the graphics chip. */
struct Shapes {
    std::vector<AreaCorner> corners;
    std::vector<uint32_t> indices;
    std::vector<Segment> segments;
};

struct Tile {
    std::vector<Style> areaStyles, lineStyles;
    std::vector<Run> runs;
    std::vector<Name> names;
    std::vector<Shield> shields;
    std::vector<OneWay> oneWays;
};

/** Takes Apple's stylesheet, without which no tile can be read. Returns false if it makes no sense. */
bool loadStyle(const uint8_t* data, size_t size);

/** Reads a tile, or returns null if it is damaged. Never reads outside [data]. */
std::shared_ptr<Tile> decode(const uint8_t* data, size_t size, Key key, Shapes& shapes);
