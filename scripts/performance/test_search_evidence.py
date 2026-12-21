"""Replay the saved API 29 diagnostics without accepting them as a baseline."""
import re
import unittest
from pathlib import Path

from statistics import quantiles

from analyze_frame_timing import load_metric


ROOT = Path(__file__).resolve().parents[2] / "docs/verification/search-853404f"


class SearchEvidenceTest(unittest.TestCase):
    def test_cpu_cells(self):
        for cell, method, counts, expected in (
            ("J5", "invoiceSearchFrames", [34, 34, 34, 30, 30], [17.140, 55.078, 103.550, 125.492]),
            ("J5-ime", "invoiceKeyboardFrames", [21, 21, 23, 22, 22], [10.831, 16.523, 22.216, 25.247]),
        ):
            with self.subTest(cell=cell):
                metrics = load_metric(ROOT / f"{cell}.json", method, diagnostic=True)
                runs = metrics["frameDurationCpuMs"]
                self.assertEqual(list(map(len, runs)), counts)
                stats = quantiles([ms for run in runs for ms in run], n=100, method="inclusive")
                for p, value in zip((50, 90, 95, 99), expected):
                    self.assertAlmostEqual(stats[p - 1], value, delta=0.00051)

    def test_typing_windows(self):
        log = (ROOT / "J5.txt").read_text(encoding="ascii")
        windows = log.split("begin=sample-search")
        self.assertEqual(len(windows), 6)
        self.assertEqual(windows[0].count("end=discard-search"), 2)
        for window in windows[1:]:
            self.assertEqual(window.count("end=sample-search"), 1)
            events = window.split("end=sample-search")[0]
            self.assertEqual(events.count("invoice.publishQuery#"), 6)
            for operation in ("load", "loadAll"):
                for phase in ("attempt", "outcome.success"):
                    self.assertEqual(events.count(f"invoice.paging.{operation}.{phase}#"), 10)
            for kind, expected in (
                ("fetched", [1000] * 4 + [999, 999, 99, 99, 10, 1]),
                ("returned", [25] * 8 + [10, 1]),
            ):
                rows = re.findall(rf"rows\.{kind}#\d+\.count=(\d+)", events)
                self.assertEqual(list(map(int, rows)), expected)
