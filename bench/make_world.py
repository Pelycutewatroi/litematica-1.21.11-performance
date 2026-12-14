"""Generate a new local-only benchmark save from a fixed vanilla world seed."""

import argparse
from pathlib import Path

from nbtlib import Byte, Compound, File, Int, List, Long, String


def noise_dimension(dimension_type, preset):
    return Compound({
        "type": String(f"minecraft:{dimension_type}"),
        "generator": Compound({
            "type": String("minecraft:noise"),
            "settings": String(f"minecraft:{preset}"),
            "biome_source": Compound(
                {"type": String("minecraft:the_end")} if dimension_type == "the_end" else
                {"type": String("minecraft:multi_noise"), "preset": String("minecraft:nether")}
            ),
        }),
    })


def make_world(path):
    path.mkdir(parents=True)
    dimensions = Compound({
        "minecraft:overworld": Compound({
            "type": String("minecraft:overworld"),
            "generator": Compound({
                "type": String("minecraft:flat"),
                "settings": Compound({
                    "biome": String("minecraft:the_void"),
                    "lakes": Byte(0),
                    "features": Byte(0),
                    "structure_overrides": List[String]([]),
                    "layers": List[Compound]([
                        Compound({"block": String("minecraft:bedrock"), "height": Int(1)}),
                    ]),
                }),
            }),
        }),
        "minecraft:the_nether": noise_dimension("the_nether", "nether"),
        "minecraft:the_end": noise_dimension("the_end", "end"),
    })
    data = Compound({
        "DataVersion": Int(4671),
        "Version": Compound({
            "Id": Int(4671), "Name": String("1.21.11"), "Series": String("main"), "Snapshot": Byte(0),
        }),
        "LevelName": String("Benchmark"),
        "version": Int(19133),
        "initialized": Byte(1),
        "hardcore": Byte(0),
        "allowCommands": Byte(1),
        "GameType": Int(3),
        "Difficulty": Byte(0),
        "SpawnX": Int(0),
        "SpawnY": Int(72),
        "SpawnZ": Int(0),
        "Time": Long(6000),
        "DayTime": Long(6000),
        "DataPacks": Compound({"Enabled": List[String]([String("vanilla")]), "Disabled": List[String]([])}),
        "WorldGenSettings": Compound({
            "seed": Long(21021117),
            "generate_features": Byte(0),
            "bonus_chest": Byte(0),
            "dimensions": dimensions,
        }),
    })
    File({"Data": data}, gzipped=True).save(path / "level.dat")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    make_world(parser.parse_args().path)
