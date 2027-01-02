# CBNX isolated lab retirement

The optional isolated synthetic and separate physical device lab APKs have been retired. CI builds and tests the ordinary Companion debug/release variants; the production signed-debug physical acceptance lane remains available. The old lab workflows, lab build types, manifest, and lab-only automated test classes are removed. Historical lab source, tools and qualification documents are retained for provenance only and are not CI entry points. Lab flags remain permanently false in production to preserve existing fail-closed boundaries.

Do not reintroduce lab workflow dispatches, emulator lanes, artifacts, or alternate APK variants. The targeted CI policy verifies the retirement.
