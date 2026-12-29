// From IvanChanPing/iosmaps-core (https://github.com/IvanChanPing/iosmaps-core), used with the author's
// permission. Trimmed to what Darwin Maps needs.
// bldg142.cpp — Apple 3D buildings decoder (style 73 BUILDINGS_V2, VMP4 chapter 142) + extruded mesh builder.
// Claude 2026-12-01. C++ port of the Python port in claude-review/bldg/port/{gpcc_geom,gpcc_hls,bldg_topo,ch142}.py,
// each stage of which equals Apple's own code (GeoServices 24B156, run under Unicorn) on z15 tiles of Manhattan,
// SF, London and Tokyo. REA decompiles: claude-review/rea-gs/pseudo/bldg-*.c. Journal:
// docs/IOSMAPS_RENDERER_IOS_LOOK_PLAN_CLAUDE.md ("3D BUILDINGS ...").
//
// Stages (Apple function -> here):
//   _readDaVinciBuildingsChapter: u32 version 16..20, MercatorDequantizer::readInfo (24 B), varuint N, N-byte block:
//     byte0 flags + continuation bytes (bit7 clear), then gcl::gpcc TLV records (u8 type, u32 BE length).
//   gcl::gpcc::Impl::decode 0x19078e06c: type 0 SPS, 1 GPS, 2 geometry brick, 4 attribute brick (bit syntax MSB-first).
//   GeometryDecoderBasic::decodeSlice 0x19078a59c: octree occupancy via DualLutCoder<true> (== TMC13's) on Apple's
//     arithmetic decoder (range 0xffff0000 init, 16-bit refills, probUpdateLutInterleaved), DualLut reset at every
//     level start; per-leaf duplicate counts.
//   RawAttributeDecoder::decode 0x192f7d8xx: n * dims * bits, MSB-first.
//   BldgDecoderV1 lambda $_5 0x192f87b3c (TLV 254): building/part/ring topology with decEgk deltas.
// Not decoded: TLV 253 (muid feature ids). Roof triangulation ignores hole rings (courtyards):
// 7 of 1512 rings in the Manhattan sample are holes; their walls are still drawn.
#include "bldg142.hpp"
#include "vertex_pool.hpp"   // DecodeError
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <zlib.h>

namespace iosmaps {
using core::DecodeError;
namespace {

const std::int16_t kLut[512] = {
#include "bldg142_lut.inc"
};

class Arith {
public:
    Arith(const std::uint8_t* b, std::size_t n) : b_(b), n_(n) {
        for (int i = 0; i < 4; ++i) value_ = (value_ << 8) | byte(i);
    }
    int bin(std::uint16_t* ctx, int i) {
        renorm();
        const std::uint32_t p = ctx[i];
        const std::uint32_t split = ((range_ >> 16) * p) & 0xffff0000u;
        const int bit = value_ >= split ? 1 : 0;
        if (bit) { value_ -= split; range_ -= split; } else range_ = split;
        ctx[i] = static_cast<std::uint16_t>(p + kLut[((p >> 7) & 0x1fe) + bit]);
        return bit;
    }
    int bypass() {
        renorm();
        const std::uint32_t split = (range_ >> 1) & 0x7fff0000u;
        const int bit = value_ >= split ? 1 : 0;
        if (bit) { value_ -= split; range_ -= split; } else range_ = split;
        return bit;
    }
private:
    std::uint32_t byte(std::size_t i) const { return i < n_ ? b_[i] : 0xffu; }
    void renorm() {
        while (range_ <= 0x40000000u) {
            value_ <<= 1; range_ <<= 1;
            if (--left_ == 0) { value_ |= (byte(pos_ + 1) << 8) | byte(pos_ + 2); pos_ += 2; left_ = 16; }
        }
    }
    const std::uint8_t* b_; std::size_t n_;
    std::uint32_t range_ = 0xffff0000u, value_ = 0;
    std::size_t pos_ = 3; int left_ = 16;
};

// TMC13 DualLutCoder<true> state + decode (cache 16, LUT 32, maxHist/maxPeriod 1024, period 16 -> min(5p>>2, max)).
class DualLut {
public:
    bool reset = false;
    DualLut() {
        for (int i = 0; i < 256; ++i) {
            cacheToIndex_[i] = i < 16 ? i : -1; hist_[i] = i < 32 ? 1 : 0; lutToIndex_[i] = i < 32 ? i : -1;
        }
        for (int i = 0; i < 16; ++i) cacheToSymbol_[i] = i;
        for (int i = 0; i < 32; ++i) lutToSymbol_[i] = i;
        ctx_.fill(0x8000); ctxIdx_.fill(0x8000);
    }
    int decode(Arith& a) {
        int sym;
        if (a.bin(ctx_.data(), 0)) {
            std::uint16_t* c = ctxIdx_.data();
            int b0 = a.bin(c, 0), b1, b2, b3, b4;
            if (b0) { b1 = a.bypass(); b2 = a.bypass(); b3 = a.bypass(); b4 = a.bypass(); }
            else {
                b1 = a.bin(c, 1);
                if (b1) { b2 = a.bypass(); b3 = a.bypass(); b4 = a.bypass(); }
                else {
                    b2 = a.bin(c, 2);
                    if (b2) { b3 = a.bypass(); b4 = a.bypass(); }
                    else { b3 = a.bin(c, 3); b4 = a.bin(c, 4); }
                }
            }
            sym = lutToSymbol_[(b0 << 4) | (b1 << 3) | (b2 << 2) | (b3 << 1) | b4];
        } else {
            if (a.bin(ctx_.data(), 1)) {
                int idx = 0;
                for (int i = 0; i < 4; ++i) idx |= a.bypass() << i;
                sym = cacheToSymbol_[idx];
            } else {
                sym = 0;
                for (int i = 0; i < 8; ++i) sym |= a.bin(ctx_.data(), 2) << i;
            }
            cachePush(sym);
        }
        lutPush(sym);
        return sym;
    }
private:
    void lutPush(int sym) {
        if (++hist_[sym] == kMax) for (auto& h : hist_) h >>= 1;
        if (--until_ == 0) update();
    }
    void update() {
        period_ = std::min((5 * period_) >> 2, kMax); until_ = period_;
        std::array<std::uint32_t, 256> keys;
        for (int k = 0; k < 256; ++k) keys[k] = ((~static_cast<std::uint32_t>(hist_[k]) & 0xffffffu) << 8) + k;
        std::partial_sort(keys.begin(), keys.begin() + 32, keys.end());
        for (int k = 0; k < 32; ++k) lutToIndex_[lutToSymbol_[k]] = -1;
        for (int k = 0; k < 32; ++k) { const int s = keys[k] & 255; lutToSymbol_[k] = s; lutToIndex_[s] = k; }
        if (reset) {
            reset = false; hist_.fill(0);
            for (int k = 0; k < 32; ++k) hist_[lutToSymbol_[k]] = 1;
        }
    }
    void cachePush(int sym) {
        const int index = cacheToIndex_[sym];
        const int i0 = static_cast<int>(cacheLast_ % 16); cacheLast_++;
        const int sym0 = cacheToSymbol_[i0];
        std::swap(cacheToIndex_[sym], cacheToIndex_[sym0]);
        if (index == -1) cacheToSymbol_[i0] = sym;
        else std::swap(cacheToSymbol_[i0], cacheToSymbol_[index]);
    }
    static constexpr int kMax = 1024;
    std::array<int, 256> cacheToIndex_{}, hist_{}, lutToIndex_{};
    std::array<int, 16> cacheToSymbol_{};
    std::array<int, 32> lutToSymbol_{};
    std::uint64_t cacheLast_ = 0;
    int period_ = 16, until_ = 16;
    std::array<std::uint16_t, 3> ctx_{};     // lutHit, cacheHit, symbolBit
    std::array<std::uint16_t, 5> ctxIdx_{};  // lutIndex[5]
};

struct Point { std::int32_t x, y, z; };

std::vector<Point> decode_slice(const std::uint8_t* data, std::size_t size, unsigned depth, std::uint32_t count, bool dup) {
    if (depth == 0 || depth > 31) throw DecodeError("bldg octree depth");
    Arith a(data, size); DualLut dl; std::uint16_t dupCtx[2] = {0x8000, 0x8000};
    std::vector<Point> nodes{{0, 0, 0}}, next;
    for (unsigned level = 0; level + 1 < depth; ++level) {
        dl.reset = true;
        next.clear();
        for (const auto& n : nodes) {
            const int occ = dl.decode(a);
            for (int i = 0; i < 8; ++i)
                if (occ >> i & 1) next.push_back({(n.x << 1) | (i >> 2 & 1), (n.y << 1) | (i >> 1 & 1), (n.z << 1) | (i & 1)});
        }
        if (next.size() > count) throw DecodeError("bldg octree exceeds point count");
        nodes.swap(next);
    }
    std::vector<Point> out;
    std::int64_t budget = count;
    dl.reset = true;
    for (const auto& n : nodes) {
        const int occ = dl.decode(a);
        for (int i = 0; i < 8; ++i) {
            if (!(occ >> i & 1)) continue;
            std::int64_t repeat = 0;
            if (dup && !a.bin(dupCtx, 0)) {
                int k = 0; std::int64_t pre = 0;
                while (a.bin(dupCtx, 1) && k <= 0x1e) { pre |= std::int64_t{1} << k; ++k; }
                std::int64_t suf = 0;
                for (int j = k - 1; j >= 0; --j) suf |= std::int64_t{a.bypass()} << j;
                repeat = pre + suf + 1;
            }
            budget -= repeat + 1;
            if (budget < 0) throw DecodeError("bldg point budget exceeded");
            const Point p{(n.x << 1) | (i >> 2 & 1), (n.y << 1) | (i >> 1 & 1), (n.z << 1) | (i & 1)};
            out.insert(out.end(), static_cast<std::size_t>(repeat + 1), p);
        }
    }
    return out;
}

// MSB-first bit reader with Exp-Golomb ue/se (gcl::gpcc HlsIo).
class Bits {
public:
    Bits(const std::uint8_t* b, std::size_t n) : b_(b), n_(n) {}
    std::uint32_t u(unsigned width) {
        std::uint64_t v = 0;
        for (unsigned i = 0; i < width; ++i) {
            if ((p_ >> 3) >= n_) throw DecodeError("bldg bits exhausted");
            v = (v << 1) | ((b_[p_ >> 3] >> (7 - (p_ & 7))) & 1); ++p_;
        }
        return static_cast<std::uint32_t>(v);
    }
    std::uint32_t ue() {
        unsigned zeros = 0;
        while (u(1) == 0) if (++zeros > 31) throw DecodeError("bldg ue overflow");
        return static_cast<std::uint32_t>(((std::uint64_t{1} << zeros) | u(zeros)) - 1);
    }
    std::int32_t se() {
        const std::uint32_t k = ue();
        return (k & 1) ? static_cast<std::int32_t>((k + 1) / 2) : -static_cast<std::int32_t>(k / 2);
    }
    std::size_t alignedBytes() const { return (p_ + 7) >> 3; }
private:
    const std::uint8_t* b_; std::size_t n_; std::size_t p_ = 0;
};

struct AttrDesc { std::uint32_t dims, bits, label; };
struct Sps { std::int32_t origin[3]{}; std::vector<AttrDesc> attrs; };

Sps parse_sps(const std::uint8_t* b, std::size_t n) {
    Bits r(b, n); Sps s;
    r.u(24); r.u(8);
    // Bounding-box flag (Impl +0x34): when 0 the origin and the 4 box fields are absent and the origin stays 0.
    // Verified 2026-12-04 by running iOS GeoServices gpcc Impl::decode (emu_gpcc_hdr.py) on s73 z15 9652/12303.
    if (r.u(1)) {
        for (auto& o : s.origin) o = r.se();
        r.ue(); r.ue(); r.ue(); r.ue();
    }
    r.u(32); r.ue();
    const std::uint32_t count = r.ue();
    if (count > 64) throw DecodeError("bldg attribute count");
    for (std::uint32_t i = 0; i < count; ++i) {
        AttrDesc d{};
        d.dims = r.ue(); r.ue(); d.bits = r.ue(); r.ue(); r.ue(); r.ue(); r.u(1);
        const bool known = r.u(1) != 0;
        d.label = known ? r.ue() : r.u(32);
        if (d.dims == 0 || d.dims > 4 || d.bits > 32) throw DecodeError("bldg attribute shape");
        s.attrs.push_back(d);
    }
    return s;
}

std::uint32_t le32(const std::uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | (std::uint32_t{p[3]} << 24); }

// lambda $_5 (TLV 254). records: point + spr01/02/03 per building, in point order.
struct Record { Point p; std::uint32_t a1, a2, a3; };

std::uint32_t egk_bypass(Arith& a, int k) {
    std::uint32_t v = 0;
    while (a.bypass()) { v += 1u << k; if (++k > 30) throw DecodeError("bldg egk overflow"); }
    std::uint32_t s = 0;
    for (int j = k - 1; j >= 0; --j) s |= static_cast<std::uint32_t>(a.bypass()) << j;
    return v + s;
}
std::uint32_t egk_ctx(Arith& a, int prefix, int k, std::uint16_t* ctx) {
    std::uint32_t v = 0; int i = prefix;
    while (true) {
        i = i != 0 ? i - 1 : 0;
        if (!a.bin(ctx, i)) break;
        v += 1u << k; if (++k > 30) throw DecodeError("bldg egk overflow");
    }
    std::uint32_t s = 0;
    for (int j = k - 1; j >= 0; --j) s |= static_cast<std::uint32_t>(a.bypass()) << j;
    return v + s;
}
std::int64_t signed_delta(Arith& a, std::uint32_t v) { return v == 0 ? 0 : (a.bypass() ? std::int64_t{v} : -std::int64_t{v}); }

std::vector<std::uint32_t> decode_topology(const std::uint8_t* payload, std::size_t size, const std::vector<Record>& records,
                                           const std::int32_t origin[3], std::uint8_t byte0) {
    const int shift = (byte0 >> 4) & 3;
    const bool f47e = (byte0 >> 3) & 1, f47f = (byte0 >> 2) & 1, f480 = ((byte0 & 0x40) == 0) && ((byte0 >> 1) & 1);
    Arith a(payload, size);
    std::uint16_t c[9]; std::fill(std::begin(c), std::end(c), 0x8000);   // ctx @0x440..0x450
    std::uint16_t cxy[8], cz[5];
    std::fill(std::begin(cxy), std::end(cxy), 0x8000); std::fill(std::begin(cz), std::end(cz), 0x8000);
    auto bin = [&](int k) { return a.bin(c, k); };   // k: 0=0x440 1=0x442 2=0x444 3=0x446 4=0x448 .. 8=0x450
    const std::int64_t ox = origin[0], oy = origin[1], oz = origin[2];
    std::vector<std::uint32_t> out;
    for (const auto& r : records) {
        bool first = true;
        std::uint32_t parts = 1 + bin(1);
        if (parts > 1) parts += egk_bypass(a, 1);
        if (parts > 4096) throw DecodeError("bldg part count");
        out.insert(out.end(), {parts, 0, 0, 0, r.a1 & 0xffffu, 0});
        std::int64_t lo = 0; bool firstPart = true;
        for (std::uint32_t part = 0; part < parts; ++part) {
            const std::size_t pidx = out.size();
            out.insert(out.end(), {0, 0, static_cast<std::uint32_t>(r.a2 + r.p.z + oz), static_cast<std::uint32_t>(lo)});
            if (!first) {
                if (f47f) out[pidx + 2] = static_cast<std::uint32_t>(out[pidx + 2] + signed_delta(a, egk_bypass(a, 1)));
                if (f480) out[pidx + 3] = static_cast<std::uint32_t>(out[pidx + 3] + signed_delta(a, egk_bypass(a, 1)));
            }
            if (f47e) out[pidx + 1] = static_cast<std::uint32_t>(bin(0));
            const std::uint32_t rings = bin(2) ? 1 + egk_bypass(a, 1) : 0;
            if (rings > 4096) throw DecodeError("bldg ring count");
            out[pidx] = rings;
            std::int64_t zmax = 0;
            for (std::uint32_t ring = 0; ring <= rings; ++ring) {
                std::int64_t px = ox + r.p.x, py = oy + r.p.y, pz = oz + r.p.z;
                std::uint32_t extra;
                if (bin(4)) extra = 0 + bin(3);
                else if (bin(5)) extra = 2 + bin(3);
                else if (bin(6)) extra = 4 + bin(3);
                else if (bin(7)) extra = 6 + bin(3);
                else if (bin(8)) extra = 8 + bin(3);
                else extra = 8 + egk_bypass(a, 2);
                const std::uint32_t nv = 3 + extra;
                if (nv > 65536) throw DecodeError("bldg ring size");
                out.push_back(nv);
                for (std::uint32_t v = 0; v < nv; ++v) {
                    std::int64_t vx, vy, vz;
                    if (first) { first = false; vx = px; vy = py; vz = pz; }
                    else {
                        const std::int64_t dx = signed_delta(a, egk_ctx(a, 8, 2, cxy));
                        const std::int64_t dy = signed_delta(a, egk_ctx(a, 8, 2, cxy));
                        const std::int64_t dz = signed_delta(a, egk_ctx(a, 5, 1, cz));
                        px += dx; py += dy; pz += dz; vx = px; vy = py; vz = pz;
                    }
                    out.insert(out.end(), {static_cast<std::uint32_t>(vx << shift), static_cast<std::uint32_t>(vy << shift),
                                           static_cast<std::uint32_t>(vz)});
                    const std::int64_t zs = static_cast<std::int32_t>(static_cast<std::uint32_t>(vz));
                    if (zmax <= zs) zmax = zs;
                }
            }
            if (firstPart) { lo = zmax - r.a3; out[pidx + 3] = static_cast<std::uint32_t>(lo); firstPart = false; }
        }
    }
    return out;
}

}  // namespace

BuildingTopology building_topology(const std::uint8_t* raw, std::size_t size) {
    BuildingTopology t;
    if (size < 29) throw DecodeError("bldg chapter header");
    const std::uint32_t version = le32(raw);
    if (version < 0x10 || version > 0x14) throw DecodeError("bldg chapter version");
    const std::uint8_t* q = raw + 4;
    std::uint16_t xyBits; std::memcpy(&xyBits, q, 2);
    std::memcpy(&t.xyScaleBits, q + 2, 2); std::memcpy(&t.xyOffset, q + 4, 4);
    std::memcpy(&t.zMin, q + 8, 2); std::memcpy(&t.zMax, q + 10, 2); std::memcpy(&t.zDiv, q + 12, 4);
    std::uint16_t zBits; std::memcpy(&zBits, q + 16, 2);
    std::memcpy(&t.zScaleBits, q + 18, 2); std::memcpy(&t.zOffset, q + 20, 4);
    if (t.xyScaleBits == 0 || t.xyScaleBits > 31 || t.zScaleBits == 0 || t.zScaleBits > 31) throw DecodeError("bldg dequant");
    std::size_t p = 28; std::uint64_t n = 0; int s = 0;
    while (true) {
        if (p >= size || s > 28) throw DecodeError("bldg block length");
        const std::uint8_t b = raw[p++]; n |= std::uint64_t{b & 0x7fu} << s; s += 7;
        if (b < 0x80) break;
    }
    if (n == 0 || n > size - p) throw DecodeError("bldg block size");
    // Purpose: decode _readMaterials(..., true), whose records OMIT the flags byte
    // used by chapter 100. Invocation: after the exact G-PCC span. Contract: u16
    // count, then u64 ID, u8 attribute count and (u16,u32) pairs; reject truncated
    // tables before indexing. MAP topology/colour/mesh bytes remain unchanged.
    // Verification: sample tail is 44 bytes, two IDs and two attributes per ID.
    std::size_t materialAt = p + static_cast<std::size_t>(n);
    auto materialNeed = [&](std::size_t bytes) {
        if (bytes > size - materialAt) throw DecodeError("bldg material table truncated");
    };
    materialNeed(2);
    const unsigned materialCount = raw[materialAt] | (unsigned(raw[materialAt + 1]) << 8);
    materialAt += 2;
    for (unsigned m = 0; m < materialCount; ++m) {
        materialNeed(9);
        std::uint64_t id = 0;
        for (unsigned k = 0; k < 8; ++k) id |= std::uint64_t(raw[materialAt++]) << (8 * k);
        const unsigned attributes = raw[materialAt++];
        materialNeed(attributes * 6);
        materialAt += attributes * 6;
        t.materialIds.push_back(id);
    }
    if (materialAt != size) throw DecodeError("bldg material table trailing bytes");
    const std::uint8_t* blk = raw + p;
    const std::uint8_t byte0 = blk[0];
    std::size_t at = 0;
    while (at < n && blk[at] < 0x80) ++at;
    ++at;
    Sps sps; bool haveSps = false, dup = true;
    std::vector<Point> points;
    std::vector<std::uint32_t> a1, a2, a3, hasColour;
    const std::uint8_t* topo = nullptr; std::size_t topoSize = 0;
    while (at + 5 <= n) {
        const std::uint8_t type = blk[at];
        const std::uint32_t len = (std::uint32_t{blk[at + 1]} << 24) | (blk[at + 2] << 16) | (blk[at + 3] << 8) | blk[at + 4];
        at += 5;
        if (len > n - at) throw DecodeError("bldg tlv length");
        const std::uint8_t* pl = blk + at; at += len;
        if (type == 0) { sps = parse_sps(pl, len); haveSps = true; }
        else if (type == 1) {
            Bits r(pl, len); r.ue(); r.ue(); r.u(1); r.u(1);
            dup = r.u(1) == 0;   // GPS +0x14: set = duplicate counts off
        } else if (type == 2) {
            Bits r(pl, len);
            for (int i = 0; i < 7; ++i) r.ue();
            const std::uint32_t depth = r.ue(), count = r.ue();
            const std::size_t hdr = r.alignedBytes();
            if (count > (1u << 22)) throw DecodeError("bldg point count");
            points = decode_slice(pl + hdr, len - hdr, depth, count, dup);
        } else if (type == 4) {
            if (!haveSps) throw DecodeError("bldg attribute before SPS");
            Bits r(pl, len); r.ue(); const std::uint32_t idx = r.ue(); r.ue();
            if (idx >= sps.attrs.size()) throw DecodeError("bldg attribute index");
            const AttrDesc d = sps.attrs[idx];
            Bits v(pl + r.alignedBytes(), len - r.alignedBytes());
            std::vector<std::uint32_t>* dst = d.label == 0x73707201u ? &a1 : d.label == 0x73707202u ? &a2
                                             : d.label == 0x73707203u ? &a3 : d.label == 0x73707216u ? &hasColour : nullptr;
            const bool colour = d.label == 0x73707214u && d.dims == 3;
            for (std::size_t i = 0; i < points.size(); ++i)
                for (std::uint32_t k = 0; k < d.dims; ++k) {
                    const std::uint32_t value = v.u(d.bits);
                    if (dst && k == 0) dst->push_back(value);
                    if (colour) t.rgb.push_back(static_cast<std::uint8_t>(value));
                }
        } else if (type == 254) { topo = pl; topoSize = len; }
    }
    if (!haveSps || topo == nullptr) return t;
    std::vector<Record> records(points.size());
    for (std::size_t i = 0; i < points.size(); ++i)
        records[i] = {points[i], i < a1.size() ? a1[i] : 0, i < a2.size() ? a2[i] : 0, i < a3.size() ? a3[i] : 0};
    t.stream = decode_topology(topo, topoSize, records, sps.origin, byte0);
    t.sectionBase = ((byte0 & 0x40) == 0) && ((byte0 >> 1) & 1);   // same bit as decode_topology's f480
    for (const auto& record : records) {
        const auto index = record.a1 & 0xffffu;
        if (index >= t.materialIds.size()) throw DecodeError("bldg material index");
        t.buildingMaterials.push_back(t.materialIds[index]);
    }
    if (t.rgb.size() != points.size() * 3) t.rgb.clear();
    // spr16 (1 bit) = colour present. On 4 tiles every building with spr16 == 0 had spr14 == 0,0,0 (153 of 3873),
    // so those keep no colour of their own: mark them with the reserved value 0,0,1 for the mesh's default colour.
    if (!t.rgb.empty() && hasColour.size() == points.size())
        for (std::size_t i = 0; i < points.size(); ++i)
            if (hasColour[i] == 0) { t.rgb[i * 3] = 0; t.rgb[i * 3 + 1] = 0; t.rgb[i * 3 + 2] = 1; }
    return t;
}

}  // namespace iosmaps
