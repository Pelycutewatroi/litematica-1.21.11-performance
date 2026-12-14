#!/usr/bin/env python3
"""Generate deterministic Litematica v7 benchmark schematics.

Requires nbtlib==2.0.4. No Minecraft runtime is needed to generate the NBT files.
"""
from __future__ import annotations

import argparse
import json
import math
import time
from pathlib import Path

import nbtlib
from nbtlib import tag

SCHEMATIC_VERSION = 7
SCHEMATIC_SUB_VERSION = 1
# Minecraft 1.21.11 data version. Keep this aligned with the GitHub runner MC jar.
MINECRAFT_DATA_VERSION = 4671
MASK64 = (1 << 64) - 1


def state(name: str, properties: dict[str, str] | None = None) -> tag.Compound:
    result = tag.Compound({"Name": tag.String(name)})
    if properties:
        result["Properties"] = tag.Compound(
            {key: tag.String(value) for key, value in sorted(properties.items())}
        )
    return result


def pack_states(values: list[int], bits: int) -> tag.LongArray:
    """Pack entries using LitematicaBitArray's contiguous cross-long layout."""
    words = [0] * math.ceil(len(values) * bits / 64)
    mask = (1 << bits) - 1
    for index, value in enumerate(values):
        bit_offset = index * bits
        word_index, shift = divmod(bit_offset, 64)
        words[word_index] |= (value & mask) << shift
        if shift + bits > 64:
            words[word_index + 1] |= (value & mask) >> (64 - shift)
    # NBT LongArray elements are signed 64-bit integers.
    signed_words = [value if value < (1 << 63) else value - (1 << 64) for value in words]
    return tag.LongArray(signed_words)


def packed_block_entity(x: int, y: int, z: int, block_id: str) -> tag.Compound:
    return tag.Compound(
        {
            "Id": tag.String(block_id),
            "Pos": tag.IntArray([x, y, z]),
            "x": tag.Int(x),
            "y": tag.Int(y),
            "z": tag.Int(z),
            "Components": tag.Compound(),
        }
    )


def make_region(
    size: tuple[int, int, int],
    position: tuple[int, int, int],
    entries: list[tuple[int, int, int, int]],
    palette_states: list[tag.Compound],
    block_entities: list[tag.Compound] | None = None,
) -> tuple[tag.Compound, dict[str, object]]:
    sx, sy, sz = size
    volume = sx * sy * sz
    bits = max(2, math.ceil(math.log2(max(2, len(palette_states)))))
    values = [0] * volume
    occupied: set[tuple[int, int, int]] = set()
    for x, y, z, palette_id in entries:
        if not (0 <= x < sx and 0 <= y < sy and 0 <= z < sz):
            raise ValueError(f"block coordinate {(x, y, z)} outside region {size}")
        index = y * sx * sz + z * sx + x
        values[index] = palette_id
        occupied.add((x, y, z))

    region = tag.Compound(
        {
            "BlockStatePalette": tag.List[tag.Compound](palette_states),
            "BlockStates": pack_states(values, bits),
            "TileEntities": tag.List[tag.Compound](block_entities or []),
            "Position": tag.IntArray(list(position)),
            "Size": tag.IntArray([sx, sy, sz]),
        }
    )
    info = {
        "size": list(size),
        "position": list(position),
        "non_air_blocks": len(occupied),
        "palette_entries": len(palette_states),
        "section_count": math.ceil(sx / 16) * math.ceil(sy / 16) * math.ceil(sz / 16),
        "block_entities": len(block_entities or []),
    }
    return region, info


def metadata(name: str, regions: list[dict[str, object]], block_count: int) -> tag.Compound:
    min_pos = [min(int(r["position"][i]) for r in regions) for i in range(3)]
    max_pos = [
        max(int(r["position"][i]) + int(r["size"][i]) for r in regions)
        for i in range(3)
    ]
    extent = [max_pos[i] - min_pos[i] for i in range(3)]
    volume = sum(math.prod(r["size"]) for r in regions)
    timestamp = int(time.time() * 1000)
    return tag.Compound(
        {
            "Name": tag.String(name),
            "Author": tag.String("Litematica benchmark fixtures"),
            "Description": tag.String("Deterministic synthetic benchmark schematic"),
            "RegionCount": tag.Int(len(regions)),
            "TotalVolume": tag.Int(volume),
            "TotalBlocks": tag.Int(block_count),
            "TimeCreated": tag.Long(timestamp),
            "TimeModified": tag.Long(timestamp),
            "EnclosingSize": tag.IntArray(extent),
            "FileType": tag.String("LITEMATICA"),
            "MinecraftDataVersion": tag.Int(MINECRAFT_DATA_VERSION),
            "SchematicVersion": tag.Int(SCHEMATIC_VERSION),
            "IsModified": tag.Byte(0),
            "BlockEntityCount": tag.Int(sum(int(r["block_entities"]) for r in regions)),
        }
    )


def save(path: Path, name: str, regions: dict[str, tuple[tag.Compound, dict[str, object]]], block_count: int) -> None:
    region_tags = tag.Compound({key: value[0] for key, value in regions.items()})
    region_info = [value[1] for value in regions.values()]
    root = tag.Compound(
        {
            "MinecraftDataVersion": tag.Int(MINECRAFT_DATA_VERSION),
            "Version": tag.Int(SCHEMATIC_VERSION),
            "SubVersion": tag.Int(SCHEMATIC_SUB_VERSION),
            "Metadata": metadata(name, region_info, block_count),
            "Regions": region_tags,
        }
    )
    nbtlib.File(root, root_name="", gzipped=True).save(path)
    report = {
        "file": path.name,
        "block_count": block_count,
        "extents": metadata(name, region_info, block_count)["EnclosingSize"].unpack(),
        "regions": {
            key: value[1] for key, value in regions.items()
        },
        "section_count": sum(int(item["section_count"]) for item in region_info),
        "palette_entry_count": sum(int(item["palette_entries"]) for item in region_info),
        "compressed_bytes": path.stat().st_size,
    }
    path.with_suffix(path.suffix + ".json").write_text(
        json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    print(json.dumps(report, sort_keys=True))


def flat_10k() -> tuple[dict[str, tuple[tag.Compound, dict[str, object]]], int]:
    # 100 x 100 x 1: a single broad, flat plane.
    entries = [(x, 0, z, 1) for z in range(100) for x in range(100)]
    palette = [state("minecraft:air"), state("minecraft:stone")]
    region, info = make_region((100, 1, 100), (0, 0, 0), entries, palette)
    return {"flat": (region, info)}, len(entries)


def mixed_100k() -> tuple[dict[str, tuple[tag.Compound, dict[str, object]]], int]:
    # A 100 x 100 x 10 build with regular transparent glass and chest blocks.
    sx, sy, sz = 100, 10, 100
    palette = [
        state("minecraft:air"),
        state("minecraft:stone"),
        state("minecraft:oak_planks"),
        state("minecraft:glass"),
        state("minecraft:chest", {"facing": "north", "type": "single", "waterlogged": "false"}),
        state("minecraft:oak_stairs", {"facing": "north", "half": "bottom", "shape": "straight", "waterlogged": "false"}),
    ]
    entries: list[tuple[int, int, int, int]] = []
    block_entities: list[tag.Compound] = []
    for y in range(sy):
        for z in range(sz):
            for x in range(sx):
                if y == 0:
                    palette_id = 1
                elif (x + z) % 7 == 0 and y < 5:
                    palette_id = 3
                elif (x * 3 + z + y) % 19 == 0:
                    palette_id = 4
                    block_entities.append(packed_block_entity(x, y, z, "minecraft:chest"))
                elif y == 1 and (x + z) % 11 == 0:
                    palette_id = 5
                elif (x + z + y) % 3:
                    palette_id = 2
                else:
                    continue
                entries.append((x, y, z, palette_id))
    region, info = make_region((sx, sy, sz), (0, 0, 0), entries, palette, block_entities)
    return {"mixed": (region, info)}, len(entries)


def dense_500k() -> tuple[dict[str, tuple[tag.Compound, dict[str, object]]], int]:
    sx, sy, sz = 100, 50, 100
    palette = [
        state("minecraft:air"),
        state("minecraft:stone"),
        state("minecraft:oak_planks"),
        state("minecraft:glass"),
    ]
    entries: list[tuple[int, int, int, int]] = []
    for y in range(sy):
        for z in range(sz):
            for x in range(sx):
                selector = (x * 13 + y * 7 + z * 3) % 17
                palette_id = 1 if selector < 10 else 2 if selector < 15 else 3
                entries.append((x, y, z, palette_id))
    region, info = make_region((sx, sy, sz), (0, 0, 0), entries, palette)
    return {"dense": (region, info)}, len(entries)


def sparse_1m() -> tuple[dict[str, tuple[tag.Compound, dict[str, object]]], int]:
    # Many small regions scattered over a 256 x 96 x 256 envelope. Each region
    # occupies one 8 x 8 x 8 corner to keep generator memory bounded.
    palette = [state("minecraft:air"), state("minecraft:stone"), state("minecraft:glass")]
    regions: dict[str, tuple[tag.Compound, dict[str, object]]] = {}
    total = 0
    region_index = 0
    for grid_y in range(3):
        for grid_z in range(16):
            for grid_x in range(16):
                sx = sy = sz = 8
                entries = []
                for y in range(8):
                    for z in range(8):
                        for x in range(8):
                            # Occupancy around 1/6, exact across every region.
                            if (x * 7 + y * 5 + z * 11 + grid_x * 3 + grid_z * 13 + grid_y) % 6:
                                pid = 2 if (x + z) % 5 == 0 else 1
                                entries.append((x, y, z, pid))
                position = (grid_x * 16, grid_y * 32, grid_z * 16)
                region, info = make_region((sx, sy, sz), position, entries, palette)
                regions[f"r{region_index:03d}"] = (region, info)
                total += len(entries)
                region_index += 1
    return regions, total


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("path", type=Path, help="output directory")
    args = parser.parse_args()
    args.path.mkdir(parents=True, exist_ok=True)
    regions, blocks = flat_10k()
    save(args.path / "flat-10k.litematic", "flat-10k", regions, blocks)
    regions, blocks = mixed_100k()
    save(args.path / "mixed-100k.litematic", "mixed-100k", regions, blocks)
    regions, blocks = dense_500k()
    save(args.path / "dense-500k.litematic", "dense-500k", regions, blocks)
    regions, blocks = sparse_1m()
    save(args.path / "sparse-1m.litematic", "sparse-1m", regions, blocks)


if __name__ == "__main__":
    main()
