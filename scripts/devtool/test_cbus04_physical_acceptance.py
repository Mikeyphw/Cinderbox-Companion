import copy
import unittest
import xml.etree.ElementTree as ET
import json
from cbus04_physical_acceptance import SCRIPT_SHA, parse_prefs, project, qualify, exact_targets


class PhysicalEvidenceTest(unittest.TestCase):
    def fixture(self):
        before = dict(schema=1, source="a"*40, apk="b"*64, device="c"*64,
                      browser="org.mozilla.firefox", browserVersion="123", script=SCRIPT_SHA,
                      targets=[["123", "456"], ["123", "457"]], captured=100,
                      ledger=[], jobs=[])
        after = copy.deepcopy(before)
        for i, file in enumerate(("456", "457"), 1):
            identity = dict(id="00000000-0000-4000-8000-00000000000"+str(i),
                            modId="123", fileId=file)
            after["ledger"].append(dict(identity, phase="RECORDED"))
            after["jobs"].append(dict(identity, source="nexus", status="QUEUED"))
        after["captured"] = 200
        return before, after

    def test_fresh_exact_pair(self):
        b, a = self.fixture()
        result = qualify(b, a)
        self.assertEqual(result["status"], "NATIVE_ADMISSION_OBSERVED")
        self.assertEqual(len(result["proof"]), 2)
        self.assertFalse(result["installationQualified"])

    def test_reject_stale_or_mismatched(self):
        for mutation in (
            lambda b,a: b["jobs"].append(a["jobs"][0]),
            lambda b,a: a["jobs"][0].update(fileId="999"),
            lambda b,a: a["ledger"][0].update(phase="VERIFY_REQUIRED"),
            lambda b,a: a["jobs"].pop(),
            lambda b,a: a["jobs"].append(a["jobs"][0]),
            lambda b,a: a.update(apk="d"*64),
            lambda b,a: a.update(source="e"*40),
            lambda b,a: a.update(device="f"*64),
            lambda b,a: a.update(browserVersion="456"),
            lambda b,a: a.update(captured=8000),
            lambda b,a: a.update(targets=[["123","999"], ["123","457"]]),
        ):
            b,a = self.fixture()
            mutation(b,a)
            with self.assertRaises(ValueError):
                qualify(b,a)

    def test_projection_drops_private_fields(self):
        _, a = self.fixture()
        a["jobs"][0].update(name="PRIVATE", detail="PRIVATE", unknown="PRIVATE")
        self.assertNotIn("PRIVATE", json.dumps(project(a["ledger"], a["jobs"])))
        a["ledger"][0]["key"] = "SECRET"
        with self.assertRaises(ValueError):
            project(a["ledger"], a["jobs"])

    def test_xml_strict_and_bounded(self):
        root = ET.Element("map")
        ET.SubElement(root, "string", name="rows").text = '[]'
        self.assertEqual(parse_prefs(ET.tostring(root), "rows", 64), [])
        for raw in (b'<map><string name="rows">[{"id":1,"id":2}]</string></map>',
                    b'<!DOCTYPE map><map/>', b'<map/>', b'x'*262145):
            with self.assertRaises(ValueError):
                parse_prefs(raw, "rows", 64)

    def test_targets_distinct(self):
        for values in (["1:2"], ["1:2","1:2"], ["1:2","0:3"]):
            with self.assertRaises(ValueError):
                exact_targets(values)
