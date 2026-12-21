#!/usr/bin/env python3
"""Summarize one raw AndroidX Macrobenchmark FrameTimingMetric JSON run."""

import argparse
import json
import math
from pathlib import Path


def percentile(values, percent):
    """Nearest-rank percentile, returning a sample from the raw distribution."""
    ordered = sorted(values)
    return ordered[max(0, math.ceil(percent / 100 * len(ordered)) - 1)]


METRICS = ("frameDurationCpuMs", "frameOverrunMs")


def load_metric(path, benchmark_name, diagnostic=False):
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    benchmarks = data.get("benchmarks")
    if not isinstance(benchmarks, list):
        raise ValueError("missing AndroidX 'benchmarks' array")
    matches = [b for b in benchmarks if b.get("name") == benchmark_name]
    if len(matches) != 1:
        raise ValueError(f"expected exactly one benchmark named {benchmark_name!r}; found {len(matches)}")
    sampled = matches[0].get("sampledMetrics")
    if not isinstance(sampled, dict):
        raise ValueError("benchmark has no sampledMetrics object")
    result = {}
    for key in METRICS:
        metric = sampled.get(key)
        if key == "frameOverrunMs" and metric is None and diagnostic:
            continue
        runs = metric.get("runs") if isinstance(metric, dict) else None
        if not isinstance(runs, list) or not runs or any(not isinstance(run, list) or not run for run in runs):
            raise ValueError(f"missing, empty, or flat sampledMetrics.{key}.runs")
        for index, run in enumerate(runs, start=1):
            if any(isinstance(x, bool) or not isinstance(x, (int, float)) or not math.isfinite(x) for x in run):
                raise ValueError(f"sampledMetrics.{key}.runs iteration {index} must contain finite numbers")
        result[key] = runs
    if METRICS[1] not in result:
        if not diagnostic:
            raise ValueError("baseline requires sampledMetrics.frameOverrunMs")
    elif len(result[METRICS[0]]) != len(result[METRICS[1]]):
        raise ValueError("CPU-duration and overrun iteration counts differ")
    if METRICS[1] in result:
        for index, (cpu, overrun) in enumerate(zip(result[METRICS[0]], result[METRICS[1]]), start=1):
            if len(cpu) != len(overrun):
                raise ValueError(f"CPU-duration and overrun sample counts differ in iteration {index}")
    if not diagnostic and len(result[METRICS[0]]) != 5:
        raise ValueError("baseline requires exactly five iterations; use --diagnostic for labeled diagnostics")
    return result


def summarize(values):
    return {
        f"p{p}": percentile(values, p)
        for p in (50, 90, 95, 99)
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("json_file", type=Path, help="one raw Macrobenchmark output JSON file")
    parser.add_argument("--benchmark", required=True, help="exact AndroidX benchmark name")
    parser.add_argument("--direction", required=True, help="journey direction, e.g. dashboard-to-invoice")
    parser.add_argument("--condition", required=True, help="fixture/build/compilation condition label")
    parser.add_argument("--diagnostic", action="store_true", help="allow a non-five iteration run, labeled diagnostic")
    args = parser.parse_args()
    try:
        metrics = load_metric(args.json_file, args.benchmark, diagnostic=args.diagnostic)
    except (OSError, json.JSONDecodeError, ValueError) as exc:
        parser.error(str(exc))
    cpu_runs = metrics["frameDurationCpuMs"]
    cpu = [value for run in cpu_runs for value in run]
    overrun_runs = metrics.get("frameOverrunMs")
    overrun = [value for run in overrun_runs for value in run] if overrun_runs else None
    iterations = []
    for index, cpu_run in enumerate(cpu_runs, start=1):
        iteration = {
            "iteration": index,
            "frame_count": len(cpu_run),
            "frame_duration_cpu_ms": {"unit": "ms", **summarize(cpu_run)},
        }
        if overrun_runs is not None:
            iteration["frame_overrun_ms"] = {
                "unit": "ms",
                **summarize(overrun_runs[index - 1]),
                "positive_share": sum(value > 0 for value in overrun_runs[index - 1]) / len(overrun_runs[index - 1]),
            }
        iterations.append(iteration)
    output = {
        "file": str(args.json_file),
        "direction": args.direction,
        "condition": args.condition,
        "run_type": "diagnostic" if args.diagnostic else "baseline",
        "iterations": iterations,
        "frame_count": len(cpu),
        "pooled_within_cell_frame_duration_cpu_ms": {"unit": "ms", **summarize(cpu)},
        "metric_scope": "cpu_only_diagnostic_no_frame_overrun" if overrun is None else "cpu_and_overrun",
        "interpretation": (
            "CPU frame work only; frame-overrun samples are unavailable, so missed deadlines "
            "cannot be inferred. This is not a baseline or FPS/60fps claim."
            if overrun is None else
            "CPU frame work and AndroidX frame-overrun samples; not display-presentation "
            "duration or an FPS/60fps claim. Pooled values combine iterations only within this "
            "single direction/condition cell; never pool files or conditions."
        ),
    }
    if overrun is not None:
        output["pooled_within_cell_frame_overrun_ms"] = {
            "unit": "ms",
            **summarize(overrun),
            "positive_share": sum(value > 0 for value in overrun) / len(overrun),
        }
    print(json.dumps(output, indent=2))


if __name__ == "__main__":
    main()
