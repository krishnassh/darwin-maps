#pragma once
#include <condition_variable>
#include <mutex>
#include <thread>
#include "gpu.h"
#include "names.h"

/** Something drawn over the map that stays upright on the screen. */
struct Marker {
    double x, y;
    std::string image;
    /** Degrees from north it points to, if [turns]. */
    double bearing;
    bool turns, foot;
};

/** A line over the map: pairs of world positions, less the first one to stay precise. */
struct Trail {
    double x, y;
    std::vector<float> points;
    Color color, edge;
    float width, edgeWidth;
};

/** The map: its tiles, and the threads that draw it and choose its names. */
class Map {
public:
    /** Returns null, and says why, if this device can't draw it. */
    static std::unique_ptr<Map> make(Host& host, const std::vector<const char*>& extensions, std::string& why);
    ~Map();

    // From any thread:
    /**
     * Gives the map something to draw on, or takes it away. Doesn't wait: the drawing thread may
     * itself be waiting for whoever calls this to take a frame off the last one.
     */
    void surface(VkSurfaceKHR surface);
    void resized();
    void look(const Camera& camera);
    /** [labels] is whether anything is named. [driving] brings out the roads, and names only what drivers look for. */
    void style(bool dark, bool satellite, bool labels, bool driving);
    void markers(std::vector<Marker> markers);
    void trails(std::vector<Trail> trails);
    /** Something about names has changed, such as a picture that arrived. */
    void refresh();
    /** Reads a tile that has arrived. Returns false if it is damaged. */
    bool tile(Key key, const uint8_t* data, size_t size);
    /** A picture of the ground. */
    bool ground(Key key, int width, int height, const uint8_t* pixels);
    /** The place at a point of the screen: its name, icon and position. */
    bool find(float x, float y, std::u16string& name, std::string& icon, double& wx, double& wy);

    VkInstance instance() const { return gpu.instance; }

    /** Draws one frame off the screen, once names have been placed for it. For checks only. */
    const uint8_t* snapshot(int width, int height);

private:
    struct Loaded {
        std::shared_ptr<const Tile> tile;
        Buffer buffer;
        VkDeviceSize indices = 0, segments = 0;
        uint32_t count = 0;
        Image picture;
        Buffer pixels;
        uint64_t used = 0;
    };

    struct Shown {
        TileId id;
        Key key;
        Loaded* loaded;
        uint32_t areas = 0, lines = 0;
    };

    struct Way {
        Trail trail;
        Buffer buffer;
    };

    explicit Map(Host& host) : host(host), placer(host) {}

    void draws();
    void places();

    /** The tiles of one frame, by kind. */
    struct Scene {
        std::vector<Shown> grounds, lands, roads, places, buildings;
    };

    /** One piece of a route, as the line shader takes it. */
    struct TrailPiece {
        float x0, y0, x1, y1;
        uint32_t style;
        float along;
    };

    bool frame(float seconds);
    void takeRequests();
    void fillTrailBuffers();
    Scene chooseTiles();
    void placeNames(const Scene& scene);
    bool gatherNames(float seconds);
    bool gatherMarkers();
    void uploadSprites();
    bool uploadGround(const std::vector<Shown>& grounds);
    void render(Scene& scene);
    void drawGround(const std::vector<Shown>& grounds);
    void drawLand(const std::vector<Shown>& lands);
    void drawBuildings(const std::vector<Shown>& buildings);
    void drawAreas(const Loaded& loaded, const Push& push);
    void standingPaints(std::vector<Shown>& list);
    void drawStanding(const std::vector<Shown>& buildings);
    float rise() const;
    float lift(const TileId& id) const;
    void drawSprites();
    std::vector<Shown> ready(const std::vector<std::pair<TileId, Key>>& list, bool standIns);
    void setup();
    void paints(std::vector<Shown>& list, bool areas, bool white);
    void roads(const std::vector<Shown>& list, bool white);
    void edges(const std::vector<Shown>& list, uint32_t pass, float by);
    void ways();
    void send(const std::vector<Key>& keys);
    void trim(size_t most);
    void drop(Loaded& l);
    Push at(const TileId& id, float over) const;

    Host& host;
    Gpu gpu;

    std::mutex lock;
    std::condition_variable wake;
    bool quit = false, dirty = false, swapped = false, sizeChanged = false;
    VkSurfaceKHR fresh = VK_NULL_HANDLE;
    Camera camera, nextCamera;
    bool dark = false, satellite = false, nextDark = false, nextSatellite = false;
    bool labels = true, driving = false, nextLabels = true, nextDriving = false;
    std::vector<Marker> marks, nextMarks;
    bool newWays = false;
    std::vector<Trail> nextWays;

    // For the drawing thread.
    std::vector<Way> trailing;
    Buffer square;
    Image atlasImage;
    bool atlasFresh = true;
    Atlas atlas;
    std::vector<Corner> corners;
    std::unordered_map<std::string, Picture> stamps;
    uint64_t frameNumber = 0;
    std::vector<uint64_t> asked;
    uint32_t mark = 0;
    std::vector<Source> placedFor;
    Camera placedCamera;
    uint64_t placedAge = 0;
    int64_t placedAt = 0, wakeAt = 0;

    std::mutex tileLock;
    std::unordered_map<uint64_t, Loaded> tiles;

    std::mutex nameLock;
    Names names;

    // For the thread that places names.
    std::mutex placeLock;
    std::condition_variable placeWake;
    bool placing = false, placed = false;
    std::vector<Source> placeSources;
    Camera placeCamera;
    bool placeDark = false, placeDriving = false;
    uint64_t age = 1;
    std::vector<Item> items;
    Placer placer;
    std::thread drawer, chooser;
};
