#!/usr/bin/env python3
"""Validate explicit CB-UX08 instrumentation evidence, not a release qualification.

No adb, network, file mutation or device action is performed; only the supplied
text is parsed. Durations are raw integer microseconds and nearest-rank percentiles.
"""
import argparse
import json
import math
import re
import sys
from pathlib import Path

SIZES = (523, 1000, 2000)
PROJECTION = {
    "projection_warm": 100, "projection_search": 100,
    "projection_grouped": 100, "projection_collapsed": 100,
    "projection_pending": 100, "dependency_gesture_cpu": 100,
    "profile_difference_cpu": 30,
}
COMPOSE = {"synthetic_toggle_compose_commit": 40, "synthetic_scroll_frame": 30}
STORAGE = {"isolated_cold_inventory": 1, "isolated_warm_cache": 100,
           "isolated_rename_preflight": 20, "isolated_rename_commit": 20}
EXPECTED = {(s, m): n for s in SIZES for m, n in (PROJECTION | COMPOSE).items()}
EXPECTED.update({(523, m): n for m, n in STORAGE.items()})
LINE = re.compile(r"^INSTRUMENTATION_STATUS: cbux08=(\{.*\})\s*$")

class EvidenceError(ValueError):
    pass

def require(condition, message):
    if not condition:
        raise EvidenceError(message)

def integer(value):
    return type(value) is int and value >= 0

def percentile(values, percent):
    return sorted(values)[max(0, math.ceil(len(values) * percent / 100) - 1)]

def analyze(raw, run_id):
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", run_id), "invalid run ID")
    require("INSTRUMENTATION_CODE: -1" in raw and re.search(r"OK \(5 tests?\)", raw),
            "instrumentation did not finish all five tests successfully")
    require(not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=", raw),
            "instrumentation error")
    chunks, ends, complete, memories, counters = {}, {}, set(), {}, None
    for line in raw.splitlines():
        match = LINE.fullmatch(line)
        if not match:
            continue
        try:
            row = json.loads(match.group(1))
        except json.JSONDecodeError as error:
            raise EvidenceError("invalid JSON record") from error
        require(isinstance(row, dict) and row.get("schema") == 1 and row.get("run_id") == run_id,
                "wrong schema or mixed run ID")
        kind = row.get("kind")
        if kind in ("samples", "metric_end"):
            key = (row.get("size"), row.get("metric"))
            require(key in EXPECTED, f"unknown metric {key}")
            total = row.get("total")
            require(integer(total) and EXPECTED[key] <= total <= 10000, f"invalid sample count {key}")
            if kind == "metric_end":
                require(key not in ends and isinstance(row.get("meta"), dict), f"duplicate/invalid metric end {key}")
                ends[key] = row
            else:
                chunk, count, values = row.get("chunk"), row.get("chunks"), row.get("values")
                require(integer(chunk) and integer(count) and 0 <= chunk < count <= 157,
                        f"invalid chunk {key}")
                require(isinstance(values, list) and 1 <= len(values) <= 64 and all(integer(v) for v in values),
                        f"invalid samples {key}")
                require(count == math.ceil(total / 64), f"bad chunk count {key}")
                entry = chunks.setdefault(key, {})
                require(chunk not in entry, f"duplicate sample chunk {key}")
                entry[chunk] = (count, total, values)
        elif kind == "complete":
            lane = (row.get("lane"), row.get("size"))
            require(lane not in complete, f"duplicate lane completion {lane}")
            complete.add(lane)
        elif kind == "memory":
            lane = (row.get("lane"), row.get("size"))
            require(lane not in memories and integer(row.get("pss_kib")) and integer(row.get("java_used_bytes")),
                    f"invalid memory record {lane}")
            memories[lane] = row
        elif kind == "inventory_counters":
            require(counters is None and row.get("size") == 523 and row.get("lane") == "isolated_direct_rename",
                    "invalid inventory counters")
            counters = row
        else:
            raise EvidenceError(f"unknown record type {kind!r}")
    require(complete == {("projection", None), ("isolated_direct", None)} | {("compose", s) for s in SIZES},
            "missing/extra workload completion")
    require(set(memories) == {(lane, s) for lane in ("projection", "compose") for s in SIZES},
            "missing/extra memory evidence")
    require(set(chunks) == set(ends) == set(EXPECTED), "missing metric(s)")
    require(counters is not None, "missing scan counters")
    for name in ("full_display", "scoped_display", "strict_inventory", "catalog_inventory",
                 "direct_manifest_reads", "direct_manifest_bytes"):
        require(integer(counters.get(name)) and counters[name] == 0, f"unexpected inventory work: {name}")
    for name in ("parsed_folder_reads", "scoped_witness_moves", "prerequisite_witnesses"):
        require(integer(counters.get(name)), f"missing counter: {name}")
    require(counters["scoped_witness_moves"] >= 20, "missing scoped physical witness evidence")

    rows, flags = [], []
    for key in sorted(EXPECTED):
        parts = chunks[key]
        total = ends[key]["total"]
        expected_count = math.ceil(total / 64)
        require(set(parts) == set(range(expected_count)), f"missing chunk {key}")
        require(all(count == expected_count and n == total for count, n, _ in parts.values()),
                f"chunk metadata mismatch {key}")
        values = [v for index in range(expected_count) for v in parts[index][2]]
        require(len(values) == total, f"sample count mismatch {key}")
        size, metric = key
        meta = ends[key]["meta"]
        stats = {"size": size, "metric": metric, "n": total,
                 **{f"p{p}_ms": percentile(values, p) / 1000 for p in (50, 95, 99)},
                 "max_ms": max(values) / 1000, "meta": meta}
        # Proxies only; the real app/device must be measured separately.
        budget = {"synthetic_toggle_compose_commit": 50, "isolated_warm_cache": 200,
                  "isolated_rename_commit": 300}.get(metric)
        if budget is not None:
            stats["proxy_budget_ms"] = budget
            stats["proxy_p95_met"] = stats["p95_ms"] < budget
            if not stats["proxy_p95_met"]:
                flags.append(f"{size}/{metric}: proxy p95 exceeds target")
        if metric == "synthetic_toggle_compose_commit":
            require(meta.get("anchor_unchanged") is True, f"scroll anchor changed {size}")
        if metric == "synthetic_scroll_frame":
            refresh = meta.get("refresh_hz")
            require(type(refresh) in (int, float) and math.isfinite(refresh) and refresh > 0,
                    f"invalid refresh rate {size}")
            for field in ("late_frames", "deadline_frames", "metric_callbacks_dropped"):
                require(integer(meta.get(field)), f"missing frame counter {size}/{field}")
            require(meta["late_frames"] <= total and meta["deadline_frames"] <= total, "invalid frame counters")
            stats["late_frame_fraction"] = meta["late_frames"] / total
            stats["frame_evidence_degraded"] = meta["metric_callbacks_dropped"] > 0
            if stats["frame_evidence_degraded"] or total < 120:
                flags.append(f"{size}: repeat frame measurement (callback loss or fewer than 120 samples)")
            elif stats["late_frame_fraction"] > .05:
                flags.append(f"{size}: investigate >5% late frames on physical device")
        rows.append(stats)
    return {"schema": 1, "run_id": run_id, "result": "SYNTHETIC_EVIDENCE_COMPLETE",
            "physical_qualification_complete": False, "release_authorized": False,
            "metrics": rows, "inventory_counters": counters, "memory": list(memories.values()), "investigate": flags,
            "renderer_decision": "Retain Compose pending repeatable physical-device traces; consider RecyclerView only if measured bottleneck persists."}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("raw", type=Path)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    try:
        result = analyze(args.raw.read_text(encoding="utf-8"), args.run_id)
    except (OSError, EvidenceError) as error:
        print(f"CBUX08_EVIDENCE_INCOMPLETE: {error}", file=sys.stderr)
        return 1
    output = json.dumps(result, indent=2) + "\n"
    if args.report:
        args.report.write_text(output, encoding="utf-8")
    else:
        print(output, end="")
    return 0

if __name__ == "__main__":
    sys.exit(main())
