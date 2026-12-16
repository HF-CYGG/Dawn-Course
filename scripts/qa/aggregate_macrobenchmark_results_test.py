import json
import re
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).with_name("aggregate_macrobenchmark_results.py")
TRACE_READER = SCRIPT.parents[2] / "benchmark/src/main/java/com/dawncourse/benchmark/DawnStartupEvidence.kt"
JOURNEYS = [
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
]
EVIDENCE_MODES = {
    JOURNEYS[0]: ("cold", "hit", "none"),
    JOURNEYS[1]: ("cold", "hit", "require"),
    JOURNEYS[2]: ("cold", "hit", "none"),
    JOURNEYS[5]: ("cold", "miss", "none"),
    JOURNEYS[7]: ("cold", "miss", "none"),
    JOURNEYS[8]: ("warm", "hit", "none"),
    JOURNEYS[9]: ("hot", "hit", "none"),
}
WIDGET_JOURNEY = JOURNEYS[6]
ROOM_JOURNEY = JOURNEYS[5]


def frame(draw_ms: int, present_ms: int | None, token: int, layer: str) -> dict:
    return {
        "drawNs": 1_000_000_000 + draw_ms * 1_000_000,
        "surfaceToken": token,
        "displayToken": token + 100 if present_ms is not None else None,
        "layer": layer,
        "presentedNs": 1_000_000_000 + present_ms * 1_000_000 if present_ms is not None else None,
    }


def frame_runs() -> list[list[float]]:
    return [[float(index)] for index in range(1, 101)]


def samples() -> list[float]:
    return [float(index) for index in range(1, 101)]


def benchmark(name: str, *, repeat: int = 100, trace: bool = True) -> dict:
    startup = name in {
        "coldStart_toToday",
        "coldStart_toToday_withBaselineProfile",
        "coldStart_toWeekTimetable",
        "roomColdQuery_toTimetableUiState_withSeededLargeDataset",
        "coldStart_toToday_withoutSnapshot",
        "warmStart_toToday",
    }
    frame = name != WIDGET_JOURNEY
    metrics = {}
    sampled_metrics = {}
    if startup:
        metrics = {
            "timeToInitialDisplayMs": {"runs": samples()},
            "timeToFullDisplayMs": {"runs": samples()},
        }
    if frame:
        sampled_metrics = {
            "frameDurationCpuMs": {"runs": frame_runs()},
            "frameOverrunMs": {"runs": frame_runs()},
        }
    if name in EVIDENCE_MODES:
        metrics["dawnStartupEvidenceId"] = {"runs": [JOURNEYS.index(name) + 1] * repeat}
    if name == WIDGET_JOURNEY and trace:
        metrics["DawnCourseBenchmark#widgetDataBuild"] = {"runs": samples()}
    return {
        "name": name,
        "metrics": metrics,
        "sampledMetrics": sampled_metrics,
        "repeatIterations": repeat,
    }


def write_results(root: Path, results: list[dict], *, context: dict | None = None) -> None:
    selected_context = {"device": "test-device", "api": 36} if context is None else context
    (root / "com.dawncourse.benchmark-BenchmarkData.json").write_text(
        json.dumps({"context": selected_context, "benchmarks": results}),
        encoding="utf-8",
    )
    for result in results:
        name = result["name"]
        if name not in EVIDENCE_MODES:
            continue
        mode, fixture, profile = EVIDENCE_MODES[name]
        samples = []
        for iteration in range(1, result["repeatIterations"] + 1):
            timings = {
                "launchToContentReadyObservedMs": 70.0,
                "firstTapToPickerObservedMs": 25.0,
                "firstTapToWeekMenuPresentedMs": 10.0,
            }
            row = {
                "iteration": iteration, "timings": timings, "targetPid": 123, "activityGeneration": 2,
                "launchOriginNs": 1_000_000_000, "contentReadyObservedNs": 1_070_000_000,
                "firstTapNs": 1_080_000_000, "weekPickerObservedNs": 1_105_000_000,
                "firstActionSettledNs": 1_120_000_000, "weekPickerFrame": frame(85, 90, 30, "Popup window"),
            }
            if mode != "cold":
                row.update(previousPid=123, previousActivityGeneration=2 if mode == "hot" else 1)
            if mode == "hot":
                timings.update(returnRequestToPresentedFrameMs=26.0, returnResumeToPresentedFrameMs=20.0)
            else:
                # 有效快照允许实时路径先呈现。另保留快照确实赢得首帧的对照迭代。
                hit = fixture == "hit" and mode == "cold" and iteration % 2 == 0
                row.update(snapshotDrew=hit, snapshotPresented=hit, firstTimetableSource="snapshot" if hit else "live")
                timings.update(launchToFirstLiveTimetableDrawMs=50.0, launchToLiveTimetablePresentedMs=60.0,
                               launchToFirstTimetablePresentedMs=40.0 if hit else 60.0)
                row["liveTimetableFrame"] = frame(50, 60, 20, "MainActivity")
                if hit:
                    timings.update(launchToFirstSnapshotTimetableDrawMs=30.0, snapshotToLiveTimetableDrawMs=20.0,
                                   launchToSnapshotTimetablePresentedMs=40.0)
                    row["snapshotTimetableFrame"] = frame(30, 40, 10, "MainActivity")
                elif fixture == "hit" and mode == "cold" and iteration % 4 == 1:
                    row["snapshotDrew"] = True
                    timings.update(launchToFirstSnapshotTimetableDrawMs=30.0, snapshotToLiveTimetableDrawMs=20.0)
                    row["snapshotTimetableFrame"] = frame(30, None, 10, "MainActivity")
            if name == ROOM_JOURNEY:
                row["coursesQuery"] = {
                    "startNs": 1_006_000_000, "endNs": 1_021_000_000,
                    "resultMarkerStartNs": 1_020_000_000, "resultMarkerEndNs": 1_022_000_000,
                }
                timings.update(launchToCoursesQueryStartMs=6.0, coursesQueryToFirstResultMs=15.0,
                               launchToCoursesFirstResultMs=21.0)
            samples.append(row)
        (root / f"{name}-DawnStartupEvidence.json").write_text(json.dumps({
            "schemaVersion": 2, "journey": name, "evidenceId": JOURNEYS.index(name) + 1,
            "startupMode": mode, "snapshotFixture": fixture, "profileMode": profile,
            "fixtureVersion": 1, "snapshotProtocolVersion": 1, "api": 36, "deviceFingerprint": "test-build",
            "samples": samples,
        }), encoding="utf-8")


def run(root: Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(SCRIPT), "--input-dir", str(root), "--output", str(root / "out.json")],
        check=False,
        capture_output=True,
        text=True,
    )


class AggregateMacrobenchmarkResultsTest(unittest.TestCase):
    def test_complete_journey_set_is_aggregated_in_stable_order(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in reversed(JOURNEYS)])

            completed = run(root)

            self.assertEqual(completed.returncode, 0, completed.stderr)
            summary = json.loads((root / "out.json").read_text(encoding="utf-8"))
            self.assertEqual([item["name"] for item in summary["benchmarks"]], JOURNEYS)
            self.assertEqual(summary["minimumIterations"], 100)
            startup = summary["benchmarks"][0]["startup"]
            self.assertEqual(startup["timeToInitialDisplayMs"]["p50"], 50.0)
            self.assertEqual(summary["benchmarks"][6]["widgetTrace"]["p99"], 99.0)
            observed = summary["benchmarks"][0]["startupEvidence"]
            self.assertEqual(observed["firstTimetableSources"], {"snapshot": 50, "live": 50})
            self.assertEqual(observed["snapshotDrawn"], 75)
            self.assertEqual(observed["snapshotPresented"], 50)
            self.assertEqual(observed["timings"]["launchToFirstTimetablePresentedMs"]["p50"], 40.0)
            self.assertEqual(summary["status"], "complete")
            hot = summary["benchmarks"][-1]
            self.assertNotIn("startup", hot)
            self.assertEqual(hot["startupEvidence"]["timings"]["returnRequestToPresentedFrameMs"]["p95"], 26.0)

    def test_missing_journey_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS[:-1]])
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("missing required benchmark journey", completed.stderr)

    def test_duplicate_journey_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS] + [benchmark(JOURNEYS[0])])
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("duplicate benchmark journey", completed.stderr)

    def test_unknown_journey_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS] + [benchmark("oldStartup")])
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("unknown benchmark journey", completed.stderr)

    def test_repeat_one_with_one_hundred_frames_does_not_pass(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            results = [benchmark(name) for name in JOURNEYS]
            results[2] = benchmark(JOURNEYS[2], repeat=1)
            write_results(root, results)
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("repeatIterations=1", completed.stderr)

    def test_missing_widget_trace_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            results = [benchmark(name) for name in JOURNEYS]
            results[6] = benchmark(WIDGET_JOURNEY, trace=False)
            write_results(root, results)
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("missing required widget trace", completed.stderr)

    def test_widget_requires_positive_slice_for_each_iteration(self) -> None:
        trace_label = "DawnCourseBenchmark#widgetDataBuild"
        variants = ([0.0] * 100, [[]] + [[1.0]] * 99, [samples()], [[1.0, 1.0]] * 100)
        for invalid_runs in variants:
            with self.subTest(runs=len(invalid_runs)), tempfile.TemporaryDirectory() as temp_dir:
                root = Path(temp_dir)
                results = [benchmark(name) for name in JOURNEYS]
                results[6]["metrics"][trace_label] = {"runs": invalid_runs}
                write_results(root, results)
                completed = run(root)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn("widget trace requires", completed.stderr)

    def test_room_cold_query_requires_interval_in_its_own_startup(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS])
            path = root / f"{ROOM_JOURNEY}-DawnStartupEvidence.json"
            evidence = json.loads(path.read_text(encoding="utf-8"))
            evidence["samples"][0]["coursesQuery"]["resultMarkerEndNs"] = 1_020_500_000
            path.write_text(json.dumps(evidence), encoding="utf-8")
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("query to end inside its first-result marker", completed.stderr)

    def test_first_operation_cannot_claim_a_frame_without_a_display_token(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS])
            path = root / f"{JOURNEYS[0]}-DawnStartupEvidence.json"
            evidence = json.loads(path.read_text(encoding="utf-8"))
            evidence["samples"][0]["weekPickerFrame"]["displayToken"] = None
            path.write_text(json.dumps(evidence), encoding="utf-8")
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("invalid frame presentation timestamp", completed.stderr)

    def test_display_frame_sql_accepts_null_and_zero_but_rejects_surface_or_ambiguous_frames(self) -> None:
        source = TRACE_READER.read_text(encoding="utf-8")
        cte = re.search(r'val DISPLAY_FRAMES_SQL = """(.*?)"""', source, re.DOTALL)
        self.assertIsNotNone(cte)
        with sqlite3.connect(":memory:") as db:
            db.executescript("""
                CREATE TABLE process (upid INTEGER, name TEXT);
                CREATE TABLE actual_frame_timeline_slice (
                    upid INTEGER, display_frame_token INTEGER, surface_frame_token INTEGER,
                    layer_name TEXT, ts INTEGER, dur INTEGER, present_type TEXT
                );
                INSERT INTO process VALUES (1, '/system/bin/surfaceflinger'), (2, 'com.dawncourse.app.macrobenchmark');
                INSERT INTO actual_frame_timeline_slice VALUES
                    (1, 10, NULL, NULL, 100, 10, 'On-time Present'),
                    (1, 11, 0, NULL, 100, 10, 'On-time Present'),
                    (1, 12, 500, NULL, 100, 10, 'On-time Present'),
                    (2, 13, NULL, NULL, 100, 10, 'On-time Present'),
                    (1, 14, NULL, 'unrelated layer', 100, 10, 'On-time Present'),
                    (1, 15, NULL, NULL, 100, 10, 'On-time Present'),
                    (1, 15, 0, NULL, 100, 10, 'On-time Present');
            """)
            rows = db.execute(cte.group(1) + " SELECT display_frame_token FROM display ORDER BY display_frame_token")
            self.assertEqual(rows.fetchall(), [(10,), (11,)])

    def test_mixed_device_contexts_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            first = root / "device-a"
            second = root / "device-b"
            first.mkdir()
            second.mkdir()
            (first / "a-BenchmarkData.json").write_text(
                json.dumps({"context": {"device": "A", "api": 36}, "benchmarks": [benchmark(name) for name in JOURNEYS[:3]]}),
                encoding="utf-8",
            )
            (second / "b-BenchmarkData.json").write_text(
                json.dumps({"context": {"device": "B", "api": 36}, "benchmarks": [benchmark(name) for name in JOURNEYS[3:]]}),
                encoding="utf-8",
            )
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("multiple devices/contexts", completed.stderr)

    def test_empty_context_is_not_accepted_as_a_device_identity(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS], context={})
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("non-empty context", completed.stderr)

    def test_under_sampled_startup_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            results = [benchmark(name) for name in JOURNEYS]
            results[0]["metrics"]["timeToInitialDisplayMs"]["runs"] = [1.0]
            write_results(root, results)
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("at least 100", completed.stderr)

    def test_invalid_trace_is_reported_and_fails_gate_without_synthetic_latency(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            write_results(root, [benchmark(name) for name in JOURNEYS])
            path = root / f"{JOURNEYS[-1]}-DawnStartupEvidence.json"
            evidence = json.loads(path.read_text(encoding="utf-8"))
            evidence["samples"][0] = {"iteration": 1, "invalidReason": "return_presented_frame_absent"}
            path.write_text(json.dumps(evidence), encoding="utf-8")
            completed = run(root)
            self.assertEqual(completed.returncode, 1, completed.stderr)
            summary = json.loads((root / "out.json").read_text(encoding="utf-8"))
            self.assertEqual(summary["status"], "incomplete")
            hot = summary["benchmarks"][-1]["startupEvidence"]
            self.assertEqual(hot["validIterations"], 99)
            self.assertEqual(hot["invalidSamples"], [{"iteration": 1, "reason": "return_presented_frame_absent"}])
            self.assertEqual(hot["timings"]["returnRequestToPresentedFrameMs"], {"sampleCount": 99})

    def test_trace_evidence_from_another_run_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            results = [benchmark(name) for name in JOURNEYS]
            write_results(root, results)
            path = root / f"{JOURNEYS[0]}-DawnStartupEvidence.json"
            evidence = json.loads(path.read_text(encoding="utf-8"))
            evidence["evidenceId"] += 1
            path.write_text(json.dumps(evidence), encoding="utf-8")
            completed = run(root)
            self.assertNotEqual(completed.returncode, 0)
            self.assertIn("belongs to a different benchmark run", completed.stderr)


if __name__ == "__main__":
    unittest.main()
