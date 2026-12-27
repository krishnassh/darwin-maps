#include "names.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace {

uint64_t mix(uint64_t h, uint64_t v) {
    return (h ^ v) * 0x100000001b3ull ^ h >> 29;
}

template <class S> uint64_t hash(const S& s) {
    uint64_t h = 0xcbf29ce484222325ull;
    for (auto c : s)
        h = mix(h, uint64_t(c));
    return h;
}

void world(const TileId& id, float x, float y, double& wx, double& wy) {
    wx = id.left() + x / EXTENT * id.size();
    wy = id.top() + y / EXTENT * id.size();
}

/** Finds the solid part of an icon, once: Apple's leave room for a shadow. */
void outline(Sprite& s) {
    if (s.across > 0 || !s.width)
        return;
    int l = s.width, r = -1, t = s.height, b = -1;
    auto alpha = [&](int x, int y) {
        return s.pixels[(size_t(y) * s.width + x) * 4 + 3];
    };
    for (int y = 0; y < s.height; y++)
        for (int x = 0; x < s.width; x++)
            if (alpha(x, y) > 200) {
                l = std::min(l, x);
                r = std::max(r, x);
                t = std::min(t, y);
                b = std::max(b, y);
            }
    if (r < 0) {
        l = t = 0;
        r = s.width - 1;
        b = s.height - 1;
    }
    s.cx = float(l + r + 1) / 2;
    s.cy = float(t + b + 1) / 2;
    s.across = float(std::max(r - l, b - t) + 1);
    const int in = int(s.across * .12f);
    s.square = l + in < s.width && t + in < s.height && alpha(l + in, t + in) > 200;
}

/** A name's line on the screen, reading from left to right. */
struct Path {
    std::vector<Point> points;
    float length = 0;

    Path(const Name& name, const TileId& id, const Camera& camera) {
        points.reserve(name.line.size() / 2);
        for (size_t i = 0; i + 1 < name.line.size(); i += 2) {
            double wx, wy;
            world(id, name.line[i], name.line[i + 1], wx, wy);
            points.push_back(camera.project(wx, wy));
            if (i)
                length += std::hypot(points.back().x - points[points.size() - 2].x,
                                     points.back().y - points[points.size() - 2].y);
        }
        if (points.back().x < points.front().x)
            std::reverse(points.begin(), points.end());
    }

    struct Spot {
        float x, y, dx, dy;
    };

    /** The point [at] pixels along. Past either end it goes straight on. */
    Spot on(float at) const {
        float left = at;
        for (size_t i = 1;; i++) {
            const Point &p = points[i - 1], &q = points[i];
            const float dx = q.x - p.x, dy = q.y - p.y, l = std::hypot(dx, dy);
            if (left > l && i + 1 < points.size()) {
                left -= l;
                continue;
            }
            if (l == 0)
                return {p.x, p.y, 1, 0};
            return {p.x + dx * left / l, p.y + dy * left / l, dx / l, dy / l};
        }
    }
};

} // namespace

/** The boxes already used on the screen, in a grid so that finding them is quick. */
struct Placer::Grid {
    struct Box {
        float l, t, r, b;
    };

    static constexpr float CELL = 96;
    int across, down;
    std::vector<std::vector<Box>> cells;

    Grid(int w, int h) : across(w / int(CELL) + 1), down(h / int(CELL) + 1), cells(size_t(across) * down) {}

    int cx(float x) const { return std::clamp(int(x / CELL), 0, across - 1); }

    int cy(float y) const { return std::clamp(int(y / CELL), 0, down - 1); }

    bool free(const Box& n) const {
        for (int y = cy(n.t); y <= cy(n.b); y++)
            for (int x = cx(n.l); x <= cx(n.r); x++)
                for (const Box& o : cells[y * across + x])
                    if (n.l < o.r && n.r > o.l && n.t < o.b && n.b > o.t)
                        return false;
        return true;
    }

    void take(const Box& n) {
        for (int y = cy(n.t); y <= cy(n.b); y++)
            for (int x = cx(n.l); x <= cx(n.r); x++)
                cells[y * across + x].push_back(n);
    }
};

struct Placer::Candidate {
    const Source* source;
    const Name* name = nullptr;
    const Shield* shield = nullptr;
    const OneWay* way = nullptr;
    uint64_t key = 0, same = 0;
    double x = 0, y = 0;
    Point at{};
    float rank = 0;
    bool seen = false;
};

namespace {

/** The part of a candidate's key that says where it is, with [fine] steps across the world. */
uint64_t spot(uint64_t key, double x, double y, double fine) {
    return mix(mix(key, uint64_t(int64_t(std::round(x * fine)))), uint64_t(int64_t(std::round(y * fine))));
}

} // namespace

/** All that could be shown: names, road signs and the arrows of one-way streets on the screen. */
/**
 * Whether a place is one that someone driving looks for: parking and gas, charging, hospitals' red and parks, told
 * apart by the colour of their discs. Towns and landmarks have no disc, and stay.
 */
bool forDrivers(Color disc) {
    for (uint32_t kept : {0x3b92f0, 0x65a1fd, 0x2ac59c, 0x3bb1a0, 0x47bf38, 0x3bb183, 0xff6a6c, 0xf3757b})
        if (disc == rgba(kept))
            return true;
    return !disc;
}

std::vector<Placer::Candidate> Placer::candidates(const std::vector<Source>& sources, const Camera& camera, bool driving) const {
    std::vector<Candidate> all;
    // Names are cut off at the edge rather than popping up inside it.
    const float edge = 40 * camera.density, zoom = float(camera.zoom);
    const float screenWidth = float(camera.width), screenHeight = float(camera.height);
    auto seen = [&](const Point& p, float over, float least) {
        return p.x > -over && p.x < screenWidth + over && p.y > -over && p.y < screenHeight + over && p.scale > least;
    };
    auto add = [&](Candidate& c, const Source& source, float x, float y, float over, float least) {
        world(source.id, x, y, c.x, c.y);
        c.at = camera.project(c.x, c.y);
        return seen(c.at, over, least);
    };
    auto keep = [&](Candidate& c) {
        c.seen = before.count(c.key);
        all.push_back(c);
    };
    for (const Source& source : sources) {
        for (const Name& name : source.tile->names) {
            // Apple says from which zoom each name is to be seen.
            if (name.ranked && name.from > zoom)
                continue;
            if (driving && source.kind == PLACE && !forDrivers(name.at(int(zoom)).disc))
                continue;
            // Rivers are not drawn this far out.
            const bool alongLine = name.line.size() > 2;
            if (zoom < 3 && source.kind == LAND && alongLine)
                continue;
            // Nor are states and ranges of mountains named, as in Apple's app.
            if (zoom < 3 && source.kind != ROAD && name.text.size() <= 2)
                continue;
            const auto latin = [](char16_t c) {
                return c >= u'a' && c <= u'z';
            };
            if (zoom < 5 && source.kind == LAND && alongLine && std::none_of(name.text.begin(), name.text.end(), latin))
                continue;
            const size_t middle = name.line.size() / 4 * 2;
            Candidate c{&source, &name};
            if (!add(c, source, name.line[middle], name.line[middle + 1], edge, .45f))
                continue;
            c.same = hash(name.text);
            // A name keeps its key from one zoom to the next, where it moves a little.
            c.key = spot(c.same, c.x, c.y, alongLine ? 16 / source.id.size() : 40'000);
            // Streets come between the places known from further out and those only known here.
            c.rank = name.ranked ? name.from : zoom - (name.at(int(zoom)).bold ? 1.2f : .5f);
            keep(c);
        }
        for (const Shield& s : source.tile->shields) {
            Candidate c{&source, nullptr, &s};
            c.rank = zoom - .8f;
            if (!add(c, source, s.x, s.y, 0, .5f))
                continue;
            c.same = hash(s.icon);
            c.key = spot(c.same, c.x, c.y, 1e6);
            keep(c);
        }
        if (zoom < 14)
            continue;
        const float dp = float(camera.world() * source.id.size() / EXTENT / camera.density);
        for (const OneWay& w : source.tile->oneWays) {
            if (w.length * dp < 34)
                continue;
            Candidate c{&source, nullptr, nullptr, &w};
            if (!add(c, source, w.x, w.y, 0, .6f))
                continue;
            c.same = 1;
            c.key = spot(c.same, c.x, c.y, 1e7);
            c.rank = 100;
            keep(c);
        }
    }
    return all;
}

std::vector<Item> Placer::place(const std::vector<Source>& sources, const Camera& camera, bool dark, bool driving) {
    std::vector<Candidate> all = candidates(sources, camera, driving);
    const float zoom = float(camera.zoom);

    // Those already shown go before others of nearly their rank, so that they do not flicker.
    std::sort(all.begin(), all.end(), [](const Candidate& a, const Candidate& b) {
        const float p = a.rank - (a.seen ? .15f : 0), q = b.rank - (b.seen ? .15f : 0);
        return p != q ? p < q : a.key < b.key;
    });

    Grid grid(camera.width, camera.height);
    std::vector<Item> out;
    std::unordered_map<uint64_t, Side> now;
    std::unordered_map<uint64_t, std::vector<Point>> twins;
    // Places keep their distance, less so once the map is close enough to look for one.
    std::vector<Point> icons;
    const float room = std::clamp(88 - 26 * (zoom - 16.5f), 46.f, 88.f) * camera.density;
    for (const Candidate& c : all) {
        if (now.count(c.key))
            continue;
        // The same name again only some way off.
        const float apart = (c.way ? 62 : c.name && c.name->line.size() == 2 ? 60 : 230) * camera.density;
        const bool place = c.name && c.source->kind == PLACE;
        if (place && std::any_of(icons.begin(), icons.end(),
                                 [&](const Point& o) { return std::hypot(o.x - c.at.x, o.y - c.at.y) < room; }))
            continue;
        auto& twin = twins[c.same];
        if (std::any_of(twin.begin(), twin.end(),
                        [&](const Point& o) { return std::hypot(o.x - c.at.x, o.y - c.at.y) < apart; }))
            continue;
        Item item;
        item.key = c.key;
        item.source = *c.source;
        item.name = c.name;
        item.way = c.way;
        item.x = c.x;
        item.y = c.y;
        const bool fits = c.way                     ? arrow(c, item, camera, grid, dark)
                          : c.shield                ? shield(c, item, camera, grid, dark)
                          : c.name->line.size() > 2 ? along(c, item, camera, grid)
                                                    : beside(c, item, camera, grid, dark);
        if (!fits)
            continue;
        twin.push_back(c.at);
        if (place)
            icons.push_back(c.at);
        now[c.key] = item.side;
        out.push_back(std::move(item));
    }
    if (zoom >= 15.5f)
        addSpecks(all, camera, dark, now, grid, out);
    before = std::move(now);
    return out;
}

/** Places without room for their name are small dots, once all the names have found theirs. */
void Placer::addSpecks(const std::vector<Candidate>& all, const Camera& camera, bool dark,
                       const std::unordered_map<uint64_t, Side>& named, Grid& grid, std::vector<Item>& out) {
    const float r = 3.5f * camera.density;
    for (const Candidate& c : all) {
        if (!c.name || c.source->kind != PLACE || named.count(c.key))
            continue;
        const NameLook& look = c.name->at(int(std::lround(camera.zoom)));
        const Grid::Box box{c.at.x - r, c.at.y - r, c.at.x + r, c.at.y + r};
        if (!look.disc || !grid.free(box))
            continue;
        grid.take(box);
        Item item;
        item.key = mix(c.key, 7);
        item.source = *c.source;
        item.name = c.name;
        item.x = c.x;
        item.y = c.y;
        item.icon = speck(look.disc, camera.density, dark);
        out.push_back(std::move(item));
    }
}

std::shared_ptr<Painted> Placer::write(const Name& name, const Camera& camera) {
    // As in Apple's map, writing changes its size once for each zoom, and so stays sharp.
    const int zoom = int(std::lround(camera.zoom));
    if (name.painted && name.painted->zoom == zoom)
        return name.painted;
    const NameLook& look = name.at(zoom);
    auto p = std::make_shared<Painted>();
    p->zoom = zoom;
    p->size = look.size * camera.density;
    p->pen = {p->size,
              look.spacing / 52,
              std::max(.75f, look.halo) * 1.3f * camera.density,
              (look.bold ? BOLD : 0) | (look.italic ? ITALIC : 0) | (look.narrow ? NARROW : 0),
              look.color,
              look.haloColor};
    auto wide = [&](const std::u16string& s) {
        return host.measure(s, p->pen);
    };
    const float most = (look.italic ? 5.5f : look.icon.empty() ? 7.5f : 7.2f) * p->size;
    const float whole = wide(name.text);
    p->lines = name.text;
    p->width = whole;
    int count = 1;
    if (name.line.size() == 2 && whole > most && name.text.find(u' ') != std::u16string::npos) {
        // Aim for lines of one length, rather than a full one and a scrap.
        const float aim = whole / std::ceil(whole / most);
        std::u16string line;
        p->lines.clear();
        p->width = 0;
        for (size_t at = 0; at < name.text.size();) {
            const size_t end = std::min(name.text.find(u' ', at), name.text.size());
            const auto word = name.text.substr(at, end - at);
            at = end + 1;
            if (line.empty()) {
                line = word;
                continue;
            }
            const auto longer = line + u' ' + word;
            const float then = wide(longer);
            if (then <= most && (then <= aim || then - aim < aim - wide(line))) {
                line = longer;
                continue;
            }
            p->width = std::max(p->width, wide(line));
            p->lines += line + u'\n';
            count++;
            line = word;
        }
        p->width = std::max(p->width, wide(line));
        p->lines += line;
    }
    p->height = float(count) * p->size * 1.12f;
    name.painted = p;
    return p;
}

void Placer::paint(Item& item, int align) {
    auto& p = *std::const_pointer_cast<Painted>(item.painted);
    if (p.lines.find(u'\n') == std::u16string::npos)
        align = 0;
    auto& sprite = p.sprites[align + 1];
    if (!sprite)
        sprite = host.paint(p.lines, p.pen, align);
    item.text = sprite;
}

/** A town's dot: a ring from far away, and filled closer in. */
Picture Placer::dot(float across, bool ring, bool dark) {
    auto& made = dots[int(across * 8) << 2 | int(ring) << 1 | int(dark)];
    if (made)
        return made;
    const float pale = across * .17f, r = across / 2;
    const int size = int(std::ceil(across + 2 * pale)) + 2;
    made = std::make_shared<Sprite>();
    made->width = made->height = size;
    made->pixels.resize(size_t(size) * size * 4);
    const float ink = dark ? 255 : 28, paper = dark ? 30 : 255, middle = float(size - 1) / 2;
    for (int y = 0; y < size; y++)
        for (int x = 0; x < size; x++) {
            const float away = std::hypot(float(x) - middle, float(y) - middle);
            const float inside = std::clamp(r - away + .5f, 0.f, 1.f),
                        whole = std::clamp(r + pale - away + .5f, 0.f, 1.f);
            const float hole = ring ? std::clamp(r * .5f - away + .5f, 0.f, 1.f) : 0;
            const float black = inside - hole;
            const float a = black + (whole - black) * (inside > 0 ? 1 : .75f);
            uint8_t* p = &made->pixels[(size_t(y) * size + x) * 4];
            p[0] = p[1] = p[2] = uint8_t(std::clamp(black * ink + (a - black) * paper, 0.f, 255.f));
            p[3] = uint8_t(std::clamp(a * 255, 0.f, 255.f));
        }
    return made;
}

namespace {
/** Puts a colour with some cover on a pixel that is empty so far. */
void put(uint8_t* p, float r, float g, float b, float cover) {
    p[0] = uint8_t(std::lround(r * cover));
    p[1] = uint8_t(std::lround(g * cover));
    p[2] = uint8_t(std::lround(b * cover));
    p[3] = uint8_t(std::lround(255 * cover));
}
} // namespace

/** A place that is there, but has no room for its name. */
Picture Placer::speck(Color color, float density, bool dark) {
    auto& made = specks[uint64_t(color) << 1 | dark];
    if (made)
        return made;
    made = std::make_shared<Sprite>();
    const float r = 1.6f * density, edge = r + .6f * density;
    const int size = made->width = made->height = int(std::ceil(edge * 2)) + 2;
    made->pixels.resize(size_t(size) * size * 4);
    const float middle = float(size - 1) / 2, rim = dark ? 22 : 255;
    for (int y = 0; y < size; y++)
        for (int x = 0; x < size; x++) {
            const float away = std::hypot(float(x) - middle, float(y) - middle);
            const float in = std::clamp(r - away + .5f, 0.f, 1.f),
                        whole = std::clamp(edge - away + .5f, 0.f, 1.f) * (dark ? .7f : .55f);
            auto mixed = [&](int shift) {
                return float(color >> shift & 255) * in + rim * (1 - in);
            };
            put(&made->pixels[(size_t(y) * size + x) * 4], mixed(0), mixed(8), mixed(16), std::max(in, whole));
        }
    return made;
}

/**
 * Apple's web icons are shaded, with a ring and a shadow, where its app has them flat: takes
 * the sign out of one, and puts it on a disc of one colour, sharp at this screen's density.
 */
Picture Placer::flat(const std::string& icon, const Sprite& from, Color disc, float density, bool dark) {
    auto& made = flats[icon + (dark ? "|n" : "|d") + std::to_string(disc)];
    if (made)
        return made;
    // The disc without its ring, in the picture that Apple sends.
    const float R = float(from.width) * 25 / 82;
    auto pixel = [&](float x, float y) {
        const int px = std::clamp(int(x), 0, from.width - 1), py = std::clamp(int(y), 0, from.height - 1);
        return &from.pixels[(size_t(py) * from.width + px) * 4];
    };
    // How far each pixel is from the shade that the disc has at its height.
    std::vector<float> sign(size_t(from.width) * from.height);
    float most = 0;
    for (int y = 0; y < from.height; y++) {
        const float dy = float(y) + .5f - from.cy;
        if (std::abs(dy) > R * .8f)
            continue;
        const float half = std::sqrt(R * R - dy * dy);
        const uint8_t *a = pixel(from.cx - half * .9f, float(y)), *b = pixel(from.cx + half * .9f, float(y));
        for (int x = 0; x < from.width; x++) {
            if (std::hypot(float(x) + .5f - from.cx, dy) > R * .82f)
                continue;
            const uint8_t* p = pixel(float(x), float(y));
            float sum = 0;
            for (int c = 0; c < 3; c++) {
                const float d = p[c] - (a[c] + b[c]) / 2.f;
                sum += d * d;
            }
            most = std::max(most, sign[size_t(y) * from.width + x] = std::sqrt(sum));
        }
    }
    made = std::make_shared<Sprite>();
    const float r = 8.25f * density, edge = r + (dark ? .75f * density : 0);
    const int size = made->width = made->height = int(std::ceil(edge * 2)) + 2;
    made->pixels.resize(size_t(size) * size * 4);
    made->cx = made->cy = float(size) / 2;
    made->across = 2 * r;
    const float middle = float(size) / 2, k = R / r, ink = dark ? 13 : 255, blue = dark ? 22 : 255;
    auto at = [&](float x, float y) {
        x = std::clamp(x - .5f, 0.f, float(from.width) - 1.001f);
        y = std::clamp(y - .5f, 0.f, float(from.height) - 1.001f);
        const int l = int(x), t = int(y);
        const float u = x - float(l), v = y - float(t);
        const float* s = &sign[size_t(t) * from.width + l];
        return (s[0] * (1 - u) + s[1] * u) * (1 - v) + (s[from.width] * (1 - u) + s[from.width + 1] * u) * v;
    };
    for (int y = 0; y < size; y++)
        for (int x = 0; x < size; x++) {
            const float dx = float(x) + .5f - middle, dy = float(y) + .5f - middle, away = std::hypot(dx, dy);
            const float in = std::clamp(r - away + .5f, 0.f, 1.f),
                        whole = std::max(in, std::clamp(edge - away + .5f, 0.f, 1.f) * (dark ? .8f : 0));
            float cover = 0;
            if (most > 40)
                for (int i = 0; i < 9; i++)
                    cover += at(from.cx + (dx + float(i % 3 - 1) / 3) * k, from.cy + (dy + float(i / 3 - 1) / 3) * k) /
                             most / 9;
            cover = std::clamp((cover - .08f) / .84f, 0.f, 1.f);
            // Past the disc's edge there is only the dark rim that it has by night.
            const float sheet = in * (1 - cover);
            put(&made->pixels[(size_t(y) * size + x) * 4], float(disc & 255) * sheet + ink * (1 - sheet),
                float(disc >> 8 & 255) * sheet + ink * (1 - sheet),
                float(disc >> 16 & 255) * sheet + blue * (1 - sheet), whole);
        }
    return made;
}

/** The arrow on one-way streets, pointing to the right. */
Picture Placer::pointer(float density, bool dark) {
    auto& made = pointers[dark];
    if (made)
        return made;
    made = std::make_shared<Sprite>();
    const int w = made->width = int(15 * density) + 2, h = made->height = int(6 * density) + 2;
    made->pixels.resize(size_t(w) * h * 4);
    const float ink = dark ? 150 : 148, head = 6 * density, middle = float(h) / 2, end = float(w) - 1;
    for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) {
            float cover = 0;
            for (int s = 0; s < 16; s++) {
                const float px = float(x) + (float(s % 4) + .5f) / 4;
                const float py = std::abs(float(y) + (float(s / 4) + .5f) / 4 - middle), back = end - px;
                cover += (back >= 0 && back <= head && py <= back / head * 2.7f * density) ||
                                 (back > head * .8f && px >= 1 && py <= .8f * density)
                             ? 1 / 16.f
                             : 0;
            }
            uint8_t* p = &made->pixels[(size_t(y) * w + x) * 4];
            p[0] = p[1] = uint8_t(ink * cover);
            p[2] = uint8_t((ink + 4) * cover);
            p[3] = uint8_t(255 * cover);
        }
    return made;
}

bool Placer::arrow(const Candidate& c, Item& item, const Camera& camera, Grid& grid, bool dark) {
    const float r = 9 * camera.density;
    const Grid::Box box{c.at.x - r, c.at.y - r, c.at.x + r, c.at.y + r};
    if (!grid.free(box))
        return false;
    grid.take(box);
    item.icon = pointer(camera.density, dark);
    return true;
}

bool Placer::shield(const Candidate& c, Item& item, const Camera& camera, Grid& grid, bool dark) {
    item.icon = host.picture(c.shield->icon, dark);
    if (!item.icon || !item.icon->width)
        return false;
    item.iconScale = camera.density / 2;
    const float w = float(item.icon->width) * item.iconScale / 2 + 14 * camera.density;
    const float h = float(item.icon->height) * item.iconScale / 2 + 14 * camera.density;
    const Grid::Box box{c.at.x - w, c.at.y - h, c.at.x + w, c.at.y + h};
    if (!grid.free(box))
        return false;
    grid.take(box);
    return true;
}

bool Placer::beside(const Candidate& c, Item& item, const Camera& camera, Grid& grid, bool dark) {
    const float d = camera.density, x = c.at.x, y = c.at.y;
    const NameLook& look = c.name->at(int(std::lround(camera.zoom)));
    item.painted = write(*c.name, camera);
    const float w = item.painted->width, h = item.painted->height, em = item.painted->size;
    auto fits = [&](float l, float t, float pad) {
        const Grid::Box box{l - pad, t - pad * .6f, l + w + pad, t + h + pad * .6f};
        if (!grid.free(box))
            return false;
        grid.take(box);
        return true;
    };
    const auto was = before.find(c.key);
    const Side old = was == before.end() ? Side::Hidden : was->second;

    if (look.dot > 0) {
        item.icon = dot(look.dot * d, camera.zoom < 6, dark);
        const float r = look.dot * d / 2, gap = r + 1.5f * d, up = h > em * 1.5f ? 0 : .32f * em;
        if (!grid.free({x - r, y - r, x + r, y + r}))
            return false;
        for (Side side : {old, Side::RightUp, Side::LeftUp, Side::RightDown, Side::LeftDown}) {
            if (side < Side::RightUp || side > Side::LeftDown)
                continue;
            const bool right = side == Side::RightUp || side == Side::RightDown,
                       above = side == Side::RightUp || side == Side::LeftUp;
            if (!fits(right ? x + gap : x - gap - w, y - h / 2 + (above ? -up : up), 3 * d))
                continue;
            grid.take({x - r, y - r, x + r, y + r});
            item.side = side;
            item.gap = gap;
            paint(item, right ? -1 : 1);
            return true;
        }
        return false;
    }
    if (look.icon.empty()) {
        if (!fits(x - w / 2, y - h / 2, 5 * d))
            return false;
        paint(item, 0);
        return true;
    }

    item.icon = host.picture("poi/" + std::to_string(look.zoom) + "/" + look.icon, dark);
    if (!item.icon)
        return false;
    outline(*item.icon);
    // Landmarks have big pictures, and stations square ones. Their names stand below.
    const bool below = item.icon->width > 130 || item.icon->square;
    item.iconScale = d / 3;
    if (look.disc && !below) {
        item.icon = flat(look.icon, *item.icon, look.disc, d, dark);
        item.iconScale = 1;
    }
    const float r = std::max(8 * d, item.icon->across * item.iconScale / 2);
    if (!grid.free({x - r, y - r, x + r, y + r}))
        return false;
    item.gap = r + 2 * d;
    static constexpr Side PLAIN[] = {Side::Right, Side::Left, Side::Below, Side::Above},
                          BIG[] = {Side::Below, Side::Above, Side::Right, Side::Left};
    for (int i = -1; i < 4; i++) {
        const Side side = i < 0 ? old : below ? BIG[i] : PLAIN[i];
        if (side < Side::Right || side > Side::Above)
            continue;
        const float l = side == Side::Right ? x + item.gap : side == Side::Left ? x - item.gap - w : x - w / 2;
        const float t = side == Side::Below ? y + item.gap : side == Side::Above ? y - item.gap - h : y - h / 2;
        if (!fits(l, t, 4 * d))
            continue;
        grid.take({x - r - 3 * d, y - r - 3 * d, x + r + 3 * d, y + r + 3 * d});
        item.side = side;
        paint(item, side == Side::Right ? -1 : side == Side::Left ? 1 : 0);
        return true;
    }
    return false;
}

bool Placer::along(const Candidate& c, Item& item, const Camera& camera, Grid& grid) {
    const Path path(*c.name, c.source->id, camera);
    item.painted = write(*c.name, camera);
    const float w = item.painted->width, h = item.painted->height * .55f + 2.5f * camera.density;
    if (path.length < w * .95f)
        return false;
    const float start = (path.length - w) / 2;
    const int steps = std::max(2, int(w / (1.6f * h)) + 1);
    std::vector<Grid::Box> boxes;
    float dx = 0, dy = 0;
    for (int i = 0; i <= steps; i++) {
        const auto s = path.on(start + w * float(i) / float(steps));
        // Writing can't be read round a sharp corner.
        if (i && dx * s.dx + dy * s.dy < .8f)
            return false;
        dx = s.dx;
        dy = s.dy;
        boxes.push_back({s.x - h, s.y - h, s.x + h, s.y + h});
        if (!grid.free(boxes.back()))
            return false;
    }
    for (const auto& b : boxes)
        grid.take(b);
    paint(item, 0);
    return true;
}

void Atlas::add(const Picture& sprite) {
    if (sprite->age == age || !sprite->width || sprite->width >= WIDTH || sprite->height >= HEIGHT)
        return;
    if (x + sprite->width + 1 > WIDTH) {
        x = 0;
        y += row + 1;
        row = 0;
    }
    if (y + sprite->height + 1 > HEIGHT)
        clear();
    sprite->x = x;
    sprite->y = y;
    sprite->age = age;
    x += sprite->width + 1;
    row = std::max(row, sprite->height);
    fresh.push_back(sprite);
}

void Names::show(std::vector<Item> items) {
    for (auto& [key, s] : shown)
        s.wanted = false;
    for (auto& item : items) {
        auto& s = shown[item.key];
        s.wanted = true;
        s.item = std::move(item);
    }
}

bool Names::draw(const Camera& camera, float seconds, Atlas& atlas, std::vector<Corner>& out) {
    bool fading = false;
    std::vector<Shown*> list;
    list.reserve(shown.size());
    for (auto i = shown.begin(); i != shown.end();) {
        Shown& s = i->second;
        s.alpha = std::clamp(s.alpha + (s.wanted ? seconds : -seconds) * 5, 0.f, 1.f);
        if (!s.wanted && s.alpha <= 0) {
            i = shown.erase(i);
            continue;
        }
        fading |= s.wanted ? s.alpha < 1 : true;
        list.push_back(&s);
        ++i;
    }
    // What is lower on the screen lies over what is higher.
    std::sort(list.begin(), list.end(), [](auto* a, auto* b) {
        return a->item.y != b->item.y ? a->item.y < b->item.y : a->item.key < b->item.key;
    });
    // The atlas can fill up part way, and then what was added before is no longer there.
    for (int tries = 0; tries < 2; tries++) {
        const int age = atlas.age;
        for (Shown* s : list) {
            if (s->item.icon)
                atlas.add(s->item.icon);
            if (s->item.text)
                atlas.add(s->item.text);
        }
        if (atlas.age == age)
            break;
    }
    auto ready = [&](const Picture& p) {
        return p && p->width && p->age == atlas.age;
    };
    for (Shown* s : list) {
        const Item& it = s->item;
        if (it.name && it.name->line.size() > 2) {
            if (ready(it.text))
                ribbon(*s, camera, out);
            continue;
        }
        const Point p = camera.project(it.x, it.y);
        if (ready(it.icon)) {
            const Sprite& i = *it.icon;
            const float k = it.iconScale;
            float turn = 0;
            if (it.way) {
                double wx, wy;
                world(it.source.id, it.way->x + it.way->dx * 64, it.way->y + it.way->dy * 64, wx, wy);
                const Point q = camera.project(wx, wy);
                turn = std::atan2(q.y - p.y, q.x - p.x) * 180 / float(M_PI);
            }
            // The solid part goes on the spot, whatever is around it.
            const float iw = float(i.width), ih = float(i.height);
            const float ox = i.across > 0 ? (iw / 2 - i.cx) * k : 0, oy = i.across > 0 ? (ih / 2 - i.cy) * k : 0;
            quad(i, p.x + ox, p.y + oy, iw * k, ih * k, s->alpha, out, turn);
        }
        if (!ready(it.text))
            continue;
        const float w = it.painted->width, h = it.painted->height, em = it.painted->size;
        const float up = h > em * 1.5f ? 0 : .32f * em;
        float x = p.x, y = p.y;
        switch (it.side) {
        case Side::Right:
            x += it.gap + w / 2;
            break;
        case Side::Left:
            x -= it.gap + w / 2;
            break;
        case Side::Below:
            y += it.gap + h / 2;
            break;
        case Side::Above:
            y -= it.gap + h / 2;
            break;
        case Side::RightUp:
            x += it.gap + w / 2;
            y -= up;
            break;
        case Side::RightDown:
            x += it.gap + w / 2;
            y += up;
            break;
        case Side::LeftUp:
            x -= it.gap + w / 2;
            y -= up;
            break;
        case Side::LeftDown:
            x -= it.gap + w / 2;
            y += up;
            break;
        default:
            break;
        }
        const float tw = float(it.text->width), th = float(it.text->height);
        // On whole pixels writing is sharpest.
        x = std::round(x - tw / 2) + tw / 2;
        y = std::round(y - th / 2) + th / 2;
        quad(*it.text, x, y, tw, th, s->alpha, out);
    }
    return fading;
}

/** Bends a painted name along its line. */
void Names::ribbon(const Shown& s, const Camera& camera, std::vector<Corner>& out) {
    const Sprite& sprite = *s.item.text;
    const Path path(*s.item.name, s.item.source.id, camera);
    if (path.length <= 0)
        return;
    const float w = float(sprite.width), half = float(sprite.height) / 2, start = (path.length - w) / 2;
    const int steps = std::max(1, int(w / (8 * camera.density)));
    const float v0 = float(sprite.y) / float(Atlas::HEIGHT),
                v1 = float(sprite.y + sprite.height) / float(Atlas::HEIGHT);
    Corner a{}, b{};
    for (int i = 0; i <= steps; i++) {
        const float part = float(i) / float(steps);
        const auto p = path.on(start + w * part);
        const float u = (float(sprite.x) + float(sprite.width) * part) / float(Atlas::WIDTH);
        const Corner c{p.x + p.dy * half, p.y - p.dx * half, u, v0, s.alpha},
            d{p.x - p.dy * half, p.y + p.dx * half, u, v1, s.alpha};
        if (i)
            out.insert(out.end(), {a, b, c, c, b, d});
        a = c;
        b = d;
    }
}

void Names::quad(const Sprite& s, float x, float y, float w, float h, float alpha, std::vector<Corner>& out,
                 float degrees) {
    const float u0 = float(s.x) / Atlas::WIDTH, u1 = float(s.x + s.width) / Atlas::WIDTH;
    const float v0 = float(s.y) / Atlas::HEIGHT, v1 = float(s.y + s.height) / Atlas::HEIGHT;
    const float c = std::cos(degrees * float(M_PI) / 180) / 2, n = std::sin(degrees * float(M_PI) / 180) / 2;
    auto corner = [&](int sx, int sy) {
        return Corner{x + sx * w * c - sy * h * n, y + sx * w * n + sy * h * c, sx < 0 ? u0 : u1, sy < 0 ? v0 : v1,
                      alpha};
    };
    const Corner a = corner(-1, -1), b = corner(-1, 1), d = corner(1, -1), e = corner(1, 1);
    out.insert(out.end(), {a, b, d, d, b, e});
}

const Item* Names::at(float x, float y, const Camera& camera) const {
    const Item* best = nullptr;
    float least = 22 * camera.density;
    for (const auto& [key, s] : shown) {
        const Item& it = s.item;
        if (!s.wanted || !it.name || it.name->line.size() > 2 || !it.icon || it.side >= Side::RightUp)
            continue;
        const Point p = camera.project(it.x, it.y);
        if (!it.painted) {
            // A small dot: only just on it, and with a name nearby coming first.
            const float away = std::hypot(p.x - x, p.y - y) + 8 * camera.density;
            if (away < least) {
                least = away;
                best = &it;
            }
            continue;
        }
        const float w = it.painted->width, h = it.painted->height;
        const float cx = p.x + (it.side == Side::Right ? it.gap + w / 2 : it.side == Side::Left ? -it.gap - w / 2 : 0);
        const float cy = p.y + (it.side == Side::Below ? it.gap + h / 2 : it.side == Side::Above ? -it.gap - h / 2 : 0);
        const float away = std::abs(x - cx) < w / 2 && std::abs(y - cy) < h / 2 ? 0 : std::hypot(p.x - x, p.y - y);
        if (away < least) {
            least = away;
            best = &it;
        }
    }
    return best;
}
