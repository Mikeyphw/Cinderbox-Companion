"""Validate the exact app wake intent surface, lab exclusion, and dispatch order."""
from pathlib import Path
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[3]
a = "{http://schemas.android.com/apk/res/android}"
t = "{http://schemas.android.com/tools}"
manifest = ET.parse(root / "app/src/main/AndroidManifest.xml").getroot()
activity = next(x for x in manifest.findall("application/activity") if x.get(a+"name")==".MainActivity")
filters = activity.findall("intent-filter")
wake = [f for f in filters if any(x.get(a+"scheme")=="cinderbox-companion" for x in f.findall("data"))]
assert len(wake)==1
assert len(wake[0].findall("data"))==1
assert wake[0].find("data").attrib == {a+"scheme":"cinderbox-companion",a+"host":"userscript",a+"path":"/connect"}
assert {x.get(a+"name") for x in wake[0].findall("category")}=={"android.intent.category.DEFAULT","android.intent.category.BROWSABLE"}
assert wake[0].find("action").get(a+"name")=="android.intent.action.VIEW"
assert any(x.get(a+"scheme")=="nxm" for f in filters for x in f.findall("data"))
lab = ET.parse(root / "app/src/cbnxLab/AndroidManifest.xml").getroot().find("application/activity")
assert lab.get(t+"node")=="replace"
assert len(lab.findall("intent-filter"))==1 and not lab.findall(".//data")
src = (root / "app/src/main/java/com/sdvsync/MainActivity.kt").read_text()
route = src[src.index("private fun handleIncomingIntent"):src.index("private fun handleNxmIntent")]
assert route.index("BuildConfig.CBNX_LAB") < route.index("isUserscriptWakeScheme") < route.index("pendingImportUri")
assert "intent.action == Intent.ACTION_VIEW && UserscriptProbe.isWakeUri" in route
assert "resumeUserscriptBridge(true)" in route and "intent.data = null" in route
resume = src[src.index("private fun resumeUserscriptBridge"):src.index("private fun isUserscriptWakeScheme")]
assert "probe.hasRememberedBrowser(trust)" in resume and "probe.resumeRememberedDownloads" in resume
assert "startBatchDownloads" not in resume and "NxmAdmissionRuntime.submit" not in resume
print("USF10 wake-only manifest, isolated lab, exact dispatch and remembered-only startup PASS")
