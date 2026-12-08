import itertools
import json
import statistics
import subprocess
from pathlib import Path


WORK = Path(__file__).resolve().parent
LOGS = WORK / "tune"
START = 60_000_000  # Inside a previously searched priority interval.


def measure(cutoff, batch, block, count, label):
    args = [
        "./bastion_cuda", "bastion-1.16.5.tsv", str(START), str(count),
        "16", "12", "priority", str(cutoff), "gpu", "1", str(batch), str(block),
    ]
    log = LOGS / f"{label}-{cutoff}-{batch}-{block}.tsv"
    with log.open("w") as output:
        subprocess.run(args, cwd=WORK, stdout=output, stderr=subprocess.STDOUT, check=True)
    rows = [row.split("\t") for row in log.read_text().splitlines() if row.startswith("DONE\t")]
    if len(rows) != 1:
        raise RuntimeError(f"Missing completion row in {log}")
    _, _, _, _, first, end, survivors, hits, time, throughput = rows[0]
    if int(first) != START or int(end) != START + count or int(hits):
        raise RuntimeError(f"Unexpected scan result in {log}")
    seconds = float(time.split()[0])
    result = {
        "cutoff": cutoff,
        "batch": batch,
        "block": block,
        "seconds": seconds,
        "rate": count / seconds,
        "survivors": int(survivors),
        "log": str(log.relative_to(WORK)),
    }
    print("TUNE", label, cutoff, batch, block, count, f"{result['rate']:.0f}", survivors, flush=True)
    return result


def main():
    LOGS.mkdir(exist_ok=True)
    warm = measure(24, 2**22, 128, 8_000_000, "warm")
    base_count = max(8_000_000, min(100_000_000, int(warm["rate"] * 3)))
    grid = [
        measure(cutoff, 2**22, block, base_count, "grid")
        for cutoff, block in itertools.product((16, 20, 24), (64, 128, 256))
    ]
    shortlist = sorted(grid, key=lambda row: row["rate"], reverse=True)[:2]
    batches = [
        measure(pick["cutoff"], batch, pick["block"], base_count, "batch")
        for pick, batch in itertools.product(shortlist, (2**20, 2**23))
    ]
    finalists = sorted(shortlist + batches, key=lambda row: row["rate"], reverse=True)[:3]
    long_count = max(12_000_000, min(250_000_000, int(warm["rate"] * 8)))
    results = {(p["cutoff"], p["batch"], p["block"]): [] for p in finalists}
    for round in range(2):
        for cutoff, batch, block in results:
            results[cutoff, batch, block].append(measure(cutoff, batch, block, long_count, f"final{round}"))
    contenders = [
        {"cutoff": c, "batch": b, "block": t, "rate": statistics.median(r["rate"] for r in rounds),
         "measurements": rounds}
        for (c, b, t), rounds in results.items()
    ]
    best = max(contenders, key=lambda r: r["rate"])
    temp = WORK / "tuning.json.tmp"
    temp.write_text(json.dumps({"best": best, "contenders": contenders, "grid": grid, "batches": batches}, indent=2) + "\n")
    temp.replace(WORK / "tuning.json")
    print("BEST", best["cutoff"], best["batch"], best["block"], f"{best['rate']:.0f}", flush=True)


if __name__ == "__main__":
    main()
