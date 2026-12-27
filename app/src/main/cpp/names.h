#pragma once
#include "camera.h"
#include "tile.h"
#include <unordered_map>

/** A picture for the map: a name, an icon or a marker. Its place in the atlas is for the drawing thread. */
struct Sprite {
    int width = 0, height = 0;
    /** Four bytes a pixel, with the colours already multiplied by the opacity. */
    std::vector<uint8_t> pixels;
    int x = 0, y = 0, age = -1;
    /** The part that is not see-through, for icons: its middle and size. */
    float cx = 0, cy = 0, across = 0;
    bool square = false;
};

using Picture = std::shared_ptr<Sprite>;

/** How writing is to look, in pixels. */
struct Pen {
    float size, spacing, halo;
    int face;
    Color color, haloColor;
};

constexpr int BOLD = 1, ITALIC = 2, NARROW = 4;

/** What the system does for the map. Writing is done by Android, so that every script is shaped correctly. */
struct Host {
    virtual ~Host() = default;
    virtual float measure(const std::u16string& text, const Pen& pen) = 0;
    /** Lines are parted by '\n'. [align] is -1 for the left, 0 for the middle and 1 for the right. */
    virtual Picture paint(const std::u16string& lines, const Pen& pen, int align) = 0;
    /** One of Apple's pictures: null while it is on its way, and of no size if there is none. */
    virtual Picture picture(const std::string& name, bool dark) = 0;
    virtual Picture marker(const std::string& name) = 0;
    virtual void want(const std::vector<uint64_t>& keys) = 0;
    /** Called at the start and end of each of the map's threads. */
    virtual void enter(bool in) = 0;
};

/** A name's writing, ready for one zoom. */
struct Painted {
    int zoom = -1;
    float size = 0, width = 0, height = 0;
    std::u16string lines;
    Pen pen{};
    Picture sprites[3];
};

enum class Side : uint8_t { Center, Right, Left, Below, Above, RightUp, RightDown, LeftUp, LeftDown, Hidden };

/** A tile that is on the screen. */
struct Source {
    std::shared_ptr<const Tile> tile;
    TileId id;
    Kind kind;
};

/** A name or sign with a place on the screen. Never changes once made. */
struct Item {
    uint64_t key;
    Source source;
    const Name* name = nullptr;
    const OneWay* way = nullptr;
    double x = 0, y = 0;
    Side side = Side::Center;
    std::shared_ptr<const Painted> painted;
    Picture text, icon;
    /** Pixels of the screen for one of the icon's. */
    float iconScale = 1;
    /** From the disc's middle to where the writing starts. */
    float gap = 0;
};

/** Chooses which names fit on the screen. Lives on a thread of its own. */
class Placer {
public:
    explicit Placer(Host& host) : host(host) {}

    std::vector<Item> place(const std::vector<Source>& sources, const Camera& camera, bool dark, bool driving);

private:
    struct Grid;
    struct Candidate;
    std::vector<Candidate> candidates(const std::vector<Source>& sources, const Camera& camera, bool driving) const;
    void addSpecks(const std::vector<Candidate>& all, const Camera& camera, bool dark,
                   const std::unordered_map<uint64_t, Side>& named, Grid& grid, std::vector<Item>& out);
    bool beside(const Candidate&, Item&, const Camera&, Grid&, bool dark);
    bool along(const Candidate&, Item&, const Camera&, Grid&);
    bool shield(const Candidate&, Item&, const Camera&, Grid&, bool dark);
    std::shared_ptr<Painted> write(const Name&, const Camera&);
    void paint(Item&, int align);
    bool arrow(const Candidate&, Item&, const Camera&, Grid&, bool dark);
    Picture dot(float across, bool ring, bool dark);
    Picture pointer(float density, bool dark);
    Picture flat(const std::string& icon, const Sprite& from, Color disc, float density, bool dark);
    Picture speck(Color color, float density, bool dark);
    Host& host;
    std::unordered_map<uint64_t, Side> before;
    std::unordered_map<int, Picture> dots;
    Picture pointers[2];
    std::unordered_map<std::string, Picture> flats;
    std::unordered_map<uint64_t, Picture> specks;
};

/** Corners of sprites on their way to the chip. */
struct Corner {
    float x, y, u, v, alpha;
};

/** Packs sprites into one texture, so that they are drawn all at once. */
struct Atlas {
    static constexpr int WIDTH = 2048, HEIGHT = 4096;
    /** Goes up when everything in it has been thrown away. */
    int age = 0;
    std::vector<Picture> fresh;
    /** Makes sure that a sprite has a place, and its pixels are on their way. */
    void add(const Picture& sprite);

    void clear() {
        age++;
        x = y = row = 0;
        fresh.clear();
    }

private:
    int x = 0, y = 0, row = 0;
};

/** What is on the screen, fading in and out. For the drawing thread. */
class Names {
public:
    void show(std::vector<Item> items);

    void clear() { shown.clear(); }

    /** Returns whether anything is still fading. */
    bool draw(const Camera&, float seconds, Atlas&, std::vector<Corner>& out);
    /** The place at a point of the screen, or null. */
    const Item* at(float x, float y, const Camera&) const;
    static void quad(const Sprite&, float x, float y, float w, float h, float alpha, std::vector<Corner>& out,
                     float degrees = 0);

private:
    struct Shown {
        Item item;
        float alpha = 0;
        bool wanted = true;
    };

    void ribbon(const Shown&, const Camera&, std::vector<Corner>& out);
    std::unordered_map<uint64_t, Shown> shown;
};
