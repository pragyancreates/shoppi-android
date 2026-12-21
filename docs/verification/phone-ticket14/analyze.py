"""Hosted comparison of the synthetic Samsung Dashboard runs."""
import re
import statistics as stats
from pathlib import Path

from analyze_frame_timing import analyze_heap_cycles


root = Path(__file__).parent
for build in ("control", "candidate"):
    for journey in ("J2", "J4"):
        transcript = (root / f"{build}-{journey}-runner.log").read_text()
        assert transcript.count("OK (1 test)") == 1 and "INSTRUMENTATION_CODE: -1" in transcript
    j2 = (root / f"{build}-J2.log").read_text()
    windows = re.findall(r"window600 x=(\d+) start=(\d+) droppedTotal=(\d+) frames=(\d+) overBudget=\d+ ns=([\d,]+)", j2)
    taps = re.findall(r"measuredTap=\S+ x=(\d+) start=(\d+)", j2)
    latency = [int(v) for v in re.findall(r"tapToObservedContentMs=(\d+)", j2)]
    assert len(taps) == len(latency) == 5
    frames = []
    drops = []
    for x, start in taps:
        i, = [i for i, w in enumerate(windows)
              if w[0] == x and 0 <= int(w[1]) - int(start) < 100_000_000]
        assert i > 0
        drops.append(int(windows[i][2]) - int(windows[i-1][2]))
        sample = list(map(int, windows[i][4].split(",")))
        assert len(sample) == int(windows[i][3]) and min(sample) > 0
        frames.extend(sample)
    p = stats.quantiles(frames, n=100, method="inclusive")
    print(build, "J2 frames", len(frames), "over", sum(f > 16_666_667 for f in frames),
          "p50/90/95/99", [round(p[k-1]/1e6, 2) for k in (50, 90, 95, 99)],
          "drops", drops, "latency", stats.median(latency), min(latency), max(latency))
    j4 = (root / f"{build}-J4.log").read_text()
    groups = j4.split("checkpoint=J4-complete")
    assert len(groups) == 6
    samples = [analyze_heap_cycles(g) for g in groups[:-1]]
    assert all(s["settle_ms"] == 5000 for s in samples)
    for key in ("java_heap", "pss"):
        deltas = [s[f"{key}_delta_cycle_1_to_10_kib"] for s in samples]
        print(build, key, "deltas KiB", deltas, "median", stats.median(deltas))
