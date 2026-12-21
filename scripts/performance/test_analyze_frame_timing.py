import json
from statistics import quantiles
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from analyze_frame_timing import analyze_heap_cycles, analyze_heap_runs, load_metric, percentile, summarize


class NavigationEvidenceTest(unittest.TestCase):
    def test_isolation_cells_match_report(self):
        root = Path(__file__).resolve().parents[2] / "docs/verification"
        for fixture, counts, percentiles in (
            ("items", [21, 23, 24, 25, 20], [9.112, 34.082, 48.580, 205.761]),
            ("movements", [12, 21, 22, 21, 22], [8.289, 42.352, 95.101, 226.485]),
        ):
            with self.subTest(fixture=fixture):
                runs = load_metric(root / f"J2-{fixture}-415c66e.json",
                                   "warmInvoiceToDashboardFrames", diagnostic=True)["frameDurationCpuMs"]
                self.assertEqual(list(map(len, runs)), counts)
                # AndroidX interpolates; the separate CLI uses nearest rank.
                stats = quantiles([ms for run in runs for ms in run], n=100, method="inclusive")
                for p, expected in zip((50, 90, 95, 99), percentiles):
                    self.assertAlmostEqual(stats[p - 1], expected, delta=0.00051)


def android_x_result(iterations=5):
    cpu = [[float(i + 1), float(i + 2), float(i + 3)] for i in range(iterations)]
    overrun = [[-1.0, 0.0, float(i - 1)] for i in range(iterations)]
    return {
        "benchmarks": [{
            "name": "warmDashboardToInvoiceFrames",
            "metrics": {"frameDurationCpuMs": {"minimum": 1}},
            "sampledMetrics": {
                "frameDurationCpuMs": {"runs": cpu},
                "frameOverrunMs": {"runs": overrun},
            },
        }],
    }


class FrameTimingAnalyzerTest(unittest.TestCase):
    def write_json(self, payload):
        temp = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", suffix=".json", delete=False)
        json.dump(payload, temp)
        temp.close()
        self.addCleanup(Path(temp.name).unlink, missing_ok=True)
        return temp.name

    def test_realistic_nested_five_iteration_shape(self):
        path = self.write_json(android_x_result())
        metric = load_metric(path, "warmDashboardToInvoiceFrames")
        self.assertEqual(len(metric["frameDurationCpuMs"]), 5)
        self.assertEqual([len(run) for run in metric["frameDurationCpuMs"]], [3] * 5)
        self.assertEqual(summarize([x for run in metric["frameDurationCpuMs"] for x in run]),
                         {"p50": 4.0, "p90": 6.0, "p95": 7.0, "p99": 7.0})
        self.assertEqual(percentile([-1, 0, 3], 50), 0)

    def test_non_five_requires_diagnostic(self):
        path = self.write_json(android_x_result(iterations=2))
        with self.assertRaisesRegex(ValueError, "exactly five"):
            load_metric(path, "warmDashboardToInvoiceFrames")
        self.assertEqual(len(load_metric(path, "warmDashboardToInvoiceFrames", diagnostic=True)
                              ["frameOverrunMs"]), 2)

    def test_cpu_only_api29_shape_is_diagnostic_only(self):
        payload = android_x_result()
        del payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]
        path = self.write_json(payload)
        with self.assertRaisesRegex(ValueError, "frameOverrunMs"):
            load_metric(path, "warmDashboardToInvoiceFrames")
        metrics = load_metric(path, "warmDashboardToInvoiceFrames", diagnostic=True)
        self.assertEqual(len(metrics["frameDurationCpuMs"]), 5)
        self.assertNotIn("frameOverrunMs", metrics)

        result = subprocess.run(
            [sys.executable, str(Path(__file__).with_name("analyze_frame_timing.py")),
             path, "--benchmark", "warmDashboardToInvoiceFrames", "--direction", "test",
             "--condition", "api29", "--diagnostic"],
            check=True, capture_output=True, text=True,
        )
        output = json.loads(result.stdout)
        self.assertEqual(output["run_type"], "diagnostic")
        self.assertEqual(output["metric_scope"], "cpu_only_diagnostic_no_frame_overrun")
        self.assertNotIn("pooled_within_cell_frame_overrun_ms", output)
        self.assertNotIn("frame_overrun_ms", output["iterations"][0])
        self.assertIn("missed deadlines cannot be inferred", output["interpretation"])

    def test_rejects_missing_empty_or_flat_runs(self):
        for runs in (None, [], [1.0, 2.0], [[]]):
            payload = android_x_result()
            if runs is None:
                del payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]
            else:
                payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]["runs"] = runs
            with self.subTest(runs=runs), self.assertRaises(ValueError):
                load_metric(self.write_json(payload), "warmDashboardToInvoiceFrames")

    def test_rejects_non_finite_and_alignment_errors(self):
        payload = android_x_result()
        payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]["runs"][1][1] = float("nan")
        with self.assertRaisesRegex(ValueError, "finite"):
            load_metric(self.write_json(payload), "warmDashboardToInvoiceFrames")
        payload = android_x_result()
        payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]["runs"][1].pop()
        with self.assertRaisesRegex(ValueError, "sample counts differ"):
            load_metric(self.write_json(payload), "warmDashboardToInvoiceFrames")
        payload = android_x_result()
        payload["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]["runs"].pop()
        with self.assertRaisesRegex(ValueError, "iteration counts differ"):
            load_metric(self.write_json(payload), "warmDashboardToInvoiceFrames")

    def test_rejects_missing_or_ambiguous_benchmark(self):
        payload = android_x_result()
        payload["benchmarks"][0]["name"] = "other"
        with self.assertRaisesRegex(ValueError, "found 0"):
            load_metric(self.write_json(payload), "direction")
        payload["benchmarks"][0]["name"] = "warmDashboardToInvoiceFrames"
        payload["benchmarks"].append(android_x_result()["benchmarks"][0])
        with self.assertRaisesRegex(ValueError, "found 2"):
            load_metric(self.write_json(payload), "warmDashboardToInvoiceFrames")

    def test_heap_cycle_analysis_requires_ten_samples_and_reports_cycle_delta(self):
        lines = [
            f"checkpoint=J4-heap cycle={i} settleMs=5000 pssKiB={1000 + i * 10} javaHeapKiB={400 + i}"
            for i in range(1, 11)
        ]
        result = analyze_heap_cycles("\n".join(lines))
        self.assertEqual(analyze_heap_runs("\n".join(lines * 5), 5), [result] * 5)
        with self.assertRaises(ValueError):
            analyze_heap_runs("\n".join(lines * 4), 5)
        with self.assertRaises(ValueError):
            analyze_heap_runs("\n".join(lines * 5).replace("5000", "1000"), 5)
        self.assertEqual(result["cycle_count"], 10)
        self.assertEqual(result["settle_ms"], 5000)
        self.assertEqual(result["pss_delta_cycle_1_to_10_kib"], 90)
        self.assertEqual(result["java_heap_delta_cycle_1_to_10_kib"], 9)
        with self.assertRaisesRegex(ValueError, "exactly cycles 1 through 10"):
            analyze_heap_cycles("\n".join(lines[:-1]))


if __name__ == "__main__":
    unittest.main()
