// Turns one of the iPhone's tiles (VMP4) and Apple's stylesheet into what the map draws.
// The reading of both formats is in apple/; see there for where it is from.
#include "tile.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <set>
#include "apple/bldg142.hpp"
#include "apple/style.hpp"
#include "apple/vmp4.hpp"

namespace {

namespace apple = iosmaps::core;
namespace style = iosmaps::core::style;

std::mutex sheetLock;
std::shared_ptr<const style::Sheet> sheet;

// Settings of a style, by their numbers in Apple's stylesheet.
constexpr uint32_t VISIBLE = 91, FILL = 92, CASING = 93, WIDTH = 94, CASING_WIDTH = 97, ORDER = 104, HALO = 109,
                   UPPERCASE = 111, DOT = 113, FONT = 114, TEXT = 115, TEXT_HALO = 116, SPACING = 119, TEXT_SHOWN = 123,
                   PRIORITY = 158, DASH = 300;
// Attributes of a feature.
constexpr uint32_t ROAD_CLASS = 1, CATEGORY = 6, MIN_ZOOM = 85;
constexpr std::uint32_t GROUP = 82, LABEL_SOURCE = 213;

/** A point in the tile's units, y down. */
struct P {
    float x, y;
};
using Ring = std::vector<P>;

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

/** Capitals, for the scripts that the stylesheet asks them of. */
void capitals(std::u16string& s) {
    for (char16_t& c : s)
        if ((c >= u'a' && c <= u'z') || (c >= 0xe0 && c <= 0xfe && c != 0xf7) || (c >= 0x3b1 && c <= 0x3c9 && c != 0x3c2) ||
            (c >= 0x430 && c <= 0x44f))
            c = char16_t(c - 32);
}

/** What Apple's app adds to a feature's own attributes before looking up its style. */
style::Attrs asked(const apple::AttrList& attrs, bool night) {
    std::map<uint32_t, uint32_t> all(attrs.begin(), attrs.end());
    all[65536] = 0;
    all[65537] = night;
    all[65605] = 2;
    all[65617] = 0;
    return {all.begin(), all.end()};
}

Color colour(const style::Sheet::Values& v, uint32_t id) {
    uint32_t argb = 0;
    return v.colour(id, argb) ? rgba(argb & 0xffffff, argb >> 24) : 0;
}

float number(const style::Sheet::Values& v, uint32_t id, float none = 0) {
    float n = none;
    return v.number(id, n) && std::isfinite(n) ? n : none;
}

const std::vector<uint8_t>* bytes(const style::Sheet::Values& v, uint32_t id) {
    for (const auto& [at, value] : v.raw)
        if (at == id)
            return &value;
    return nullptr;
}

std::string word(const style::Sheet::Values& v, uint32_t id) {
    const auto* b = bytes(v, id);
    return b ? std::string(b->begin(), std::find(b->begin(), b->end(), 0)) : std::string();
}

bool shown(const style::Sheet::Values& v, uint32_t id = VISIBLE) {
    return !v.has(id) || v.integer(id);
}

/** A size of writing is a small floating point number of its own. */
float textSize(const style::Sheet::Values& v) {
    const auto* b = bytes(v, style::kTextSize);
    if (!b || b->size() < 5)
        return 10.5f;
    const int exponent = 128 + 2 * ((*b)[4] >> 7) + (((*b)[2] >> 6) & 1);
    const float size = std::ldexp(1 + float((*b)[2] & 63) / 64, exponent - 127);
    return std::clamp(size, 6.f, 40.f);
}

/** Cuts a ring at the edges of the tile. */
Ring clip(Ring in) {
    for (int side = 0; side < 4 && in.size() >= 3; side++) {
        auto depth = [&](P p) {
            return side == 0 ? p.x : side == 1 ? p.y : side == 2 ? EXTENT - p.x : EXTENT - p.y;
        };
        Ring kept;
        kept.reserve(in.size() + 4);
        for (size_t a = 0; a < in.size(); a++) {
            const P p = in[a], q = in[(a + 1) % in.size()];
            const float d = depth(p), e = depth(q);
            if (d >= 0)
                kept.push_back(p);
            if ((d < 0) != (e < 0)) {
                const float s = d / (d - e);
                kept.push_back({p.x + (q.x - p.x) * s, p.y + (q.y - p.y) * s});
            }
        }
        in = std::move(kept);
    }
    return in;
}

/**
 * Triangles that fill the rings by the nonzero rule, as a stack of trapezoids. One goes on for as long as the same
 * two sides bound it.
 */
void fill(const std::vector<Ring>& rings, uint16_t style, Shapes& out) {
    struct Side {
        float top, bottom, x, slope;
        int turn;
        float at(float y) const { return x + slope * (y - top); }
    };
    std::vector<Side> sides;
    std::vector<float> rows;
    for (const Ring& ring : rings)
        for (size_t i = 0; i < ring.size(); i++) {
            P p = ring[i], q = ring[(i + 1) % ring.size()];
            p.y = std::round(p.y);
            q.y = std::round(q.y);
            if (p.y == q.y)
                continue;
            const int turn = p.y < q.y ? 1 : -1;
            if (turn < 0)
                std::swap(p, q);
            sides.push_back({p.y, q.y, p.x, (q.x - p.x) / (q.y - p.y), turn});
            rows.push_back(p.y);
            rows.push_back(q.y);
        }
    // Whatever could take this long is not a tile of a map.
    if (sides.empty() || sides.size() > 60'000)
        return;
    std::sort(rows.begin(), rows.end());
    rows.erase(std::unique(rows.begin(), rows.end()), rows.end());
    std::sort(sides.begin(), sides.end(), [](const Side& a, const Side& b) { return a.top < b.top; });

    struct Span {
        uint32_t left, right;
        float from;
    };
    std::vector<Span> open, now;
    std::vector<std::pair<float, uint32_t>> active;
    auto close = [&](const Span& s, float to) {
        const Side &l = sides[s.left], &r = sides[s.right];
        const uint32_t start = uint32_t(out.corners.size());
        for (const P p : {P{l.at(s.from), s.from}, P{r.at(s.from), s.from}, P{r.at(to), to}, P{l.at(to), to}})
            out.corners.push_back({int16_t(std::lround(std::clamp(p.x, -32000.f, 32000.f))), int16_t(p.y), style, 0});
        for (const uint32_t c : {0, 1, 2, 0, 2, 3})
            out.indices.push_back(start + c);
    };
    size_t next = 0;
    for (size_t row = 0; row < rows.size(); row++) {
        const float y = rows[row], middle = row + 1 < rows.size() ? (y + rows[row + 1]) / 2 : y;
        std::erase_if(active, [&](auto& a) { return sides[a.second].bottom <= y; });
        while (next < sides.size() && sides[next].top <= y)
            active.push_back({0, uint32_t(next++)});
        for (auto& [x, side] : active)
            x = sides[side].at(middle);
        std::sort(active.begin(), active.end());
        now.clear();
        int winding = 0;
        uint32_t left = 0;
        for (const auto& [x, side] : active) {
            if (winding == 0)
                left = side;
            winding += sides[side].turn;
            if (winding == 0)
                now.push_back({left, side, y});
        }
        for (const Span& was : open) {
            const auto same = std::find_if(now.begin(), now.end(),
                                           [&](const Span& s) { return s.left == was.left && s.right == was.right; });
            if (same != now.end())
                same->from = was.from;
            else
                close(was, y);
        }
        open = now;
    }
}

float area(const Ring& ring) {
    float sum = 0;
    for (size_t i = 0; i < ring.size(); i++) {
        const P p = ring[i], q = ring[(i + 1) % ring.size()];
        sum += p.x * q.y - q.x * p.y;
    }
    return sum;
}

struct Reader {
    const style::Sheet& sheet;
    Key key;
    Shapes& out;
    Tile& tile;
    /** Styles that look the same are one. */
    std::map<std::string, uint32_t> areaKnown, lineKnown;

    /** The zooms at which a tile of this one can be on the screen. */
    int lowest() const { return std::max(0, key.z - 1); }

    int highest() const { return key.z >= 12 ? 21 : key.z + 4; }

    static uint32_t share(std::vector<Style>& list, std::map<std::string, uint32_t>& known, Style&& made) {
        std::string name;
        auto add = [&](const void* at, size_t n) {
            name.append(static_cast<const char*>(at), n);
        };
        for (const Look& l : made.looks) {
            const uint32_t all[] = {uint32_t(l.zoom), uint32_t(l.shown), l.fill, l.casing, uint32_t(l.layer),
                                    uint32_t(l.order), l.road, uint32_t(l.dash.size())};
            add(all, sizeof all);
            add(&l.width, sizeof l.width);
            add(&l.casingWidth, sizeof l.casingWidth);
            add(l.dash.data(), l.dash.size() * sizeof(float));
        }
        const auto [at, fresh] = known.try_emplace(name, uint32_t(list.size()));
        if (fresh)
            list.push_back(std::move(made));
        return at->second;
    }

    static P point(const apple::ShapeLayer& layer, size_t i) {
        return {layer.xy[2 * i] * EXTENT, (1 - layer.xy[2 * i + 1]) * EXTENT};
    }

    static Ring points(const apple::ShapeLayer& layer, size_t shape) {
        const auto range = layer.shapes[shape];
        Ring ring;
        ring.reserve(range.count);
        for (size_t i = range.start; i < size_t(range.start) + range.count && 2 * i + 1 < layer.xy.size(); i++) {
            const P p = point(layer, i);
            // Tiles have a margin, but nothing is many tiles away.
            ring.push_back({std::clamp(p.x, -16000.f, 24000.f), std::clamp(p.y, -16000.f, 24000.f)});
        }
        return ring;
    }

    void areas(const apple::ShapeLayer& layer) {
        // Those of each kind of feature, with the style that they have.
        struct Feature {
            int order;
            uint32_t style;
            size_t first, end;
        };
        std::vector<Feature> features;
        std::vector<int64_t> styles(layer.attrs.size(), -1);
        std::vector<int> orders(layer.attrs.size());
        std::vector<bool> seen(layer.attrs.size());
        for (size_t from = 0, to; from < layer.shapes.size(); from = to) {
            const uint32_t list = layer.shapeAttrs[from];
            for (to = from + 1; to < layer.shapes.size() && layer.shapeAttrs[to] == list;)
                to++;
            if (!list || list >= layer.attrs.size())
                continue;
            if (!seen[list]) {
                seen[list] = true;
                const auto attrs = asked(layer.attrs[list], key.dark);
                const int found = sheet.match(attrs);
                if (found >= 0) {
                    Style made;
                    bool any = false;
                    for (int z = lowest(); z <= highest(); z++) {
                        const auto v = sheet.resolve(found, attrs, z);
                        Look l;
                        l.zoom = z;
                        l.fill = colour(v, FILL);
                        l.shown = shown(v) && l.fill >> 24;
                        any |= l.shown;
                        made.looks.push_back(l);
                    }
                    if (any) {
                        orders[list] = int(sheet.resolve(found, attrs, key.z).integer(ORDER));
                        styles[list] = share(tile.areaStyles, areaKnown, std::move(made));
                    }
                }
            }
            if (styles[list] >= 0 && styles[list] <= 0xffff)
                features.push_back({orders[list], uint32_t(styles[list]), from, to});
        }
        std::stable_sort(features.begin(), features.end(), [](const Feature& a, const Feature& b) {
            return a.order != b.order ? a.order < b.order : a.style < b.style;
        });
        std::vector<Ring> rings;
        for (const Feature& f : features) {
            rings.clear();
            for (size_t i = f.first; i < f.end; i++)
                if (Ring ring = clip(points(layer, i)); ring.size() >= 3)
                    rings.push_back(std::move(ring));
            fill(rings, uint16_t(f.style), out);
        }
    }

    /** A line as segments that carry how far along it they are, for dashes. */
    void segments(const Ring& line, uint32_t style) {
        const uint32_t first = uint32_t(out.segments.size());
        float along = 0;
        for (size_t i = 1; i < line.size(); i++) {
            const P p = line[i - 1], q = line[i];
            if (std::lround(p.x) == std::lround(q.x) && std::lround(p.y) == std::lround(q.y))
                continue;
            out.segments.push_back({int16_t(std::lround(p.x)), int16_t(std::lround(p.y)), int16_t(std::lround(q.x)),
                                    int16_t(std::lround(q.y)), style, along});
            along += std::hypot(q.x - p.x, q.y - p.y);
        }
        if (out.segments.size() > first)
            tile.runs.push_back({style, first, uint32_t(out.segments.size()) - first});
    }

    /** What kind of road it is to a driver. */
    static uint8_t roadClass(const apple::AttrList& attrs) {
        const auto* c = apple::attrValue(attrs, ROAD_CLASS);
        if (!c)
            return ROAD_NONE;
        if (*c == 9 || *c == 10)
            return ROAD_HIGHWAY;
        if (*c >= 5 && *c <= 8)
            return ROAD_MAIN;
        if (*c >= 2 && *c <= 4)
            return ROAD_STREET;
        return *c == 11 ? ROAD_FERRY : ROAD_NONE;
    }

    void lines(const apple::ShapeLayer& layer) {
        std::vector<int64_t> styles(layer.attrs.size(), -1);
        std::vector<bool> seen(layer.attrs.size());
        for (size_t i = 0; i < layer.shapes.size(); i++) {
            const uint32_t list = layer.shapeAttrs[i];
            if (!list || list >= layer.attrs.size())
                continue;
            if (!seen[list]) {
                seen[list] = true;
                const auto attrs = asked(layer.attrs[list], key.dark);
                const int found = sheet.match(attrs);
                if (found >= 0) {
                    Style made;
                    bool any = false;
                    for (int z = lowest(); z <= highest(); z++) {
                        const auto v = sheet.resolve(found, attrs, z);
                        Look l;
                        l.zoom = z;
                        l.fill = colour(v, FILL);
                        l.width = std::clamp(number(v, WIDTH), 0.f, 64.f);
                        const Color casing = colour(v, CASING);
                        const float edge = std::clamp(number(v, CASING_WIDTH), 0.f, 16.f);
                        if (casing >> 24 && edge > 0) {
                            l.casing = casing;
                            l.casingWidth = l.width + 2 * edge;
                        }
                        l.layer = int(v.integer(ORDER));
                        // In a layer, the wider roads are over the narrower ones.
                        l.order = int(l.width * 4);
                        l.road = roadClass(layer.attrs[list]);
                        l.shown = shown(v) && ((l.fill >> 24 && l.width > 0) || l.casingWidth > 0);
                        // Lengths of strokes and gaps, in quarters of a point. A gap of none is a whole line.
                        if (const auto* d = bytes(v, DASH)) {
                            bool gaps = d->size() >= 4;
                            for (size_t k = 0; k + 1 < d->size() && k < 16; k += 2) {
                                const float length = float((*d)[k] | (*d)[k + 1] << 8) / 4;
                                l.dash.push_back(length);
                                gaps &= length > 0;
                            }
                            if (!gaps || l.dash.size() % 2)
                                l.dash.clear();
                        }
                        any |= l.shown;
                        made.looks.push_back(std::move(l));
                    }
                    if (any)
                        styles[list] = share(tile.lineStyles, lineKnown, std::move(made));
                }
            }
            if (styles[list] >= 0)
                segments(points(layer, i), uint32_t(styles[list]));
        }
    }

    /** How a name is to be written, at each zoom. */
    NameLook nameLook(const style::Sheet::Values& v, int zoom) const {
        NameLook l;
        l.zoom = zoom;
        l.size = textSize(v);
        l.color = colour(v, TEXT);
        l.haloColor = colour(v, TEXT_HALO);
        l.halo = std::clamp(number(v, HALO), 0.f, 4.f);
        // In points between letters; names.cpp wants 52nds of the height of the writing.
        l.spacing = std::clamp(number(v, SPACING), -1.f, 4.f) * 52 / l.size;
        const std::string font = word(v, FONT);
        l.italic = font.find("italic") != std::string::npos;
        l.bold = font.find("bold") != std::string::npos || (key.kind != ROAD && font.find("medium") != std::string::npos);
        if (const auto at = font.find("width="); at != std::string::npos)
            l.narrow = std::atoi(font.c_str() + at + 6) < 90;
        return l;
    }

    /** The list of "key:value" that describes a place, from which its icon is found. */
    static std::string described(const apple::AttrList& attrs) {
        std::string s;
        for (const auto& [k, v] : attrs) {
            if (!s.empty())
                s += ',';
            s += std::to_string(k) + ":" + std::to_string(v);
        }
        return s;
    }

    /** The names of places, which stand at a point. */
    void places(const apple::VectorTile& from) {
        const auto& layer = from.points;
        std::set<uint32_t> done;
        for (const auto& label : from.placeLabels) {
            // The first of a point's names is the one in the language of the place.
            if (label.isShield || label.first >= layer.shapes.size() || !done.insert(label.first).second)
                continue;
            const uint32_t list = layer.shapeAttrs[label.first];
            const size_t at = layer.shapes[label.first].start;
            if (list >= layer.attrs.size() || 2 * at + 1 >= layer.xy.size())
                continue;
            const P p = point(layer, at);
            // The next tile has those that are outside.
            if (p.x < 0 || p.y < 0 || p.x >= EXTENT || p.y >= EXTENT)
                continue;
            Name n;
            n.text = utf16(label.text);
            if (n.text.empty())
                continue;
            n.line = {p.x, p.y};
            n.ranked = true;
            const auto* category = apple::attrValue(layer.attrs[list], CATEGORY);
            const auto* least = apple::attrValue(layer.attrs[list], MIN_ZOOM);
            const auto attrs = asked(layer.attrs[list], key.dark);
            const int found = sheet.match(attrs);
            int first = -1;
            float priority = 100;
            bool upper = false;
            for (int z = lowest(); z <= highest(); z++) {
                NameLook l;
                if (found >= 0) {
                    const auto v = sheet.resolve(found, attrs, z);
                    if (!shown(v) || (key.kind != PLACE && !shown(v, TEXT_SHOWN)))
                        continue;
                    l = nameLook(v, z);
                    l.tinted = v.integer(LABEL_SOURCE) == 5 || v.integer(LABEL_SOURCE) == 6;
                    upper = v.integer(UPPERCASE);
                    priority = number(v, PRIORITY, priority);
                    const std::string dot = word(v, DOT);
                    if (dot.find("SettlementDot") != std::string::npos)
                        l.dot = dot.find("Ring") != std::string::npos ? 7 : 6;
                } else if (key.kind == PLACE && category) {
                    // A few kinds have no style of their own.
                    l.zoom = z;
                    l.size = 10.5f;
                    l.bold = true;
                    l.halo = 1.5f;
                    l.color = key.dark ? rgba(0xd0d0d0) : rgba(0x333333);
                    l.tinted = true;
                    l.haloColor = key.dark ? rgba(0x1c1c1e, 0xcc) : rgba(0xf8f8f6, 0xcc);
                } else
                    continue;
                if (!(l.color >> 24))
                    continue;
                if (first < 0)
                    first = z;
                if (l.dot == 0 && category && key.kind == PLACE) {
                    l.icon = described(layer.attrs[list]);
                    // Drivers look for parks, hospitals, and parking and fuel.
                    const auto* group = apple::attrValue(layer.attrs[list], GROUP);
                    l.forDrivers = group && (*group == 7 || *group == 9 || *group == 10);
                }
                n.looks.push_back(std::move(l));
            }
            if (n.looks.empty())
                continue;
            if (upper)
                capitals(n.text);
            // Of those shown from the same zoom, the smaller the priority the sooner it gets its room.
            n.from = std::max(float(first > lowest() ? first : 0), least ? float(*least) : 0.f) +
                     std::clamp(priority, 0.f, 100.f) / 256;
            tile.names.push_back(std::move(n));
        }
    }

    /** The names of streets and rivers, written along them, and the signs of roads. */
    void along(const apple::VectorTile& from) {
        const auto& layer = from.lines;
        struct Way {
            uint32_t list;
            std::vector<Ring> pieces;
        };
        std::map<std::string, Way> ways;
        std::set<uint32_t> done;
        std::set<std::string> signs;
        for (const auto& label : from.roadLabels) {
            if (label.first >= layer.shapes.size() || !label.count)
                continue;
            const size_t end = std::min<size_t>(layer.shapes.size(), size_t(label.first) + label.count);
            if (label.isShield) {
                const Ring line = points(layer, label.first + (end - label.first) / 2);
                if (line.empty() || label.text.empty() || label.text.size() > 12)
                    continue;
                const P p = line[line.size() / 2];
                if (p.x >= 0 && p.y >= 0 && p.x < EXTENT && p.y < EXTENT && signs.insert(label.text).second)
                    tile.shields.push_back({utf16(label.text), p.x, p.y});
                continue;
            }
            if (!done.insert(label.first).second)
                continue;
            auto [at, fresh] = ways.try_emplace(label.text);
            if (fresh)
                at->second.list = layer.shapeAttrs[label.first];
            for (size_t i = label.first; i < end; i++)
                if (Ring line = points(layer, i); line.size() >= 2)
                    at->second.pieces.push_back(std::move(line));
        }
        for (auto& [text, way] : ways) {
            const std::u16string written = utf16(text);
            if (written.empty() || way.list >= layer.attrs.size())
                continue;
            const auto attrs = style::Sheet::textAttributes(asked(layer.attrs[way.list], key.dark));
            const int found = sheet.match(attrs);
            if (found < 0)
                continue;
            std::vector<NameLook> looks;
            bool upper = false, visible = false;
            for (int z = lowest(); z <= highest(); z++) {
                const auto v = sheet.resolve(found, attrs, z);
                if (!shown(v, TEXT_SHOWN) || !(colour(v, TEXT) >> 24))
                    continue;
                visible |= z >= key.z && z <= key.z + 2;
                upper = v.integer(UPPERCASE);
                looks.push_back(nameLook(v, z));
            }
            if (!visible)
                continue;
            join(way.pieces);
            for (const Ring& piece : way.pieces) {
                Name n;
                n.text = written;
                if (upper)
                    capitals(n.text);
                for (const P p : piece) {
                    n.line.push_back(p.x);
                    n.line.push_back(p.y);
                }
                n.looks = looks;
                tile.names.push_back(std::move(n));
            }
        }
    }

    /** Puts pieces that meet end to start into one, so that there is room for a name. */
    static void join(std::vector<Ring>& pieces) {
        auto meet = [](P a, P b) {
            return std::abs(a.x - b.x) < 2 && std::abs(a.y - b.y) < 2;
        };
        // A very common name is not worth the time.
        if (pieces.size() > 200)
            return;
        for (size_t i = 0; i < pieces.size(); i++)
            for (size_t j = i + 1; j < pieces.size();) {
                Ring &a = pieces[i], &b = pieces[j];
                if (meet(a.back(), b.front()))
                    a.insert(a.end(), b.begin() + 1, b.end());
                else if (meet(b.back(), a.front()))
                    a.insert(a.begin(), b.begin(), b.end() - 1);
                else {
                    j++;
                    continue;
                }
                pieces.erase(pieces.begin() + long(j));
                j = i + 1;
            }
    }

    /** An arrow in the middle of each piece of a one way street. */
    void arrows(const apple::VectorTile& from) {
        for (const auto& way : from.oneWays) {
            if (way.first >= from.lines.shapes.size())
                continue;
            const uint32_t list = from.lines.shapeAttrs[way.first];
            if (list >= from.lines.attrs.size() || roadClass(from.lines.attrs[list]) == ROAD_NONE)
                continue;
            Ring line = points(from.lines, way.first);
            if (way.way == 2)
                std::reverse(line.begin(), line.end());
            float whole = 0;
            for (size_t i = 1; i < line.size(); i++)
                whole += std::hypot(line[i].x - line[i - 1].x, line[i].y - line[i - 1].y);
            float left = whole / 2;
            for (size_t i = 1; i < line.size(); i++) {
                const float dx = line[i].x - line[i - 1].x, dy = line[i].y - line[i - 1].y, l = std::hypot(dx, dy);
                if (left > l || l <= 0) {
                    left -= l;
                    continue;
                }
                const float x = line[i - 1].x + dx * left / l, y = line[i - 1].y + dy * left / l;
                if (x >= 0 && y >= 0 && x < EXTENT && y < EXTENT)
                    tile.oneWays.push_back({x, y, dx / l, dy / l, whole});
                break;
            }
        }
    }

    /**
     * Footprints, and around each the lines that are its edge and, under it, its walls. Each runs so that the
     * building is on the same side of it, which tells the walls which way they face.
     */
    void buildings(const iosmaps::BuildingTopology& t) {
        if (t.xyScaleBits < 1 || t.xyScaleBits > 30)
            return;
        Style roof, edge;
        for (int z = lowest(); z <= highest(); z++) {
            Look l;
            l.zoom = z;
            l.shown = true;
            l.fill = key.dark ? rgba(0x39455a) : rgba(0xe9e9e2);
            roof.looks.push_back(l);
            l.fill = key.dark ? rgba(0x4a5568) : rgba(0xd9d7d4);
            l.width = z < 15 ? .35f : z < 17 ? .6f : .8f;
            l.casing = key.dark ? rgba(0x4a5070) : rgba(0xc9c7c4);
            l.casingWidth = wallWidth(float(z));
            edge.looks.push_back(l);
        }
        tile.areaStyles.push_back(std::move(roof));
        tile.lineStyles.push_back(std::move(edge));
        const uint32_t start = uint32_t(out.segments.size());
        const float scale = float(1.0 / double(uint64_t{1} << (t.xyScaleBits - 1)));
        const auto& s = t.stream;
        size_t i = 0;
        std::vector<Ring> rings, cut;
        // Six words for each building, the first being its number of parts; four for each part, the first being
        // its number of holes; then the rings, each a count and that many x, y and z.
        while (i + 6 <= s.size()) {
            const uint32_t parts = s[i];
            i += 6;
            for (uint32_t part = 0; part < parts; part++) {
                if (i + 4 > s.size())
                    return;
                const uint32_t holes = s[i];
                i += 4;
                rings.clear();
                bool raised = false;
                for (uint32_t r = 0; r <= holes; r++) {
                    if (i >= s.size())
                        return;
                    const size_t n = s[i++];
                    if (n > (s.size() - i) / 3)
                        return;
                    Ring ring;
                    for (size_t v = 0; v < n; v++, i += 3) {
                        const float x = (float(t.xyOffset) + float(int32_t(s[i]))) * scale,
                                    y = (float(t.xyOffset) + float(int32_t(s[i + 1]))) * scale;
                        ring.push_back({std::clamp(x, -2.f, 3.f) * EXTENT, (1 - std::clamp(y, -1.f, 2.f)) * EXTENT});
                        raised |= s[i + 2] != 0;
                    }
                    if (ring.size() > 3 && ring.front().x == ring.back().x && ring.front().y == ring.back().y)
                        ring.pop_back();
                    if (ring.size() < 3)
                        continue;
                    // The outside goes one way around and holes the other.
                    if ((area(ring) < 0) != (r > 0))
                        std::reverse(ring.begin(), ring.end());
                    rings.push_back(std::move(ring));
                }
                // Parts that lie all at no height at all are not buildings.
                if (!raised)
                    continue;
                cut.clear();
                for (const Ring& ring : rings) {
                    if (Ring c = clip(ring); c.size() >= 3)
                        cut.push_back(std::move(c));
                    for (size_t v = 0; v < ring.size(); v++) {
                        const P p = ring[v], q = ring[(v + 1) % ring.size()];
                        // The next tile has those that are outside.
                        if ((p.x < 0 && q.x < 0) || (p.y < 0 && q.y < 0) || (p.x > EXTENT && q.x > EXTENT) ||
                            (p.y > EXTENT && q.y > EXTENT))
                            continue;
                        out.segments.push_back({int16_t(std::lround(p.x)), int16_t(std::lround(p.y)),
                                                int16_t(std::lround(q.x)), int16_t(std::lround(q.y)), 0, 0});
                    }
                }
                fill(cut, 0, out);
            }
        }
        if (out.segments.size() > start)
            tile.runs.push_back({0, start, uint32_t(out.segments.size()) - start});
    }

    void read(const uint8_t* data, size_t size) {
        if (key.kind == BUILDING) {
            const auto chapter = apple::readTileChapter(data, size, 142);
            if (!chapter.empty())
                buildings(iosmaps::building_topology(chapter.data(), chapter.size()));
            return;
        }
        const auto from = apple::decodeVectorTile(data, size, unsigned(key.z));
        if (key.kind == LAND)
            areas(from.polygons);
        if (key.kind == ROAD) {
            lines(from.lines);
            arrows(from);
        }
        if (key.kind != PLACE)
            along(from);
        places(from);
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

bool loadStyle(const uint8_t* data, size_t size) {
    try {
        std::shared_ptr<const style::Sheet> read = style::Sheet::parse(data, size);
        std::lock_guard l(sheetLock);
        sheet = std::move(read);
        return true;
    } catch (const std::exception&) {
        return false;
    }
}

std::shared_ptr<Tile> decode(const uint8_t* data, size_t size, Key key, Shapes& shapes) {
    auto tile = std::make_shared<Tile>();
    if (!size)
        return tile;
    std::shared_ptr<const style::Sheet> with;
    {
        std::lock_guard l(sheetLock);
        with = sheet;
    }
    if (!with)
        return nullptr;
    try {
        Reader{*with, key, shapes, *tile, {}, {}}.read(data, size);
    } catch (const std::exception&) {
        return nullptr;
    }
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
