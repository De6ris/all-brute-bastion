import argparse
import pathlib
import re
import zipfile

from nbt import read


def rows(source, jar):
    yield "# Java Edition 1.16.5 Bastion*Pools/BastionPieces and structures/bastion NBT"
    yield "# Pools: id, fallback, then pairs of template id and weight"
    yield "# Templates: id and size, followed by their jigsaws and mobs"
    yield "# Jigsaws: block position, front, top, pool, name, target, rollable"
    yield "# Mobs: id, block position, precise position, yaw, pitch, persistent, cannot be hunted, main hand"
    pools_pattern = re.compile(
        r'new StructureTemplatePool\(\s*new ResourceLocation\("([^"]+)"\),\s*'
        r'new ResourceLocation\("([^"]+)"\),\s*ImmutableList\.of\((.*?)\),\s*'
        r'StructureTemplatePool\.Projection\.RIGID', re.S
    )
    member_pattern = re.compile(
        r'Pair\.of\(StructurePoolElement\.single\("([^"]+)"(?:, ProcessorLists\.\w+)?\), (\d+)\)'
    )
    used_templates = set()
    pool_names = {"minecraft:empty"}
    yield ("pool", "minecraft:empty", "minecraft:empty")
    source_files = sorted(source.glob("Bastion*.java"))
    if not source_files:
        raise ValueError(f"No Bastion pool sources found in {source}")
    for path in source_files:
        text = path.read_text(encoding="utf-8")
        pools = pools_pattern.findall(text)
        if len(pools) != text.count("new StructureTemplatePool("):
            raise ValueError(f"Unsupported pool definition in {path}")
        for pool, fallback, choices in pools:
            members = member_pattern.findall(choices)
            if len(members) != choices.count("Pair.of("):
                raise ValueError(f"Unsupported pool member in {pool}")
            fields = []
            for template, weight in members:
                used_templates.add(template)
                fields.extend((f"minecraft:{template}", weight))
            pool_id = f"minecraft:{pool}"
            if pool_id in pool_names:
                raise ValueError(f"Duplicate pool {pool_id}")
            pool_names.add(pool_id)
            yield ("pool", pool_id, f"minecraft:{fallback}", *fields)

    if "minecraft:bastion/starts" not in pool_names:
        raise ValueError(f"Missing bastion start pool in {source}")

    with zipfile.ZipFile(jar) as archive:
        for template in sorted(used_templates):
            data = read(archive.read(f"data/minecraft/structures/{template}.nbt"))
            assert "palettes" not in data and all(n > 0 for n in data["size"]), template
            assert data["blocks"] or data["entities"], template
            yield ("template", f"minecraft:{template}", *data["size"])
            jigsaws = []
            for block in data["blocks"]:
                state = data["palette"][block["state"]]
                if state["Name"] != "minecraft:jigsaw":
                    continue
                tag = block["nbt"]
                front, top = state["Properties"]["orientation"].upper().split("_")
                joint = tag.get("joint")
                rollable = joint == "rollable" if joint in ("rollable", "aligned") else front in ("UP", "DOWN")
                jigsaws.append((*block["pos"], front, top, tag["pool"], tag["name"], tag["target"], int(rollable)))
            # StructureTemplate sorts block entities by Y, X, Z after loading the palette.
            for jigsaw in sorted(jigsaws, key=lambda j: (j[1], j[0], j[2])):
                yield ("jigsaw", *jigsaw)
            for entity in data["entities"]:
                tag = entity["nbt"]
                assert not tag.get("Passengers"), template
                assert all(0 <= p < size for p, size in zip(entity["blockPos"], data["size"])), template
                main_hand = tag["HandItems"][0].get("id", "minecraft:air")
                if tag["id"] == "minecraft:piglin_brute":
                    main_hand = "minecraft:golden_axe"  # PiglinBrute.finalizeSpawn
                yield (
                    "mob", tag["id"], *entity["blockPos"], *entity["pos"], *tag["Rotation"],
                    tag.get("PersistenceRequired", 0), tag.get("CannotBeHunted", 0), main_hand
                )


def main():
    parser = argparse.ArgumentParser(description="Export Minecraft Java Edition 1.16.5 bastion pools and templates.")
    parser.add_argument("source", type=pathlib.Path, help="Directory containing the Bastion* Java pool definitions")
    parser.add_argument("jar", type=pathlib.Path, help="Minecraft 1.16.5 JAR containing the structure NBT")
    parser.add_argument("output", type=pathlib.Path, help="Output TSV path")
    args = parser.parse_args()
    lines = [row if isinstance(row, str) else "\t".join(map(str, row)) for row in rows(args.source, args.jar)]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
