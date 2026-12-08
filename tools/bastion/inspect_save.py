import gzip
import json
import pathlib
import struct
import sys
import zlib

from nbt import read


def chunk(root, x, z):
    with (root / "DIM-1" / "region" / f"r.{x >> 5}.{z >> 5}.mca").open("rb") as file:
        file.seek(4 * ((x & 31) + 32 * (z & 31)))
        sector = int.from_bytes(file.read(3), "big")
        assert sector, (x, z)
        file.seek(4096 * sector)
        size, compression = struct.unpack(">IB", file.read(5))
        data = {1: gzip.decompress, 2: zlib.decompress, 3: lambda b: b}[compression](file.read(size - 1))
    return read(data, compressed=False)["Level"]


def inspect(root, x, z):
    level = read((root / "level.dat").read_bytes())["Data"]
    start = chunk(root, x, z)["Structures"]["Starts"]["bastion_remnant"]
    assert start["id"] == "minecraft:bastion_remnant"
    assert (start["ChunkX"], start["ChunkZ"]) == (x, z)
    x0, y0, z0, x1, y1, z1 = start["BB"]
    entities = []
    for cx in range(x0 >> 4, (x1 >> 4) + 1):
        for cz in range(z0 >> 4, (z1 >> 4) + 1):
            for entity in chunk(root, cx, cz)["Entities"]:
                if entity["id"] not in ("minecraft:piglin", "minecraft:piglin_brute", "minecraft:hoglin"):
                    continue
                ex, ey, ez = entity["Pos"]
                if x0 <= ex < x1 + 1 and y0 <= ey < y1 + 1 and z0 <= ez < z1 + 1:
                    entities.append({
                        key: entity.get(key)
                        for key in ("id", "Pos", "Rotation", "PersistenceRequired", "CannotBeHunted", "IsBaby", "Age", "HandItems")
                    })
    return {"seed": level["WorldGenSettings"]["seed"], "start": start, "entities": entities}


if __name__ == "__main__":
    data = inspect(pathlib.Path(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3]))
    print(json.dumps(data, indent=2))
