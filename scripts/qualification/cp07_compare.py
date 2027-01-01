#!/usr/bin/env python3
"""Compare completed CP07 runs; reject mixed contexts and unqualified adapter settings."""
import argparse
import collections
import json
import math
import pathlib
import statistics

SCENARIOS = {
    "baseline": ("Off", False, False, False, False, False),
    "profile": ("Profile", False, False, False, False, False),
    "cp01-02": ("Replay", False, False, False, False, False),
    "cp01-02-disk": ("Replay", False, False, False, False, False),
    "cp03-04": ("Off", True, True, False, False, False),
    "cp05": ("Off", False, False, True, False, False),
    "cp06": ("Off", False, False, False, True, True),
    "combined": ("Replay", True, True, True, True, True),
    "cp10": ("Off", False, False, False, False, False),
    "cp11": ("Off", False, False, False, False, False),
    "cp12": ("Replay", False, False, False, False, False),
}
FIELDS = ("mode", "expressions", "patchEvaluation", "assetCache", "texture", "map")
METRICS = {
    "entry_to_game_launched_ms": ("entryToGameLaunchedMs",),
    "save_parsed_to_ready_ms": ("parsedToReadyMs",),
    "mean_render_interval_ms": ("frames", "meanMs"),
    "p95_render_interval_upper_ms": ("frames", "p95MsUpper"),
    "p99_render_interval_upper_ms": ("frames", "p99MsUpper"),
    "peak_sampled_managed_heap_bytes": ("memory", "peakSampledHeap"),
    "allocated_bytes": ("memory", "allocatedBytes"),
    "process_cpu_ms": ("memory", "cpuMs"),
}
WORKLOADS = ("ridgeside", "east-scarp", "both")


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0


def at(report, keys):
    for key in keys:
        if not isinstance(report, dict):
            return None
        report = report.get(key)
    return report if number(report) else None


def admit(report):
    if report.get("schema") != 1 or report.get("kind") != "cp07-device":
        return "unknown report schema"
    if report.get("complete") is not True or report.get("checkpoint") != "returned-to-title" or report.get("saveLoads") != 1:
        return "incomplete run"
    if report.get("invalidReason") or report.get("failures") != 0:
        return "configuration changed or capture error"
    if report.get("workload") not in WORKLOADS or not report.get("targetPacks") or not report.get("modIdentity") or not report.get("platform"):
        return "unknown/incomplete workload identity"
    if not isinstance(report.get("runId"), str) or not report["runId"]:
        return "missing run identity"
    requested = report.get("requested") or {}
    if requested.get("QualificationCacheState") not in ("Cold", "Warm") or not requested.get("QualificationRoute"):
        return "cache state and route must be labeled"
    expected = SCENARIOS.get(report.get("scenario"))
    if expected is None:
        return "custom scenario; use a named matrix configuration"
    for key in ("launchAdapters", "finalAdapters"):
        actual = report.get(key) or {}
        if tuple(actual.get(f) for f in FIELDS) != expected:
            return "adapter admission mismatch: " + key
        cp10 = report["scenario"] in ("cp10", "cp11")
        if actual.get("includeOptimization", False) is not cp10 or actual.get("includeAnyActive", False) is not cp10:
            return "CP10 adapter admission mismatch: " + key
        if actual.get("includeStructure", False) is not (report["scenario"] == "cp11"):
            return "CP11 adapter admission mismatch: " + key
        if actual.get("adaptiveReplay", False) is not (report["scenario"] == "cp12"):
            return "CP12 adapter admission mismatch: " + key
        if actual.get("scenario") != report["scenario"]:
            return "scenario changed"
    if requested.get("ContentPatcherIncludeOptimization", False) is not (report["scenario"] in ("cp10", "cp11")):
        return "CP10 requested state mismatch"
    if requested.get("ContentPatcherIncludeStructure", False) is not (report["scenario"] == "cp11"):
        return "CP11 requested state mismatch"
    if requested.get("ContentPatcherAdaptiveReplay", False) is not (report["scenario"] == "cp12"):
        return "CP12 requested state mismatch"
    if report["scenario"] in ("cp01-02", "combined", "cp12") and requested.get("ContentPatcherHotCache") is not True:
        return "hot cache must be enabled"
    if report["scenario"] == "cp01-02-disk" and requested.get("ContentPatcherHotCache") is not False:
        return "hot cache must be disabled"
    if (at(report, ("frames", "samples")) or 0) < 300 or (at(report, ("playWindowMs",)) or 0) < 10_000:
        return "insufficient world render samples"
    if at(report, ("parsedToReadyMs",)) is None:
        return "missing save parsed-to-ready interval"
    if at(report, ("warps",)) is None:
        return "missing warp count"
    return None


def context(report):
    r = report["requested"]
    return (report["workload"], report["modIdentity"],
            json.dumps(report["targetPacks"], sort_keys=True),
            json.dumps(report["platform"], sort_keys=True),
            r["QualificationCacheState"], r["QualificationRoute"], report["warps"],
            (report.get("memory") or {}).get("measurement", "legacy-live-heap"),
            json.dumps((report.get("launchAdapters") or {}).get("nativePerformance"), sort_keys=True))


def comparable_durations(rows):
    durations = [r["playWindowMs"] for r in rows]
    return max(durations) <= min(durations) * 1.10


def metric_summary(baseline, candidate):
    out = {}
    for key, path in METRICS.items():
        a = [at(r, path) for r in baseline]
        b = [at(r, path) for r in candidate]
        if None in a or None in b:
            continue
        base, opt = statistics.median(a), statistics.median(b)
        out[key] = {"baseline_median": round(base, 3), "candidate_median": round(opt, 3),
                    "reduction_percent": round(100*(base-opt)/base, 2) if base > 0 else None}
    return out


def compare(reports, min_repeats=3):
    groups = collections.defaultdict(lambda: collections.defaultdict(list))
    rejected, seen = [], set()
    for report in reports:
        if not isinstance(report, dict):
            rejected.append({"run": None, "reason": "not an object"})
            continue
        reason = admit(report)
        ident = report.get("runId")
        if isinstance(ident, str) and ident in seen:
            reason = "duplicate run ID"
        if reason:
            rejected.append({"run": ident, "reason": reason})
            continue
        seen.add(ident)
        groups[context(report)][report["scenario"]].append(report)
    comparisons, pending = [], []
    for ctx, scenarios in groups.items():
        workload, mods, packs, platform, condition, route, warps, memory_measurement, native = ctx
        scope = {"workload": workload, "mod_identity": mods, "target_packs": json.loads(packs),
                 "platform": json.loads(platform), "cache_state": condition, "route": route, "warps": warps,
                 "memory_measurement": memory_measurement, "native_performance": json.loads(native)}
        for name in SCENARIOS:
            if name == "baseline":
                continue
            baseline_name = "cp10" if name == "cp11" else "cp01-02" if name == "cp12" else "baseline"
            baseline = scenarios.get(baseline_name, [])
            rows = scenarios.get(name, [])
            if len(baseline) < min_repeats or len(rows) < min_repeats:
                pending.append({**scope, "scenario": name, "baseline_scenario": baseline_name, "baseline_runs": len(baseline), "candidate_runs": len(rows),
                                "reason": "insufficient independent runs"})
                continue
            if not comparable_durations(baseline + rows):
                pending.append({**scope, "scenario": name, "baseline_scenario": baseline_name, "reason": "play durations differ by more than 10%"})
                continue
            trace_rows = baseline + rows
            hashes = {r.get("assets", {}).get("nameSetSha256") for r in trace_rows}
            trace_matches = len(hashes) == 1 and None not in hashes and all(not r.get("assets", {}).get("truncated", True) for r in trace_rows)
            comparisons.append({**scope, "scenario": name, "baseline_scenario": baseline_name, "baseline_runs": len(baseline),
                                "candidate_runs": len(rows), "metrics": metric_summary(baseline, rows),
                                "asset_name_sets_match": trace_matches,
                                "correctness": "manual/native asset equivalence still required"})
    return {"schema": 1, "kind": "cp07-comparison", "minimum_repeats": min_repeats, "comparisons": comparisons,
            "pending": pending, "rejected": rejected,
            "limitations": ["Render-event intervals are not GPU timings or engine FPS; percentile bounds are 1 ms.",
                            "Startup begins at mod Entry; save timer starts after parsing.",
                            "Same device, save snapshot, actual pack bytes and route must be controlled by operator.",
                            "Asset names are observability only, not asset-value equivalence."]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reports", nargs="+", type=pathlib.Path)
    parser.add_argument("--output", type=pathlib.Path)
    args = parser.parse_args()
    paths = []
    for p in args.reports:
        paths.extend(sorted(p.glob("cp07-*.json")) if p.is_dir() else [p])
    reports = [json.loads(p.read_text(encoding="utf-8")) for p in paths]
    result = compare(reports)
    data = json.dumps(result, indent=2) + "\n"
    if args.output:
        args.output.write_text(data, encoding="utf-8")
    else:
        print(data, end="")


if __name__ == "__main__":
    main()
