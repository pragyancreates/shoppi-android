#!/usr/bin/env python3
"""Stage the exact base and checkout engine sources in disjoint JVM packages."""

from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[3]
OUTPUT = Path(__file__).resolve().parent / "generated"
BASE = "afd040edf5916f3f2bd9e0c8c096fff7e013cbf4"
FILES = (
    "core/model/src/main/kotlin/com/shoppi/model/analytics/AnomalyEngine.kt",
    "core/model/src/main/kotlin/com/shoppi/model/analytics/ReorderEngine.kt",
    "core/model/src/main/kotlin/com/shoppi/model/analytics/FullDaysBetween.kt",
    "core/model/src/main/kotlin/com/shoppi/model/stock/AnalyticsMovementKind.kt",
    "core/model/src/main/kotlin/com/shoppi/model/stock/QuantityFormat.kt",
    "core/model/src/main/kotlin/com/shoppi/model/Quantity.kt",
)


def stage(label: str, source: str, revision: str | None) -> None:
    destination = OUTPUT / label
    for relative in FILES:
        if revision is None:
            text = (ROOT / relative).read_text(encoding="utf-8")
        else:
            text = subprocess.run(
                ["git", "show", f"{revision}:{relative}"],
                cwd=ROOT,
                check=True,
                capture_output=True,
                text=True,
                encoding="utf-8",
            ).stdout
        text = text.replace("com.shoppi.model", f"anomalycomparison.{label}.com.shoppi.model")
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8", newline="\n")


stage("old", BASE, BASE)
stage("new", "checkout", None)
