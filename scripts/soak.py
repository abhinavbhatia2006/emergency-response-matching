"""Sustain synthetic multi-replica traffic on a disposable loopback deployment."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import time

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--disposable", action="store_true", required=True)
parser.add_argument("--port", type=int, required=True)
parser.add_argument("--peer", type=int, required=True)
parser.add_argument("--seconds", type=int, default=300)
parser.add_argument("--count", type=int, default=1000)
parser.add_argument("--clients", type=int, default=24)
args = parser.parse_args()
if not 1 <= args.seconds <= 86400 or args.port == args.peer:
    parser.error("Select distinct ports and a duration between one second and one day")

start = time.monotonic()
waves = []
while True:
    wave_start = time.monotonic()
    output = subprocess.check_output([
        sys.executable, str(Path(__file__).with_name("load.py")), "--disposable",
        "--port", str(args.port), "--peer", str(args.peer),
        "--count", str(args.count), "--clients", str(args.clients)
    ], timeout=300)
    row = json.loads(output)
    waves.append(row)
    print(json.dumps(dict(row, wave=len(waves))), flush=True)
    if time.monotonic()-start >= args.seconds:
        break
    # Each wave signs in once. Respect the service's per-account limit.
    time.sleep(max(0, 7-(time.monotonic()-wave_start)))
print(json.dumps({
    "waves": len(waves), "elapsed_seconds": round(time.monotonic()-start, 1),
    "requests": sum(row["submitted"] for row in waves),
    "reserved": sum(row["reserved"] for row in waves),
    "waiting": sum(row["waiting"] for row in waves),
    "worst_wave_p95_ms": max(row["p95_submit_ms"] for row in waves)
}))
