#pragma once
#include <cstdint>
#include <string>
#include <vector>
#include <vulkan/vulkan.h>

struct Buffer {
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    uint8_t* data = nullptr;
    size_t size = 0;
};

struct Image {
    VkImage image = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkDescriptorSet set = VK_NULL_HANDLE;
    int width = 0, height = 0;
};

/** What a shader is told with each drawing. The same as in common.glsl. */
struct Push {
    float matrix[16];
    float scale, units;
    uint32_t base, pass;
    /** How far above the ground to draw, in the units of the positions. */
    float lift;
};

/** How a line or area is to look in this frame. The same as in paints.glsl. */
struct Paint {
    uint32_t fill, casing;
    float width, casingWidth;
    uint32_t dash0, dash1, dashes;
    float dashScale;
};

/** The kinds of drawing. Roof, Wall and Rim are of buildings that stand up, and hide what is behind them. */
enum class Draw { Area, Line, Once, Trail, Picture, Sprite, Roof, Wall, Rim };
constexpr int DRAWS = 9;

/** The graphics chip, through Vulkan. All but making buffers and images is for the drawing thread. */
class Gpu {
public:
    /** Returns why it can't be used, or nothing. */
    std::string start(const std::vector<const char*>& extensions);
    ~Gpu();

    VkInstance instance = nullptr;
    /** Takes over the surface, or lets go of the last one. Without one, frames of [width] go to [pixels]. */
    bool surface(VkSurfaceKHR surface);
    bool resize();
    bool offscreen(int width, int height);

    bool ready() const { return !targets.empty(); }

    int width = 0, height = 0;

    // Any thread:
    /** Memory that the chip draws from and that can be written to. No data if there is none left. */
    Buffer buffer(size_t size, VkBufferUsageFlags usage);
    Image image(int width, int height);
    void destroy(Buffer& b);
    void destroy(Image& i);

    // In a frame:
    /** Begins a frame. Returns false if there is nothing to draw on just now. */
    bool begin();
    /** Copies pixels to parts of an image, from a buffer that is thrown away after. */
    void copy(Buffer from, Image& to, const std::vector<VkBufferImageCopy>& parts, bool fresh);
    void clear(uint32_t color);
    void use(Draw what, uint32_t mark = 0);
    void push(const Push& p);
    void vertices(VkBuffer buffer, VkDeviceSize offset);
    void indices(VkBuffer buffer, VkDeviceSize offset);
    void texture(Image& image);
    void draw(uint32_t vertices, uint32_t instances = 1, uint32_t first = 0);
    void drawIndexed(uint32_t count);
    /** Room for this frame alone. Returns null if it is used up. */
    uint8_t* stream(size_t size, size_t align, VkDeviceSize& offset);

    VkBuffer streaming() const { return frames[now].stream.buffer; }

    void end();
    /** Throws something away once no frame uses it. */
    void drop(Buffer b);
    void drop(Image i);
    /** What was drawn off the screen, four bytes a pixel. */
    const uint8_t* pixels();
    /** The chip was lost, and everything on it. */
    bool lost = false;

private:
    static constexpr int FRAMES = 2;
    static constexpr size_t STREAM = 4 << 20;

    struct Frame {
        VkCommandPool pool = VK_NULL_HANDLE;
        VkCommandBuffer commands = nullptr;
        VkFence fence = VK_NULL_HANDLE;
        VkSemaphore acquired = VK_NULL_HANDLE;
        Buffer stream;
        size_t used = 0;
        VkDescriptorSet paints = VK_NULL_HANDLE;
        std::vector<Buffer> buffers;
        std::vector<Image> images;
    };

    struct Target {
        VkImage image;
        VkImageView view;
        VkFramebuffer frame;
        VkSemaphore done;
    };

    bool createInstance(const std::vector<const char*>& extensions);
    bool pickDevice();
    bool pickDepthFormat();
    bool createDevice();
    bool createLayouts();
    bool createFrame(Frame& frame);
    bool format(VkFormat format);
    bool targetsFor(const std::vector<VkImage>& images);
    void dropTargets();
    void empty(Frame& f);
    uint32_t memoryType(uint32_t allowed, VkMemoryPropertyFlags wanted, VkMemoryPropertyFlags also = 0) const;
    bool attachment(VkFormat format, VkImageUsageFlags usage, VkImageAspectFlags aspect, Image& out);
    VkPipeline pipeline(Draw what);
    VkShaderModule module(const uint32_t* code, size_t size);
    bool check(VkResult r);

    VkPhysicalDevice physical = nullptr;
    VkDevice device = nullptr;
    VkQueue queue = nullptr;
    uint32_t family = 0;
    VkPhysicalDeviceMemoryProperties memory{};
    VkFormat depth = VK_FORMAT_UNDEFINED, colors = VK_FORMAT_UNDEFINED;
    VkRenderPass pass = VK_NULL_HANDLE;
    VkDescriptorSetLayout paintLayout = VK_NULL_HANDLE, pictureLayout = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkDescriptorPool pool = VK_NULL_HANDLE;
    VkSampler sampler = VK_NULL_HANDLE;
    VkPipeline pipelines[DRAWS]{};
    VkSurfaceKHR window = VK_NULL_HANDLE;
    VkSwapchainKHR chain = VK_NULL_HANDLE;
    std::vector<Target> targets;
    Image smooth, depthStencil;
    Image screen;
    Buffer read;
    Frame frames[FRAMES];
    int now = 0;
    uint32_t target = 0;
};
