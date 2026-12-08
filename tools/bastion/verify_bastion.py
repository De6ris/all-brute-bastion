import collections
import pathlib
import sys

from inspect_save import inspect


def save_rows(data):
    yield ("bounds", *data["start"]["BB"])
    for piece in data["start"]["Children"]:
        model = piece["pool_element"]
        assert model["projection"] == "rigid"
        assert model["element_type"] == "minecraft:single_pool_element"
        yield (
            "piece", model["location"], piece["PosX"], piece["PosY"], piece["PosZ"], piece["rotation"],
            piece["ground_level_delta"], *piece["BB"]
        )
        for junction in piece["junctions"]:
            assert junction["dest_proj"] == "rigid"
            yield ("junction", junction["source_x"], junction["source_ground_y"], junction["source_z"], junction["delta_y"])

    for mob in data["entities"]:
        if mob["PersistenceRequired"]:
            yield (
                "mob", mob["id"], *mob["Pos"], *mob["Rotation"], mob["PersistenceRequired"],
                mob["CannotBeHunted"] or 0, mob["HandItems"][0].get("id", "minecraft:air")
            )


def compare(expected, actual):
    expected_layout = [row for row in expected if row[0] != "mob"]
    actual_layout = [row for row in actual if row[0] != "mob"]
    for index, (expected_row, actual_row) in enumerate(zip(expected_layout, actual_layout)):
        assert expected_row == actual_row, (index, expected_row, actual_row)
    assert len(expected_layout) == len(actual_layout), (len(expected_layout), len(actual_layout))
    expected_mobs = collections.Counter(row for row in expected if row[0] == "mob")
    actual_mobs = collections.Counter(row for row in actual if row[0] == "mob")
    assert expected_mobs == actual_mobs, (expected_mobs - actual_mobs, actual_mobs - expected_mobs)
    counts = collections.Counter(row[1] for row in actual if row[0] == "mob")
    print(f"{sum(row[0] == 'piece' for row in actual)} pieces, "
          f"{sum(row[0] == 'junction' for row in actual)} junctions, {dict(counts)}")


if __name__ == "__main__":
    root = pathlib.Path(sys.argv[1])
    data = inspect(root, 16, 12)
    assert data["seed"] == 999
    expected = list(save_rows(data))
    actual = []
    for line in pathlib.Path(sys.argv[2]).read_text(encoding="utf-8").splitlines():
        row = line.split("\t")
        if row[0] == "mob":
            row[2:7] = map(float, row[2:7])
            row[7:9] = map(int, row[7:9])
        elif row[0] == "piece":
            row[2:5] = map(int, row[2:5])
            row[6:] = map(int, row[6:])
        else:
            row[1:] = map(int, row[1:])
        actual.append(tuple(row))
    compare(expected, actual)
