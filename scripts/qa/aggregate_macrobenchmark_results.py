#!/usr/bin/env python3
"""Fail-closed aggregation for the Dawn Course Macrobenchmark contract."""

from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
from typing import Any


MINIMUM_ITERATIONS = 100
PERCENTILES = (("p50", 0.50), ("p95", 0.95), ("p99", 0.99))
STARTUP_METRICS = ("timeToInitialDisplayMs", "timeToFullDisplayMs")
FRAME_METRICS = ("frameDurationCpuMs", "frameOverrunMs")
WIDGET_TRACE_KEYS = (
    "DawnCourseBenchmark#widgetDataBuild",
    "DawnCourseBenchmark#widgetDataBuildSumMs",
    "widgetDataBuild",
)

# This is deliberately an allow-list. A new journey must update this contract
# and its tests instead of silently appearing in CI artifacts.
EXPECTED_JOURNEYS = (
    "coldStart_toToday",
    "coldStart_toToday_withBaselineProfile",
    "coldStart_toWeekTimetable",
    "switchWeek_fiveTimes",
    "flingCourseGrid_withMoreThanOneHundredCourses",
    "roomColdQuery_toTimetableUiState_withSeededLargeDataset",
    "widgetDataBuild_throughProductionRepositoryChain",
    "coldStart_toToday_withoutSnapshot",
    "warmStart_toToday",
    "hotReturn_toSameActivity",
)

JOURNEY_REQUIREMENTS: dict[str, tuple[bool, bool, bool]] = {
    "coldStart_toToday": (True, True, False),
    "coldStart_toToday_withBaselineProfile": (True, True, False),
    "coldStart_toWeekTimetable": (True, True, False),
    "switchWeek_fiveTimes": (False, True, False),
    "flingCourseGrid_withMoreThanOneHundredCourses": (False, True, False),
    "roomColdQuery_toTimetableUiState_withSeededLargeDataset": (True, True, False),
    "widgetDataBuild_throughProductionRepositoryChain": (False, False, True),
    "coldStart_toToday_withoutSnapshot": (True, True, False),
    "warmStart_toToday": (True, True, False),
    "hotReturn_toSameActivity": (False, True, False),
}

STARTUP_EVIDENCE = {
    "coldStart_toToday": ("cold", "hit", "none"),
    "coldStart_toToday_withBaselineProfile": ("cold", "hit", "require"),
    "coldStart_toWeekTimetable": ("cold", "hit", "none"),
    "roomColdQuery_toTimetableUiState_withSeededLargeDataset": ("cold", "miss", "none"),
    "coldStart_toToday_withoutSnapshot": ("cold", "miss", "none"),
    "warmStart_toToday": ("warm", "hit", "none"),
    "hotReturn_toSameActivity": ("hot", "hit", "none"),
}
COMMON_EVIDENCE_METRICS = {
    "launchToContentReadyObservedMs", "firstTapToPickerObservedMs", "firstTapToWeekMenuPresentedMs",
}
ROOM_JOURNEY = "roomColdQuery_toTimetableUiState_withSeededLargeDataset"
ROOM_EVIDENCE_METRICS = {"launchToCoursesQueryStartMs", "coursesQueryToFirstResultMs", "launchToCoursesFirstResultMs"}
CONTENT_EVIDENCE_METRICS = {"launchToFirstTimetablePresentedMs", "launchToFirstLiveTimetableDrawMs"}
HOT_EVIDENCE_METRICS = {"returnRequestToPresentedFrameMs", "returnResumeToPresentedFrameMs"}
OPTIONAL_CONTENT_METRICS = {
    "launchToFirstSnapshotTimetableDrawMs", "snapshotToLiveTimetableDrawMs",
    "launchToSnapshotTimetablePresentedMs", "launchToLiveTimetablePresentedMs",
}
UI_EVIDENCE_CLOCKS = ("launchOriginNs", "contentReadyObservedNs", "firstTapNs", "weekPickerObservedNs", "firstActionSettledNs")
STARTUP_PHASES = {
    "Dawn#StartupSnapshotRead", "Dawn#StartupSnapshotProjection", "Dawn#StartupDatabaseReady",
    "Dawn#StartupLiveAggregate", "Dawn#StartupLiveProjection", "Dawn#StartupWeekLayout",
}


def percentile(values: list[float], fraction: float) -> float:
    if not values:
        raise ValueError("cannot calculate a percentile from zero samples")
    ordered = sorted(values)
    return ordered[math.ceil(fraction * len(ordered)) - 1]


def summary(values: list[float], minimum_samples: int, metric_name: str) -> dict[str, Any]:
    if len(values) < minimum_samples:
        raise ValueError(
            f"{metric_name} only has {len(values)} samples; "
            f"at least {minimum_samples} are required for P95/P99"
        )
    return {
        "sampleCount": len(values),
        **{name: percentile(values, fraction) for name, fraction in PERCENTILES},
    }


def numbers(values: Any, metric_name: str) -> list[float]:
    if not isinstance(values, list):
        raise ValueError(f"{metric_name}.runs must be an array")
    parsed: list[float] = []
    for value in values:
        if not isinstance(value, (int, float)) or isinstance(value, bool):
            raise ValueError(f"{metric_name} contains a non-numeric sample")
        number = float(value)
        if not math.isfinite(number):
            raise ValueError(f"{metric_name} contains a non-finite sample")
        parsed.append(number)
    return parsed


def flatten_runs(runs: Any, metric_name: str) -> list[float]:
    if not isinstance(runs, list):
        raise ValueError(f"{metric_name}.runs must be an array")
    flattened: list[float] = []
    for iteration in runs:
        if not isinstance(iteration, list):
            raise ValueError(f"{metric_name}.runs must contain one array per iteration")
        flattened.extend(numbers(iteration, metric_name))
    return flattened


def _metric_object(metrics: Any, metric_name: str, journey: str) -> dict[str, Any]:
    if not isinstance(metrics, dict):
        raise ValueError(f"{journey} is missing AndroidX metrics or sampledMetrics")
    metric = metrics.get(metric_name)
    if not isinstance(metric, dict):
        raise ValueError(f"{journey} is missing required metric: {metric_name}")
    return metric


def _trace_metric(result: dict[str, Any], journey: str) -> tuple[str, Any]:
    for container_name in ("metrics", "sampledMetrics", "traceMetrics"):
        container = result.get(container_name)
        if not isinstance(container, dict):
            continue
        for key in WIDGET_TRACE_KEYS:
            if key in container:
                return key, container[key]
    raise ValueError(
        f"{journey} is missing required widget trace metric "
        f"({WIDGET_TRACE_KEYS[0]})"
    )


def _aggregate_trace(metric: Any, journey: str, minimum_samples: int, iterations: int) -> dict[str, Any]:
    if not isinstance(metric, dict):
        raise ValueError(f"{journey} widget trace is not a metric object")
    # TraceSectionMetric emits one numeric value per iteration. Accept the
    # nested shape too, but never accept percentile-only data that hides runs.
    runs = metric.get("runs")
    if not isinstance(runs, list) or len(runs) != iterations:
        raise ValueError(f"{journey} widget trace requires one duration per iteration")
    if all(isinstance(value, list) for value in runs):
        if any(len(run) != 1 for run in runs):
            raise ValueError(f"{journey} widget trace requires one duration per iteration")
        values = numbers([run[0] for run in runs], f"{journey}.widgetTrace")
    else:
        values = numbers(runs, f"{journey}.widgetTrace")
    if any(value <= 0 for value in values):
        raise ValueError(f"{journey} widget trace requires a positive slice duration in every iteration")
    return summary(values, minimum_samples, f"{journey}.widgetTrace")


def aggregate_benchmark(
    result: dict[str, Any], minimum_iterations: int = MINIMUM_ITERATIONS
) -> dict[str, Any]:
    name = result.get("name")
    if not isinstance(name, str) or not name:
        raise ValueError("benchmark result is missing a non-empty name")
    if name not in JOURNEY_REQUIREMENTS:
        raise ValueError(f"unknown active journey: {name}")
    if minimum_iterations < MINIMUM_ITERATIONS:
        raise ValueError(f"minimum iteration gate must be at least {MINIMUM_ITERATIONS}")

    repeat_iterations = result.get("repeatIterations")
    if not isinstance(repeat_iterations, int) or isinstance(repeat_iterations, bool):
        raise ValueError(f"{name}.repeatIterations must be an integer")
    if repeat_iterations < minimum_iterations:
        raise ValueError(
            f"{name}.repeatIterations={repeat_iterations}; "
            f"at least {minimum_iterations} are required"
        )

    metrics = result.get("metrics")
    sampled_metrics = result.get("sampledMetrics")
    needs_startup, needs_frame, needs_trace = JOURNEY_REQUIREMENTS[name]
    item: dict[str, Any] = {"name": name, "repeatIterations": repeat_iterations}

    if needs_startup:
        startup: dict[str, Any] = {}
        for metric_name in STARTUP_METRICS:
            metric = _metric_object(metrics, metric_name, name)
            startup[metric_name] = summary(
                numbers(metric.get("runs"), f"{name}.{metric_name}"),
                minimum_iterations,
                f"{name}.{metric_name}",
            )
        item["startup"] = startup

    if needs_frame:
        frame_timing: dict[str, Any] = {}
        for metric_name in FRAME_METRICS:
            metric = _metric_object(sampled_metrics, metric_name, name)
            runs = metric.get("runs")
            if not isinstance(runs, list) or len(runs) < minimum_iterations or any(not run for run in runs):
                raise ValueError(f"{name}.{metric_name} requires frames in at least {minimum_iterations} distinct iterations")
            frame_timing[metric_name] = summary(
                flatten_runs(runs, f"{name}.{metric_name}"),
                minimum_iterations,
                f"{name}.{metric_name}",
            )
        item["frameTiming"] = frame_timing

    if needs_trace:
        trace_name, trace = _trace_metric(result, name)
        item["widgetTrace"] = {
            "metricName": trace_name,
            **_aggregate_trace(trace, name, minimum_iterations, repeat_iterations),
        }

    return item


def load_startup_evidence(benchmark: dict, input_dir: Path) -> dict:
    name = benchmark["name"]
    files = list(input_dir.rglob(f"{name}-DawnStartupEvidence.json"))
    if len(files) != 1:
        raise ValueError(f"{name} requires exactly one Dawn startup trace evidence file; found {len(files)}")
    try:
        evidence = json.loads(files[0].read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise ValueError(f"{name} cannot read Dawn startup trace evidence: {error}") from error
    if (not isinstance(evidence, dict) or type(evidence.get("schemaVersion")) is not int
            or evidence["schemaVersion"] != 2 or evidence.get("journey") != name):
        raise ValueError(f"{name} has incompatible startup trace evidence")
    expected = STARTUP_EVIDENCE[name]
    if tuple(evidence.get(key) for key in ("startupMode", "snapshotFixture", "profileMode")) != expected:
        raise ValueError(f"{name} has the wrong startup mode, snapshot fixture or profile configuration")
    for key in ("evidenceId", "fixtureVersion", "snapshotProtocolVersion", "api"):
        if type(evidence.get(key)) is not int or evidence[key] <= 0:
            raise ValueError(f"{name} has invalid {key}")
    if evidence["api"] < 31 or not isinstance(evidence.get("deviceFingerprint"), str) or not evidence["deviceFingerprint"]:
        raise ValueError(f"{name} needs Android 12+ FrameTimeline and a device fingerprint")
    count = benchmark["repeatIterations"]
    ids = numbers(_metric_object(benchmark.get("metrics"), "dawnStartupEvidenceId", name).get("runs"), name)
    if len(ids) != count or any(value != evidence["evidenceId"] for value in ids):
        raise ValueError(f"{name} startup trace evidence belongs to a different benchmark run")
    samples = evidence.get("samples")
    if not isinstance(samples, list) or len(samples) != count:
        raise ValueError(f"{name} needs exactly one trace evidence record per iteration")
    return evidence


def validate_observation(row: dict, mode: str, name: str) -> None:
    identity_keys = ("targetPid", "activityGeneration")
    previous_keys = ("previousPid", "previousActivityGeneration")
    keys = identity_keys + UI_EVIDENCE_CLOCKS
    if mode != "cold":
        keys += previous_keys
    if any(type(row.get(key)) is not int or row[key] <= 0 for key in keys):
        raise ValueError(f"{name} has missing Activity identity or UI timestamps")
    clocks = [row[key] for key in UI_EVIDENCE_CLOCKS]
    if clocks != sorted(clocks):
        raise ValueError(f"{name} has out-of-order UI timestamps")
    launch, ready, tap, popup, settled = clocks
    timings = row["timings"]
    if (timings["launchToContentReadyObservedMs"] != (ready - launch) / 1_000_000
            or timings["firstTapToPickerObservedMs"] != (popup - tap) / 1_000_000):
        raise ValueError(f"{name} startup evidence disagrees with its UI observations")
    menu_draw, menu_present, _ = presentation(row.get("weekPickerFrame"), tap, settled, name)
    if menu_present is None or not tap <= menu_draw <= menu_present or (
        timings["firstTapToWeekMenuPresentedMs"] != (menu_present - tap) / 1_000_000
    ):
        raise ValueError(f"{name} is missing the tapped week menu's exact presented frame")
    if mode != "cold":
        same_pid = row["targetPid"] == row["previousPid"]
        same_activity = row["activityGeneration"] == row["previousActivityGeneration"]
        if not same_pid or same_activity != (mode == "hot"):
            raise ValueError(f"{name} Activity identity does not match {mode} startup")


def presentation(frame: Any, start: int, end: int, journey: str) -> tuple[int, int | None, int]:
    if not isinstance(frame, dict) or not isinstance(frame.get("layer"), str) or not frame["layer"]:
        raise ValueError(f"{journey} has missing marker frame layer evidence")
    draw = frame.get("drawNs")
    surface = frame.get("surfaceToken")
    display = frame.get("displayToken")
    presented = frame.get("presentedNs")
    if type(draw) is not int or not start <= draw <= end or type(surface) is not int or surface <= 0:
        raise ValueError(f"{journey} has an invalid marker-to-surface frame association")
    if display is not None and (type(display) is not int or display <= 0):
        raise ValueError(f"{journey} has an invalid display frame token")
    if presented is not None and (display is None or type(presented) is not int or not draw <= presented <= end):
        raise ValueError(f"{journey} has an invalid frame presentation timestamp")
    return draw, presented, surface


def aggregate_startup_evidence(benchmark: dict, evidence: dict, minimum: int) -> dict:
    name = benchmark["name"]
    mode, fixture, profile = STARTUP_EVIDENCE[name]
    rows = evidence["samples"]
    timings_by_name: dict[str, list[float]] = {}
    phases_by_name: dict[str, list[dict]] = {}
    invalid_samples = []
    valid_indices = []
    sources = {"snapshot": 0, "live": 0}
    snapshot_drawn = snapshot_presented = 0
    required = COMMON_EVIDENCE_METRICS | (HOT_EVIDENCE_METRICS if mode == "hot" else CONTENT_EVIDENCE_METRICS)
    if name == ROOM_JOURNEY:
        required |= ROOM_EVIDENCE_METRICS
    allowed = required if mode == "hot" else required | OPTIONAL_CONTENT_METRICS

    for index, row in enumerate(rows):
        if not isinstance(row, dict) or type(row.get("iteration")) is not int or row["iteration"] != index + 1:
            raise ValueError(f"{name} has unordered or malformed trace records")
        if "invalidReason" in row:
            if not isinstance(row["invalidReason"], str) or not row["invalidReason"] or "timings" in row:
                raise ValueError(f"{name} has a malformed invalid trace record")
            invalid_samples.append({"iteration": index + 1, "reason": row["invalidReason"]})
            continue
        timings = row.get("timings")
        if not isinstance(timings, dict) or not required <= timings.keys() <= allowed:
            raise ValueError(f"{name} has missing or unknown startup evidence metrics")
        validate_observation(row, mode, name)
        if mode != "hot":
            source = row.get("firstTimetableSource")
            drew = row.get("snapshotDrew")
            presented = row.get("snapshotPresented")
            if source not in sources or type(drew) is not bool or type(presented) is not bool:
                raise ValueError(f"{name} needs an observed timetable source and snapshot presentation flags")
            if (
                (presented and not drew)
                or (fixture == "miss" and drew)
                or drew != ("launchToFirstSnapshotTimetableDrawMs" in timings)
                or presented != ("launchToSnapshotTimetablePresentedMs" in timings)
            ):
                raise ValueError(f"{name} has inconsistent snapshot fixture and presentation evidence")
            origin, clicked, settled = (row[key] for key in ("launchOriginNs", "firstTapNs", "firstActionSettledNs"))
            live_draw, live_present, live_surface = presentation(row.get("liveTimetableFrame"), origin, settled, name)
            if live_draw > clicked or timings["launchToFirstLiveTimetableDrawMs"] != (live_draw - origin) / 1_000_000:
                raise ValueError(f"{name} live window frame does not match its startup draw marker")
            frame_times = {"live": live_present}
            if drew:
                snapshot_draw, snapshot_present, snapshot_surface = presentation(
                    row.get("snapshotTimetableFrame"), origin, settled, name,
                )
                if snapshot_draw > clicked or timings["launchToFirstSnapshotTimetableDrawMs"] != (
                    snapshot_draw - origin
                ) / 1_000_000:
                    raise ValueError(f"{name} snapshot window frame does not match its startup draw marker")
                if snapshot_surface != live_surface:
                    frame_times["snapshot"] = snapshot_present
            for window in ("live", "snapshot"):
                presented_at = frame_times.get(window)
                expected_time = (presented_at - origin) / 1_000_000 if presented_at is not None else None
                if timings.get(f"launchTo{window.title()}TimetablePresentedMs") != expected_time:
                    raise ValueError(f"{name} {window} presentation metric does not match its exact frame")
            sources_at = {
                source: timings[f"launchTo{source.title()}TimetablePresentedMs"]
                for source in sources if f"launchTo{source.title()}TimetablePresentedMs" in timings
            }
            for candidate, time in sources_at.items():
                numbers([time], f"{name}.{candidate}")
            # Kotlin breaks equal display-token ties in favour of the live content.
            if (not sources_at or source != min(sources_at, key=lambda key: (sources_at[key], key)) or
                    timings["launchToFirstTimetablePresentedMs"] != sources_at[source]):
                raise ValueError(f"{name} has inconsistent first timetable presentation time")
            snapshot_drawn += drew
            snapshot_presented += presented
            sources[source] += 1
            if name == ROOM_JOURNEY:
                query = row.get("coursesQuery")
                query_start = query.get("startNs") if isinstance(query, dict) else None
                query_end = query.get("endNs") if isinstance(query, dict) else None
                if (type(query_start) is not int or type(query_end) is not int
                        or not origin <= query_start < query_end <= live_draw):
                    raise ValueError(f"{name} requires the completed courses query before the live draw")
                result_start = query.get("resultMarkerStartNs")
                result_end = query.get("resultMarkerEndNs")
                if (type(result_start) is not int or type(result_end) is not int
                        or not query_start <= result_start <= query_end <= result_end <= live_draw
                        or result_end <= result_start):
                    raise ValueError(f"{name} requires the courses query to end inside its first-result marker")
                if (timings["launchToCoursesQueryStartMs"] != (query_start - origin) / 1_000_000
                        or timings["coursesQueryToFirstResultMs"] != (query_end - query_start) / 1_000_000
                        or timings["launchToCoursesFirstResultMs"] != (query_end - origin) / 1_000_000):
                    raise ValueError(f"{name} Room timings do not match its query interval")
        for field, time in timings.items():
            value = numbers([time], f"{name}.{field}")[0]
            if value < 0:
                raise ValueError(f"{name}.{field} contains a negative interval")
            timings_by_name.setdefault(field, []).append(value)
        phases = row.get("phases", {})
        if not isinstance(phases, dict) or not phases.keys() <= STARTUP_PHASES or (mode == "hot" and phases):
            raise ValueError(f"{name} has unknown startup phase evidence")
        for phase, interval in phases.items():
            if not isinstance(interval, dict) or interval.keys() != {"launchToStartMs", "durationMs"}:
                raise ValueError(f"{name}.{phase} has a malformed trace interval")
            if any(value < 0 for value in numbers(list(interval.values()), phase)):
                raise ValueError(f"{name}.{phase} contains a negative interval")
            phases_by_name.setdefault(phase, []).append(interval)
        valid_indices.append(index)

    def summarize_available(values: list[float], field: str) -> dict:
        if len(values) >= minimum:
            return summary(values, minimum, field)
        return {"sampleCount": len(values)}

    # 保留原 TTID/TTFD、帧分位字段，只纳入与有效带索引证据对应的原始样本。
    valid_benchmark = dict(benchmark)
    for container, fields in (("metrics", STARTUP_METRICS if mode != "hot" else ()), ("sampledMetrics", FRAME_METRICS)):
        valid_benchmark[container] = {}
        for field in fields:
            metric = _metric_object(benchmark.get(container), field, name)
            runs = metric.get("runs")
            if not isinstance(runs, list) or len(runs) != len(rows):
                raise ValueError(f"{name}.{field} needs exactly one run per trace iteration and at least {minimum} valid runs")
            if container == "sampledMetrics" and any(not runs[index] for index in valid_indices):
                raise ValueError(f"{name}.{field} has an empty frame iteration")
            valid_benchmark[container][field] = {"runs": [runs[index] for index in valid_indices]}
    if mode != "hot":
        starts = valid_benchmark["metrics"]
        initial, full = (numbers(starts[key]["runs"], f"{name}.{key}") for key in STARTUP_METRICS)
        if any(ttid <= 0 or ttfd < ttid for ttid, ttfd in zip(initial, full)):
            raise ValueError(f"{name} contains inconsistent TTID/TTFD for a valid startup")

    result = aggregate_benchmark(valid_benchmark, minimum) if len(valid_indices) >= minimum else {
        "name": name, "repeatIterations": benchmark["repeatIterations"],
    }
    phase_summaries = {}
    if mode != "hot":
        for phase in sorted(STARTUP_PHASES):
            intervals = phases_by_name.get(phase, [])
            phase_summaries[phase] = {
                key: summarize_available([entry[key] for entry in intervals], f"{name}.{phase}.{key}")
                for key in ("launchToStartMs", "durationMs")
            }
    result["startupEvidence"] = {
        "startupMode": mode, "snapshotFixture": fixture, "profileMode": profile,
        "validIterations": len(valid_indices), "invalidSamples": invalid_samples,
        "timings": {field: summarize_available(values, field) for field, values in sorted(timings_by_name.items())},
        "phases": phase_summaries,
    }
    if mode != "hot":
        result["startupEvidence"].update(
            firstTimetableSources=sources, snapshotDrawn=snapshot_drawn, snapshotPresented=snapshot_presented,
        )
    return result


def _context_fingerprint(context: Any) -> str:
    if not isinstance(context, dict) or not context:
        raise ValueError("BenchmarkData JSON must contain a non-empty context")
    return json.dumps(context, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def load_benchmark_results(input_dir: Path) -> list[dict[str, Any]]:
    input_dir = input_dir.resolve()
    if not input_dir.is_dir():
        raise ValueError(f"input directory does not exist: {input_dir}")
    files = sorted(input_dir.rglob("*BenchmarkData.json"))
    if not files:
        raise ValueError(f"No AndroidX *BenchmarkData.json files found under {input_dir}")

    results: list[dict[str, Any]] = []
    contexts: set[str] = set()
    for file in files:
        try:
            payload = json.loads(file.read_text(encoding="utf-8"))
        except json.JSONDecodeError as error:
            raise ValueError(f"Invalid JSON in {file}: {error}") from error
        if not isinstance(payload, dict) or not isinstance(payload.get("benchmarks"), list):
            raise ValueError(f"{file} does not match AndroidX BenchmarkData JSON schema")
        contexts.add(_context_fingerprint(payload.get("context")))
        for benchmark in payload["benchmarks"]:
            if not isinstance(benchmark, dict):
                raise ValueError(f"{file} contains a non-object benchmark result")
            result = dict(benchmark)
            result["_sourceFile"] = str(file)
            results.append(result)

    if len(contexts) != 1:
        raise ValueError(
            "BenchmarkData input mixes multiple devices/contexts; "
            "provide one explicit result directory from one benchmark context"
        )
    if not results:
        raise ValueError("AndroidX BenchmarkData JSON contains no benchmark results")
    return results


def validate_journey_set(results: list[dict[str, Any]]) -> None:
    names = [result.get("name") for result in results]
    unknown = sorted({str(name) for name in names if name not in EXPECTED_JOURNEYS})
    if unknown:
        raise ValueError(f"unknown benchmark journey(s): {', '.join(map(str, unknown))}")
    duplicate = sorted({name for name in names if names.count(name) > 1})
    if duplicate:
        raise ValueError(f"duplicate benchmark journey(s): {', '.join(duplicate)}")
    missing = [name for name in EXPECTED_JOURNEYS if name not in names]
    if missing:
        raise ValueError(f"missing required benchmark journey(s): {', '.join(missing)}")
    if len(names) != len(EXPECTED_JOURNEYS):
        raise ValueError(f"benchmark result set must contain exactly {len(EXPECTED_JOURNEYS)} active journeys")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input-dir", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--min-iterations", type=int, default=MINIMUM_ITERATIONS)
    args = parser.parse_args()
    if args.min_iterations < MINIMUM_ITERATIONS:
        parser.error(f"--min-iterations must be at least {MINIMUM_ITERATIONS}")

    try:
        benchmarks = load_benchmark_results(args.input_dir)
        validate_journey_set(benchmarks)
        aggregated = {}
        capture_context = None
        for benchmark in benchmarks:
            name = benchmark["name"]
            if name in STARTUP_EVIDENCE:
                # 先沿用原始采集轮数门禁，再按有效同轮证据计算分位。
                count = benchmark.get("repeatIterations")
                if type(count) is not int or count < args.min_iterations:
                    raise ValueError(f"{name}.repeatIterations={count}; at least {args.min_iterations} are required")
                evidence = load_startup_evidence(benchmark, args.input_dir)
                context = {key: evidence[key] for key in ("fixtureVersion", "snapshotProtocolVersion", "api", "deviceFingerprint")}
                if capture_context is not None and capture_context != context:
                    raise ValueError("startup evidence mixes devices, SDKs or fixture/snapshot versions")
                capture_context = context
                aggregated[name] = aggregate_startup_evidence(benchmark, evidence, args.min_iterations)
            else:
                aggregated[name] = aggregate_benchmark(benchmark, args.min_iterations)
        insufficient = [name for name in STARTUP_EVIDENCE
                        if aggregated[name]["startupEvidence"]["validIterations"] < args.min_iterations]
        result = {
            "schemaVersion": 4,
            "sourceFormat": "AndroidX BenchmarkData",
            "minimumIterations": args.min_iterations,
            "requiredJourneys": list(EXPECTED_JOURNEYS),
            "captureContext": capture_context,
            "status": "incomplete" if insufficient else "complete",
            "insufficientEvidenceJourneys": insufficient,
            "benchmarks": [aggregated[name] for name in EXPECTED_JOURNEYS],
        }
    except ValueError as error:
        parser.error(str(error))

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 1 if insufficient else 0


if __name__ == "__main__":
    raise SystemExit(main())
