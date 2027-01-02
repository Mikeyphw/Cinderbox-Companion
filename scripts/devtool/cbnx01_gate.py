#!/usr/bin/env python3
"""CB-NX01 source-only gate. Does not certify Nexus authentication or real device delivery."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

def required_tokens(path, tokens):
    src = (ROOT / path).read_text(encoding='utf-8')
    missing = [token for token in tokens if token not in src]
    if missing: raise SystemExit(f'CBNX01_SOURCE_REFUSED:{path}:{missing}')

required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmUriPolicy.kt',
                ['"nxm"', '"stardewvalley"', 'pathPattern.matchEntire', 'MAX_FUTURE_SECONDS', 'params["key"]'])
required_tokens('app/src/main/java/com/sdvsync/mods/api/NexusBrowserHandoff.kt',
                ['?tab=files&file_id=$fileId&nmm=1', 'fun isCanonical(url: String)'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['NxmUriPolicy.parse(uri.toString())', 'NxmAdmissionRuntime.submit(parsed, nexusSource, downloadManager)',
                 'downloadManager.startDownload(url, modName, parsed.modId, "nexus", parsed.fileId, jobId)'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ApprovedModDetailScreen.kt',
                ['cbnx01.browser-handoff', 'NexusBrowserHandoff.createUrl(mod.modId, file.fileId)',
                 'NexusBrowserLauncher.open(context, url)',
                 'onDownloadForReview(file.fileId)'])
required_tokens('app/src/main/java/com/sdvsync/mods/api/NexusBrowserLauncher.kt',
                ['io.github.forkmaintainers.iceraven', 'org.mozilla.firefox',
                 'org.mozilla.firefox_beta', 'Intent.ACTION_VIEW', 'NexusBrowserHandoff.isCanonical(url)'])
required_tokens('app/src/main/java/com/sdvsync/ui/viewmodels/ModDetailViewModel.kt',
                ['mapDownloadError(e.message, fileId)', 'NexusBrowserHandoff.createUrl(modId, fileId)'])
required_tokens('app/src/main/java/com/sdvsync/mods/ModDownloadManager.kt',
                ['@Synchronized', 'ModDownloadService.start(', 'fileId: String = ""'])
required_tokens('app/src/main/java/com/sdvsync/mods/ModDownloadService.kt',
                ['ModReviewQueue(filesDir).enqueue(', 'fileManager.installRequestedArchive(tmp, item.source, item.modId, item.fileId, authorizedScope,',
                 'fileManager.requireDirectMutationAllowed()', 'RequestedArchiveOutcome.Deferred',
                 'ModDownloadPreferences.requiresApproval(this)'])
required_tokens('app/src/main/java/com/sdvsync/mods/ModFileManager.kt',
                ['val plan = prepareArchivePlan(zipFile, temporary, mode, "", emptyMap())',
                 'AutomaticArchivePolicy.check(preview, plan.inventory, source, modId,',
                 'updates.verify(plan.inventory, source, modId, fileId, preview)',
                 'check(workspaceDeploymentScope() == expectedScope)',
                 'val installed = commitArchivePlan(plan, stopped = false)',
                 'updates.recordCommitted(source, modId, fileId, preview, installed)',
                 'RequestedArchiveOutcome.Installed(installed)'])
required_tokens('app/src/test/java/com/sdvsync/mods/api/CbNx01HandoffTest.kt',
                ['selectedModAndFileRemainInBrowserHandoff', 'onlyValidNxmMayStartDownload'])
# Q01 HF02 ID navigation: source-only contract; Kotlin JVM tests verify parsing.
required_tokens('app/src/main/java/com/sdvsync/mods/api/NexusIdJumpPolicy.kt',
                ['object NexusIdJumpPolicy', 'positiveId.matches', 'fileId'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ApprovedModsScreen.kt',
                ['cbnx01.mods.open-by-id', 'cbnx01.id-lookup.mod',
                 'cbnx01.id-lookup.file', 'onOpenExactNexusSelection(target.modId, target.fileId)'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ApprovedModDetailScreen.kt',
                ['cbnx01.id-lookup.result', 'cbnx01.detail.file-id-filter',
                 'visibleFiles', 'cbnx01.id-lookup.browser', 'File ID: ${file.fileId}'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['route = "mod_detail/{modId}/{source}"',
                 'onOpenExactNexusSelection = { modId, fileId ->',
                 '.getStateFlow("cbnx01_selected_file_id", "").collectAsState()',
                 '?.set("cbnx01_selected_file_id", fileId)'])
# Q01 HF04 physical intent receipt: no URL, token, key or query parameter is logged.
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt', [
    'private const val NXM_DIAG_TAG = "CBNX01_NXM_RX"',
    '"NXM_RECEIVED_VIEW"', '"NXM_PARSE_REJECTED"', '"NXM_PARSE_ACCEPTED"',
    'event = { event -> Log.i(NXM_DIAG_TAG, event.name) }'])
required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmAdmissionDrain.kt', [
    'NXM_URL_RESOLUTION_STARTED', 'NXM_RESOLUTION_OR_DOWNLOAD_FAILURE',
    'NXM_MANAGER_RETURNED_NOT_STAGED_PROOF', 'queue.next()', 'queue.finish(parsed, message)'])
print('CBNX01_Q01_HF02_DIRECT_ID_NAVIGATION_SOURCE_PASS')
print('CBNX01_CINDERBOX_SOURCE_PASS_RUNTIME_NOT_QUALIFIED')


# CB-US01: upstream userscript interop is source-checked; no real browser qualification.
required_tokens('app/src/main/java/com/sdvsync/mods/api/NexusBrowserHandoff.kt',
                ['&file_id=$fileId&nmm=1'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['if (intent.action != Intent.ACTION_VIEW)', 'intent.data = null'])
required_tokens('app/src/main/java/com/sdvsync/mods/api/NexusModSource.kt',
                ['.addQueryParameter("key", nxmKey)', '.addQueryParameter("expires", nxmExpires)'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/SettingsScreen.kt',
                ['cbus01.userscript.guide', 'bounded session queue', 'not required for standard NXM links'])
print('CBUS01_STAGED_INTEROP_SOURCE_PASS')

# US02: FIFO, exact identity, bounded capacity, and atomic worker handoff.
required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmAdmissionQueue.kt',
                ['@Synchronized fun offer', '@Synchronized fun next', '@Synchronized fun finish',
                 'pending.removeFirst()', 'running = false', 'Offer.DUPLICATE', 'Offer.FULL',
                 'Snapshot(pending.map(::identity)'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['NXM_ADMISSION_DUPLICATE', 'NXM_ADMISSION_FULL',
                 'NXM_ADMISSION_QUEUED', 'check(!BuildConfig.CBNX_LAB)'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ModDownloadsScreen.kt',
                ['cbus02.downloads.admission', 'NxmAdmissionRuntime.state.collectAsState()'])
print('CBUS02_BOUNDED_ADMISSION_SOURCE_PASS')

# US03: credential-free durable intent record precedes dispatch, exact native ID correlation.
required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmRecoveryLedger.kt',
                ['put("id", row.id).put("modId", row.modId)', 'put("fileId", row.fileId).put("phase", row.phase.name)',
                 '.commit()', 'NxmRecoveryPolicy.reconcile(rows, native.list())', 'Phase.DISPATCHING'])
required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmRecoveryPolicy.kt',
                ['it.id == row.id', 'it.source == "nexus"', 'it.modId == row.modId', 'it.fileId == row.fileId',
                 'Phase.VERIFY_REQUIRED', 'Phase.REAUTH_REQUIRED'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['queue.offer(parsed) { ledger?.begin(parsed.modId, parsed.fileId) == true }',
                 'ledger?.prepareDispatch(parsed.modId, parsed.fileId)',
                 'ledger?.complete(parsed.modId, parsed.fileId, receipt)'])
required_tokens('app/src/main/java/com/sdvsync/mods/ModDownloadJournal.kt',
                ['requestedJobId ?: UUID.randomUUID().toString()', 'rows.any { it.id == id }'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ModDownloadsScreen.kt',
                ['NxmRecoveryPolicy.exactReceipt(row, records)', 'cbus03.recovery.retry-exact',
                 'NexusBrowserHandoff.createUrl(row.modId, row.fileId)'])
print('CBUS03_DURABLE_RECOVERY_SOURCE_PASS')

# US05: standard route must not depend on extension state; LAB remains isolated.
required_tokens('app/src/main/java/com/sdvsync/mods/NexusPairingBridge.kt',
                ['MutableStateFlow(false)', 'check(BuildConfig.CBNX_LAB || legacyOptIn.value)', 'if (!enabled) stopLocked()'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/SettingsScreen.kt',
                ['cbus05.legacy.toggle', 'if (BuildConfig.CBNX_LAB || legacyEnabled)'])
required_tokens('app/src/main/java/com/sdvsync/ui/screens/ModDownloadsScreen.kt',
                ['LaunchedEffect(showLegacy, toolsOpen)', 'while (showLegacy && toolsOpen)', 'if (showLegacy) Column'])
assert 'cinderbox_' not in (ROOT / 'app/src/main/java/com/sdvsync/mods/api/NexusBrowserHandoff.kt').read_text()
print('CBUS05_STANDARD_DEFAULT_SOURCE_PASS_PHYSICAL_RETIREMENT_PENDING')

# US04: exercise the CPU-only verifier on every existing handoff source gate.
import subprocess
import sys
subprocess.run([sys.executable, '-B', '-m', 'unittest', 'discover',
                '-s', str(ROOT / 'scripts/devtool'), '-p', 'test_cbus04_physical_acceptance.py'], check=True)
print('CBUS04_SYNTHETIC_EVIDENCE_GATE_PASS_PHYSICAL_PENDING')

# US06: same worker used by runtime and offline acceptance; expiry before network and dispatch.
required_tokens('app/src/main/java/com/sdvsync/mods/api/NxmAdmissionDrain.kt',
                ['NXM_ADMISSION_EXPIRED', 'if (expired(parsed))', 'if (jobId == null)',
                 'complete(parsed, receipt)', 'NXM_RECOVERY_COMPLETION_FAILED', 'queue.finish(parsed, message)'])
required_tokens('app/src/main/java/com/sdvsync/MainActivity.kt',
                ['NxmAdmissionDrain(', 'prepareDispatch = { parsed ->', 'dispatch = { parsed, resolved, jobId ->'])
worker = (ROOT / 'app/src/main/java/com/sdvsync/mods/api/NxmAdmissionDrain.kt').read_text()
assert worker.count('if (expired(parsed))') == 3
assert worker.index('val resolved = resolve(parsed)') < worker.index('val jobId = prepareDispatch(parsed)') < worker.index('val admission = dispatch(parsed, resolved, jobId)')
print('CBUS06_SHARED_DRAIN_SOURCE_PASS_RUNTIME_PENDING')
