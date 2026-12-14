"""Summarize fresh client measurements without pooling independent JVM runs."""

import argparse
import csv
import json
import math
from pathlib import Path
import re
import statistics


def percentile(values, p):
    return values[math.ceil(len(values) * p) - 1]


def frame_summary(rows):
    intervals = sorted(int(row["frame_time_ns"]) / 1e6 for row in rows if int(row["frame_time_ns"]) > 0)
    if not intervals:
        raise ValueError("No measured frame intervals")
    tail = intervals[-max(1, math.ceil(len(intervals) / 100)):]
    return {
        "frames": len(intervals),
        "fps": 1000 / statistics.mean(intervals),
        "fps_1pct_low": 1000 / statistics.mean(tail),
        "frame_ms_p50": percentile(intervals, .50),
        "frame_ms_p95": percentile(intervals, .95),
        "frame_ms_p99": percentile(intervals, .99),
        **{f"frames_above_{ms}_ms": sum(frame > ms for frame in intervals) for ms in (33.3, 50, 100)},
    }


def memory_summary(rows, key):
    values = [int(row[key]) for row in rows if int(row[key]) > 0]
    if not values:
        return {"peak": None, "median": None}
    return {"peak": max(values), "median": statistics.median(values)}


def number_from_log(log, key):
    match = re.search(r"\b" + re.escape(key) + r"=(\d+)", log)
    return int(match[1]) if match else None


def summarize(path):
    run = path.parent.parent
    metadata = json.loads((run / "metadata.json").read_text())
    log = (run / "client.log").read_text(errors="replace")
    if "[LitematicaBench] RUN_COMPLETE " not in log or "[LitematicaBench] RUN_FAILED " in log:
        raise ValueError(f"Benchmark did not complete: {run}")
    with path.open(newline="") as stream:
        frames = list(csv.DictReader(stream))
    steady = [row for row in frames if re.fullmatch(r"(?:pose_[0-9]+|empty)", row["phase"])]
    if len(steady) < 30:
        raise ValueError(f"Fewer than 30 steady-state frames: {run}")
    with (path.parent / "process-memory.csv").open(newline="") as stream:
        memory = list(csv.DictReader(stream))
    return {
        "trial": run.name,
        "scenario": metadata["scenario"],
        "mods": metadata["mods"],
        "phases": {
            phase: frame_summary([row for row in steady if row["phase"] == phase])
            for phase in sorted({row["phase"] for row in steady})
        },
        "steady_state": frame_summary(steady),
        "heap_used_bytes": {"all": memory_summary(frames, "heap_used_bytes"),
                            "steady": memory_summary(steady, "heap_used_bytes")},
        "heap_committed_bytes": memory_summary(frames, "heap_committed_bytes"),
        "process_rss_kib": memory_summary(memory, "rss_kib"),
        "process_pss_kib": memory_summary(memory, "pss_kib"),
        "parse_ns": number_from_log(log, "parse_ns"),
        "placement_ns": number_from_log(log, "placement_ns"),
        "first_visible_ns": number_from_log(log, "first_visible_ns"),
        "settled_ns": number_from_log(log, "settled_ns"),
        "renderers_peak": max(int(row["visible_renderers"]) for row in frames),
        "rebuild_queue_peak": max(int(row["rebuild_queue"]) for row in frames),
        "upload_queue_peak": max(int(row["upload_queue"]) for row in frames),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    trials = [summarize(path) for path in sorted(args.directory.glob("*/measurements/frames.csv"))]
    if not trials:
        raise ValueError("No measured client trials")
    grouped = {}
    for trial in trials:
        by_variant = grouped.setdefault(trial["scenario"], {})
        variant = trial["trial"].split("-")[0]
        by_variant.setdefault(variant, []).append(trial)
    summary = {}
    for scenario, variants in grouped.items():
        summary[scenario] = {}
        for variant, group in variants.items():
            by_metric = {}
            for metric in ("fps", "fps_1pct_low", "frame_ms_p95", "frame_ms_p99"):
                values = [trial["steady_state"][metric] for trial in group]
                by_metric[metric] = {
                    "median": statistics.median(values),
                    "min": min(values),
                    "max": max(values),
                    "cv_pct": 100 * statistics.stdev(values) / statistics.mean(values) if len(values) > 1 else None,
                }
            summary[scenario][variant] = {"runs": len(group), "steady_state": by_metric}
    (args.directory / "summary.json").write_text(
        json.dumps({"trials": trials, "summary": summary}, indent=2) + "\n", encoding="utf-8",
    )
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
