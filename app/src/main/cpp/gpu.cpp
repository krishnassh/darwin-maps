#include "gpu.h"
#include <algorithm>
#include <cstddef>
#include <cstring>
#include "names.h"
#include "tile.h"

namespace {
#define SHADER(name) const uint32_t name[] = {
SHADER(AREA_VERT)
#include "area.vert.inc"
};
SHADER(AREA_FRAG)
#include "area.frag.inc"
}
;
SHADER(LINE_VERT)
#include "line.vert.inc"
}
;
SHADER(LINE_FRAG)
#include "line.frag.inc"
}
;
SHADER(ONCE_FRAG)
#include "once.frag.inc"
}
;
SHADER(WALL_VERT)
#include "wall.vert.inc"
}
;
SHADER(WALL_FRAG)
#include "wall.frag.inc"
}
;
SHADER(IMAGE_VERT)
#include "image.vert.inc"
}
;
SHADER(IMAGE_FRAG)
#include "image.frag.inc"
}
;
SHADER(SPRITE_VERT)
#include "sprite.vert.inc"
}
;
SHADER(SPRITE_FRAG)
#include "sprite.frag.inc"
}
;
#undef SHADER

/** A Vulkan structure with its type set and the rest empty. */
template <class T> T make(VkStructureType type) {
    T t{};
    t.sType = type;
    return t;
}
} // namespace

bool Gpu::check(VkResult r) {
    if (r == VK_ERROR_DEVICE_LOST)
        lost = true;
    return r >= 0;
}

std::string Gpu::start(const std::vector<const char*>& extensions) {
    if (!createInstance(extensions))
        return "no Vulkan";
    if (!pickDevice())
        return "no graphics device";
    if (!pickDepthFormat())
        return "no depth format";
    if (!createDevice())
        return "no device";
    bool ok = createLayouts();
    for (auto& frame : frames)
        ok = ok && createFrame(frame);
    return ok ? "" : "out of memory";
}

bool Gpu::createInstance(const std::vector<const char*>& extensions) {
    auto app = make<VkApplicationInfo>(VK_STRUCTURE_TYPE_APPLICATION_INFO);
    app.apiVersion = VK_API_VERSION_1_0;
    auto info = make<VkInstanceCreateInfo>(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO);
    info.pApplicationInfo = &app;
    info.enabledExtensionCount = uint32_t(extensions.size());
    info.ppEnabledExtensionNames = extensions.data();
    if (vkCreateInstance(&info, nullptr, &instance) >= 0)
        return true;
    instance = nullptr;
    return false;
}

/** The first chip that draws graphics. On Android every such queue can show its pictures. */
bool Gpu::pickDevice() {
    uint32_t deviceCount = 0;
    vkEnumeratePhysicalDevices(instance, &deviceCount, nullptr);
    std::vector<VkPhysicalDevice> devices(deviceCount);
    vkEnumeratePhysicalDevices(instance, &deviceCount, devices.data());
    for (auto candidate : devices) {
        uint32_t familyCount = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &familyCount, nullptr);
        std::vector<VkQueueFamilyProperties> families(familyCount);
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &familyCount, families.data());
        for (uint32_t i = 0; i < familyCount && !physical; i++)
            if (families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) {
                physical = candidate;
                family = i;
            }
    }
    if (!physical)
        return false;
    vkGetPhysicalDeviceMemoryProperties(physical, &memory);
    return true;
}

bool Gpu::pickDepthFormat() {
    for (auto format : {VK_FORMAT_D24_UNORM_S8_UINT, VK_FORMAT_D32_SFLOAT_S8_UINT, VK_FORMAT_D16_UNORM_S8_UINT}) {
        VkFormatProperties properties;
        vkGetPhysicalDeviceFormatProperties(physical, format, &properties);
        if (!(properties.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT))
            continue;
        VkImageFormatProperties image;
        if (vkGetPhysicalDeviceImageFormatProperties(
                physical, format, VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL,
                VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSIENT_ATTACHMENT_BIT, 0, &image))
            continue;
        if (image.sampleCounts & VK_SAMPLE_COUNT_4_BIT) {
            depth = format;
            return true;
        }
    }
    return false;
}

bool Gpu::createDevice() {
    const float priority = 1;
    auto queueInfo = make<VkDeviceQueueCreateInfo>(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO);
    queueInfo.queueFamilyIndex = family;
    queueInfo.queueCount = 1;
    queueInfo.pQueuePriorities = &priority;
    const char* swapchain = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
    auto info = make<VkDeviceCreateInfo>(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO);
    info.queueCreateInfoCount = 1;
    info.pQueueCreateInfos = &queueInfo;
    info.enabledExtensionCount = 1;
    info.ppEnabledExtensionNames = &swapchain;
    if (vkCreateDevice(physical, &info, nullptr, &device) < 0) {
        device = nullptr;
        return false;
    }
    vkGetDeviceQueue(device, family, 0, &queue);
    return true;
}

/** What the shaders are given: the paints of this frame, a picture, and a few numbers for each drawing. */
bool Gpu::createLayouts() {
    VkDescriptorSetLayoutBinding binding{0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1,
                                         VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    auto setInfo = make<VkDescriptorSetLayoutCreateInfo>(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO);
    setInfo.bindingCount = 1;
    setInfo.pBindings = &binding;
    if (!check(vkCreateDescriptorSetLayout(device, &setInfo, nullptr, &paintLayout)))
        return false;
    binding.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    binding.stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT;
    if (!check(vkCreateDescriptorSetLayout(device, &setInfo, nullptr, &pictureLayout)))
        return false;

    const VkDescriptorSetLayout sets[] = {paintLayout, pictureLayout};
    const VkPushConstantRange range{VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(Push)};
    auto layoutInfo = make<VkPipelineLayoutCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO);
    layoutInfo.setLayoutCount = 2;
    layoutInfo.pSetLayouts = sets;
    layoutInfo.pushConstantRangeCount = 1;
    layoutInfo.pPushConstantRanges = &range;
    if (!check(vkCreatePipelineLayout(device, &layoutInfo, nullptr, &layout)))
        return false;

    const VkDescriptorPoolSize sizes[] = {{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, FRAMES},
                                          {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 512}};
    auto poolInfo = make<VkDescriptorPoolCreateInfo>(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO);
    poolInfo.flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT;
    poolInfo.maxSets = 512 + FRAMES;
    poolInfo.poolSizeCount = 2;
    poolInfo.pPoolSizes = sizes;
    if (!check(vkCreateDescriptorPool(device, &poolInfo, nullptr, &pool)))
        return false;

    auto samplerInfo = make<VkSamplerCreateInfo>(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO);
    samplerInfo.magFilter = samplerInfo.minFilter = VK_FILTER_LINEAR;
    samplerInfo.addressModeU = samplerInfo.addressModeV = samplerInfo.addressModeW =
        VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    return check(vkCreateSampler(device, &samplerInfo, nullptr, &sampler));
}

/** What each of the frames in flight needs for itself. */
bool Gpu::createFrame(Frame& frame) {
    auto poolInfo = make<VkCommandPoolCreateInfo>(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO);
    poolInfo.queueFamilyIndex = family;
    poolInfo.flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
    if (!check(vkCreateCommandPool(device, &poolInfo, nullptr, &frame.pool)))
        return false;
    auto commandInfo = make<VkCommandBufferAllocateInfo>(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO);
    commandInfo.commandPool = frame.pool;
    commandInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    commandInfo.commandBufferCount = 1;
    if (!check(vkAllocateCommandBuffers(device, &commandInfo, &frame.commands)))
        return false;
    auto fenceInfo = make<VkFenceCreateInfo>(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
    fenceInfo.flags = VK_FENCE_CREATE_SIGNALED_BIT;
    if (!check(vkCreateFence(device, &fenceInfo, nullptr, &frame.fence)))
        return false;
    const auto semaphoreInfo = make<VkSemaphoreCreateInfo>(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
    if (!check(vkCreateSemaphore(device, &semaphoreInfo, nullptr, &frame.acquired)))
        return false;

    frame.stream = buffer(STREAM, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
    if (!frame.stream.data)
        return false;
    auto setInfo = make<VkDescriptorSetAllocateInfo>(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO);
    setInfo.descriptorPool = pool;
    setInfo.descriptorSetCount = 1;
    setInfo.pSetLayouts = &paintLayout;
    if (!check(vkAllocateDescriptorSets(device, &setInfo, &frame.paints)))
        return false;
    const VkDescriptorBufferInfo whole{frame.stream.buffer, 0, VK_WHOLE_SIZE};
    auto write = make<VkWriteDescriptorSet>(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET);
    write.dstSet = frame.paints;
    write.descriptorCount = 1;
    write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    write.pBufferInfo = &whole;
    vkUpdateDescriptorSets(device, 1, &write, 0, nullptr);
    return true;
}

Gpu::~Gpu() {
    if (device) {
        vkDeviceWaitIdle(device);
        dropTargets();
        destroy(screen);
        destroy(read);
        for (auto& f : frames) {
            empty(f);
            destroy(f.stream);
            if (f.acquired)
                vkDestroySemaphore(device, f.acquired, nullptr);
            if (f.fence)
                vkDestroyFence(device, f.fence, nullptr);
            if (f.pool)
                vkDestroyCommandPool(device, f.pool, nullptr);
        }
        for (auto p : pipelines)
            if (p)
                vkDestroyPipeline(device, p, nullptr);
        if (pass)
            vkDestroyRenderPass(device, pass, nullptr);
        if (chain)
            vkDestroySwapchainKHR(device, chain, nullptr);
        if (sampler)
            vkDestroySampler(device, sampler, nullptr);
        if (pool)
            vkDestroyDescriptorPool(device, pool, nullptr);
        if (layout)
            vkDestroyPipelineLayout(device, layout, nullptr);
        if (paintLayout)
            vkDestroyDescriptorSetLayout(device, paintLayout, nullptr);
        if (pictureLayout)
            vkDestroyDescriptorSetLayout(device, pictureLayout, nullptr);
        vkDestroyDevice(device, nullptr);
    }
    if (window)
        vkDestroySurfaceKHR(instance, window, nullptr);
    if (instance)
        vkDestroyInstance(instance, nullptr);
}

// MARK: Memory

uint32_t Gpu::memoryType(uint32_t allowed, VkMemoryPropertyFlags wanted, VkMemoryPropertyFlags also) const {
    for (auto flags : {wanted | also, wanted})
        for (uint32_t i = 0; i < memory.memoryTypeCount; i++)
            if (allowed >> i & 1 && (memory.memoryTypes[i].propertyFlags & flags) == flags)
                return i;
    return UINT32_MAX;
}

Buffer Gpu::buffer(size_t size, VkBufferUsageFlags usage) {
    Buffer b;
    auto bi = make<VkBufferCreateInfo>(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO);
    bi.size = std::max<size_t>(size, 4);
    bi.usage = usage;
    if (vkCreateBuffer(device, &bi, nullptr, &b.buffer) < 0)
        return {};
    VkMemoryRequirements need;
    vkGetBufferMemoryRequirements(device, b.buffer, &need);
    auto ai = make<VkMemoryAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO);
    ai.allocationSize = need.size;
    // Phones have one memory for both chips, so nothing has to be copied over.
    ai.memoryTypeIndex =
        memoryType(need.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                   VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    void* data = nullptr;
    if (ai.memoryTypeIndex == UINT32_MAX || vkAllocateMemory(device, &ai, nullptr, &b.memory) < 0 ||
        vkBindBufferMemory(device, b.buffer, b.memory, 0) < 0 ||
        vkMapMemory(device, b.memory, 0, VK_WHOLE_SIZE, 0, &data) < 0) {
        destroy(b);
        return {};
    }
    b.data = static_cast<uint8_t*>(data);
    b.size = size;
    return b;
}

Image Gpu::image(int w, int h) {
    Image i;
    auto ii = make<VkImageCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO);
    ii.imageType = VK_IMAGE_TYPE_2D;
    ii.format = VK_FORMAT_R8G8B8A8_UNORM;
    ii.extent = {uint32_t(w), uint32_t(h), 1};
    ii.mipLevels = ii.arrayLayers = 1;
    ii.samples = VK_SAMPLE_COUNT_1_BIT;
    ii.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    if (vkCreateImage(device, &ii, nullptr, &i.image) < 0)
        return {};
    VkMemoryRequirements need;
    vkGetImageMemoryRequirements(device, i.image, &need);
    auto ai = make<VkMemoryAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO);
    ai.allocationSize = need.size;
    ai.memoryTypeIndex = memoryType(need.memoryTypeBits, 0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    auto vi = make<VkImageViewCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO);
    vi.image = i.image;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = ii.format;
    vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (ai.memoryTypeIndex == UINT32_MAX || vkAllocateMemory(device, &ai, nullptr, &i.memory) < 0 ||
        vkBindImageMemory(device, i.image, i.memory, 0) < 0 || vkCreateImageView(device, &vi, nullptr, &i.view) < 0) {
        destroy(i);
        return {};
    }
    i.width = w;
    i.height = h;
    return i;
}

void Gpu::destroy(Buffer& b) {
    if (b.buffer)
        vkDestroyBuffer(device, b.buffer, nullptr);
    if (b.memory)
        vkFreeMemory(device, b.memory, nullptr);
    b = {};
}

void Gpu::destroy(Image& i) {
    if (i.set)
        vkFreeDescriptorSets(device, pool, 1, &i.set);
    if (i.view)
        vkDestroyImageView(device, i.view, nullptr);
    if (i.image)
        vkDestroyImage(device, i.image, nullptr);
    if (i.memory)
        vkFreeMemory(device, i.memory, nullptr);
    i = {};
}

void Gpu::empty(Frame& f) {
    for (auto& b : f.buffers)
        destroy(b);
    for (auto& i : f.images)
        destroy(i);
    f.buffers.clear();
    f.images.clear();
}

void Gpu::drop(Buffer b) {
    if (b.buffer)
        frames[now].buffers.push_back(b);
}

void Gpu::drop(Image i) {
    if (i.image)
        frames[now].images.push_back(i);
}

uint8_t* Gpu::stream(size_t size, size_t align, VkDeviceSize& offset) {
    Frame& f = frames[now];
    const size_t at = (f.used + align - 1) / align * align;
    if (at + size > STREAM)
        return nullptr;
    f.used = at + size;
    offset = at;
    return f.stream.data + at;
}

// MARK: What is drawn on

bool Gpu::attachment(VkFormat format, VkImageUsageFlags usage, VkImageAspectFlags aspect, Image& out) {
    auto ii = make<VkImageCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO);
    ii.imageType = VK_IMAGE_TYPE_2D;
    ii.format = format;
    ii.extent = {uint32_t(width), uint32_t(height), 1};
    ii.mipLevels = ii.arrayLayers = 1;
    ii.samples = VK_SAMPLE_COUNT_4_BIT;
    ii.usage = usage | VK_IMAGE_USAGE_TRANSIENT_ATTACHMENT_BIT;
    if (!check(vkCreateImage(device, &ii, nullptr, &out.image)))
        return false;
    VkMemoryRequirements need;
    vkGetImageMemoryRequirements(device, out.image, &need);
    auto ai = make<VkMemoryAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO);
    ai.allocationSize = need.size;
    // Phones keep these in the chip's own tile memory, and no real memory is used.
    ai.memoryTypeIndex =
        memoryType(need.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT);
    if (ai.memoryTypeIndex == UINT32_MAX || !check(vkAllocateMemory(device, &ai, nullptr, &out.memory)) ||
        !check(vkBindImageMemory(device, out.image, out.memory, 0)))
        return false;
    auto vi = make<VkImageViewCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO);
    vi.image = out.image;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = format;
    vi.subresourceRange = {aspect, 0, 1, 0, 1};
    return check(vkCreateImageView(device, &vi, nullptr, &out.view));
}

/** Prepares for drawing in a format of pixels. */
bool Gpu::format(VkFormat format) {
    if (format == colors)
        return true;
    for (auto& p : pipelines) {
        if (p)
            vkDestroyPipeline(device, p, nullptr);
        p = VK_NULL_HANDLE;
    }
    if (pass)
        vkDestroyRenderPass(device, pass, nullptr);
    pass = VK_NULL_HANDLE;
    colors = format;
    const auto last = window ? VK_IMAGE_LAYOUT_PRESENT_SRC_KHR : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    const VkAttachmentDescription parts[] = {
        {0, format, VK_SAMPLE_COUNT_4_BIT, VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_DONT_CARE,
         VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_DONT_CARE, VK_IMAGE_LAYOUT_UNDEFINED,
         VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL},
        {0, depth, VK_SAMPLE_COUNT_4_BIT, VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_DONT_CARE,
         VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_DONT_CARE, VK_IMAGE_LAYOUT_UNDEFINED,
         VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL},
        {0, format, VK_SAMPLE_COUNT_1_BIT, VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_STORE,
         VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_DONT_CARE, VK_IMAGE_LAYOUT_UNDEFINED, last}};
    const VkAttachmentReference color{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL},
        mark{1, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL}, whole{2, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &color;
    sub.pResolveAttachments = &whole;
    sub.pDepthStencilAttachment = &mark;
    const VkPipelineStageFlags stages = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                        VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT |
                                        VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    const VkAccessFlags writes = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    // The frames share what they draw on, so each waits for the last.
    const VkSubpassDependency after[] = {
        {VK_SUBPASS_EXTERNAL, 0, stages, stages, writes,
         writes | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT, 0},
        {0, VK_SUBPASS_EXTERNAL, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
         VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT, 0}};
    auto ri = make<VkRenderPassCreateInfo>(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO);
    ri.attachmentCount = 3;
    ri.pAttachments = parts;
    ri.subpassCount = 1;
    ri.pSubpasses = &sub;
    ri.dependencyCount = 2;
    ri.pDependencies = after;
    if (!check(vkCreateRenderPass(device, &ri, nullptr, &pass))) {
        colors = VK_FORMAT_UNDEFINED;
        return false;
    }
    for (int i = 0; i < DRAWS; i++)
        if (!(pipelines[i] = pipeline(Draw(i)))) {
            colors = VK_FORMAT_UNDEFINED;
            return false;
        }
    return true;
}

bool Gpu::targetsFor(const std::vector<VkImage>& images) {
    if (!attachment(colors, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, VK_IMAGE_ASPECT_COLOR_BIT, smooth) ||
        !attachment(depth, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                    VK_IMAGE_ASPECT_STENCIL_BIT | VK_IMAGE_ASPECT_DEPTH_BIT, depthStencil))
        return false;
    for (VkImage image : images) {
        targets.push_back({image, VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE});
        Target& t = targets.back();
        auto vi = make<VkImageViewCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO);
        vi.image = image;
        vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
        vi.format = colors;
        vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        if (!check(vkCreateImageView(device, &vi, nullptr, &t.view)))
            return false;
        const VkImageView views[] = {smooth.view, depthStencil.view, t.view};
        auto fi = make<VkFramebufferCreateInfo>(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO);
        fi.renderPass = pass;
        fi.attachmentCount = 3;
        fi.pAttachments = views;
        fi.width = width;
        fi.height = height;
        fi.layers = 1;
        const auto si = make<VkSemaphoreCreateInfo>(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
        if (!check(vkCreateFramebuffer(device, &fi, nullptr, &t.frame)) ||
            !check(vkCreateSemaphore(device, &si, nullptr, &t.done)))
            return false;
    }
    return true;
}

void Gpu::dropTargets() {
    vkDeviceWaitIdle(device);
    for (auto& t : targets) {
        if (t.frame)
            vkDestroyFramebuffer(device, t.frame, nullptr);
        if (t.view)
            vkDestroyImageView(device, t.view, nullptr);
        if (t.done)
            vkDestroySemaphore(device, t.done, nullptr);
    }
    targets.clear();
    destroy(smooth);
    destroy(depthStencil);
}

bool Gpu::surface(VkSurfaceKHR surface) {
    dropTargets();
    if (chain)
        vkDestroySwapchainKHR(device, chain, nullptr);
    chain = VK_NULL_HANDLE;
    if (window)
        vkDestroySurfaceKHR(instance, window, nullptr);
    window = surface;
    return window && resize();
}

bool Gpu::resize() {
    dropTargets();
    VkBool32 can = false;
    VkSurfaceCapabilitiesKHR caps;
    if (!check(vkGetPhysicalDeviceSurfaceSupportKHR(physical, family, window, &can)) || !can ||
        !check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, window, &caps)))
        return false;
    if (caps.currentExtent.width == UINT32_MAX || !caps.currentExtent.width || !caps.currentExtent.height)
        return false;
    width = int(caps.currentExtent.width);
    height = int(caps.currentExtent.height);
    uint32_t n = 0;
    vkGetPhysicalDeviceSurfaceFormatsKHR(physical, window, &n, nullptr);
    std::vector<VkSurfaceFormatKHR> formats(n);
    vkGetPhysicalDeviceSurfaceFormatsKHR(physical, window, &n, formats.data());
    if (formats.empty())
        return false;
    VkSurfaceFormatKHR best = formats[0];
    for (const auto& f : formats)
        if (f.format == VK_FORMAT_R8G8B8A8_UNORM && f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
            best = f;
    if (!format(best.format))
        return false;
    auto ci = make<VkSwapchainCreateInfoKHR>(VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR);
    ci.surface = window;
    // Frames that wait in line for the screen make the map trail behind the finger. Where it can,
    // the screen takes the newest instead, and one more picture keeps the drawing from waiting.
    vkGetPhysicalDeviceSurfacePresentModesKHR(physical, window, &n, nullptr);
    std::vector<VkPresentModeKHR> modes(n);
    vkGetPhysicalDeviceSurfacePresentModesKHR(physical, window, &n, modes.data());
    const bool newest = std::find(modes.begin(), modes.end(), VK_PRESENT_MODE_MAILBOX_KHR) != modes.end();
    ci.minImageCount = std::max(newest ? 4u : 3u, caps.minImageCount);
    if (caps.maxImageCount)
        ci.minImageCount = std::min(ci.minImageCount, caps.maxImageCount);
    ci.imageFormat = best.format;
    ci.imageColorSpace = best.colorSpace;
    ci.imageExtent = caps.currentExtent;
    ci.imageArrayLayers = 1;
    ci.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
    // The system turns the picture itself if it has to.
    ci.preTransform = caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                          ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                          : caps.currentTransform;
    for (auto a : {VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR,
                   VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR})
        if (caps.supportedCompositeAlpha & a) {
            ci.compositeAlpha = a;
            break;
        }
    ci.presentMode = newest ? VK_PRESENT_MODE_MAILBOX_KHR : VK_PRESENT_MODE_FIFO_KHR;
    ci.clipped = true;
    ci.oldSwapchain = chain;
    VkSwapchainKHR fresh = VK_NULL_HANDLE;
    const bool ok = check(vkCreateSwapchainKHR(device, &ci, nullptr, &fresh));
    if (chain)
        vkDestroySwapchainKHR(device, chain, nullptr);
    chain = ok ? fresh : VK_NULL_HANDLE;
    if (!ok)
        return false;
    vkGetSwapchainImagesKHR(device, chain, &n, nullptr);
    std::vector<VkImage> images(n);
    vkGetSwapchainImagesKHR(device, chain, &n, images.data());
    if (targetsFor(images))
        return true;
    dropTargets();
    return false;
}

bool Gpu::offscreen(int w, int h) {
    dropTargets();
    destroy(screen);
    destroy(read);
    width = w;
    height = h;
    auto ii = make<VkImageCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO);
    ii.imageType = VK_IMAGE_TYPE_2D;
    ii.format = VK_FORMAT_R8G8B8A8_UNORM;
    ii.extent = {uint32_t(w), uint32_t(h), 1};
    ii.mipLevels = ii.arrayLayers = 1;
    ii.samples = VK_SAMPLE_COUNT_1_BIT;
    ii.usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    if (!check(vkCreateImage(device, &ii, nullptr, &screen.image)))
        return false;
    VkMemoryRequirements need;
    vkGetImageMemoryRequirements(device, screen.image, &need);
    auto ai = make<VkMemoryAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO);
    ai.allocationSize = need.size;
    ai.memoryTypeIndex = memoryType(need.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    read = buffer(size_t(w) * h * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
    return check(vkAllocateMemory(device, &ai, nullptr, &screen.memory)) &&
           check(vkBindImageMemory(device, screen.image, screen.memory, 0)) && read.data && format(ii.format) &&
           targetsFor({screen.image});
}

// MARK: Pipelines

VkShaderModule Gpu::module(const uint32_t* code, size_t size) {
    auto mi = make<VkShaderModuleCreateInfo>(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO);
    mi.codeSize = size;
    mi.pCode = code;
    VkShaderModule m = VK_NULL_HANDLE;
    vkCreateShaderModule(device, &mi, nullptr, &m);
    return m;
}

VkPipeline Gpu::pipeline(Draw what) {
    using V = VkVertexInputAttributeDescription;
    VkVertexInputBindingDescription binding{0, sizeof(AreaCorner), VK_VERTEX_INPUT_RATE_VERTEX};
    std::vector<V> places;
    VkShaderModule vertex, fragment;
    // Whole numbers come as fractions of 32767, so that one shader does for both kinds of line.
    constexpr auto SHORTS = VK_FORMAT_R16G16_SNORM;
#define MODULE(code) module(code, sizeof(code))
    switch (what) {
    case Draw::Area:
    case Draw::Roof:
        places = {V{0, 0, SHORTS, 0}, V{1, 0, VK_FORMAT_R16G16_UINT, 4}};
        vertex = MODULE(AREA_VERT);
        fragment = MODULE(AREA_FRAG);
        break;
    case Draw::Picture:
        places = {V{0, 0, SHORTS, 0}};
        vertex = MODULE(IMAGE_VERT);
        fragment = MODULE(IMAGE_FRAG);
        break;
    case Draw::Line:
    case Draw::Once:
    case Draw::Rim:
        binding = {0, sizeof(Segment), VK_VERTEX_INPUT_RATE_INSTANCE};
        places = {V{0, 0, SHORTS, 0}, V{1, 0, SHORTS, 4}, V{2, 0, VK_FORMAT_R32_UINT, 8},
                  V{3, 0, VK_FORMAT_R32_SFLOAT, 12}};
        vertex = MODULE(LINE_VERT);
        fragment = what == Draw::Once ? MODULE(ONCE_FRAG) : MODULE(LINE_FRAG);
        break;
    case Draw::Wall:
        binding = {0, sizeof(Segment), VK_VERTEX_INPUT_RATE_INSTANCE};
        places = {V{0, 0, SHORTS, 0}, V{1, 0, SHORTS, 4}, V{2, 0, VK_FORMAT_R32_UINT, 8}};
        vertex = MODULE(WALL_VERT);
        fragment = MODULE(WALL_FRAG);
        break;
    case Draw::Trail:
        binding = {0, 24, VK_VERTEX_INPUT_RATE_INSTANCE};
        places = {V{0, 0, VK_FORMAT_R32G32_SFLOAT, 0}, V{1, 0, VK_FORMAT_R32G32_SFLOAT, 8},
                  V{2, 0, VK_FORMAT_R32_UINT, 16}, V{3, 0, VK_FORMAT_R32_SFLOAT, 20}};
        vertex = MODULE(LINE_VERT);
        fragment = MODULE(LINE_FRAG);
        break;
    case Draw::Sprite:
        binding.stride = sizeof(Corner);
        places = {V{0, 0, VK_FORMAT_R32G32_SFLOAT, 0}, V{1, 0, VK_FORMAT_R32G32_SFLOAT, 8},
                  V{2, 0, VK_FORMAT_R32_SFLOAT, 16}};
        vertex = MODULE(SPRITE_VERT);
        fragment = MODULE(SPRITE_FRAG);
        break;
    }
#undef MODULE
    VkPipelineShaderStageCreateInfo stages[2];
    for (int i = 0; i < 2; i++) {
        stages[i] = make<VkPipelineShaderStageCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO);
        stages[i].stage = i ? VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_VERTEX_BIT;
        stages[i].module = i ? fragment : vertex;
        stages[i].pName = "main";
    }
    auto vi = make<VkPipelineVertexInputStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);
    vi.vertexBindingDescriptionCount = 1;
    vi.pVertexBindingDescriptions = &binding;
    vi.vertexAttributeDescriptionCount = uint32_t(places.size());
    vi.pVertexAttributeDescriptions = places.data();
    auto as = make<VkPipelineInputAssemblyStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO);
    as.topology = binding.inputRate == VK_VERTEX_INPUT_RATE_INSTANCE ? VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP
                                                                     : VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    auto vp = make<VkPipelineViewportStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO);
    vp.viewportCount = vp.scissorCount = 1;
    auto rs = make<VkPipelineRasterizationStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO);
    rs.polygonMode = VK_POLYGON_MODE_FILL;
    rs.cullMode = VK_CULL_MODE_NONE;
    rs.lineWidth = 1;
    auto ms = make<VkPipelineMultisampleStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO);
    ms.rasterizationSamples = VK_SAMPLE_COUNT_4_BIT;
    auto ds = make<VkPipelineDepthStencilStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO);
    ds.stencilTestEnable = what == Draw::Once;
    ds.depthTestEnable = what == Draw::Roof || what == Draw::Wall || what == Draw::Rim;
    // Rims only lie on roofs, and hide nothing.
    ds.depthWriteEnable = what == Draw::Roof || what == Draw::Wall;
    ds.depthCompareOp = VK_COMPARE_OP_LESS_OR_EQUAL;
    ds.front = {VK_STENCIL_OP_KEEP, VK_STENCIL_OP_REPLACE, VK_STENCIL_OP_KEEP, VK_COMPARE_OP_NOT_EQUAL, 0xff, 0xff, 0};
    ds.back = ds.front;
    VkPipelineColorBlendAttachmentState mix{};
    mix.blendEnable = what != Draw::Picture;
    mix.srcColorBlendFactor = mix.srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
    mix.dstColorBlendFactor = mix.dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
    mix.colorWriteMask = 0xf;
    auto cb = make<VkPipelineColorBlendStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO);
    cb.attachmentCount = 1;
    cb.pAttachments = &mix;
    const VkDynamicState moving[] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                                     VK_DYNAMIC_STATE_STENCIL_REFERENCE};
    auto dy = make<VkPipelineDynamicStateCreateInfo>(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO);
    dy.dynamicStateCount = 3;
    dy.pDynamicStates = moving;
    auto pi = make<VkGraphicsPipelineCreateInfo>(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO);
    pi.stageCount = 2;
    pi.pStages = stages;
    pi.pVertexInputState = &vi;
    pi.pInputAssemblyState = &as;
    pi.pViewportState = &vp;
    pi.pRasterizationState = &rs;
    pi.pMultisampleState = &ms;
    pi.pDepthStencilState = &ds;
    pi.pColorBlendState = &cb;
    pi.pDynamicState = &dy;
    pi.layout = layout;
    pi.renderPass = pass;
    VkPipeline out = VK_NULL_HANDLE;
    if (vertex && fragment && !check(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &pi, nullptr, &out)))
        out = VK_NULL_HANDLE;
    if (vertex)
        vkDestroyShaderModule(device, vertex, nullptr);
    if (fragment)
        vkDestroyShaderModule(device, fragment, nullptr);
    return out;
}

// MARK: Frames

bool Gpu::begin() {
    if (targets.empty())
        return false;
    Frame& f = frames[now];
    if (!check(vkWaitForFences(device, 1, &f.fence, true, UINT64_MAX)))
        return false;
    if (chain) {
        const VkResult r = vkAcquireNextImageKHR(device, chain, UINT64_MAX, f.acquired, VK_NULL_HANDLE, &target);
        if (r == VK_ERROR_OUT_OF_DATE_KHR) {
            resize();
            return false;
        }
        if (!check(r)) {
            dropTargets();
            return false;
        }
    } else
        target = 0;
    vkResetFences(device, 1, &f.fence);
    empty(f);
    f.used = 0;
    vkResetCommandPool(device, f.pool, 0);
    auto bi = make<VkCommandBufferBeginInfo>(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(f.commands, &bi);
    return true;
}

void Gpu::copy(Buffer from, Image& to, const std::vector<VkBufferImageCopy>& parts, bool fresh) {
    const auto c = frames[now].commands;
    auto b = make<VkImageMemoryBarrier>(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER);
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = to.image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    b.oldLayout = fresh ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    b.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0,
                         nullptr, 1, &b);
    vkCmdCopyBufferToImage(c, from.buffer, to.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, uint32_t(parts.size()),
                           parts.data());
    b.oldLayout = b.newLayout;
    b.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    b.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, nullptr, 0,
                         nullptr, 1, &b);
    drop(from);
}

void Gpu::clear(uint32_t color) {
    const Frame& f = frames[now];
    VkClearValue clear[2]{};
    clear[1].depthStencil = {1, 0};
    for (int i = 0; i < 4; i++)
        clear[0].color.float32[i] = (color >> 8 * i & 0xff) / 255.f;
    auto ri = make<VkRenderPassBeginInfo>(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO);
    ri.renderPass = pass;
    ri.framebuffer = targets[target].frame;
    ri.renderArea.extent = {uint32_t(width), uint32_t(height)};
    ri.clearValueCount = 2;
    ri.pClearValues = clear;
    vkCmdBeginRenderPass(f.commands, &ri, VK_SUBPASS_CONTENTS_INLINE);
    const VkViewport view{0, 0, float(width), float(height), 0, 1};
    vkCmdSetViewport(f.commands, 0, 1, &view);
    vkCmdSetScissor(f.commands, 0, 1, &ri.renderArea);
    vkCmdSetStencilReference(f.commands, VK_STENCIL_FACE_FRONT_AND_BACK, 0);
    vkCmdBindDescriptorSets(f.commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, 1, &f.paints, 0, nullptr);
}

void Gpu::use(Draw what, uint32_t mark) {
    vkCmdBindPipeline(frames[now].commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines[int(what)]);
    if (what == Draw::Once)
        vkCmdSetStencilReference(frames[now].commands, VK_STENCIL_FACE_FRONT_AND_BACK, mark);
}

void Gpu::push(const Push& p) {
    vkCmdPushConstants(frames[now].commands, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof p, &p);
}

void Gpu::vertices(VkBuffer b, VkDeviceSize offset) {
    vkCmdBindVertexBuffers(frames[now].commands, 0, 1, &b, &offset);
}

void Gpu::indices(VkBuffer b, VkDeviceSize offset) {
    vkCmdBindIndexBuffer(frames[now].commands, b, offset, VK_INDEX_TYPE_UINT32);
}

void Gpu::draw(uint32_t n, uint32_t instances, uint32_t first) {
    vkCmdDraw(frames[now].commands, n, instances, 0, first);
}

void Gpu::drawIndexed(uint32_t count) {
    vkCmdDrawIndexed(frames[now].commands, count, 1, 0, 0, 0);
}

void Gpu::texture(Image& image) {
    if (!image.set) {
        auto da = make<VkDescriptorSetAllocateInfo>(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO);
        da.descriptorPool = pool;
        da.descriptorSetCount = 1;
        da.pSetLayouts = &pictureLayout;
        if (!check(vkAllocateDescriptorSets(device, &da, &image.set))) {
            image.set = VK_NULL_HANDLE;
            return;
        }
        const VkDescriptorImageInfo ii{sampler, image.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        auto w = make<VkWriteDescriptorSet>(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET);
        w.dstSet = image.set;
        w.descriptorCount = 1;
        w.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        w.pImageInfo = &ii;
        vkUpdateDescriptorSets(device, 1, &w, 0, nullptr);
    }
    vkCmdBindDescriptorSets(frames[now].commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 1, 1, &image.set, 0,
                            nullptr);
}

void Gpu::end() {
    Frame& f = frames[now];
    vkCmdEndRenderPass(f.commands);
    if (!chain) {
        VkBufferImageCopy part{};
        part.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        part.imageExtent = {uint32_t(width), uint32_t(height), 1};
        vkCmdCopyImageToBuffer(f.commands, screen.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, read.buffer, 1, &part);
    }
    vkEndCommandBuffer(f.commands);
    const VkPipelineStageFlags stage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    auto si = make<VkSubmitInfo>(VK_STRUCTURE_TYPE_SUBMIT_INFO);
    si.commandBufferCount = 1;
    si.pCommandBuffers = &f.commands;
    if (chain) {
        si.waitSemaphoreCount = si.signalSemaphoreCount = 1;
        si.pWaitSemaphores = &f.acquired;
        si.pWaitDstStageMask = &stage;
        si.pSignalSemaphores = &targets[target].done;
    }
    const bool sent = check(vkQueueSubmit(queue, 1, &si, f.fence));
    if (sent && chain) {
        auto pi = make<VkPresentInfoKHR>(VK_STRUCTURE_TYPE_PRESENT_INFO_KHR);
        pi.waitSemaphoreCount = 1;
        pi.pWaitSemaphores = &targets[target].done;
        pi.swapchainCount = 1;
        pi.pSwapchains = &chain;
        pi.pImageIndices = &target;
        const VkResult r = vkQueuePresentKHR(queue, &pi);
        now = (now + 1) % FRAMES;
        if (r == VK_ERROR_OUT_OF_DATE_KHR)
            resize();
        else if (!check(r))
            dropTargets();
        return;
    }
    // Without its fence the next frame would wait for ever.
    if (!sent)
        lost = true;
    now = (now + 1) % FRAMES;
}

const uint8_t* Gpu::pixels() {
    vkDeviceWaitIdle(device);
    return read.data;
}
