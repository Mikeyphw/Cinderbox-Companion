"""Fail-closed evidence and read-only probe tests; no Android required."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import cbux10_qualification as q

def kit():
    return dict(schema=1, kind="cbux10-debug-kit", repository=q.REPO,
                source="a"*40, run_id="123", app_sha256="b"*64, test_sha256="c"*64,
                provenance_sha256="d"*64, signer_sha256="e"*64, **q.FALSE_FLAGS)

class ReceiptTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.kit = kit()
        self.packet = q.template(self.kit, "run", ["direct"])

    def ref(self, filename, data):
        path = self.dir / filename
        path.write_text(json.dumps(data) if isinstance(data, dict) else data)
        return {"file": filename, "sha256": q.digest(path)}

    def complete(self):
        p = self.packet
        p["prior_apk_sha256"] = "f"*64
        p["operator_attests_real_device_and_disposable_backups"] = True
        probe = dict(schema=1, kind="cbux10-readonly-probe", session="run", source=self.kit["source"],
                     app_sha256=self.kit["app_sha256"], test_sha256=self.kit["test_sha256"],
                     device_key="1"*64, api=36, emulator_indicators=False, **q.FALSE_FLAGS)
        p["before_probe"] = self.ref("before.json", dict(probe, utc="2026-12-29T12:00:00+00:00"))
        p["after_probe"] = self.ref("after.json", dict(probe, utc="2026-12-29T13:00:00+00:00"))
        for i, scenario in enumerate(p["scenarios"]):
            scenario.update(result="pass", evidence=self.ref(f"scenario-{i}.txt", f"observation {i}"))
        for i in range(2):
            run = dict(provider="direct", run_id=f"physical-{i}", session="run", source=self.kit["source"],
                       app_sha256=self.kit["app_sha256"], device_key=probe["device_key"], mod_count=523,
                       trace=self.ref(f"trace-{i}.pftrace", f"trace {i}"),
                       samples_us={metric: [1000]*30 for metric in q.METRICS},
                       warm_toggle_scan_delta={k: 0 for k in q.COUNTERS},
                       frames=150, late_frames=1, lost_frame_callbacks=0, refresh_hz=60, pss_kib=200,
                       peak_pss_kib=300, read_bytes=100, write_bytes=100, thermal="nominal", battery_percent=75)
            p["performance"].append(self.ref(f"performance-{i}.json", run))
            p["synthetic"].append(dict(run_id=f"synthetic-{i}", raw=self.ref(f"synthetic-{i}.txt", f"raw {i}")))
        return p

    def assess(self, packet=None):
        with patch.object(q, "analyze", return_value={"investigate": []}):
            return q.assess(self.kit, self.packet if packet is None else packet, self.dir, ["direct"])

    def test_complete_only_ready_for_human_review(self):
        result = self.assess(self.complete())
        self.assertEqual(result["result"], "REVIEW_REQUIRED")
        self.assertEqual(result["scenario_count"], len(q.SCENARIOS))
        self.assertEqual(len(result["physical_runs"]), 2)
        self.assertTrue(result["operator_evidence_not_independently_authenticated"])
        for k in q.FALSE_FLAGS:
            self.assertIs(result[k], False)

    def test_template_is_not_evidence(self):
        with self.assertRaises(q.Refused):
            self.assess()

    def test_mismatched_or_tampered_artifacts(self):
        self.complete()
        (self.dir / "scenario-0.txt").write_text("tampered")
        with self.assertRaises(q.Refused):
            self.assess()

    def test_bad_provider_or_forged_release_flag(self):
        self.complete()
        for change in ({"providers": ["shizuku"]}, {"release_authorized": True}, {"source": "3"*40}):
            with self.subTest(change=change), self.assertRaises(q.Refused):
                self.assess(dict(self.packet, **change))

    def test_missing_failed_or_duplicate_scenario(self):
        self.complete()
        rows = self.packet["scenarios"]
        for bad in (rows[:-1], rows + [rows[0]], [dict(rows[0], result="fail")] + rows[1:]):
            with self.assertRaises(q.Refused):
                self.assess(dict(self.packet, scenarios=bad))

    def test_missing_repeat_or_unsafe_evidence_path(self):
        self.complete()
        for bad in (dict(self.packet, performance=self.packet["performance"][:1]),
                    dict(self.packet, before_probe={"file":"../before.json", "sha256":"1"*64})):
            with self.assertRaises(q.Refused):
                self.assess(bad)

    def test_performance_budget_and_scan_regression(self):
        self.complete()
        run = q.load(self.dir / "performance-0.json")
        run["samples_us"]["toggle_visible"] = [60000]*30
        self.packet["performance"][0] = self.ref("changed-run.json", run)
        self.assertEqual(self.assess()["result"], "INVESTIGATION_REQUIRED")
        run["warm_toggle_scan_delta"]["full_display"] = 1
        self.packet["performance"][0] = self.ref("scan-run.json", run)
        with self.assertRaises(q.Refused):
            self.assess()

    def test_duplicate_json_and_no_overwrite(self):
        path = self.dir / "bad.json"
        path.write_text('{"x": 1, "x": 2}')
        with self.assertRaises(q.Refused):
            q.load(path)
        with self.assertRaises(FileExistsError):
            q.save(path, {})

    def test_probe_rejects_emulator_or_wrong_apk(self):
        with self.assertRaises(q.Refused):
            q.probe(self.kit, "emulator-5554", "run")
        with patch.object(q, "adb", side_effect=["device", "36", "0", "0"]), \
             patch.object(q, "installed_digest", side_effect=["0"*64, "c"*64]):
            with self.assertRaises(q.Refused):
                q.probe(self.kit, "serial", "run")

    def test_probe_is_read_only_and_exact(self):
        with patch.object(q, "adb", side_effect=["device", "36", "", "0",
                                                "package:/data/app/base.apk", "b"*64+"  /data/app/base.apk",
                                                "package:/data/app/test.apk", "c"*64+"  /data/app/test.apk"]) as adb:
            row = q.probe(self.kit, "serial", "run")
        self.assertEqual(row["api"], 36)
        self.assertNotIn("serial", row)
        self.assertTrue(all(not any(s in call.args for s in ("install", "uninstall", "root", "clear")) for call in adb.call_args_list))

if __name__ == "__main__":
    unittest.main()
