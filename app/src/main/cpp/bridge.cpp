// Between the map and Kotlin: see NativeMap.kt.
#include <set>
#include <jni.h>
#include <cstring>
#include "map.h"
#ifdef __ANDROID__
#include <android/native_window_jni.h>
#include <vulkan/vulkan_android.h>
#endif

namespace {

JavaVM* vm;

JNIEnv* env() {
    JNIEnv* e = nullptr;
    vm->GetEnv(reinterpret_cast<void**>(&e), JNI_VERSION_1_6);
    return e;
}

/** Lets go of everything Java made for a call, which a thread of our own would keep for ever. */
struct Locals {
    JNIEnv* e;

    explicit Locals(JNIEnv* e) : e(e) { e->PushLocalFrame(16); }

    ~Locals() {
        if (e->ExceptionCheck()) {
            e->ExceptionDescribe();
            e->ExceptionClear();
        }
        e->PopLocalFrame(nullptr);
    }
};

std::string text(JNIEnv* e, jstring s) {
    const char* c = e->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c)
        e->ReleaseStringUTFChars(s, c);
    return out;
}

jstring text(JNIEnv* e, const std::u16string& s) {
    return e->NewString(reinterpret_cast<const jchar*>(s.data()), jsize(s.size()));
}

/** Calls the methods of NativeMap.kt. */
struct JavaHost : Host {
    jobject self;
    jmethodID measures, paints, pictures, markers, wants;
    jfieldID width, height, pixels;

    JavaHost(JNIEnv* e, jobject object) : self(e->NewGlobalRef(object)) {
        const jclass c = e->GetObjectClass(object);
        measures = e->GetMethodID(c, "measure", "(Ljava/lang/String;FFI)F");
        paints = e->GetMethodID(c, "paint", "(Ljava/lang/String;FFFIIII)Lcom/darwinmaps/app/map/Picture;");
        pictures = e->GetMethodID(c, "picture", "(Ljava/lang/String;Z)Lcom/darwinmaps/app/map/Picture;");
        markers = e->GetMethodID(c, "marker", "(Ljava/lang/String;)Lcom/darwinmaps/app/map/Picture;");
        wants = e->GetMethodID(c, "want", "([J)V");
        const jclass p = e->FindClass("com/darwinmaps/app/map/Picture");
        width = e->GetFieldID(p, "width", "I");
        height = e->GetFieldID(p, "height", "I");
        pixels = e->GetFieldID(p, "pixels", "Ljava/nio/ByteBuffer;");
    }

    ~JavaHost() override { env()->DeleteGlobalRef(self); }

    Picture take(JNIEnv* e, jobject o) {
        if (e->ExceptionCheck() || !o)
            return nullptr;
        auto s = std::make_shared<Sprite>();
        const int w = e->GetIntField(o, width), h = e->GetIntField(o, height);
        const jobject b = e->GetObjectField(o, pixels);
        const auto* data = static_cast<const uint8_t*>(e->GetDirectBufferAddress(b));
        const size_t size = size_t(std::max(w, 0)) * std::max(h, 0) * 4;
        if (!size || !data || size_t(e->GetDirectBufferCapacity(b)) < size)
            return s;
        s->width = w;
        s->height = h;
        s->pixels.assign(data, data + size);
        return s;
    }

    float measure(const std::u16string& s, const Pen& pen) override {
        JNIEnv* e = env();
        Locals l(e);
        return e->CallFloatMethod(self, measures, text(e, s), pen.size, pen.spacing, pen.face);
    }

    Picture paint(const std::u16string& s, const Pen& pen, int align) override {
        JNIEnv* e = env();
        Locals l(e);
        return take(e, e->CallObjectMethod(self, paints, text(e, s), pen.size, pen.spacing, pen.halo, pen.face,
                                           jint(pen.color), jint(pen.haloColor), align));
    }

    std::unordered_map<std::string, Picture> held[2];

    Picture picture(const std::string& name, bool dark) override {
        auto& kept = held[dark];
        if (const auto found = kept.find(name); found != kept.end())
            return found->second;
        JNIEnv* e = env();
        Locals l(e);
        auto p = take(e, e->CallObjectMethod(self, pictures, e->NewStringUTF(name.c_str()), jboolean(dark)));
        // They come from the disk again if they are needed later.
        if (kept.size() > 400)
            kept.clear();
        if (p)
            kept[name] = p;
        return p;
    }

    Picture marker(const std::string& name) override {
        JNIEnv* e = env();
        Locals l(e);
        return take(e, e->CallObjectMethod(self, markers, e->NewStringUTF(name.c_str())));
    }

    void want(const std::vector<uint64_t>& keys) override {
        JNIEnv* e = env();
        Locals l(e);
        const jlongArray a = e->NewLongArray(jsize(keys.size()));
        if (!a)
            return;
        e->SetLongArrayRegion(a, 0, jsize(keys.size()), reinterpret_cast<const jlong*>(keys.data()));
        e->CallVoidMethod(self, wants, a);
    }

    void enter(bool in) override {
        if (!in) {
            vm->DetachCurrentThread();
            return;
        }
#ifdef __ANDROID__
        JNIEnv* e;
        vm->AttachCurrentThread(&e, nullptr);
#else
        void* e;
        vm->AttachCurrentThread(&e, nullptr);
#endif
    }
};

struct Handle {
    std::unique_ptr<JavaHost> host;
    std::unique_ptr<Map> map;
};

Map& map(jlong h) {
    return *reinterpret_cast<Handle*>(h)->map;
}

Key unpack(jlong k) {
    return {Kind(k >> 46 & 7), bool(k >> 45 & 1), int(k >> 40 & 31), int(k >> 20 & 0xfffff), int(k & 0xfffff)};
}

} // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* v, void*) {
    vm = v;
    return JNI_VERSION_1_6;
}

#define NATIVE(type, name) JNIEXPORT type JNICALL Java_com_darwinmaps_app_map_NativeMap_##name

NATIVE(jlong, create)(JNIEnv* e, jobject self) {
#ifdef __ANDROID__
    const std::vector<const char*> extensions{VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
#else
    const std::vector<const char*> extensions;
#endif
    auto h = std::make_unique<Handle>();
    h->host = std::make_unique<JavaHost>(e, self);
    std::string why;
    h->map = Map::make(*h->host, extensions, why);
    if (h->map)
        return reinterpret_cast<jlong>(h.release());
    e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), why.c_str());
    return 0;
}

NATIVE(void, destroy)(JNIEnv*, jobject, jlong h) {
    auto* handle = reinterpret_cast<Handle*>(h);
    handle->map.reset();
    delete handle;
}

NATIVE(void, surface)(JNIEnv* e, jobject, jlong h, jobject surface) {
    VkSurfaceKHR out = VK_NULL_HANDLE;
#ifdef __ANDROID__
    if (ANativeWindow* window = surface ? ANativeWindow_fromSurface(e, surface) : nullptr) {
        VkAndroidSurfaceCreateInfoKHR info{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR, nullptr, 0, window};
        if (vkCreateAndroidSurfaceKHR(map(h).instance(), &info, nullptr, &out) < 0)
            out = VK_NULL_HANDLE;
        ANativeWindow_release(window); // The surface holds on to it.
    }
#else
    (void)e;
    (void)surface;
#endif
    map(h).surface(out);
}

NATIVE(void, resized)(JNIEnv*, jobject, jlong h) {
    map(h).resized();
}

NATIVE(void, refresh)(JNIEnv*, jobject, jlong h) {
    map(h).refresh();
}

NATIVE(void, look)(JNIEnv*, jobject, jlong h, jdouble x, jdouble y, jdouble zoom, jdouble bearing, jdouble tilt,
                   jdouble lower, jint width, jint height, jfloat density) {
    Camera c;
    c.x = x;
    c.y = y;
    c.zoom = zoom;
    c.bearing = bearing;
    c.tilt = tilt;
    c.lower = lower;
    c.width = width;
    c.height = height;
    c.density = density;
    map(h).look(c);
}

NATIVE(void, style)(JNIEnv*, jobject, jlong h, jboolean dark, jboolean satellite, jboolean labels, jboolean driving) {
    map(h).style(dark, satellite, labels, driving);
}

/** Three numbers for each marker: x, y and the bearing, which is not a number if it stays upright. */
NATIVE(void, markers)(JNIEnv* e, jobject, jlong h, jobjectArray names, jdoubleArray numbers, jbooleanArray feet) {
    const jsize n = e->GetArrayLength(names);
    std::vector<double> d(size_t(n) * 3);
    std::vector<jboolean> f(n);
    e->GetDoubleArrayRegion(numbers, 0, n * 3, d.data());
    e->GetBooleanArrayRegion(feet, 0, n, f.data());
    std::vector<Marker> out;
    for (jsize i = 0; i < n; i++) {
        const auto s = static_cast<jstring>(e->GetObjectArrayElement(names, i));
        const double b = d[3 * i + 2];
        out.push_back({d[3 * i], d[3 * i + 1], text(e, s), b == b ? b : 0, b == b, bool(f[i])});
        e->DeleteLocalRef(s);
    }
    map(h).markers(std::move(out));
}

/** For each trail two doubles, x and y, and four numbers: colour, edge, and their widths as float bits. */
NATIVE(void, trails)(JNIEnv* e, jobject, jlong h, jobjectArray points, jdoubleArray origins, jintArray looks) {
    const jsize n = e->GetArrayLength(points);
    std::vector<double> o(size_t(n) * 2);
    std::vector<jint> l(size_t(n) * 4);
    e->GetDoubleArrayRegion(origins, 0, n * 2, o.data());
    e->GetIntArrayRegion(looks, 0, n * 4, l.data());
    std::vector<Trail> out(n);
    for (jsize i = 0; i < n; i++) {
        const auto a = static_cast<jfloatArray>(e->GetObjectArrayElement(points, i));
        Trail& t = out[i];
        t.x = o[2 * i];
        t.y = o[2 * i + 1];
        t.points.resize(e->GetArrayLength(a));
        e->GetFloatArrayRegion(a, 0, jsize(t.points.size()), t.points.data());
        t.color = Color(l[4 * i]);
        t.edge = Color(l[4 * i + 1]);
        memcpy(&t.width, &l[4 * i + 2], 4);
        memcpy(&t.edgeWidth, &l[4 * i + 3], 4);
        e->DeleteLocalRef(a);
    }
    map(h).trails(std::move(out));
}

NATIVE(jboolean, tile)(JNIEnv* e, jobject, jlong h, jlong key, jbyteArray data) {
    std::vector<uint8_t> bytes(e->GetArrayLength(data));
    e->GetByteArrayRegion(data, 0, jsize(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    return map(h).tile(unpack(key), bytes.data(), bytes.size());
}

NATIVE(jboolean, ground)(JNIEnv* e, jobject, jlong h, jlong key, jint width, jint height, jobject pixels) {
    if (width > 0 && e->GetDirectBufferCapacity(pixels) < jlong(width) * height * 4)
        return false;
    return map(h).ground(unpack(key), width, height,
                         width > 0 ? static_cast<uint8_t*>(e->GetDirectBufferAddress(pixels)) : nullptr);
}

/** The name and icon of the place at a point, or null; its position goes to [at]. */
NATIVE(jobjectArray, find)(JNIEnv* e, jobject, jlong h, jfloat x, jfloat y, jdoubleArray at) {
    std::u16string name;
    std::string icon;
    double w[2];
    if (!map(h).find(x, y, name, icon, w[0], w[1]))
        return nullptr;
    e->SetDoubleArrayRegion(at, 0, 2, w);
    const jobjectArray out = e->NewObjectArray(2, e->FindClass("java/lang/String"), nullptr);
    e->SetObjectArrayElement(out, 0, text(e, name));
    e->SetObjectArrayElement(out, 1, e->NewStringUTF(icon.c_str()));
    return out;
}

JNIEXPORT jboolean JNICALL Java_com_darwinmaps_app_map_TileNames_style(JNIEnv* e, jobject, jbyteArray data) {
    std::vector<uint8_t> bytes(e->GetArrayLength(data));
    e->GetByteArrayRegion(data, 0, jsize(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    return loadStyle(bytes.data(), bytes.size());
}

JNIEXPORT jobjectArray JNICALL Java_com_darwinmaps_app_map_TileNames_pictures(JNIEnv* e, jobject, jint kind,
                                                                              jbyteArray data) {
    std::vector<uint8_t> bytes(e->GetArrayLength(data));
    e->GetByteArrayRegion(data, 0, jsize(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    Shapes shapes;
    const auto tile = decode(bytes.data(), bytes.size(), Key{Kind(kind), false, 14, 0, 0}, shapes);
    if (!tile)
        return nullptr;
    std::set<std::string> found;
    for (const Name& n : tile->names)
        for (const NameLook& l : n.looks)
            if (!l.icon.empty())
                found.insert("poi/17/" + l.icon);
    for (const Shield& s : tile->shields)
        found.insert(s.icon);
    const jobjectArray out = e->NewObjectArray(jsize(found.size()), e->FindClass("java/lang/String"), nullptr);
    jsize i = 0;
    for (const auto& name : found) {
        const jstring s = e->NewStringUTF(name.c_str());
        e->SetObjectArrayElement(out, i++, s);
        e->DeleteLocalRef(s);
    }
    return out;
}

#ifndef __ANDROID__
NATIVE(jbyteArray, snapshot)(JNIEnv* e, jobject, jlong h, jint width, jint height) {
    const auto* p = map(h).snapshot(width, height);
    if (!p)
        return nullptr;
    const jbyteArray out = e->NewByteArray(width * height * 4);
    e->SetByteArrayRegion(out, 0, width * height * 4, reinterpret_cast<const jbyte*>(p));
    return out;
}
#endif
}
