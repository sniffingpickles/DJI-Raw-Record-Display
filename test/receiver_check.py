"""Recompute rates from a saved Loop Live receiver run. Never opens a camera or media."""

import json
import statistics
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
samples = sorted(root.glob("run-*.json"))
if len(sys.argv) < 2 and not samples:
    raise SystemExit("Pass a completed receiver JSON file or run receiver.py first.")
path = Path(sys.argv[1]) if len(sys.argv) > 1 else samples[-1]
r = json.loads(path.read_text())
assert (r["width"], r["height"]) == (1920, 1080)
assert r["frames"] > 0 and r["frames"] == r["decoded"] and r["decoder_exit"] == 0
assert r["invalid_pts"] == 0 and abs(r["codec_fps"] - 60000 / 1001) < 0.01
assert abs((r["frames"] - 1) / r["duration"] - r["wall_fps"]) < 0.005
rows = r["intervals"]
assert all(
    a["frames"] < b["frames"] and a["t"] < b["t"] for a, b in zip(rows, rows[1:])
)
print(path.name)
print(
    f"{r['width']} x {r['height']}   {r['decoded']:,} frames decoded over {r['duration']:.3f} s"
)
print(
    f"PTS {r['codec_fps']:.3f} fps   wall {r['wall_fps']:.3f} fps   {r['bytes'] * 8e-6 / r['duration']:.2f} Mbps"
)
print(
    f"Adjacent repeats {r['adjacent_equal']}   gaps >250ms {r['gaps_over_250ms']}   max {r['max_gap_ms']:.1f} ms   p99 {r['p99_ms']:.1f} ms"
)
if len(rows) > 1:
    print(f"Median 5s interval {statistics.median(q['fps'] for q in rows[1:]):.3f} fps")
    for a, b in zip(rows, rows[1:]):
        if b["fps"] < 58.0 or b["fps"] > 62.0:
            print(f"Check {a['t']:.1f}-{b['t']:.1f}s: {b['fps']} fps")
