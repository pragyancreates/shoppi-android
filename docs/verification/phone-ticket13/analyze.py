"""Summarize the two matched Samsung builds from their recorded device logs."""
import re
from pathlib import Path
from statistics import median, quantiles

root = Path(__file__).parent
for cell, raw in zip(
    ("before3-J2", "before3-J3", "after3-J2", "after3-J3"),
    ("97ec4384", "e4be9fd0", "e4450238", "a358f31e"),
):
    result = (root / f"{raw}.log").read_text()
    assert result.count("OK (1 test)") == 1 and "INSTRUMENTATION_CODE: -1" in result
    text = (root / f"{cell}.log").read_text()
    taps = re.findall(r"measuredTap=\S+ x=(\d+) start=(\d+)", text)
    windows = re.findall(r"window600 x=(\d+) start=(\d+) droppedTotal=(\d+) frames=(\d+) overBudget=\d+ ns=([\d,]+)", text)
    ms = list(map(int, re.findall(r"tapToObservedContentMs=(\d+)", text)))
    assert len(taps) == len(ms) == 5
    frames = []
    losses = []
    for x, start in taps:
        matches = [i for i, row in enumerate(windows)
                   if row[0] == x and 0 <= int(row[1]) - int(start) < 100_000_000]
        assert len(matches) == 1, (cell, start)
        i = matches[0]
        _, _, dropped, count, ns = windows[i]
        losses.append(int(dropped) - int(windows[i-1][2]))
        sample = list(map(int, ns.split(",")))
        assert len(sample) == int(count) and min(sample) > 0
        frames.extend(sample)
    p = quantiles(frames, n=100, method="inclusive")
    print(cell, "frames", len(frames), "above16.67", sum(f > 16_666_667 for f in frames),
          "p50/90/95/99", [round(p[k-1]/1e6, 2) for k in (50, 90, 95, 99)],
          "drop deltas", losses, "latency", median(ms), min(ms), max(ms),
          "CPU", re.findall(r"frame_duration_cpu_millis_p\d+=(\S+)", result))
