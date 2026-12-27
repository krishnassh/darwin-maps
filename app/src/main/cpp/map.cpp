#include "map.h"
#include <algorithm>
#include <chrono>
#include <cstring>
#ifdef __ANDROID__
#include <sys/resource.h>
#endif

namespace {

int64_t millis() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

/** A colour between two, both not multiplied by their opacity. */
Color between(Color a, Color b, float t) {
    // From or to nothing, only the opacity changes.
    if (!(a >> 24)) a = b & 0xffffff;
    if (!(b >> 24)) b = a & 0xffffff;
    Color out = 0;
    for (int i = 0; i < 32; i += 8) {
        const float p = a >> i & 0xff, q = b >> i & 0xff;
        out |= Color(p + (q - p) * t + .5f) << i;
    }
    return out;
}

/** The land where nothing is known of it, which turns warmer close to. */
Color landColor(bool night, double zoom) {
    if (night) return rgba(0x3d536d);
    return between(rgba(0xf1f0eb), rgba(0xf6f4eb), float(std::clamp((zoom - 12) / 2, 0., 1.)));
}

}  // namespace

std::unique_ptr<Map> Map::make(Host& host, const std::vector<const char*>& extensions, std::string& why) {
    std::unique_ptr<Map> map(new Map(host));
    why = map->gpu.start(extensions);
    if (!why.empty()) return nullptr;
    map->setup();
    if (!map->square.data || !map->atlasImage.image) { why = "out of memory"; return nullptr; }
    if (!extensions.empty()) map->drawer = std::thread([m = map.get()] { m->draws(); });
    map->chooser = std::thread([m = map.get()] { m->places(); });
    return map;
}

void Map::setup() {
    const AreaCorner c[] = {{0, 0, 0, 0}, {EXTENT, 0, 0, 0}, {0, EXTENT, 0, 0}, {0, EXTENT, 0, 0}, {EXTENT, 0, 0, 0}, {EXTENT, EXTENT, 0, 0}};
    square = gpu.buffer(sizeof c, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
    if (square.data) memcpy(square.data, c, sizeof c);
    atlasImage = gpu.image(Atlas::WIDTH, Atlas::HEIGHT);
}

Map::~Map() {
    { std::lock_guard l(lock); quit = true; }
    wake.notify_all();
    { std::lock_guard l(placeLock); placing = false; age = 0; }
    placeWake.notify_all();
    if (drawer.joinable()) drawer.join();
    if (chooser.joinable()) chooser.join();
    if (swapped && fresh) vkDestroySurfaceKHR(gpu.instance, fresh, nullptr);
    for (auto& [key, t] : tiles) drop(t);
    for (auto& w : trailing) gpu.drop(w.buffer);
    gpu.drop(square);
    gpu.drop(atlasImage);
}

// MARK: What it is told

void Map::surface(VkSurfaceKHR surface) {
    {
        std::lock_guard l(lock);
        // One that was never drawn on.
        if (swapped && fresh) vkDestroySurfaceKHR(gpu.instance, fresh, nullptr);
        fresh = surface;
        swapped = true;
    }
    wake.notify_all();
}

void Map::resized() { { std::lock_guard l(lock); sizeChanged = dirty = true; } wake.notify_all(); }
void Map::look(const Camera& c) { { std::lock_guard l(lock); nextCamera = c; nextCamera.ready(); dirty = true; } wake.notify_all(); }
void Map::style(bool d, bool s) { { std::lock_guard l(lock); nextDark = d; nextSatellite = s; dirty = true; } wake.notify_all(); }
void Map::markers(std::vector<Marker> m) { { std::lock_guard l(lock); nextMarks = std::move(m); dirty = true; } wake.notify_all(); }
void Map::trails(std::vector<Trail> t) { { std::lock_guard l(lock); nextWays = std::move(t); newWays = dirty = true; } wake.notify_all(); }
void Map::refresh() {
    { std::lock_guard l(placeLock); if (age) age++; }
    { std::lock_guard l(lock); dirty = true; }
    wake.notify_all();
}

bool Map::tile(Key key, const uint8_t* data, size_t size) {
    Shapes s;
    Loaded l;
    l.tile = decode(data, size, key, s);
    if (!l.tile) return false;
    const size_t cornerBytes = s.corners.size() * sizeof(AreaCorner), indexBytes = s.indices.size() * 4, segmentBytes = s.segments.size() * sizeof(Segment);
    if (cornerBytes + segmentBytes) {
        l.buffer = gpu.buffer(cornerBytes + indexBytes + segmentBytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        if (!l.buffer.data) return false;
        memcpy(l.buffer.data, s.corners.data(), cornerBytes);
        memcpy(l.buffer.data + cornerBytes, s.indices.data(), indexBytes);
        memcpy(l.buffer.data + cornerBytes + indexBytes, s.segments.data(), segmentBytes);
        l.indices = cornerBytes; l.segments = cornerBytes + indexBytes; l.count = uint32_t(s.indices.size());
    }
    {
        std::lock_guard g(tileLock);
        // Another copy can only come of asking twice.
        if (!tiles.try_emplace(key.packed(), l).second) gpu.destroy(l.buffer);
    }
    { std::lock_guard g(lock); dirty = true; }
    wake.notify_all();
    return true;
}

bool Map::ground(Key key, int width, int height, const uint8_t* pixels) {
    Loaded l;
    l.tile = std::make_shared<Tile>();
    if (width > 0) {
        l.picture = gpu.image(width, height);
        l.pixels = gpu.buffer(size_t(width) * height * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        if (!l.picture.image || !l.pixels.data) { gpu.destroy(l.picture); gpu.destroy(l.pixels); return false; }
        memcpy(l.pixels.data, pixels, l.pixels.size);
    }
    {
        std::lock_guard g(tileLock);
        if (!tiles.try_emplace(key.packed(), l).second) { gpu.destroy(l.picture); gpu.destroy(l.pixels); return true; }
    }
    { std::lock_guard g(lock); dirty = true; }
    wake.notify_all();
    return true;
}

bool Map::find(float x, float y, std::u16string& name, std::string& icon, double& wx, double& wy) {
    Camera c;
    { std::lock_guard l(lock); c = nextCamera; }
    std::lock_guard l(nameLock);
    const Item* it = names.at(x, y, c);
    if (!it) return false;
    name = it->name->text;
    icon = it->name->at(int(std::lround(c.zoom))).icon;
    wx = it->x; wy = it->y;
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
        const auto due = [&] { return quit || swapped || ((dirty || sizeChanged) && gpu.ready()); };
        if (more && gpu.ready()) wake.wait_until(l, last + PACE, due);
        else if (wakeAt) {
            if (!wake.wait_for(l, std::chrono::milliseconds(std::max<int64_t>(1, wakeAt - millis())), due)) { wakeAt = 0; more = gpu.ready(); continue; }
        } else wake.wait(l, due);
        if (quit) break;
        if (swapped) {
            const auto next = fresh;
            fresh = VK_NULL_HANDLE;
            swapped = false; sizeChanged = false; dirty = true;
            l.unlock();
            gpu.surface(next);
            l.lock();
            continue;
        }
        if (!gpu.ready()) continue;
        const bool resize = sizeChanged;
        dirty = sizeChanged = false;
        l.unlock();
        if (resize && !gpu.resize()) { l.lock(); continue; }
        const auto now = std::chrono::steady_clock::now();
        const float seconds = std::min(.1f, std::chrono::duration<float>(now - last).count());
        last = now;
        more = frame(more ? seconds : .016f);
        l.lock();
        if (gpu.lost) break;
    }
    l.unlock();
    host.enter(false);
}

void Map::places() {
    host.enter(true);
    std::unique_lock l(placeLock);
    while (true) {
        placeWake.wait(l, [&] { return placing || !age; });
        if (!age) break;
        const auto sources = std::move(placeSources);
        const Camera c = placeCamera;
        const bool d = placeDark;
        l.unlock();
        auto out = placer.place(sources, c, d);
        l.lock();
        if (!age) break;
        items = std::move(out);
        placed = true;
        placing = false;
        l.unlock();
        placeWake.notify_all();
        { std::lock_guard g(lock); dirty = true; }
        wake.notify_all();
        l.lock();
    }
    l.unlock();
    host.enter(false);
}

// MARK: A frame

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
            if (found == tiles.end()) continue;
            found->second.used = count;
            const bool there = up && std::any_of(out.begin(), out.end(), [&](const Shown& s) { return s.loaded == &found->second && s.id.lap == p.lap; });
            if (!there) out.push_back({p, k, &found->second});
            break;
        }
    }
    std::stable_sort(out.begin(), out.end(), [](auto& a, auto& b) { return a.id.z < b.id.z; });
    return out;
}

/** Works out how each of the tiles' styles looks at this zoom, for the chip to look up. */
void Map::paints(std::vector<Shown>& list, bool areas, bool white) {
    const int z = int(std::floor(camera.zoom));
    const float t = float(camera.zoom - z);
    // Closer than Apple has a style for, everything just grows.
    const float grow = camera.zoom > 19 ? std::exp2(float(camera.zoom - 19)) : 1;
    for (Shown& s : list) {
        const auto& styles = areas ? s.loaded->tile->areaStyles : s.loaded->tile->lineStyles;
        VkDeviceSize offset = 0;
        auto* out = reinterpret_cast<Paint*>(gpu.stream((styles.size() + 1) * sizeof(Paint), sizeof(Paint), offset));
        if (!out) { s.loaded = nullptr; continue; }
        (areas ? s.areas : s.lines) = uint32_t(offset / sizeof(Paint));
        for (const Style& style : styles) {
            const Look &a = style.at(z), &b = style.at(z + 1);
            Paint p{};
            p.dashScale = 1;
            if (areas) p.fill = between(a.shown ? a.fill : 0, b.shown ? b.fill : 0, t);
            else if (a.shown) {
                const Look& n = b.shown ? b : a;
                p.fill = white ? rgba(0xffffff, 90) : between(a.fill, n.fill, t);
                p.casing = white ? 0 : between(a.casing, n.casing, t);
                p.width = (a.width + (n.width - a.width) * t) * grow;
                p.casingWidth = (a.casingWidth + (n.casingWidth - a.casingWidth) * t) * grow;
                p.dashes = uint32_t(std::min<size_t>(8, a.dash.size()));
                for (uint32_t i = 0; i < p.dashes; i++)
                    (i < 4 ? p.dash0 : p.dash1) |= uint32_t(std::clamp(a.dash[i], 0.f, 255.f)) << 8 * (i & 3);
            }
            *out++ = p;
        }
        // For the land under a tile.
        *out = {};
        out->fill = landColor(dark, camera.zoom);
    }
    std::erase_if(list, [](const Shown& s) { return !s.loaded; });
}

/** Lines go layer by layer over all tiles, edges first, so that roads join where they cross. */
void Map::roads(const std::vector<Shown>& list, bool white) {
    struct Piece { int layer; uint32_t tile, first, count; bool clear; };
    static thread_local std::vector<Piece> pieces;
    pieces.clear();
    const int z = int(std::floor(camera.zoom));
    for (uint32_t i = 0; i < list.size(); i++) {
        const Tile& tile = *list[i].loaded->tile;
        for (const Run& run : tile.runs) {
            const Look& l = tile.lineStyles[run.style].at(z);
            if (!l.shown) continue;
            const bool clear = white || l.fill >> 24 < 255;
            // Runs are in the order they are drawn in, and mostly follow one another.
            if (!pieces.empty()) if (Piece& p = pieces.back(); p.tile == i && p.layer == l.layer && p.first + p.count == run.first) {
                p.count += run.count; p.clear |= clear;
                continue;
            }
            pieces.push_back({l.layer, i, run.first, run.count, clear});
        }
    }
    std::stable_sort(pieces.begin(), pieces.end(), [](auto& a, auto& b) { return a.layer < b.layer; });
    for (size_t from = 0, to; from < pieces.size(); from = to) {
        for (to = from; to < pieces.size() && pieces[to].layer == pieces[from].layer;) to++;
        const bool clear = std::any_of(pieces.begin() + from, pieces.begin() + to, [](auto& p) { return p.clear; });
        for (uint32_t pass = white ? 1 : 0; pass < 2; pass++) {
            gpu.use(clear ? Draw::Once : Draw::Line, mark = mark % 255 + 1);
            for (size_t i = from; i < to; i++) {
                const Shown& s = list[pieces[i].tile];
                Push p = at(s.id, 0);
                p.base = s.lines; p.pass = pass;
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
        if (tile.runs.empty()) continue;
        Push p = at(s.id, 0);
        for (int c = 0; c < 4; c++) {
            p.matrix[4 * c] += p.matrix[4 * c + 3] * 2 * by / float(camera.width);
            p.matrix[4 * c + 1] += p.matrix[4 * c + 3] * 2 * by / float(camera.height);
        }
        p.base = s.lines; p.pass = pass;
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
        for (to = from; to < trailing.size() && trailing[to].trail.color == first.color;) to++;
        VkDeviceSize offset = 0;
        auto* paint = reinterpret_cast<Paint*>(gpu.stream(sizeof(Paint), sizeof(Paint), offset));
        if (!paint) return;
        *paint = {first.color, first.edge, first.width, first.width + 2 * first.edgeWidth, 0, 0, 0, 1};
        for (uint32_t pass = 0; pass < 2; pass++) for (size_t i = from; i < to; i++) {
            const Way& w = trailing[i];
            if (!w.buffer.data) continue;
            Push p{};
            // A route is drawn in the lap of the world nearest to the camera.
            camera.matrix(w.trail.x + std::rint(camera.x - w.trail.x), w.trail.y, 1, 1, p.matrix);
            p.scale = 1; p.units = float(camera.density / camera.world());
            p.base = uint32_t(offset / sizeof(Paint)); p.pass = pass;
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
        if (!tiles.count(p)) missing.push_back(p);
    }
    if (missing == asked) return;
    asked = std::move(missing);
    host.want(asked);
}

void Map::drop(Loaded& l) { gpu.drop(l.buffer); gpu.drop(l.picture); gpu.drop(l.pixels); }

/** Lets go of the tiles not used lately beyond [most]. */
void Map::trim(size_t most) {
    if (tiles.size() <= most + most / 8) return;
    std::vector<std::pair<uint64_t, uint64_t>> old;
    for (const auto& [key, t] : tiles) if (t.used < count) old.push_back({t.used, key});
    std::sort(old.begin(), old.end());
    for (const auto& [used, key] : old) {
        if (tiles.size() <= most) return;
        const auto found = tiles.find(key);
        drop(found->second);
        tiles.erase(found);
    }
}

/** Draws a frame. Returns whether another should follow at once. */
bool Map::frame(float seconds) {
    if (!gpu.begin()) return false;
    {
        std::lock_guard l(lock);
        camera = nextCamera;
        if (dark != nextDark || satellite != nextSatellite) turned = true;
        dark = nextDark; satellite = nextSatellite;
        marks = nextMarks;
        if (newWays) {
            for (auto& w : trailing) gpu.drop(w.buffer);
            trailing.clear();
            for (auto& t : nextWays) if (t.points.size() >= 4) trailing.push_back({std::move(t), {}});
            nextWays.clear();
            newWays = false;
        }
    }
    for (auto& w : trailing) if (!w.buffer.data) {
        const auto& p = w.trail.points;
        w.buffer = gpu.buffer((p.size() / 2 - 1) * 24, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (!w.buffer.data) continue;
        struct Bit { float x0, y0, x1, y1; uint32_t style; float along; };
        auto* out = reinterpret_cast<Bit*>(w.buffer.data);
        for (size_t i = 0; i + 3 < p.size(); i += 2) *out++ = {p[i], p[i + 1], p[i + 2], p[i + 3], 0, 0};
    }
    if (turned) {
        turned = false;
        placedFor.clear();
        placedAge = 0;
        placedAt = 0;
        std::lock_guard l(nameLock);
        names.clear();
    }
    count++;
    const bool night = dark || satellite;
    const int z = int(std::floor(camera.zoom));

    // Apple has each kind only at some zooms. Those between are stretched from further out.
    const int landZoom = z >= 14 ? 14 : z >= 12 ? 12 : z >= 10 ? 10 : std::clamp(z, 1, 8);
    const int placeZoom = z >= 13 ? std::min(z, 17) : z == 12 ? 12 : z >= 10 ? 10 : z == 9 ? 9 : z >= 7 ? 7 : z == 6 ? 6 : z >= 4 ? 4 : 0;
    std::vector<Key> wanted;
    auto keys = [&](Kind kind, int zoom, double least = 0) {
        std::vector<std::pair<TileId, Key>> out;
        for (const TileId& t : camera.tiles(zoom, least)) {
            out.push_back({t, Key{kind, night && kind != SATELLITE, t.z, t.x, t.y}});
            wanted.push_back(out.back().second);
        }
        return out;
    };
    using List = std::vector<std::pair<TileId, Key>>;
    const List ground = satellite ? keys(SATELLITE, std::clamp(z + 1, 3, 19), .3) : List();
    // Over pictures of the ground, for the names of towns and districts.
    const List land = keys(LAND, landZoom);
    // Borders begin at 2, and are among the roads. Apple has no such tiles further out than 3.
    const List road = z >= 2 ? keys(ROAD, std::clamp(z, 3, 15), .25) : List();
    const List poi = placeZoom ? keys(PLACE, placeZoom, .45) : List();
    const List building = camera.zoom >= 14.4 && !satellite ? keys(BUILDING, 15, .4) : List();
    // A few tiles from further out, to have something to show at once when the map moves on.
    keys(LAND, landZoom >= 14 ? 12 : landZoom >= 12 ? 10 : landZoom >= 10 ? 8 : std::max(1, landZoom - 2));
    if (z >= 5) keys(ROAD, std::min(z, 15) - 2, .25);
    if (satellite) keys(SATELLITE, std::max(3, z - 2), .3);

    std::vector<Shown> grounds, lands, roadss, pois, buildings;
    {
        std::lock_guard l(tileLock);
        grounds = ready(ground, true); lands = ready(land, true); roadss = ready(road, true);
        pois = ready(poi, true); buildings = ready(building, false);
        send(wanted);
        trim(satellite ? 130 : camera.tilt > 0 ? 220 : 160);
    }

    // Names are placed anew on the other thread, a few times a second while anything moves.
    std::vector<Source> sources;
    for (const auto* list : {&lands, &roadss, &pois}) for (const Shown& s : *list) sources.push_back({s.loaded->tile, s.id, s.key.kind});
    const int64_t now = millis();
    wakeAt = 0;
    {
        std::lock_guard l(placeLock);
        if (placed) {
            placed = false;
            // Those chosen for another look are of no use any more.
            if (placeDark == night && placedAt) { std::lock_guard g(nameLock); names.show(std::move(items)); }
            items.clear();
        }
        const bool same = placedAge == age && placedCamera.same(camera) && placedFor.size() == sources.size() &&
            std::equal(sources.begin(), sources.end(), placedFor.begin(), [](auto& a, auto& b) { return a.tile == b.tile && a.id.lap == b.id.lap; });
        if (!same && !placing) {
            if (now - placedAt >= 100) {
                placeSources = placedFor = sources;
                placeCamera = placedCamera = camera;
                placeDark = night;
                placedAge = age;
                placedAt = now;
                placing = true;
                placeWake.notify_all();
            } else wakeAt = placedAt + 100;
        }
    }

    bool fading;
    corners.clear();
    {
        std::lock_guard l(nameLock);
        fading = names.draw(camera, seconds, atlas, corners);
    }
    for (const Marker& m : marks) {
        auto& picture = stamps[m.image];
        if (!picture) picture = host.marker(m.image);
        if (!picture) continue;
        const int before = atlas.age;
        atlas.add(picture);
        if (atlas.age != before) { corners.clear(); fading = true; }
        const Point p = camera.project(m.x + std::rint(camera.x - m.x), m.y);
        Names::quad(*picture, p.x, p.y - (m.foot ? float(picture->height) / 2 : 0), float(picture->width), float(picture->height), 1, corners,
            m.turns ? float(m.bearing - camera.bearing) : 0);
    }
    if (stamps.size() > 300) stamps.clear();

    // Whatever is new goes to the chip.
    if (!atlas.fresh.empty()) {
        size_t size = 0;
        for (const auto& s : atlas.fresh) size += s->pixels.size();
        Buffer b = gpu.buffer(size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        std::vector<VkBufferImageCopy> parts;
        size = 0;
        if (b.data) for (const auto& s : atlas.fresh) {
            memcpy(b.data + size, s->pixels.data(), s->pixels.size());
            VkBufferImageCopy part{};
            part.bufferOffset = size;
            part.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            part.imageOffset = {s->x, s->y, 0}; part.imageExtent = {uint32_t(s->width), uint32_t(s->height), 1};
            parts.push_back(part);
            size += s->pixels.size();
        }
        atlas.fresh.clear();
        if (b.data) { gpu.copy(b, atlasImage, parts, atlasFresh); atlasFresh = false; }
    }
    int uploads = 6;
    for (Shown& s : grounds) if (s.loaded->pixels.data && uploads > 0) {
        uploads--;
        VkBufferImageCopy part{};
        part.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        part.imageExtent = {uint32_t(s.loaded->picture.width), uint32_t(s.loaded->picture.height), 1};
        gpu.copy(s.loaded->pixels, s.loaded->picture, {part}, true);
        s.loaded->pixels = {};
    }

    mark = 0;
    if (!satellite) { paints(lands, true, false); paints(buildings, true, false); paints(buildings, false, false); }
    paints(roadss, false, satellite);
    gpu.clear(satellite ? rgba(0x10141c) : landColor(night, camera.zoom));

    if (satellite) {
        gpu.use(Draw::Picture);
        gpu.vertices(square.buffer, 0);
        for (Shown& s : grounds) {
            if (!s.loaded->picture.image || s.loaded->pixels.data) continue;
            gpu.texture(s.loaded->picture);
            if (!s.loaded->picture.set) continue;
            // Laid half a pixel over its edges, or a line can show where two tiles meet.
            gpu.push(at(s.id, .5f));
            gpu.draw(6);
        }
    } else {
        gpu.use(Draw::Area);
        for (const auto* list : {&lands, &buildings}) {
            // The walls stick out from under the roofs, as if seen from just above.
            if (list == &buildings) { edges(buildings, 0, wallWidth(float(camera.zoom)) / 2 * camera.density); gpu.use(Draw::Area); }
            for (const Shown& s : *list) {
                // A tile without any areas is not whole.
                if (!s.loaded->count) continue;
                Push p = at(s.id, list == &lands ? .5f : 0);
                if (list == &lands && lands.front().id.z != lands.back().id.z) {
                    // Its own land, to hide a coarser tile under it.
                    p.base = s.areas + uint32_t(s.loaded->tile->areaStyles.size());
                    gpu.push(p);
                    gpu.vertices(square.buffer, 0);
                    gpu.draw(6);
                }
                p.base = s.areas;
                gpu.push(p);
                gpu.vertices(s.loaded->buffer.buffer, 0);
                gpu.indices(s.loaded->buffer.buffer, s.loaded->indices);
                gpu.drawIndexed(s.loaded->count);
            }
        }
    }
    if (z >= 15) edges(buildings, 1, 0);
    roads(roadss, satellite);
    ways();

    VkDeviceSize offset = 0;
    if (!corners.empty() && !atlasFresh) if (auto* out = gpu.stream(corners.size() * sizeof(Corner), 4, offset)) {
        memcpy(out, corners.data(), corners.size() * sizeof(Corner));
        gpu.use(Draw::Sprite);
        Push p{};
        p.scale = float(camera.width); p.units = float(camera.height);
        gpu.push(p);
        gpu.texture(atlasImage);
        gpu.vertices(gpu.streaming(), offset);
        gpu.draw(uint32_t(corners.size()));
    }
    gpu.end();
    return fading || uploads == 0;
}

const uint8_t* Map::snapshot(int width, int height) {
    if ((gpu.width != width || gpu.height != height || !gpu.ready()) && !gpu.offscreen(width, height)) return nullptr;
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
