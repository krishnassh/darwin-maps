// From IvanChanPing/iosmaps-core (https://github.com/IvanChanPing/iosmaps-core), used with the author's
// permission. Trimmed to what Darwin Maps needs.
#pragma once
// bldg142.hpp — Apple 3D buildings from a style-73 (BUILDINGS_V2) VMP4 tile, chapter 142 (Claude 2026-12-01).
// Port of the Python decoder in claude-review/bldg/port/ (checked equal to Apple's own GeoServices 24B156 code run
// under Unicorn on 4 z15 tiles: Manhattan, SF, London, Tokyo). See bldg142.cpp for the stage-by-stage contract.
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace iosmaps {

// Apple's BldgDecoderV1 topology u32 stream (lambda $_5 output) plus the per-building colour attribute spr14 (RGB,
// one per building, in stream order) and the chapter's Mercator dequantiser. Type 253 feature ids are NOT decoded
// (id words are 0); nothing here needs them to draw.
struct BuildingTopology {
    std::vector<std::uint32_t> stream;
    std::vector<std::uint8_t> rgb;          // 3 bytes per building (spr14), empty if absent; 0,0,1 = no colour (spr16 == 0)
    // Purpose: retain the native chapter-142 material identity independently of spr14.
    // Invocation: building_topology, after the G-PCC block. Contract: table order is
    // spr01 order; buildingMaterials has one resolved ID per decoded building.
    // Verification: original _readMaterials(true) and the two-entry Queensboro fixture.
    std::vector<std::uint64_t> materialIds, buildingMaterials;
    std::uint16_t xyScaleBits = 0, zScaleBits = 0;
    std::int32_t xyOffset = 0, zOffset = 0;
    std::int16_t zMin = 0, zMax = 0;
    float zDiv = 0;                         // tile size in Mercator metres (equator), e.g. 1222.99 at z15
    // Chapter byte0 flag f480 ((byte0 & 0x40) == 0 && bit 1). GeoServices 24B156 readDVBuildingsChapter 0x192fb4000-4028
    // keeps it and, when set, stores part header word 3 as the section's terrain elevation (0x192fb4ad4-4af4); VectorKit
    // _getBuildingTerrainElevation then uses that value as the section base instead of the section's MAX z.
    bool sectionBase = false;
};

// Decompressed chapter-142 bytes -> topology. Throws DecodeError on malformed input.
BuildingTopology building_topology(const std::uint8_t* data, std::size_t size);

}  // namespace iosmaps
