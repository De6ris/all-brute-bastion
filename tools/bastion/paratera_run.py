import argparse
import fcntl
import json
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo


WORK = Path(__file__).resolve().parent
LOGS = WORK / "logs"
LIMIT = 1 << 46
ZONE = ZoneInfo("Asia/Shanghai")
SHARD_SIZE = 40_000_000_000
SIGBUS_RETRIES = 3


def now():
    return datetime.now(ZONE).isoformat(timespec="seconds")


def load_plan(first, hours, path):
    if path.exists():
        return json.loads(path.read_text())
    best = json.loads((WORK / "tuning.json").read_text())["best"]
    count = min(LIMIT - first, max(1, int(best["rate"] * hours * 3600 / 1_000_000)) * 1_000_000)
    if count <= 0:
        raise ValueError("No stable states after this start index")
    plan = {
        "first": first,
        "end": first + count,
        "count": count,
        "target_hours": hours,
        "measured_layouts_per_second": best["rate"],
        "cutoff": best["cutoff"],
        "batch": best["batch"],
        "block": best["block"],
        "cpu_verifiers": 1,
        "chunk_x": 16,
        "chunk_z": 12,
        "mode": "priority",
        "planned_at": now(),
    }
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(plan, indent=2) + "\n")
    temp.replace(path)
    return plan


def checkpoint(log, plan):
    next_index = plan["first"]
    if log.exists():
        with log.open() as src:
            for line in src:
                if not line.endswith("\n"):
                    continue
                row = line.rstrip("\n").split("\t")
                if len(row) == 4 and row[0] == "BATCH":
                    i = int(row[1])
                    if not next_index <= i <= plan["end"]:
                        raise RuntimeError(f"Unexpected checkpoint {i}")
                    next_index = i
    return next_index


def write_log(sink, line):
    sink.write(line + "\n")
    print(line, flush=True)


def run_shard(binary, plan, start, end, sink):
    args = [
        str(binary), "bastion-1.16.5.tsv", str(start), str(end - start),
        str(plan["chunk_x"]), str(plan["chunk_z"]), plan["mode"], str(plan["cutoff"]), "gpu",
        str(plan["cpu_verifiers"]), str(plan["batch"]), str(plan["block"]),
    ]
    write_log(sink, f"START\t{now()}\t{start}\t{end}\t{json.dumps(args)}")
    next_index = start
    with subprocess.Popen(args, cwd=WORK, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, bufsize=1) as process:
        for line in process.stdout:
            write_log(sink, line.rstrip("\n"))
            if line.startswith("BATCH\t"):
                index = int(line.split("\t", 2)[1])
                if not next_index < index <= end:
                    raise RuntimeError(f"Invalid scanner checkpoint {index}")
                next_index = index
        status = process.wait()
    write_log(sink, f"SHARD_EXIT\t{now()}\t{status}\t{next_index}")
    return status, next_index


def run(first, hours):
    LOGS.mkdir(exist_ok=True)
    log = LOGS / f"search-{first}.tsv"
    plan_path = LOGS / f"plan-{first}.json"
    with (LOGS / f"run-{first}.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        plan = load_plan(first, hours, plan_path)
        start = checkpoint(log, plan)
        end = plan["end"]
        print(f"Plan {plan_path}\nLog  {log}\nInterval [{start}, {end})", flush=True)
        if start == end:
            print("Plan completed", flush=True)
            return 0
        # Keep the mapped executable off the shared NFS mount during the scan.
        with tempfile.TemporaryDirectory(prefix="bastion-scan-") as runtime, log.open("a", buffering=1) as sink:
            binary = Path(runtime) / "bastion_cuda"
            shutil.copy2(WORK / "bastion_cuda", binary)
            retries = 0
            while start < end:
                shard_end = min(start + SHARD_SIZE, end)
                status, start = run_shard(binary, plan, start, shard_end, sink)
                if status == 0 and start == shard_end:
                    continue
                if status == -signal.SIGBUS and retries < SIGBUS_RETRIES and start < end:
                    retries += 1
                    write_log(sink, f"RETRY\t{now()}\tSIGBUS\t{start}\t{retries}/{SIGBUS_RETRIES}")
                    time.sleep(5)
                    continue
                status = status or 1
                write_log(sink, f"EXIT\t{now()}\t{status}\t{start}")
                return status if status >= 0 else 128 - status
            write_log(sink, f"EXIT\t{now()}\t0\t{end}")
            return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("first", type=int)
    parser.add_argument("hours", type=float)
    options = parser.parse_args()
    if not 0 <= options.first < LIMIT or not options.hours > 0:
        parser.error("expected a stable-state index and a positive duration")
    sys.exit(run(options.first, options.hours))
