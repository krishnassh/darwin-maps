#include "tile.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <tuple>
#include <unordered_map>

namespace {

/** The bytes of a tile. Reading outside them gives 0 and marks the tile as damaged. */
struct Bytes {
    const uint8_t* data;
    size_t size;
    mutable bool bad = false;

    template <class T> T get(int64_t at) const {
        T v{};
        if (at < 0 || at + int64_t(sizeof(T)) > int64_t(size))
            bad = true;
        else
            memcpy(&v, data + at, sizeof(T));
        return v;
    }
};

/** One table of a FlatBuffers buffer. */
struct Table {
    const Bytes* b = nullptr;
    int64_t pos = 0;

    explicit operator bool() const { return b != nullptr; }

    /** The position of field [i], or 0 if it is absent. */
    int64_t field(int i) const {
        const int64_t v = pos - b->get<int32_t>(pos);
        const int slot = 4 + 2 * i;
        if (slot >= b->get<uint16_t>(v))
            return 0;
        const int offset = b->get<uint16_t>(v + slot);
        return offset ? pos + offset : 0;
    }

    template <class T> T get(int i, T none = T{}) const {
        const auto at = field(i);
        return at ? b->get<T>(at) : none;
    }

    int64_t follow(int64_t at) const { return at + b->get<int32_t>(at); }

    Table table(int i) const {
        const auto at = field(i);
        return at ? Table{b, follow(at)} : Table{};
    }

    int64_t start(int i) const {
        const auto at = field(i);
        return at ? follow(at) + 4 : 0;
    }

    /** How many a list has. No element is smaller than a byte, so a count past the end is damage. */
    uint32_t count(int i, int each = 1) const {
        const auto at = field(i);
        if (!at)
            return 0;
        const auto n = b->get<uint32_t>(follow(at));
        if (uint64_t(n) * each > b->size) {
            b->bad = true;
            return 0;
        }
        return n;
    }

    std::vector<Table> tables(int i) const {
        const auto n = count(i, 4);
        const auto first = start(i);
        std::vector<Table> out(n);
        for (uint32_t k = 0; k < n; k++)
            out[k] = {b, follow(first + 4 * int64_t(k))};
        return out;
    }

    std::string text(int i) const {
        const auto n = count(i);
        const auto first = start(i);
        if (!n || first < 0 || first + int64_t(n) > int64_t(b->size))
            return {};
        return {reinterpret_cast<const char*>(b->data + first), n};
    }

    Color color(int i) const { return count(i) < 4 ? 0 : b->get<Color>(start(i)); }
};

std::u16string utf16(const std::string& s) {
    std::u16string out;
    for (size_t i = 0; i < s.size();) {
        const uint8_t c = s[i];
        const int more = c < 0x80 ? 0 : c >> 5 == 6 ? 1 : c >> 4 == 14 ? 2 : c >> 3 == 30 ? 3 : -1;
        if (more < 0 || i + more >= s.size()) {
            i++;
            continue;
        }
        uint32_t v = more == 0 ? c : c & (0x3f >> more);
        for (int k = 1; k <= more; k++)
            v = v << 6 | (s[i + k] & 0x3f);
        i += more + 1;
        if (v >= 0x10000) {
            out += char16_t(0xd800 + ((v - 0x10000) >> 10));
            out += char16_t(0xdc00 + ((v - 0x10000) & 0x3ff));
        } else
            out += char16_t(v);
    }
    const auto a = out.find_first_not_of(u" \u00a0"), z = out.find_last_not_of(u" \u00a0");
    return a == std::u16string::npos ? std::u16string() : out.substr(a, z - a + 1);
}

// What Apple's own renderer changes at night, where the tiles give other colours.
Color night(Color c) {
    for (uint32_t road : {0x3d4d63, 0x515b6f, 0x526074, 0x586a7f, 0x616f84, 0x63758d})
        if (c == rgba(road))
            return rgba(0x2e343f);
    return c;
}

Color nightArea(Color c) {
    return c == rgba(0x46466f) || c == rgba(0x494975) ? rgba(0x60607d) : c;
}

/** The colours of each kind of place: the tiles' for its name, and the flat ones of Apple's own app. */
struct Flat {
    uint32_t from, disc, name;
};

constexpr Flat FLAT[] = {
    // By day: food, shops, hotels, parks, parking, sport, worship, health, fun, learning, charging and the rest.
    {0xae470e, 0xff9b3b, 0xed6500},
    {0x8f6901, 0xffba00, 0xe38100},
    {0x6648b6, 0xb889ff, 0x9553ff},
    {0x1f823d, 0x47bf38, 0x1ca00d},
    {0x2a65c5, 0x3b92f0, 0x2a87e7},
    {0x0583a7, 0x00c8f6, 0x00a4e5},
    {0x4b65b9, 0x7b87fe, 0x5d6cff},
    {0xa4212b, 0xff6a6c, 0xf1494d},
    {0xb83883, 0xff7fb9, 0xff559e},
    {0x7d594a, 0xb57040, 0xa35f31},
    {0x048263, 0x2ac59c, 0x0a9a74},
    {0x5a5e70, 0xa6a5a3, 0x85858a},
    {0x6c6e78, 0xa6a5a3, 0x85858a},
    // By night, in the same order.
    {0xfaae6d, 0xf6883d, 0xf88631},
    {0xf6df73, 0xefa116, 0xf3a92e},
    {0xc290f6, 0xa992fe, 0xaf9bff},
    {0x7de08c, 0x3bb183, 0x40b280},
    {0x6fb3ff, 0x65a1fd, 0x65a1fd},
    {0x88c8d6, 0x35abe0, 0x4faddb},
    {0xb3c0ff, 0x8b9bf2, 0x8c9ff3},
    {0xff8e92, 0xf3757b, 0xf37a81},
    {0xf88ed5, 0xe180c5, 0xe087c7},
    {0xaa8a76, 0xba8b72, 0xbb8b71},
    {0x8fd9c3, 0x3bb1a0, 0x46b8a8},
    {0xb5bcc2, 0x9ba7b5, 0x9ba7b5},
    {0xb5bcc1, 0x9ba7b5, 0x9ba7b5},
};

struct Reader {
    Bytes b;
    Key key;
    Shapes& out;
    Tile& tile;
    std::unordered_map<int64_t, Table> styles;
    std::unordered_map<int64_t, std::vector<float>> dashes;
    std::unordered_map<int64_t, std::string> attributes;
    std::vector<Table> indices, points;

    /** Calls [use] with each zoom a feature is styled for, and its style. */
    template <class F> void each(const Table& of, int field, F use) {
        for (const auto& ref : of.tables(field)) {
            const auto found = styles.find(ref.get<int64_t>(1));
            if (found != styles.end())
                use(int(ref.get<uint8_t>(0)), found->second);
        }
    }

    // A packed point: a flag in the top bit, a bias, and y up.
    static int px(uint32_t raw) { return int(raw & 0x7fff) - 8191; }

    static int py(uint32_t raw) { return EXTENT - (int(raw >> 16 & 0x7fff) - 8191); }

    /** Styles are shared by many features, and kept once. */
    std::unordered_map<std::string, uint32_t> known;

    template <class F> uint32_t share(std::vector<Style>& list, const Table& of, int field, F read) {
        std::string name;
        for (const auto& ref : of.tables(field)) {
            const int64_t id = ref.get<int64_t>(1);
            name += char(ref.get<uint8_t>(0));
            name.append(reinterpret_cast<const char*>(&id), 8);
        }
        const auto [at, fresh] = known.try_emplace(name, uint32_t(list.size()));
        if (fresh) {
            Style style;
            each(of, field, [&](int zoom, const Table& t) {
                Look l;
                l.zoom = zoom;
                read(l, t);
                style.looks.push_back(l);
            });
            std::sort(style.looks.begin(), style.looks.end(), [](auto& a, auto& b) { return a.zoom < b.zoom; });
            list.push_back(std::move(style));
        }
        return at->second;
    }

    void area(const Table& t) {
        const uint32_t style = share(tile.areaStyles, t, 6, [&](Look& l, const Table& s) {
            l.shown = s.get<uint8_t>(1) != 0;
            l.fill = key.kind == BUILDING ? s.color(8) : key.dark ? nightArea(s.color(5)) : s.color(5);
        });
        // A building's edge, and its walls under it as the casing of the same line.
        if (key.kind == BUILDING && style == tile.lineStyles.size()) {
            auto& edge = tile.lineStyles.emplace_back().looks;
            each(t, 6, [&](int zoom, const Table& s) {
                Look l;
                l.zoom = zoom;
                l.shown = s.get<uint8_t>(1) != 0;
                l.fill = s.color(4);
                l.width = zoom < 15 ? .35f : zoom < 17 ? .6f : .8f;
                // Not see-through, as the pieces of a line lie over each other.
                l.casing = key.dark ? rgba(0x4a5070) : s.color(9) | 0xff000000;
                l.casingWidth = wallWidth(float(zoom));
                edge.push_back(l);
            });
            std::sort(edge.begin(), edge.end(), [](auto& a, auto& b) { return a.zoom < b.zoom; });
        }
        const auto& looks = tile.areaStyles[style].looks;
        if (style > 0xffff || std::none_of(looks.begin(), looks.end(), [](auto& l) { return l.shown && l.fill >> 24; }))
            return;
        const size_t p = t.get<uint8_t>(0), q = t.get<uint8_t>(1);
        if (p >= points.size() || q >= indices.size()) {
            b.bad = true;
            return;
        }
        const int64_t from = points[p].start(0), list = indices[q].start(0);
        const int64_t base = t.get<int32_t>(2), first = t.get<int32_t>(4), count = t.get<int32_t>(5) / 3 * 3;
        if (count <= 0)
            return;
        if (first < 0 || list + 2 * (first + count) > int64_t(b.size)) {
            b.bad = true;
            return;
        }
        int low = 0xffff, high = 0;
        for (int64_t i = first; i < first + count; i++) {
            const int index = b.get<uint16_t>(list + 2 * i);
            low = std::min(low, index);
            high = std::max(high, index);
        }
        const uint32_t start = uint32_t(out.corners.size());
        std::vector<uint8_t> outside(high - low + 1);
        for (int i = low; i <= high; i++) {
            const uint32_t raw = b.get<uint32_t>(from + 4 * (base + i));
            const int x = px(raw), y = py(raw);
            // Which sides of the tile it is beyond.
            outside[i - low] = uint8_t((x < 0) | (y < 0) << 1 | (x > EXTENT) << 2 | (y > EXTENT) << 3);
            out.corners.push_back({int16_t(x), int16_t(y), uint16_t(style), 0});
        }
        for (int64_t i = first; i < first + count; i += 3) {
            int k[3];
            for (int c = 0; c < 3; c++)
                k[c] = b.get<uint16_t>(list + 2 * (i + c)) - low;
            const int all = outside[k[0]] & outside[k[1]] & outside[k[2]],
                      any = outside[k[0]] | outside[k[1]] | outside[k[2]];
            if (all)
                continue;
            if (!any)
                for (int c : k)
                    out.indices.push_back(start + c);
            else
                clip(start + k[0], start + k[1], start + k[2], uint16_t(style));
        }
        if (key.kind == BUILDING)
            outline(style, list, first, count, from + 4 * base);
    }

    /** A side of a triangle: its two corners, in one number to sort by, and the third corner. */
    struct Edge {
        uint32_t ends;
        uint16_t third;
    };

    /**
     * Lines around the shapes of an area: the sides that only one of its triangles has. Each runs so that the
     * shape is on the same side of it, which tells the walls of buildings which way they face.
     */
    void outline(uint32_t style, int64_t list, int64_t first, int64_t count, int64_t from) {
        std::vector<Edge> sides;
        sides.reserve(size_t(count));
        for (int64_t i = first; i < first + count; i += 3) {
            uint16_t k[3];
            for (int c = 0; c < 3; c++)
                k[c] = b.get<uint16_t>(list + 2 * (i + c));
            for (int c = 0; c < 3; c++) {
                const uint32_t p = k[c], q = k[(c + 1) % 3];
                if (p != q)
                    sides.push_back({std::min(p, q) << 16 | std::max(p, q), k[(c + 2) % 3]});
            }
        }
        std::sort(sides.begin(), sides.end(), [](const Edge& a, const Edge& z) { return a.ends < z.ends; });
        const uint32_t start = uint32_t(out.segments.size());
        for (size_t i = 0, to; i < sides.size(); i = to) {
            for (to = i; to < sides.size() && sides[to].ends == sides[i].ends;)
                to++;
            if (to - i == 1)
                edge(style, sides[i], from);
        }
        if (out.segments.size() > start)
            tile.runs.push_back({style, start, uint32_t(out.segments.size()) - start});
    }

    void edge(uint32_t style, const Edge& side, int64_t from) {
        const uint32_t p = b.get<uint32_t>(from + 4 * int64_t(side.ends >> 16)),
                       q = b.get<uint32_t>(from + 4 * int64_t(side.ends & 0xffff)),
                       r = b.get<uint32_t>(from + 4 * int64_t(side.third));
        int x0 = px(p), y0 = py(p), x1 = px(q), y1 = py(q);
        // The next tile has those that are outside.
        if ((x0 < 0 && x1 < 0) || (y0 < 0 && y1 < 0) || (x0 > EXTENT && x1 > EXTENT) || (y0 > EXTENT && y1 > EXTENT))
            return;
        const int64_t turn = int64_t(x1 - x0) * (py(r) - y0) - int64_t(y1 - y0) * (px(r) - x0);
        if (turn < 0) {
            std::swap(x0, x1);
            std::swap(y0, y1);
        }
        out.segments.push_back({int16_t(x0), int16_t(y0), int16_t(x1), int16_t(y1), style, 0});
    }

    /** Cuts a triangle at the edge of the tile, so that the chip needn't look at every pixel. */
    void clip(uint32_t i, uint32_t j, uint32_t k, uint16_t style) {
        struct P {
            float x, y;
        };

        P in[10], kept[10];
        int n = 3;
        int at = 0;
        for (uint32_t c : {i, j, k})
            in[at++] = {float(out.corners[c].x), float(out.corners[c].y)};
        for (int side = 0; side < 4; side++) {
            auto depth = [&](P p) {
                return side == 0 ? p.x : side == 1 ? p.y : side == 2 ? EXTENT - p.x : EXTENT - p.y;
            };
            int m = 0;
            for (int a = 0; a < n; a++) {
                const P p = in[a], q = in[(a + 1) % n];
                const float d = depth(p), e = depth(q);
                if (d >= 0)
                    kept[m++] = p;
                if ((d < 0) != (e < 0)) {
                    const float s = d / (d - e);
                    kept[m++] = {p.x + (q.x - p.x) * s, p.y + (q.y - p.y) * s};
                }
            }
            n = m;
            std::copy(kept, kept + n, in);
            if (n < 3)
                return;
        }
        const uint32_t start = uint32_t(out.corners.size());
        for (int a = 0; a < n; a++)
            out.corners.push_back({int16_t(std::lround(in[a].x)), int16_t(std::lround(in[a].y)), style, 0});
        for (int a = 2; a < n; a++)
            for (int c : {0, a - 1, a})
                out.indices.push_back(start + c);
    }

    void road(const Table& t) {
        const uint32_t style = share(tile.lineStyles, t, 4, [&](Look& l, const Table& s) {
            l.shown = s.get<uint8_t>(12) != 0;
            l.fill = s.color(3);
            l.casing = s.color(7);
            l.width = s.get<float>(5);
            l.casingWidth = s.get<float>(6);
            l.layer = s.get<uint8_t>(2);
            l.order = s.get<uint8_t>(1);
            // Borders of countries and of states. The tiles have them fainter than Apple's app draws them.
            if (l.layer == 20 || l.layer == 19) {
                const bool state = l.layer == 19;
                if (state && !key.dark)
                    l.fill = rgba(0x7f0070, l.fill >> 24);
                l.fill = (l.fill & 0xffffff) | std::max(l.fill >> 24, state ? 0x3cu : 0x4cu) << 24;
                l.width = std::max(l.width, state ? 1.2f : 1.5f);
            }
            // Apple draws the ways of ferries as hairlines.
            if (l.layer == 3)
                l.width *= .35f;
            if (key.dark)
                l.fill = night(l.fill);
            const auto dash = s.field(9) ? dashes.find(s.get<int64_t>(9)) : dashes.end();
            if (dash != dashes.end())
                l.dash = dash->second;
        });
        const auto& looks = tile.lineStyles[style].looks;
        if (std::none_of(looks.begin(), looks.end(),
                         [](auto& l) { return l.shown && (l.width > 0 || l.casingWidth > 0); }))
            return;
        const size_t p = t.get<uint8_t>(0);
        const int64_t n = t.get<int32_t>(2), skip = t.get<int64_t>(1), most = int64_t(b.size / 4);
        if (p >= points.size() || n < 0 || n > most || skip < 0 || skip > most) {
            b.bad = true;
            return;
        }
        const int64_t from = points[p].start(0) + 4 * skip;
        const uint32_t first = uint32_t(out.segments.size());
        int lx = 0, ly = 0;
        bool jumped = false;
        float along = 0;
        // Footpaths, on the lower layers, are marked too.
        const bool oneWay = t.get<uint8_t>(7) == 1 && tile.lineStyles[style].at(std::max(key.z, 14)).layer >= 5;
        size_t block = first;
        for (int64_t i = 0; i < n; i++) {
            const uint32_t raw = b.get<uint32_t>(from + 4 * i);
            const int x = px(raw), y = py(raw);
            // As in Apple's shader, what is between two flagged points is not drawn.
            const bool jump = raw >> 31;
            if (i && (x != lx || y != ly) && !(jump && jumped)) {
                out.segments.push_back({int16_t(lx), int16_t(ly), int16_t(x), int16_t(y), style, along});
                along += std::hypot(float(x - lx), float(y - ly));
            }
            // Blocks end where streets meet, at points with either flag.
            if (oneWay && (jump || raw >> 15 & 1 || i + 1 == n)) {
                arrow(block);
                block = out.segments.size();
            }
            lx = x;
            ly = y;
            jumped = jump;
        }
        if (out.segments.size() > first)
            tile.runs.push_back({style, first, uint32_t(out.segments.size()) - first});
    }

    void arrow(size_t from) {
        if (from >= out.segments.size())
            return;
        const Segment& last = out.segments.back();
        const float whole =
            last.along + std::hypot(float(last.x1 - last.x0), float(last.y1 - last.y0)) - out.segments[from].along;
        for (size_t i = from; i < out.segments.size(); i++) {
            const Segment& s = out.segments[i];
            const float dx = s.x1 - s.x0, dy = s.y1 - s.y0, l = std::hypot(dx, dy),
                        at = whole / 2 - (s.along - out.segments[from].along);
            if (at > l)
                continue;
            const float x = s.x0 + dx * at / l, y = s.y0 + dy * at / l;
            // Those beyond the edge are in the next tile, too.
            if (x >= 0 && y >= 0 && x < EXTENT && y < EXTENT)
                tile.oneWays.push_back({x, y, dx / l, dy / l, whole});
            return;
        }
    }

    // A name's position is two shorts, x to the right and y up.
    float nx(int64_t at) const { return b.get<int16_t>(at); }

    float ny(int64_t at) const { return EXTENT - b.get<int16_t>(at + 2); }

    void name(const Table& t) {
        Name n;
        n.text = utf16(t.text(14));
        if (n.text.empty())
            return;
        if (t.count(6, 4))
            n.line = {nx(t.start(6)), ny(t.start(6))};
        else
            curve(t, n.line);
        if (n.line.empty())
            return;
        n.ranked = t.field(8) != 0;
        n.from = t.get<float>(8);
        nameLooks(t, n);
        if (n.looks.empty())
            return;
        std::sort(n.looks.begin(), n.looks.end(), [](auto& a, auto& b) { return a.zoom < b.zoom; });
        nameIcons(t, n);
        tile.names.push_back(std::move(n));
    }

    /** How a name is to be written, at each zoom it is styled for. */
    void nameLooks(const Table& t, Name& n) {
        each(t, 2, [&](int zoom, const Table& s) {
            NameLook l;
            l.zoom = zoom;
            l.size = std::max(6.f, 48 * s.get<float>(2));
            l.halo = s.get<float>(1);
            l.spacing = s.get<float>(16);
            l.color = s.color(3);
            l.haloColor = s.color(4);
            if (key.kind == PLACE)
                flatten(l);
            // Streets say when they are heavy; everything else is.
            l.bold = key.kind != ROAD || s.get<uint8_t>(6) == 10;
            l.italic = s.get<uint8_t>(9) == 3 || (key.kind == LAND && n.line.size() > 2);
            const int face = s.get<uint8_t>(5);
            l.narrow = key.kind == LAND && !l.italic && (face == 2 || face == 5);
            if (s.get<uint8_t>(9) == 2 && s.field(20))
                l.dot = b.get<uint8_t>(s.field(20)) / 2.f;
            n.looks.push_back(std::move(l));
        });
    }

    /** Puts the flat colours of Apple's own app in place of those of a kind of place. */
    static void flatten(NameLook& look) {
        for (const Flat& f : FLAT)
            if (look.color == rgba(f.from)) {
                look.color = rgba(f.name);
                look.disc = rgba(f.disc);
                return;
            }
    }

    /** The picture beside a name: for each look, the one for the zoom nearest to it. */
    void nameIcons(const Table& t, Name& n) {
        const auto icons = t.start(9);
        const auto count = n.line.size() > 2 ? 0 : t.count(9, 16);
        for (auto& look : n.looks) {
            if (look.dot > 0)
                continue;
            int best = 1000;
            for (uint32_t i = 0; i < count; i++) {
                const int64_t ref = icons + 16 * int64_t(i);
                const int gap = std::abs(b.get<uint8_t>(ref) - look.zoom);
                if (gap >= best)
                    continue;
                best = gap;
                const auto found = attributes.find(b.get<int64_t>(ref + 8));
                look.icon = found == attributes.end() ? "" : found->second;
            }
            // Towns have no picture but their dot: the service only knows a grey disc for them.
            const auto list = "," + look.icon + ",";
            if (list.find(",6:3,") != std::string::npos || list.find(",6:411,") != std::string::npos)
                look.icon.clear();
        }
    }

    /** The curves for the zoom nearest to this one, as straight pieces. */
    void curve(const Table& t, std::vector<float>& line) {
        Table curves;
        int best = 1000;
        for (const auto& c : t.tables(5)) {
            const int gap = std::abs(int(c.get<uint8_t>(0)) - key.z);
            if (gap < best) {
                best = gap;
                curves = c;
            }
        }
        if (!curves)
            return;
        const auto n = curves.count(1, 16);
        for (uint32_t c = 0; c < n; c++) {
            const int64_t at = curves.start(1) + 16 * int64_t(c);
            for (int step = c ? 1 : 0; step <= 6; step++) {
                const float s = float(step) / 6, u = 1 - s;
                const float w[4] = {u * u * u, 3 * u * u * s, 3 * u * s * s, s * s * s};
                float x = 0, y = 0;
                for (int k = 0; k < 4; k++) {
                    x += w[k] * nx(at + 4 * k);
                    y += w[k] * ny(at + 4 * k);
                }
                line.push_back(x);
                line.push_back(y);
            }
        }
    }

    /** Lists of "key:value" that describe places, by hash, as Apple's icon service takes them. */
    void readAttributes(const Table& top) {
        const auto features = top.table(10);
        if (!features)
            return;
        std::vector<std::string> lists;
        for (const auto& list : features.tables(1)) {
            std::string s;
            const auto first = list.start(0);
            const auto n = list.count(0, 16);
            for (uint32_t i = 0; i < n; i++) {
                if (i)
                    s += ',';
                s += std::to_string(b.get<int32_t>(first + 16 * int64_t(i))) + ":" +
                     std::to_string(b.get<int64_t>(first + 16 * int64_t(i) + 8));
            }
            lists.push_back(std::move(s));
        }
        const auto first = features.start(0);
        const auto n = features.count(0, 16);
        for (uint32_t i = 0; i < n; i++) {
            const size_t which = b.get<uint16_t>(first + 16 * int64_t(i) + 8);
            if (which < lists.size())
                attributes[b.get<int64_t>(first + 16 * int64_t(i))] = lists[which];
        }
    }

    void read() {
        const Table top{&b, b.get<int32_t>(0)};
        if (const auto resources = top.table(1)) {
            indices = resources.tables(0);
            points = resources.tables(2);
        }
        for (const auto& entry : top.tables(2))
            if (const auto style = entry.table(1); style && style.field(0))
                styles[style.get<int64_t>(0)] = style;
        if (key.kind == ROAD)
            for (const auto& p : top.tables(11)) {
                auto& dash = dashes[p.get<int64_t>(0)];
                const auto n = std::min(p.count(2, 2), 8u);
                for (uint32_t i = 0; i < n; i++)
                    dash.push_back(b.get<uint16_t>(p.start(2) + 2 * i));
            }
        for (const auto& t : top.tables(5)) {
            if (b.bad)
                return;
            area(t);
        }
        if (key.kind == BUILDING)
            return;
        known.clear();
        for (const auto& t : top.tables(3)) {
            if (b.bad)
                return;
            road(t);
        }
        readAttributes(top);
        for (const auto& t : top.tables(8)) {
            if (b.bad)
                return;
            name(t);
        }
        for (const auto& t : top.tables(7)) {
            const auto text = t.text(0);
            if (text.empty() || !t.count(2))
                continue;
            const auto at = t.start(2);
            tile.shields.push_back({"shield/" + std::to_string(t.get<int64_t>(1)) + "/" +
                                        std::to_string(t.get<uint8_t>(6)) + "/" + std::to_string(t.get<uint8_t>(7)) +
                                        "/" + text,
                                    nx(at), ny(at)});
        }
    }
};

template <class T> const T& nearest(const std::vector<T>& looks, int zoom) {
    const T* best = &looks.front();
    for (const auto& l : looks)
        if (std::abs(l.zoom - zoom) < std::abs(best->zoom - zoom))
            best = &l;
    return *best;
}

} // namespace

const Look& Style::at(int zoom) const {
    static const Look none;
    return looks.empty() ? none : nearest(looks, zoom);
}

const NameLook& Name::at(int zoom) const {
    return nearest(looks, zoom);
}

std::shared_ptr<Tile> decode(const uint8_t* data, size_t size, Key key, Shapes& shapes) {
    auto tile = std::make_shared<Tile>();
    if (!size)
        return tile;
    Reader reader{{data, size}, key, shapes, *tile, {}, {}, {}, {}, {}, {}};
    reader.read();
    if (reader.b.bad)
        return nullptr;
    // In the order they are drawn in, so that a layer goes to the chip in one piece.
    auto rank = [&](const Run& r) {
        const Look& l = tile->lineStyles[r.style].at(key.z);
        return std::tuple(l.layer, l.order, r.style);
    };
    std::stable_sort(tile->runs.begin(), tile->runs.end(),
                     [&](const Run& a, const Run& b) { return rank(a) < rank(b); });
    std::vector<Segment> segments;
    std::vector<Run> runs;
    segments.reserve(shapes.segments.size());
    for (const Run& r : tile->runs) {
        const uint32_t first = uint32_t(segments.size());
        segments.insert(segments.end(), shapes.segments.begin() + r.first, shapes.segments.begin() + r.first + r.count);
        if (!runs.empty() && runs.back().style == r.style)
            runs.back().count += r.count;
        else
            runs.push_back({r.style, first, r.count});
    }
    tile->runs = std::move(runs);
    shapes.segments = std::move(segments);
    return tile;
}
