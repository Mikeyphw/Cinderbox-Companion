import json
import unittest
from pathlib import Path
from cbux08_evidence import EXPECTED, SIZES, analyze, EvidenceError, percentile

class EvidenceGate(unittest.TestCase):
    def fixture(self):
        records = []
        def emit(**row):
            records.append(dict(schema=1, run_id="test-run", **row))
        for (size, metric), n in EXPECTED.items():
            meta = {}
            if metric == "synthetic_scroll_frame":
                n = 120
                meta = dict(refresh_hz=60.0, late_frames=0, deadline_frames=n, metric_callbacks_dropped=0)
            if metric == "synthetic_toggle_compose_commit":
                meta = dict(anchor_unchanged=True)
            values = [1000] * n
            parts = [values[i:i+64] for i in range(0, n, 64)]
            for i, part in enumerate(parts):
                emit(kind="samples", size=size, metric=metric, chunk=i, chunks=len(parts), total=n, values=part)
            emit(kind="metric_end", size=size, metric=metric, total=n, meta=meta)
        for s in SIZES:
            for lane in ("projection", "compose"):
                emit(kind="memory", size=s, lane=lane, pss_kib=100, java_used_bytes=200)
            emit(kind="complete", lane="compose", size=s)
        emit(kind="complete", lane="projection")
        emit(kind="complete", lane="isolated_direct")
        emit(kind="inventory_counters", size=523, lane="isolated_direct_rename", full_display=0,
             scoped_display=0, strict_inventory=0, catalog_inventory=0, direct_manifest_reads=0,
             direct_manifest_bytes=0, parsed_folder_reads=20, scoped_witness_moves=20, prerequisite_witnesses=10)
        return records

    def raw(self, records):
        return "\n".join("INSTRUMENTATION_STATUS: cbux08=" + json.dumps(row) for row in records) + "\nOK (5 tests)\nINSTRUMENTATION_CODE: -1\n"

    def test_nearest_rank_and_never_release_authorization(self):
        self.assertEqual(95, percentile(list(range(1, 101)), 95))
        result = analyze(self.raw(self.fixture()), "test-run")
        self.assertEqual("SYNTHETIC_EVIDENCE_COMPLETE", result["result"])
        self.assertFalse(result["physical_qualification_complete"])
        self.assertFalse(result["release_authorized"])

    def test_missing_mixed_duplicate_and_failed_evidence_rejected(self):
        records = self.fixture()
        for bad in [records[1:], records + [records[0]], [dict(records[0], run_id="old")] + records[1:]]:
            with self.assertRaises(EvidenceError):
                analyze(self.raw(bad), "test-run")
        with self.assertRaises(EvidenceError):
            analyze(self.raw(records).replace("OK (5 tests)", "FAILURES!!!"), "test-run")

    def test_inventory_walk_and_anchor_drift_rejected(self):
        records = self.fixture()
        records[-1]["strict_inventory"] = 1
        with self.assertRaises(EvidenceError):
            analyze(self.raw(records), "test-run")
        records = self.fixture()
        next(r for r in records if r.get("metric") == "synthetic_toggle_compose_commit" and r["kind"] == "metric_end")["meta"]["anchor_unchanged"] = False
        with self.assertRaises(EvidenceError):
            analyze(self.raw(records), "test-run")

    def test_bad_frames_flag_investigation_not_automatic_renderer_switch(self):
        records = self.fixture()
        next(r for r in records if r.get("metric") == "synthetic_scroll_frame" and r["kind"] == "metric_end")["meta"]["late_frames"] = 20
        result = analyze(self.raw(records), "test-run")
        self.assertTrue(result["investigate"])
        self.assertIn("Retain Compose", result["renderer_decision"])

    def test_production_projection_uses_worker_cancellation_and_no_io(self):
        root = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
        vm = (root / "ui/viewmodels/ModManagerViewModel.kt").read_text()
        engine = (root / "ui/viewmodels/LocalLibraryProjection.kt").read_text()
        for marker in ("projectionJob?.cancel()", "context.ensureActive()", "generation != projectionGeneration.get()", "LocalLibraryProjection.project(state, projectionCache)"):
            self.assertIn(marker, vm)
        for forbidden in ("fileManager", "java.io", "dataStore", "android.", "http"):
            self.assertNotIn(forbidden, engine)
        self.assertGreaterEqual(engine.count("checkpoint()"), 5)
        self.assertIn('LocalLibraryTrace.async("CBUX08:physicalDeployment")', vm)
        stage = vm.split("private fun stageWorkspaceGesture", 1)[1].split("fun changeWorkspaceMembership", 1)[0]
        self.assertLess(stage.index("deploymentGestures.withLock"), stage.index("withContext(Dispatchers.Default)"))
        self.assertIn("inventoryWork.strictStart()", (root / "mods/ModFileManager.kt").read_text())

if __name__ == "__main__": unittest.main()
