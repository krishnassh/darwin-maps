#include "map.h"
#include <algorithm>
#include <chrono>
#include <cstring>
#ifdef __ANDROID__
#include <sys/resource.h>
#endif

namespace {

int64_t millis() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

/** A colour between two, both not multiplied by their opacity. */
Color between(Color a, Color b, float t) {
    // From or to nothing, only the opacity changes.
    if (!(a >> 24))
        a = b & 0xffffff;
    if (!(b >> 24))
        b = a & 0xffffff;
    Color out = 0;
    for (int i = 0; i < 32; i += 8) {
        const float p = a >> i & 0xff, q = b >> i & 0xff;
        out |= Color(p + (q - p) * t + .5f) << i;
    }
    return out;
}

/** The land where nothing is known of it, which turns warmer close to. */
Color landColor(bool night, double zoom) {
    if (night)
        return rgba(0x3d536d);
    return between(rgba(0xf1f0eb), rgba(0xf6f4eb), float(std::clamp((zoom - 12) / 2, 0., 1.)));
}

} // namespace

std::unique_ptr<Map> Map::make(Host& host, const std::vector<const char*>& extensions, std::string& why) {
    std::unique_ptr<Map> map(new Map(host));
    why = map->gpu.start(extensions);
    if (!why.empty())
        return nullptr;
    map->setup();
    if (!map->square.data || !map->atlasImage.image) {
        why = "out of memory";
        return nullptr;
    }
    if (!extensions.empty())
        map->drawer = std::thread([m = map.get()] { m->draws(); });
    map->chooser = std::thread([m = map.get()] { m->places(); });
    return map;
}

void Map::setup() {
    const AreaCorner c[] = {{0, 0, 0, 0},      {EXTENT, 0, 0, 0}, {0, EXTENT, 0, 0},
                            {0, EXTENT, 0, 0}, {EXTENT, 0, 0, 0}, {EXTENT, EXTENT, 0, 0}};
    square = gpu.buffer(sizeof c, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
    if (square.data)
        memcpy(square.data, c, sizeof c);
    atlasImage = gpu.image(Atlas::WIDTH, Atlas::HEIGHT);
}

Map::~Map() {
    {
        std::lock_guard l(lock);
        quit = true;
    }
    wake.notify_all();
    {
        std::lock_guard l(placeLock);
        placing = false;
        age = 0;
    }
    placeWake.notify_all();
    if (drawer.joinable())
        drawer.join();
    if (chooser.joinable())
        chooser.join();
    if (swapped && fresh)
        vkDestroySurfaceKHR(gpu.instance, fresh, nullptr);
    for (auto& [key, t] : tiles)
        drop(t);
    for (auto& w : trailing)
        gpu.drop(w.buffer);
    gpu.drop(square);
    gpu.drop(atlasImage);
}

// MARK: What it is told

void Map::surface(VkSurfaceKHR surface) {
    {
        std::lock_guard l(lock);
        // One that was never drawn on.
        if (swapped && fresh)
            vkDestroySurfaceKHR(gpu.instance, fresh, nullptr);
        fresh = surface;
        swapped = true;
    }
    wake.notify_all();
}

void Map::resized() {
    {
        std::lock_guard l(lock);
        sizeChanged = dirty = true;
    }
    wake.notify_all();
}

void Map::look(const Camera& c) {
    {
        std::lock_guard l(lock);
        nextCamera = c;
        nextCamera.ready();
        dirty = true;
    }
    wake.notify_all();
}

void Map::style(bool d, bool s, bool named, bool drive) {
    {
        std::lock_guard l(lock);
        nextDark = d;
        nextSatellite = s;
        nextLabels = named;
        nextDriving = drive;
        dirty = true;
    }
    wake.notify_all();
}

void Map::markers(std::vector<Marker> m) {
    {
        std::lock_guard l(lock);
        nextMarks = std::move(m);
        dirty = true;
    }
    wake.notify_all();
}

void Map::trails(std::vector<Trail> t) {
    {
        std::lock_guard l(lock);
        nextWays = std::move(t);
        newWays = dirty = true;
    }
    wake.notify_all();
}

void Map::refresh() {
    {
        std::lock_guard l(placeLock);
        if (age)
            age++;
    }
    {
        std::lock_guard l(lock);
        dirty = true;
    }
    wake.notify_all();
}

bool Map::tile(Key key, const uint8_t* data, size_t size) {
    Shapes s;
    Loaded l;
    l.tile = decode(data, size, key, s);
    if (!l.tile)
        return false;
    const size_t cornerBytes = s.corners.size() * sizeof(AreaCorner);
    const size_t indexBytes = s.indices.size() * sizeof(uint32_t);
    const size_t segmentBytes = s.segments.size() * sizeof(Segment);
    if (cornerBytes + segmentBytes) {
        l.buffer = gpu.buffer(cornerBytes + indexBytes + segmentBytes,
                              VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        if (!l.buffer.data)
            return false;
        memcpy(l.buffer.data, s.corners.data(), cornerBytes);
        memcpy(l.buffer.data + cornerBytes, s.indices.data(), indexBytes);
        memcpy(l.buffer.data + cornerBytes + indexBytes, s.segments.data(), segmentBytes);
        l.indices = cornerBytes;
        l.segments = cornerBytes + indexBytes;
        l.count = uint32_t(s.indices.size());
    }
    {
        std::lock_guard g(tileLock);
        // Another copy can only come of asking twice.
        if (!tiles.try_emplace(key.packed(), l).second)
            gpu.destroy(l.buffer);
    }
    {
        std::lock_guard g(lock);
        dirty = true;
    }
    wake.notify_all();
    return true;
}

bool Map::ground(Key key, int width, int height, const uint8_t* pixels) {
    Loaded l;
    l.tile = std::make_shared<Tile>();
    if (width > 0) {
        l.picture = gpu.image(width, height);
        l.pixels = gpu.buffer(size_t(width) * height * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        if (!l.picture.image || !l.pixels.data) {
            gpu.destroy(l.picture);
            gpu.destroy(l.pixels);
            return false;
        }
        memcpy(l.pixels.data, pixels, l.pixels.size);
    }
    {
        std::lock_guard g(tileLock);
        if (!tiles.try_emplace(key.packed(), l).second) {
            gpu.destroy(l.picture);
            gpu.destroy(l.pixels);
            return true;
        }
    }
    {
        std::lock_guard g(lock);
        dirty = true;
    }
    wake.notify_all();
    return true;
}

bool Map::find(float x, float y, std::u16string& name, std::string& icon, double& wx, double& wy) {
    Camera c;
    {
        std::lock_guard l(lock);
        c = nextCamera;
    }
    std::lock_guard l(nameLock);
    const Item* it = names.at(x, y, c);
    if (!it)
        return false;
    name = it->name->text;
    icon = it->name->at(int(std::lround(c.zoom))).icon;
    wx = it->x;
    wy = it->y;
    return true;
}

// MARK: Threads

void Map::draws() {
    host.enter(true);
#ifdef __ANDROID__
    // As urgent as what draws the interface. Being refused only makes it less smooth.
    setpriority(PRIO_PROCESS, 0, -8);
#endif
    // What moves by itself needs no more frames than this. The fingers' come at once.
    constexpr auto PACE = std::chrono::milliseconds(15);
    auto last = std::chrono::steady_clock::now() - PACE;
    bool more = false;
    std::unique_lock l(lock);
    while (!quit) {
        const auto due = [&] {
            return quit || swapped || ((dirty || sizeChanged) && gpu.ready());
        };
        if (more && gpu.ready())
            wake.wait_until(l, last + PACE, due);
        else if (wakeAt) {
            if (!wake.wait_for(l, std::chrono::milliseconds(std::max<int64_t>(1, wakeAt - millis())), due)) {
                wakeAt = 0;
                more = gpu.ready();
                continue;
            }
        } else
            wake.wait(l, due);
        if (quit)
            break;
        if (swapped) {
            const auto next = fresh;
            fresh = VK_NULL_HANDLE;
            swapped = false;
            sizeChanged = false;
            dirty = true;
            l.unlock();
            gpu.surface(next);
            l.lock();
            continue;
        }
        if (!gpu.ready())
            continue;
        const bool resize = sizeChanged;
        dirty = sizeChanged = false;
        l.unlock();
        if (resize && !gpu.resize()) {
            l.lock();
            continue;
        }
        const auto now = std::chrono::steady_clock::now();
        const float seconds = std::min(.1f, std::chrono::duration<float>(now - last).count());
        last = now;
        more = frame(more ? seconds : .016f);
        l.lock();
        if (gpu.lost)
            break;
    }
    l.unlock();
    host.enter(false);
}

void Map::places() {
    host.enter(true);
    std::unique_lock l(placeLock);
    while (true) {
        placeWake.wait(l, [&] { return placing || !age; });
        if (!age)
            break;
        const auto sources = std::move(placeSources);
        const Camera c = placeCamera;
        const bool d = placeDark, drive = placeDriving;
        l.unlock();
        auto out = placer.place(sources, c, d, drive);
        l.lock();
        if (!age)
            break;
        items = std::move(out);
        placed = true;
        placing = false;
        l.unlock();
        placeWake.notify_all();
        {
            std::lock_guard g(lock);
            dirty = true;
        }
        wake.notify_all();
        l.lock();
    }
    l.unlock();
    host.enter(false);
}

// MARK: Where tiles are

Push Map::at(const TileId& id, float over) const {
    Push p{};
    const double size = id.size(), side = over / camera.world();
    camera.matrix(id.left() - side, id.top() - side, size + 2 * side, EXTENT, p.matrix);
    p.scale = 32767;
    p.units = float(EXTENT * camera.density / (camera.world() * size));
    return p;
}

/** The tiles of a list that are here, coarse ones first. [tileLock] must be held. */
std::vector<Map::Shown> Map::ready(const std::vector<std::pair<TileId, Key>>& list, bool standIns) {
    std::vector<Shown> out;
    for (const auto& [id, key] : list) {
        // Until a tile has come, one from further out stands in for it.
        for (int up = 0; up <= (standIns ? std::min(id.z, 6) : 0); up++) {
            const TileId p = id.parent(up);
            const Key k{key.kind, key.dark, p.z, p.x, p.y};
            const auto found = tiles.find(k.packed());
            if (found == tiles.end())
                continue;
            found->second.used = frameNumber;
            const bool there = up && std::any_of(out.begin(), out.end(), [&](const Shown& s) {
                                   return s.loaded == &found->second && s.id.lap == p.lap;
                               });
            if (!there)
                out.push_back({p, k, &found->second});
            break;
        }
    }
    std::stable_sort(out.begin(), out.end(), [](auto& a, auto& b) { return a.id.z < b.id.z; });
    return out;
}

namespace {

/** The four first lengths of a dash pattern go in one number, a byte each, and the next four in another. */
void packDashes(const std::vector<float>& dash, Paint& paint) {
    paint.dashes = uint32_t(std::min<size_t>(8, dash.size()));
    for (uint32_t i = 0; i < paint.dashes; i++) {
        uint32_t& word = i < 4 ? paint.dash0 : paint.dash1;
        word |= uint32_t(std::clamp(dash[i], 0.f, 255.f)) << 8 * (i & 3);
    }
}

/** An area's colour [part] of the way from zoom [zoom] to the next. */
Paint areaPaint(const Style& style, int zoom, float part) {
    const Look &here = style.at(zoom), &next = style.at(zoom + 1);
    Paint paint{};
    paint.dashScale = 1;
    paint.fill = between(here.shown ? here.fill : 0, next.shown ? next.fill : 0, part);
    return paint;
}

enum class Importance { Street, Main, Highway };

/**
 * How much a road matters to someone driving. The layers don't tell: a side street can be on the same one as an
 * avenue. The colours do, by day in the fill, which is greyer the bigger the road, and by night in the casing.
 */
Importance importance(const Look& look, bool night) {
    if (look.layer >= 6)
        return Importance::Highway;
    if (look.layer < 5)
        return Importance::Street;
    if (!night) {
        const uint32_t green = look.fill >> 8 & 0xff;
        return green >= 0xf0 ? Importance::Street : green > 0xd8 ? Importance::Main : Importance::Highway;
    }
    if (look.casing == rgba(0x2e3d51) || look.casing == rgba(0x26374b))
        return Importance::Highway;
    return look.casing == rgba(0x15151c, 0xc7) || look.casing == rgba(0x15151c, 0x54) ? Importance::Main
                                                                                     : Importance::Street;
}

/** Makes a road stand out for drivers: roads wider, main ones yellow and highways amber, footpaths thin. */
void forDriving(Paint& paint, const Look& look, bool night) {
    // Ferries are below the streets, and borders far above.
    if (look.layer == 2) {
        paint.width *= .6f;
        paint.casingWidth *= .6f;
    }
    if (look.layer < 4 || look.layer >= 19)
        return;
    const Importance much = importance(look, night);
    const float wider = much == Importance::Street ? 1.1f : 1.35f;
    paint.width *= wider;
    paint.casingWidth *= wider;
    const auto recolour = [](Color& of, uint32_t to) {
        if (of >> 24)
            of = (of & 0xff000000) | (rgba(to) & 0xffffff);
    };
    if (much == Importance::Main) {
        recolour(paint.fill, night ? 0x8a8a72 : 0xffe9a0);
        recolour(paint.casing, night ? 0x3d3b30 : 0xd4b354);
    } else if (much == Importance::Highway) {
        recolour(paint.fill, night ? 0xb08d45 : 0xffcc4d);
        recolour(paint.casing, night ? 0x4d3d1c : 0xc4901c);
    } else if (!night) {
        recolour(paint.casing, 0xc2c5cc);
    }
}

/** A line's colours and widths, the widths made [grow] times what Apple gives. */
Paint linePaint(const Style& style, int zoom, float part, float grow, bool white) {
    const Look &here = style.at(zoom), &next = style.at(zoom + 1);
    Paint paint{};
    paint.dashScale = 1;
    if (!here.shown)
        return paint;
    const Look& to = next.shown ? next : here;
    // Over pictures of the ground, roads are only a pale wash.
    paint.fill = white ? rgba(0xffffff, 90) : between(here.fill, to.fill, part);
    paint.casing = white ? 0 : between(here.casing, to.casing, part);
    paint.width = (here.width + (to.width - here.width) * part) * grow;
    paint.casingWidth = (here.casingWidth + (to.casingWidth - here.casingWidth) * part) * grow;
    packDashes(here.dash, paint);
    return paint;
}

/** A colour [part] of the way to white, or to black if [part] is less than 0. It stays as see-through. */
Color lighter(Color c, float part) {
    return between(c, (c & 0xff000000) | (part > 0 ? 0xffffff : 0), std::abs(part));
}

/** What the paints of buildings that stand up hold: the roof to fill with, the walls as the casing. */
Paint roofPaint(Paint area, const Look& edge, bool night) {
    if (!(area.fill >> 24))
        return area;
    // Opaque, as what is behind a building is hidden by it.
    const Color fill = area.fill | 0xff000000;
    area.fill = night ? fill : between(fill, rgba(0xe9e7e6), .6f);
    area.casing = night ? lighter(fill, -.22f) : edge.casing;
    return area;
}

/** The light along the edge of a roof. */
Paint rimPaint(const Paint& roof, bool night) {
    Paint p{};
    p.dashScale = 1;
    if (!(roof.fill >> 24))
        return p;
    p.fill = lighter(roof.fill, night ? .12f : .45f);
    p.width = .9f;
    return p;
}

} // namespace

/** Works out how each of the tiles' styles looks at this zoom, for the chip to look up. */
void Map::paints(std::vector<Shown>& list, bool areas, bool white) {
    const int zoom = int(std::floor(camera.zoom));
    const float part = float(camera.zoom - zoom);
    // Closer than Apple has a style for, everything just grows.
    const float grow = camera.zoom > 19 ? std::exp2(float(camera.zoom - 19)) : 1;
    for (Shown& shown : list) {
        const auto& styles = areas ? shown.loaded->tile->areaStyles : shown.loaded->tile->lineStyles;
        VkDeviceSize offset = 0;
        // One more than there are styles, for the land under the tile.
        auto* out = reinterpret_cast<Paint*>(gpu.stream((styles.size() + 1) * sizeof(Paint), sizeof(Paint), offset));
        if (!out) {
            shown.loaded = nullptr;
            continue;
        }
        (areas ? shown.areas : shown.lines) = uint32_t(offset / sizeof(Paint));
        // The edges of buildings are lines too, and stay as they are.
        const bool drive = driving && !areas && shown.key.kind == ROAD;
        for (const Style& style : styles) {
            Paint paint = areas ? areaPaint(style, zoom, part) : linePaint(style, zoom, part, grow, white);
            if (drive)
                forDriving(paint, style.at(zoom), dark);
            *out++ = paint;
        }
        *out = {};
        out->fill = landColor(dark, camera.zoom);
    }
    std::erase_if(list, [](const Shown& s) { return !s.loaded; });
}

/** The paints of buildings that stand up: roofs and walls in the areas' list, rims in the lines'. */
void Map::standingPaints(std::vector<Shown>& list) {
    const bool night = dark;
    const int zoom = int(std::floor(camera.zoom));
    const float part = float(camera.zoom - zoom);
    for (Shown& shown : list) {
        const Tile& tile = *shown.loaded->tile;
        const size_t count = tile.areaStyles.size();
        VkDeviceSize offset = 0;
        auto* out = reinterpret_cast<Paint*>(gpu.stream(2 * count * sizeof(Paint), sizeof(Paint), offset));
        if (!out) {
            shown.loaded = nullptr;
            continue;
        }
        shown.areas = uint32_t(offset / sizeof(Paint));
        shown.lines = shown.areas + uint32_t(count);
        for (size_t i = 0; i < count; i++) {
            // A building's edge has the same number as its area.
            const Look& edge = i < tile.lineStyles.size() ? tile.lineStyles[i].at(zoom) : Style().at(zoom);
            const Paint roof = roofPaint(areaPaint(tile.areaStyles[i], zoom, part), edge, night);
            out[i] = roof;
            out[count + i] = rimPaint(roof, night);
        }
    }
    std::erase_if(list, [](const Shown& s) { return !s.loaded; });
}

/** How high buildings stand now, from 0 to 1: they rise as the map is tilted, and as it comes close to them. */
float Map::rise() const {
    const double tilted = std::clamp(camera.tilt / 20, 0., 1.), close = std::clamp((camera.zoom - 14.4) / .8, 0., 1.);
    return float(tilted * close);
}

/** The height of a tile's buildings, in the tile's units. */
float Map::lift(const TileId& id) const {
    constexpr double AROUND = 40'075'017;
    // The world is stretched away from the equator, and so are its metres.
    const double stretch = std::cosh(M_PI * (1 - 2 * (id.top() + id.size() / 2)));
    return float(BUILDING_HEIGHT * stretch / (AROUND * id.size()) * EXTENT) * rise();
}

/** Lines go layer by layer over all tiles, edges first, so that roads join where they cross. */
void Map::roads(const std::vector<Shown>& list, bool white) {
    struct Piece {
        int layer;
        uint32_t tile, first, count;
        bool clear;
    };

    static thread_local std::vector<Piece> pieces;
    pieces.clear();
    const int z = int(std::floor(camera.zoom));
    for (uint32_t i = 0; i < list.size(); i++) {
        const Tile& tile = *list[i].loaded->tile;
        for (const Run& run : tile.runs) {
            const Look& l = tile.lineStyles[run.style].at(z);
            if (!l.shown)
                continue;
            const bool clear = white || l.fill >> 24 < 255;
            // Runs are in the order they are drawn in, and mostly follow one another.
            if (!pieces.empty())
                if (Piece& p = pieces.back(); p.tile == i && p.layer == l.layer && p.first + p.count == run.first) {
                    p.count += run.count;
                    p.clear |= clear;
                    continue;
                }
            pieces.push_back({l.layer, i, run.first, run.count, clear});
        }
    }
    std::stable_sort(pieces.begin(), pieces.end(), [](auto& a, auto& b) { return a.layer < b.layer; });
    for (size_t from = 0, to; from < pieces.size(); from = to) {
        for (to = from; to < pieces.size() && pieces[to].layer == pieces[from].layer;)
            to++;
        const bool clear = std::any_of(pieces.begin() + from, pieces.begin() + to, [](auto& p) { return p.clear; });
        for (uint32_t pass = white ? 1 : 0; pass < 2; pass++) {
            gpu.use(clear ? Draw::Once : Draw::Line, mark = mark % 255 + 1);
            for (size_t i = from; i < to; i++) {
                const Shown& s = list[pieces[i].tile];
                Push p = at(s.id, 0);
                p.base = s.lines;
                p.pass = pass;
                gpu.push(p);
                gpu.vertices(s.loaded->buffer.buffer, s.loaded->segments);
                gpu.draw(4, pieces[i].count, pieces[i].first);
            }
        }
    }
}

/** The edges of buildings, or in the first pass their walls, moved by [by] pixels to the right and down. */
void Map::edges(const std::vector<Shown>& list, uint32_t pass, float by) {
    gpu.use(Draw::Line);
    for (const Shown& s : list) {
        const Tile& tile = *s.loaded->tile;
        if (tile.runs.empty())
            continue;
        Push p = at(s.id, 0);
        for (int c = 0; c < 4; c++) {
            p.matrix[4 * c] += p.matrix[4 * c + 3] * 2 * by / float(camera.width);
            p.matrix[4 * c + 1] += p.matrix[4 * c + 3] * 2 * by / float(camera.height);
        }
        p.base = s.lines;
        p.pass = pass;
        gpu.push(p);
        gpu.vertices(s.loaded->buffer.buffer, s.loaded->segments);
        // All of the tile's lines are edges, one after another.
        gpu.draw(4, tile.runs.back().first + tile.runs.back().count);
    }
}

/** Routes, each of one colour, edges first. */
void Map::ways() {
    gpu.use(Draw::Trail);
    for (size_t from = 0, to; from < trailing.size(); from = to) {
        const Trail& first = trailing[from].trail;
        for (to = from; to < trailing.size() && trailing[to].trail.color == first.color;)
            to++;
        VkDeviceSize offset = 0;
        auto* paint = reinterpret_cast<Paint*>(gpu.stream(sizeof(Paint), sizeof(Paint), offset));
        if (!paint)
            return;
        *paint = {first.color, first.edge, first.width, first.width + 2 * first.edgeWidth, 0, 0, 0, 1};
        for (uint32_t pass = 0; pass < 2; pass++)
            for (size_t i = from; i < to; i++) {
                const Way& w = trailing[i];
                if (!w.buffer.data)
                    continue;
                Push p{};
                // A route is drawn in the lap of the world nearest to the camera.
                camera.matrix(w.trail.x + std::rint(camera.x - w.trail.x), w.trail.y, 1, 1, p.matrix);
                p.scale = 1;
                p.units = float(camera.density / camera.world());
                p.base = uint32_t(offset / sizeof(Paint));
                p.pass = pass;
                gpu.push(p);
                gpu.vertices(w.buffer.buffer, 0);
                gpu.draw(4, uint32_t(w.trail.points.size() / 2 - 1));
            }
    }
}

/** Asks for the tiles that are missing, most wanted first, when that has changed. */
void Map::send(const std::vector<Key>& keys) {
    std::vector<uint64_t> missing;
    for (const Key& k : keys) {
        const uint64_t p = k.packed();
        if (!tiles.count(p))
            missing.push_back(p);
    }
    if (missing == asked)
        return;
    asked = std::move(missing);
    host.want(asked);
}

void Map::drop(Loaded& l) {
    gpu.drop(l.buffer);
    gpu.drop(l.picture);
    gpu.drop(l.pixels);
}

/** Lets go of the tiles not used lately beyond [most]. */
void Map::trim(size_t most) {
    if (tiles.size() <= most + most / 8)
        return;
    std::vector<std::pair<uint64_t, uint64_t>> old;
    for (const auto& [key, t] : tiles)
        if (t.used < frameNumber)
            old.push_back({t.used, key});
    std::sort(old.begin(), old.end());
    for (const auto& [used, key] : old) {
        if (tiles.size() <= most)
            return;
        const auto found = tiles.find(key);
        drop(found->second);
        tiles.erase(found);
    }
}

// MARK: A frame

/** Draws a frame. Returns whether another should follow at once. */
bool Map::frame(float seconds) {
    if (!gpu.begin())
        return false;
    takeRequests();
    fillTrailBuffers();
    frameNumber++;

    Scene scene = chooseTiles();
    placeNames(scene);
    bool fading = gatherNames(seconds);
    fading |= gatherMarkers();
    uploadSprites();
    const bool moreGround = uploadGround(scene.grounds);
    render(scene);
    gpu.end();
    return fading || moreGround;
}

/** Takes over what other threads have asked for since the last frame. */
void Map::takeRequests() {
    bool looksDifferent;
    {
        std::lock_guard l(lock);
        camera = nextCamera;
        looksDifferent =
            dark != nextDark || satellite != nextSatellite || labels != nextLabels || driving != nextDriving;
        dark = nextDark;
        satellite = nextSatellite;
        labels = nextLabels;
        driving = nextDriving;
        marks = nextMarks;
        if (newWays) {
            for (auto& way : trailing)
                gpu.drop(way.buffer);
            trailing.clear();
            for (auto& trail : nextWays)
                if (trail.points.size() >= 4)
                    trailing.push_back({std::move(trail), {}});
            nextWays.clear();
            newWays = false;
        }
    }
    if (!looksDifferent)
        return;
    // The names on the screen were chosen for the other look.
    placedFor.clear();
    placedAge = 0;
    placedAt = 0;
    std::lock_guard l(nameLock);
    names.clear();
}

/** Puts the routes that are new on the chip: one instance for each piece. */
void Map::fillTrailBuffers() {
    for (auto& way : trailing) {
        if (way.buffer.data)
            continue;
        const auto& points = way.trail.points;
        way.buffer = gpu.buffer((points.size() / 2 - 1) * sizeof(TrailPiece), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (!way.buffer.data)
            continue;
        auto* out = reinterpret_cast<TrailPiece*>(way.buffer.data);
        for (size_t i = 0; i + 3 < points.size(); i += 2)
            *out++ = {points[i], points[i + 1], points[i + 2], points[i + 3], 0, 0};
    }
}

/** Which tiles are on the screen and have come. Asks for those that are missing. */
Map::Scene Map::chooseTiles() {
    const bool night = dark || satellite;
    const int z = int(std::floor(camera.zoom));
    // Apple has each kind only at some zooms. Those between are stretched from further out.
    const int landZoom = z >= 14 ? 14 : z >= 12 ? 12 : z >= 10 ? 10 : std::clamp(z, 1, 8);
    const int placeZoom = z >= 13   ? std::min(z, 17)
                          : z == 12 ? 12
                          : z >= 10 ? 10
                          : z == 9  ? 9
                          : z >= 7  ? 7
                          : z == 6  ? 6
                          : z >= 4  ? 4
                                    : 0;

    std::vector<Key> wanted;
    using List = std::vector<std::pair<TileId, Key>>;
    auto keys = [&](Kind kind, int zoom, double least = 0) {
        List out;
        for (const TileId& t : camera.tiles(zoom, least)) {
            out.push_back({t, Key{kind, night && kind != SATELLITE, t.z, t.x, t.y}});
            wanted.push_back(out.back().second);
        }
        return out;
    };
    // Most wanted first.
    const List ground = satellite ? keys(SATELLITE, std::clamp(z + 1, 3, 19), .3) : List();
    // Over pictures of the ground, for the names of towns and districts.
    const List land = keys(LAND, landZoom);
    // Borders begin at 2, and are among the roads. Apple has no such tiles further out than 3.
    const List road = z >= 2 ? keys(ROAD, std::clamp(z, 3, 15), .25) : List();
    const List place = placeZoom ? keys(PLACE, placeZoom, .45) : List();
    const List building = camera.zoom >= 14.4 && !satellite ? keys(BUILDING, 15, .4) : List();
    // A few tiles from further out, to have something to show at once when the map moves on.
    keys(LAND, landZoom >= 14 ? 12 : landZoom >= 12 ? 10 : landZoom >= 10 ? 8 : std::max(1, landZoom - 2));
    if (z >= 5)
        keys(ROAD, std::min(z, 15) - 2, .25);
    if (satellite)
        keys(SATELLITE, std::max(3, z - 2), .3);

    Scene scene;
    std::lock_guard l(tileLock);
    scene.grounds = ready(ground, true);
    scene.lands = ready(land, true);
    scene.roads = ready(road, true);
    scene.places = ready(place, true);
    scene.buildings = ready(building, false);
    send(wanted);
    trim(satellite ? 130 : camera.tilt > 0 ? 220 : 160);
    return scene;
}

/** Names are placed anew on the other thread, a few times a second while anything moves. */
void Map::placeNames(const Scene& scene) {
    const bool night = dark || satellite;
    std::vector<Source> sources;
    if (labels)
        for (const auto* list : {&scene.lands, &scene.roads, &scene.places})
            for (const Shown& s : *list)
                sources.push_back({s.loaded->tile, s.id, s.key.kind});

    const int64_t now = millis();
    wakeAt = 0;
    std::lock_guard l(placeLock);
    if (placed) {
        placed = false;
        // Those chosen for another look are of no use any more.
        if (placeDark == night && placeDriving == driving && placedAt) {
            std::lock_guard g(nameLock);
            names.show(std::move(items));
        }
        items.clear();
    }
    const auto sameTile = [](const Source& a, const Source& b) {
        return a.tile == b.tile && a.id.lap == b.id.lap;
    };
    const bool same = placedAge == age && placedCamera.same(camera) && placedFor.size() == sources.size() &&
                      std::equal(sources.begin(), sources.end(), placedFor.begin(), sameTile);
    if (same || placing)
        return;
    if (now - placedAt < 100) {
        wakeAt = placedAt + 100;
        return;
    }
    placeSources = placedFor = sources;
    placeCamera = placedCamera = camera;
    placeDark = night;
    placeDriving = driving;
    placedAge = age;
    placedAt = now;
    placing = true;
    placeWake.notify_all();
}

/** Starts this frame's sprites with the names. Returns whether any is still fading. */
bool Map::gatherNames(float seconds) {
    corners.clear();
    std::lock_guard l(nameLock);
    return names.draw(camera, seconds, atlas, corners);
}

/** Adds the markers. Returns whether another frame is needed to draw what this one had to leave out. */
bool Map::gatherMarkers() {
    bool startedOver = false;
    for (const Marker& marker : marks) {
        auto& picture = stamps[marker.image];
        if (!picture)
            picture = host.marker(marker.image);
        if (!picture)
            continue;
        const int before = atlas.age;
        atlas.add(picture);
        // A full atlas was emptied, and with it what the names had there.
        if (atlas.age != before) {
            corners.clear();
            startedOver = true;
        }
        const Point p = camera.project(marker.x + std::rint(camera.x - marker.x), marker.y);
        const float width = float(picture->width), height = float(picture->height);
        const float turn = marker.turns ? float(marker.bearing - camera.bearing) : 0;
        Names::quad(*picture, p.x, p.y - (marker.foot ? height / 2 : 0), width, height, 1, corners, turn);
    }
    if (stamps.size() > 300)
        stamps.clear();
    return startedOver;
}

/** Sends the sprites that are new in the atlas to the chip. */
void Map::uploadSprites() {
    if (atlas.fresh.empty())
        return;
    size_t size = 0;
    for (const auto& sprite : atlas.fresh)
        size += sprite->pixels.size();
    Buffer staging = gpu.buffer(size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
    std::vector<VkBufferImageCopy> parts;
    size_t at = 0;
    if (staging.data)
        for (const auto& sprite : atlas.fresh) {
            memcpy(staging.data + at, sprite->pixels.data(), sprite->pixels.size());
            VkBufferImageCopy part{};
            part.bufferOffset = at;
            part.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            part.imageOffset = {sprite->x, sprite->y, 0};
            part.imageExtent = {uint32_t(sprite->width), uint32_t(sprite->height), 1};
            parts.push_back(part);
            at += sprite->pixels.size();
        }
    atlas.fresh.clear();
    if (!staging.data)
        return;
    gpu.copy(staging, atlasImage, parts, atlasFresh);
    atlasFresh = false;
}

/** Sends a few new pictures of the ground to the chip. Returns whether there may be more. */
bool Map::uploadGround(const std::vector<Shown>& grounds) {
    int left = 6;
    for (const Shown& shown : grounds) {
        Loaded& loaded = *shown.loaded;
        if (!loaded.pixels.data || left == 0)
            continue;
        left--;
        VkBufferImageCopy part{};
        part.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        part.imageExtent = {uint32_t(loaded.picture.width), uint32_t(loaded.picture.height), 1};
        gpu.copy(loaded.pixels, loaded.picture, {part}, true);
        loaded.pixels = {};
    }
    return left == 0;
}

// MARK: Drawing, from the bottom up

void Map::render(Scene& scene) {
    const bool night = dark || satellite;
    mark = 0;
    const bool standing = rise() > 0;
    if (!satellite) {
        paints(scene.lands, true, false);
        if (standing)
            standingPaints(scene.buildings);
        else {
            paints(scene.buildings, true, false);
            paints(scene.buildings, false, false);
        }
    }
    // Pictures of the ground without names have nothing else drawn over them.
    if (satellite && !labels)
        scene.roads.clear();
    paints(scene.roads, false, satellite);
    gpu.clear(satellite ? rgba(0x10141c) : landColor(night, camera.zoom));

    if (satellite)
        drawGround(scene.grounds);
    else {
        drawLand(scene.lands);
        if (!standing)
            drawBuildings(scene.buildings);
    }
    if (!standing && std::floor(camera.zoom) >= 15)
        edges(scene.buildings, 1, 0);
    roads(scene.roads, satellite);
    // Over the roads, which they hide, and under the route, which has to stay in sight.
    if (standing)
        drawStanding(scene.buildings);
    ways();
    drawSprites();
}

void Map::drawGround(const std::vector<Shown>& grounds) {
    gpu.use(Draw::Picture);
    gpu.vertices(square.buffer, 0);
    for (const Shown& s : grounds) {
        if (!s.loaded->picture.image || s.loaded->pixels.data)
            continue;
        gpu.texture(s.loaded->picture);
        if (!s.loaded->picture.set)
            continue;
        // Laid half a pixel over its edges, or a line can show where two tiles meet.
        gpu.push(at(s.id, .5f));
        gpu.draw(6);
    }
}

/** The triangles of a tile's areas, in the colours that [push] points to. */
void Map::drawAreas(const Loaded& loaded, const Push& push) {
    gpu.push(push);
    gpu.vertices(loaded.buffer.buffer, 0);
    gpu.indices(loaded.buffer.buffer, loaded.indices);
    gpu.drawIndexed(loaded.count);
}

void Map::drawLand(const std::vector<Shown>& lands) {
    gpu.use(Draw::Area);
    // Coarse tiles stand in under fine ones, which then have to cover them up.
    const bool mixed = !lands.empty() && lands.front().id.z != lands.back().id.z;
    for (const Shown& s : lands) {
        // A tile without any areas is not whole.
        if (!s.loaded->count)
            continue;
        Push push = at(s.id, .5f);
        if (mixed) {
            push.base = s.areas + uint32_t(s.loaded->tile->areaStyles.size());
            gpu.push(push);
            gpu.vertices(square.buffer, 0);
            gpu.draw(6);
        }
        push.base = s.areas;
        drawAreas(*s.loaded, push);
    }
}

void Map::drawBuildings(const std::vector<Shown>& buildings) {
    // The walls stick out from under the roofs, as if seen from just above.
    edges(buildings, 0, wallWidth(float(camera.zoom)) / 2 * camera.density);
    gpu.use(Draw::Area);
    for (const Shown& s : buildings) {
        if (!s.loaded->count)
            continue;
        Push push = at(s.id, 0);
        push.base = s.areas;
        drawAreas(*s.loaded, push);
    }
}

void Map::drawStanding(const std::vector<Shown>& buildings) {
    const auto lines = [&](const Shown& s, const Push& push) {
        const auto& runs = s.loaded->tile->runs;
        if (runs.empty())
            return;
        gpu.push(push);
        gpu.vertices(s.loaded->buffer.buffer, s.loaded->segments);
        // All of the tile's lines are edges, one after another.
        gpu.draw(4, runs.back().first + runs.back().count);
    };
    gpu.use(Draw::Wall);
    for (const Shown& s : buildings) {
        Push push = at(s.id, 0);
        push.base = s.areas;
        push.lift = lift(s.id);
        lines(s, push);
    }
    gpu.use(Draw::Roof);
    for (const Shown& s : buildings) {
        if (!s.loaded->count)
            continue;
        Push push = at(s.id, 0);
        push.base = s.areas;
        push.lift = lift(s.id);
        drawAreas(*s.loaded, push);
    }
    gpu.use(Draw::Rim);
    for (const Shown& s : buildings) {
        Push push = at(s.id, 0);
        push.base = s.lines;
        push.pass = 1;
        // A little above the roof, or the two would fight over which is in front.
        push.lift = lift(s.id) * 1.01f;
        lines(s, push);
    }
}

/** Names and markers, over everything else. */
void Map::drawSprites() {
    if (corners.empty() || atlasFresh)
        return;
    VkDeviceSize offset = 0;
    auto* out = gpu.stream(corners.size() * sizeof(Corner), 4, offset);
    if (!out)
        return;
    memcpy(out, corners.data(), corners.size() * sizeof(Corner));
    gpu.use(Draw::Sprite);
    Push push{};
    push.scale = float(camera.width);
    push.units = float(camera.height);
    gpu.push(push);
    gpu.texture(atlasImage);
    gpu.vertices(gpu.streaming(), offset);
    gpu.draw(uint32_t(corners.size()));
}

const uint8_t* Map::snapshot(int width, int height) {
    if ((gpu.width != width || gpu.height != height || !gpu.ready()) && !gpu.offscreen(width, height))
        return nullptr;
    // Once to ask for names, and again until they are all there.
    for (int i = 0; i < 4; i++) {
        placedAt = 1;
        frame(1);
        std::unique_lock l(placeLock);
        placeWake.wait(l, [&] { return !placing; });
    }
    frame(1);
    frame(1);
    return gpu.pixels();
}
