package com.sdvsync

import android.content.Intent
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.sdvsync.mods.ModDownloadManager
import com.sdvsync.mods.UserscriptProbe
import com.sdvsync.mods.UserscriptNativeAdmission
import java.io.File
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.api.NxmUriPolicy
import com.sdvsync.mods.api.NxmAdmissionQueue
import com.sdvsync.mods.api.NxmAdmissionDrain
import com.sdvsync.mods.api.NxmRecoveryLedger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.SupervisorJob
import com.sdvsync.steam.SteamAuthenticator
import com.sdvsync.steam.SteamBackgroundService
import com.sdvsync.steam.SteamClientManager
import com.sdvsync.steam.ConnectionState
import com.sdvsync.ui.components.AppUpdateDialog
import com.sdvsync.ui.components.CinderboxMigrationDialog
import com.sdvsync.ui.screens.BackupListScreen
import com.sdvsync.ui.screens.DashboardScreen
import com.sdvsync.ui.screens.ApprovedSavesScreen
import com.sdvsync.ui.screens.AdvancedLoadoutsDialog
import com.sdvsync.ui.viewmodels.DashboardViewModel
import com.sdvsync.ui.viewmodels.BackupListViewModel
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import com.sdvsync.ui.screens.ApprovedSaveDeepScreen
import com.sdvsync.ui.screens.SaveDeepArea
import com.sdvsync.ui.screens.GameDownloadScreen
import com.sdvsync.ui.screens.ApprovedGameScreen
import com.sdvsync.ui.screens.HomeScreen
import com.sdvsync.ui.screens.InstallationHealthScreen
import com.sdvsync.ui.screens.InstalledModDetailScreen
import com.sdvsync.ui.screens.LoginScreen
import com.sdvsync.ui.screens.ModBrowseScreen
import com.sdvsync.ui.screens.ApprovedModDetailScreen
import com.sdvsync.ui.screens.ModDetailScreen
import com.sdvsync.ui.screens.ModManagerScreen
import com.sdvsync.ui.screens.ModDownloadsScreen
import com.sdvsync.ui.screens.ApprovedModsScreen
import com.sdvsync.ui.screens.ApprovedDiscoverScreen
import com.sdvsync.ui.screens.OperationCenterScreen
import com.sdvsync.diagnostics.OperationDestination
import com.sdvsync.ui.screens.SaveViewerScreen
import com.sdvsync.ui.screens.SettingsScreen
import com.sdvsync.ui.screens.ApprovedMoreScreen
import com.sdvsync.ui.screens.ApprovedDeepStatusScreen
import com.sdvsync.ui.screens.ApprovedGameDeepScreen
import com.sdvsync.ui.screens.ApprovedProfileDetailScreen
import com.sdvsync.ui.screens.DeepGameArea
import com.sdvsync.ui.screens.DeepStatusArea
import com.sdvsync.ui.screens.ApprovedMoreInfoScreen
import com.sdvsync.ui.screens.SteamDiagnosticsScreen
import com.sdvsync.ui.policy.DeveloperFeaturePolicy
import com.sdvsync.ui.policy.Workspace
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.policy.PrimaryNavigationPolicy
import com.sdvsync.ui.policy.WorkspaceNavigationPolicy
import com.sdvsync.ui.components.PrimaryTopBar
import com.sdvsync.ui.components.PrimaryBottomBar
import com.sdvsync.ui.screens.WorkspaceHealthScreen
import com.sdvsync.ui.screens.WorkspaceSaveBackupsScreen
import com.sdvsync.ui.screens.WorkspaceSteamAccountScreen
import com.sdvsync.ui.screens.WorkspaceModBackupsScreen
import com.sdvsync.ui.screens.WorkspaceCollectionsScreen
import com.sdvsync.ui.screens.SyncDetailScreen
import com.sdvsync.ui.screens.SyncLogScreen
import com.sdvsync.ui.theme.AppearancePreferences
import com.sdvsync.ui.theme.AppearanceSettings
import com.sdvsync.ui.theme.SdvSyncTheme
import com.sdvsync.ui.viewmodels.AppUpdateViewModel
import com.sdvsync.ui.viewmodels.CinderboxMigrationViewModel
import com.sdvsync.ui.viewmodels.InstalledModDetailViewModel
import com.sdvsync.ui.viewmodels.ModBrowseViewModel
import com.sdvsync.ui.viewmodels.ModDetailViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class MainActivity : ComponentActivity() {
    private var openDownloadsRequested by mutableStateOf(false)
    private var openConsoleRequested by mutableStateOf(false)
    private var openOperationsRequested by mutableStateOf(false)
    private var archiveImports by mutableStateOf<List<android.net.Uri>>(emptyList())
    private var archiveShareNotice by mutableStateOf<String?>(null)
    private var nxmNotice by mutableStateOf<String?>(null)
    private var highlightedDownloadJobId by mutableStateOf<String?>(null)

    private val nexusSource: NexusModSource by inject()
    private val downloadManager: ModDownloadManager by inject()
    private val steamAuthenticator: SteamAuthenticator by inject()
    private val steamClientManager: SteamClientManager by inject()

    /** URI from an incoming .sdvsync file intent, consumed by the DashboardScreen. */
    var pendingImportUri: android.net.Uri? = null
        private set

    fun consumePendingImportUri(): android.net.Uri? {
        val uri = pendingImportUri
        pendingImportUri = null
        return uri
    }

    override fun onResume() {
        super.onResume()
        resumeUserscriptBridge(false)
    }

    private fun resumeUserscriptBridge(wake: Boolean) {
        if (BuildConfig.CBNX_LAB) return
        lifecycleScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val trust = File(noBackupFilesDir, "userscript-trusted-browser-v1")
                    val probe = UserscriptProbe.INSTANCE
                    if (!probe.hasRememberedBrowser(trust)) false
                    else {
                        probe.resumeRememberedDownloads(File(filesDir, "userscript-batches-v1"),
                            File(filesDir, "userscript-batch-runs-v1"),
                            UserscriptNativeAdmission(applicationContext, nexusSource, downloadManager), trust)
                        probe.snapshot().let { it.listening && it.remembered }
                    }
                }
            }
            if (result.isFailure) Log.w(NXM_DIAG_TAG, "USF10_RECONNECT_UNAVAILABLE")
            if (wake) nxmNotice = when {
                result.isFailure -> "Cinderbox connection unavailable. Check Settings."
                result.getOrDefault(false) -> "Browser connection ready. Return to Nexus to continue."
                else -> "Enable direct connection in Cinderbox Settings once."
            }
        }
    }

    private fun isUserscriptWakeScheme(intent: Intent?): Boolean =
        intent?.data?.scheme.equals("cinderbox-companion", ignoreCase = true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        openDownloadsRequested = !isUserscriptWakeScheme(intent) && intent?.getBooleanExtra("cinderbox_open_downloads", false) == true
        highlightedDownloadJobId = if (isUserscriptWakeScheme(intent)) null else intent?.getStringExtra("cinderbox_download_job_id")
        consumeConsoleShortcut(intent)
        openOperationsRequested = intent?.getBooleanExtra("cinderbox_open_operations",false) == true
        handleIncomingIntent(intent)
        // Only launch a foreground service from a STARTED (visible) Activity.
        // The service remains active while the app is backgrounded and until logout/opt-out.
        if (!BuildConfig.CBNX_LAB) lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                steamClientManager.connectionState.collect { state ->
                    if (state == ConnectionState.LOGGED_IN) {
                        SteamBackgroundService.start(this@MainActivity)
                    }
                }
            }
        }
        setContent {
            // A real download must be visible from both an external NXM link and a notification.
            SdvSyncTheme {
                val navController = rememberNavController()
                val snackbar = remember { SnackbarHostState() }
                val archiveModel: ModManagerViewModel = koinViewModel(viewModelStoreOwner = this@MainActivity, key = "incoming-archive")
                val archiveState by archiveModel.state.collectAsState()
                val importRunning by archiveModel.persistentImportRunning.collectAsState()
                LaunchedEffect(Unit) {
                    if (!BuildConfig.CBNX_LAB && archiveImports.isEmpty()) archiveModel.recoverImportOnStartup()
                }
                val importQueueRevision by com.sdvsync.mods.ModReviewQueue.revision.collectAsState()
                LaunchedEffect(importQueueRevision, importRunning) {
                    if (!BuildConfig.CBNX_LAB && !importRunning && archiveImports.isEmpty())
                        archiveModel.recoverImportWhenQueueHasRoom()
                }
                LaunchedEffect(archiveImports, archiveState.isImportingArchive, importRunning, archiveState.isApplyingReview) {
                    if (archiveImports.isNotEmpty() && !archiveState.isImportingArchive && !importRunning) {
                        val selected = archiveImports
                        if (archiveModel.importSharedArchives(selected)) {
                            archiveImports = archiveImports.filterNot { it in selected }
                            navController.openWorkspaceGlobal("download_queue")
                        }
                    }
                }
                LaunchedEffect(archiveShareNotice) {
                    archiveShareNotice?.let { snackbar.showSnackbar(it); archiveShareNotice = null }
                }
                LaunchedEffect(archiveState.importMessage) {
                    archiveState.importMessage?.let { message ->
                        snackbar.showSnackbar(message)
                        archiveModel.clearImportMessage()
                    }
                }
                LaunchedEffect(openOperationsRequested) {
                    if (openOperationsRequested) {
                        navController.openWorkspaceGlobal("operation_center")
                        openOperationsRequested = false
                    }
                }
                Box(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background)) {
                    SdvSyncNavGraph(navController, highlightedDownloadJobId)
                    SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
                    if (BuildConfig.CBNX_LAB) Text(
                        text = "CINDERBOX LAB - PRIVATE GAME DATA",
                        modifier = Modifier.align(Alignment.TopCenter)
                            .testTag("cbnx06.lab.persistent-banner"),
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall
                    )
                }
                LaunchedEffect(openDownloadsRequested) {
                    if (openDownloadsRequested) {
                        navController.openWorkspaceGlobal("download_queue")
                        openDownloadsRequested = false
                    }
                }
                LaunchedEffect(openConsoleRequested) {
                    if (openConsoleRequested) {
                        if (navController.currentDestination?.route != "main" &&
                            !navController.popBackStack("main", inclusive = false)) navController.navigate("main")
                        navController.currentBackStackEntry?.savedStateHandle?.set("switchToTab", PrimaryNavigationPolicy.CONSOLE)
                        openConsoleRequested = false
                    }
                }
                LaunchedEffect(nxmNotice) {
                    nxmNotice?.let { message ->
                        // Do not clear the LaunchedEffect key before the suspending
                        // snackbar call: doing so cancels it before feedback appears.
                        snackbar.showSnackbar(message)
                        if (nxmNotice == message) nxmNotice = null
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!BuildConfig.CBNX_LAB) steamAuthenticator.onAppForeground()
    }

    override fun onStop() {
        if (!BuildConfig.CBNX_LAB) steamAuthenticator.onAppBackground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!isUserscriptWakeScheme(intent) && intent.getBooleanExtra("cinderbox_open_downloads", false)) {
            highlightedDownloadJobId = intent.getStringExtra("cinderbox_download_job_id")
            openDownloadsRequested = true
        }
        consumeConsoleShortcut(intent)
        openOperationsRequested = intent.getBooleanExtra("cinderbox_open_operations",false)
        handleIncomingIntent(intent)
    }

    private fun consumeConsoleShortcut(intent: Intent?) {
        if (!BuildConfig.CBNX_LAB && intent?.getBooleanExtra(com.sdvsync.console.ConsoleShortcutActivity.EXTRA_OPEN_CONSOLE, false) == true) {
            // This extra grants read-only navigation, never overlay start or command authority.
            intent.removeExtra(com.sdvsync.console.ConsoleShortcutActivity.EXTRA_OPEN_CONSOLE)
            openConsoleRequested = true
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (!BuildConfig.CBNX_LAB && intent.action in setOf(Intent.ACTION_SEND,Intent.ACTION_SEND_MULTIPLE)) {
            @Suppress("DEPRECATION")
            val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty()
                else listOfNotNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
            val clipped = intent.clipData?.let { data ->
                if (data.itemCount > 24) emptyList() else (0 until data.itemCount).mapNotNull { data.getItemAt(it).uri }
            }.orEmpty()
            val candidates = (streams + clipped).filter { it.scheme == "content" }.distinct()
            val combined = (archiveImports + candidates).distinct()
            if (candidates.isNotEmpty() && combined.size <= 24 && (intent.clipData?.itemCount ?: 0) <= 24) {
                archiveImports = combined
            } else archiveShareNotice = "Choose up to 24 downloaded archives using the Downloads import picker."
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.clipData = null
            return
        }
        // Even explicit VIEW intents are not Nexus install authority in the lab.
        if (BuildConfig.CBNX_LAB && intent.action == Intent.ACTION_VIEW) {
            intent.data = null
            return
        }
        val uri = intent.data
        if (isUserscriptWakeScheme(intent)) {
            // Consume every variant; malformed wake links never become imports or Nexus requests.
            intent.data = null
            if (intent.action == Intent.ACTION_VIEW && UserscriptProbe.isWakeUri(uri?.toString()))
                resumeUserscriptBridge(true)
            return
        }
        if (uri?.scheme.equals("nxm", ignoreCase = true)) {
            // Safe physical-device witness; never log uri.toString(), auth keys, or URLs.
            Log.i(NXM_DIAG_TAG, if (intent.action == Intent.ACTION_VIEW)
                "NXM_RECEIVED_VIEW" else "NXM_RECEIVED_OTHER_ACTION")
        }
        if (uri != null && intent.action == Intent.ACTION_VIEW && uri.scheme != "nxm") {
            val type = intent.type.orEmpty().lowercase(java.util.Locale.ROOT)
            val name = runCatching {
                contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            if (uri.scheme == "content" && !name.endsWith(".sdvsync",true) &&
                (com.sdvsync.mods.BatchArchiveImport.isArchive(name) || type in setOf("application/zip",
                    "application/x-zip-compressed","application/x-7z-compressed","application/vnd.rar","application/x-rar-compressed"))) {
                if (archiveImports.size < 24 || uri in archiveImports) archiveImports = (archiveImports + uri).distinct()
                else archiveShareNotice = "Choose up to 24 downloaded archives at a time."
            } else pendingImportUri = uri
            intent.data = null
            return
        }
        handleNxmIntent(intent)
    }

    private fun handleNxmIntent(intent: Intent?) {
        if (BuildConfig.CBNX_LAB) { intent?.data = null; return }
        val uri = intent?.data ?: return
        if (uri.scheme != "nxm") return
        // Only a browser/mod-manager VIEW handoff may request a native download.
        if (intent.action != Intent.ACTION_VIEW) {
            intent.data = null
            return
        }

        val parsed = NxmUriPolicy.parse(uri.toString())
        Log.i(NXM_DIAG_TAG, if (parsed == null) "NXM_PARSE_REJECTED" else "NXM_PARSE_ACCEPTED")
        if (parsed == null) {
            nxmNotice = "Invalid or expired Nexus download link"
            Toast.makeText(this, getString(R.string.nxm_invalid_link), Toast.LENGTH_SHORT).show()
            intent?.data = null
            return
        }

        // Clear the incoming credential-bearing URI before asynchronous work.
        intent.data = null
        openDownloadsRequested = true
        val result = NxmAdmissionRuntime.submit(parsed, nexusSource, downloadManager)
        val message = when (result) {
            NxmAdmissionQueue.Offer.START_WORKER, NxmAdmissionQueue.Offer.QUEUED ->
                "Nexus request received; awaiting native admission."
            NxmAdmissionQueue.Offer.DUPLICATE -> "That exact file is already awaiting admission."
            NxmAdmissionQueue.Offer.FULL -> "Browser admission queue is full. Retry this file later."
            NxmAdmissionQueue.Offer.TRACKING_REFUSED -> "Request tracking unavailable or requires attention. Check Downloads."
        }
        nxmNotice = message
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

}

// Redacted, fixed-code Android log tag. Do not include URI data or auth credentials.
private const val NXM_DIAG_TAG = "CBNX01_NXM_RX"

/** Process-local credential queue: no Activity reference, no credential persistence, one resolver. */
internal object NxmAdmissionRuntime {
    private val queue = NxmAdmissionQueue()
    val state = queue.state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableRecovery = MutableStateFlow(NxmRecoveryLedger.Snapshot())
    val recoveryState = mutableRecovery.asStateFlow()
    private var ledger: NxmRecoveryLedger? = null
    // Fixed reason codes only; no URL, key, provider response or exception text is retained.
    private val batchFailures = LinkedHashMap<String, String>()
    private val batchJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var providerCooldownUntil = 0L

    @Synchronized fun batchFailure(jobId: String): String? = batchFailures[jobId]
    fun providerCoolingDown(): Boolean = android.os.SystemClock.elapsedRealtime() < providerCooldownUntil
    @Synchronized private fun rememberFailure(parsed: NxmUriPolicy.Request, reason: String) {
        val row = recoveryState.value.rows.singleOrNull { it.modId == parsed.modId && it.fileId == parsed.fileId }
        if (row != null) {
            batchFailures[row.id] = reason
            while (batchFailures.size > 128) batchFailures.remove(batchFailures.keys.first())
        }
        if (reason == "RATE_LIMITED") providerCooldownUntil = android.os.SystemClock.elapsedRealtime() + 30_000L
    }

    fun initialize(context: Context) {
        check(!BuildConfig.CBNX_LAB)
        check(ledger == null)
        ledger = runCatching { NxmRecoveryLedger(context.applicationContext, mutableRecovery) }.getOrNull()
    }

    fun dismissRecovery(id: String): Boolean = ledger?.dismiss(id) == true

    fun submit(parsed: NxmUriPolicy.Request, nexusSource: NexusModSource,
               downloadManager: ModDownloadManager, requestedJobId: String? = null): NxmAdmissionQueue.Offer {
        check(!BuildConfig.CBNX_LAB)
        val result = if (requestedJobId == null) queue.offer(parsed) { ledger?.begin(parsed.modId, parsed.fileId) == true }
        else queue.offer(parsed) {
            val accepted = ledger?.begin(parsed.modId, parsed.fileId, requestedJobId) == true
            if (accepted) batchJobs.add(requestedJobId)
            accepted
        }
        when (result) {
            NxmAdmissionQueue.Offer.START_WORKER -> scope.launch {
                drain(nexusSource, downloadManager)
            }
            NxmAdmissionQueue.Offer.QUEUED -> Log.i(NXM_DIAG_TAG, "NXM_ADMISSION_QUEUED")
            NxmAdmissionQueue.Offer.DUPLICATE -> Log.i(NXM_DIAG_TAG, "NXM_ADMISSION_DUPLICATE")
            NxmAdmissionQueue.Offer.FULL -> Log.i(NXM_DIAG_TAG, "NXM_ADMISSION_FULL")
            NxmAdmissionQueue.Offer.TRACKING_REFUSED -> Log.i(NXM_DIAG_TAG, "NXM_ADMISSION_TRACKING_REFUSED")
        }
        return result
    }

    private suspend fun drain(nexusSource: NexusModSource, downloadManager: ModDownloadManager) {
        NxmAdmissionDrain(
            queue = queue,
            resolve = { parsed ->
                val url = try {
                    nexusSource.getDownloadUrl(parsed.modId, parsed.fileId, parsed.key, parsed.expires)
                } catch (e: com.sdvsync.mods.api.NexusApiException) {
                    val reason = when (e.failure) {
                        com.sdvsync.mods.api.NexusApiFailure.RATE_LIMITED -> "RATE_LIMITED"
                        com.sdvsync.mods.api.NexusApiFailure.AUTHENTICATION,
                        com.sdvsync.mods.api.NexusApiFailure.API_KEY_REQUIRED -> "AUTH_REQUIRED"
                        else -> "RETRY"
                    }
                    rememberFailure(parsed, reason)
                    throw e
                }
                val modName = try {
                    nexusSource.getModDetails(parsed.modId).name
                } catch (e: Exception) {
                    if (e is com.sdvsync.mods.api.NexusApiException &&
                        e.failure == com.sdvsync.mods.api.NexusApiFailure.RATE_LIMITED)
                        rememberFailure(parsed, "RATE_LIMITED")
                    "Mod #${parsed.modId}"
                }
                NxmAdmissionDrain.Resolved(url, modName)
            },
            prepareDispatch = { parsed -> ledger?.prepareDispatch(parsed.modId, parsed.fileId) },
            dispatch = { parsed, resolved, jobId ->
                val (url, modName) = resolved
                if (batchJobs.contains(jobId))
                    downloadManager.startDownload(url, modName, parsed.modId, "nexus", parsed.fileId, jobId, forceReview = true)
                else downloadManager.startDownload(url, modName, parsed.modId, "nexus", parsed.fileId, jobId)
            },
            complete = { parsed, receipt ->
                if (receipt?.reason in setOf("QUEUE_FULL", "AUTH_EXPIRED")) rememberFailure(parsed, "RETRY")
                val id = recoveryState.value.rows.singleOrNull { it.modId == parsed.modId && it.fileId == parsed.fileId }?.id
                try { ledger?.complete(parsed.modId, parsed.fileId, receipt) }
                finally { if (id != null) batchJobs.remove(id) }
            },
            event = { event -> Log.i(NXM_DIAG_TAG, event.name) }
        ).drain()
    }
}


private const val NAV_ANIM_DURATION = 300
private const val FADE_ANIM_DURATION = 400

/** Global siblings return to an immediately preceding instance instead of stacking a loop. */
private fun NavHostController.openWorkspaceGlobal(route: String) {
    require(route == "download_queue" || route == "operation_center")
    if (currentDestination?.route == route) return
    if (previousBackStackEntry?.destination?.route == route && popBackStack()) return
    navigate(route) { launchSingleTop = true }
}

@Composable
fun SdvSyncNavGraph(navController: NavHostController, highlightedDownloadJobId: String? = null) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    // Explicit legacy Steam routes also unlock saved-session recovery.
    val steamAuthenticator: SteamAuthenticator = org.koin.compose.koinInject()
    LifecycleResumeEffect(currentRoute) {
        if (currentRoute in setOf("saves_advanced", "game_setup_advanced", "steam_diagnostics"))
            steamAuthenticator.activateWorkspace()
        onPauseOrDispose {}
    }

    // All navigation destinations, including Steam and Advanced Mods, must respect
    // the actual phone status bar on Android edge-to-edge. Consume once here.
    NavHost(
        navController = navController,
        startDestination = "main",
        modifier = Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .consumeWindowInsets(WindowInsets.statusBars),
        enterTransition = {
            slideIntoContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Left,
                animationSpec = tween(NAV_ANIM_DURATION, easing = EaseInOut)
            )
        },
        exitTransition = {
            slideOutOfContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Left,
                animationSpec = tween(NAV_ANIM_DURATION, easing = EaseInOut)
            )
        },
        popEnterTransition = {
            slideIntoContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Right,
                animationSpec = tween(NAV_ANIM_DURATION, easing = EaseInOut)
            )
        },
        popExitTransition = {
            slideOutOfContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Right,
                animationSpec = tween(NAV_ANIM_DURATION, easing = EaseInOut)
            )
        }
    ) {
        // Login screen — outside the bottom bar
        composable(
            route = "login",
            enterTransition = { fadeIn(tween(FADE_ANIM_DURATION)) },
            exitTransition = { fadeOut(tween(FADE_ANIM_DURATION)) }
        ) {
            if (BuildConfig.CBNX_LAB) {
                Text("LAB mode: Steam login and cloud sync disabled")
            } else LoginScreen(
                onLoginSuccess = {
                    // Steam is a voluntary secondary flow. Return to the local shell.
                    if (!navController.popBackStack()) navController.navigate("main")
                },
                onOpenSettings = { navController.navigate("prelogin_settings") },
                onContinueOffline = {
                    if (!navController.popBackStack()) navController.navigate("main")
                }
            )
        }

        // Pre-login local settings. Steam-only features remain unavailable.
        composable("prelogin_settings") {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onLogout = { navController.popBackStack() },
                preLogin = true,
                onOpenDeveloperDiagnostics = { navController.navigate("steam_diagnostics") },
                onOpenInstallationHealth = { navController.navigate("installation_health") },
                onOpenOperationCenter = { navController.navigate("operation_center") }
            )
        }
        composable("operation_center") {
            OperationCenterScreen(
                onBack = { navController.popBackStack() },
                onOpenDestination = { destination ->
                    if (destination.tab == null) {
                        if (destination.route == "download_queue") navController.openWorkspaceGlobal(destination.route)
                        else navController.navigate(destination.route) { launchSingleTop = true }
                        if (destination == OperationDestination.DEPENDENCIES)
                            navController.currentBackStackEntry?.savedStateHandle?.set("openDependencyQueue", true)
                    } else {
                        // Work from both pre-login and authenticated Settings without Steam auth.
                        navController.popBackStack("main", inclusive = false).let { hadMain ->
                            if (!hadMain) navController.navigate("main")
                        }
                        navController.currentBackStackEntry?.savedStateHandle?.set("switchToTab", destination.tab.route)
                    }
                }
            )
        }
        composable("installation_health") {
            InstallationHealthScreen(onBack = { navController.popBackStack() })
        }
        composable("steam_diagnostics") {
            if (DeveloperFeaturePolicy.canOpenDiagnostics(LocalContext.current)) {
                SteamDiagnosticsScreen(onBack = { navController.popBackStack() })
            } else {
                LaunchedEffect(Unit) { navController.popBackStack() }
            }
        }

        // UX-03: the established backend and its guarded setup actions survive
        // behind an explicit secondary route. Normal Game tab never auto-downloads.
        composable("game_setup_advanced") {
            GameDownloadScreen(
                onBack = { navController.popBackStack() },
                onOpenInstallationHealth = { navController.navigate("installation_health") },
                onFixAccess = { navController.navigate("file_access_overview") }
            )
        }

        // UX-04: original import, backup and sync dashboard remains available
        // only by explicit navigation. No automatic sync or file mutation.
        composable("saves_advanced") {
            DashboardScreen(
                onSignInClick = { navController.navigate("login") },
                onBackupsClick = { folderName -> navController.navigate("backups/${Uri.encode(folderName)}") },
                onViewSaveClick = { folderName -> navController.navigate("save_viewer/${Uri.encode(folderName)}") },
                onSaveClick = { folderName, hasCloud, hasLocal ->
                    navController.navigate("sync_detail/${Uri.encode(folderName)}/$hasCloud/$hasLocal")
                },
                onSyncLogClick = { navController.navigate("sync_log") }
            )
        }

        // UX-05: original mod manager keeps reviewed install/profile/bulk flows.
        // No operations are triggered by navigating to this secondary route.
        composable("mods_advanced") {
            ModManagerScreen(
                onBack = { navController.popBackStack() },
                onBrowseClick = { navController.navigate("discover") { launchSingleTop = true } },
                onOpenNexusMod = { modId -> navController.navigate("mod_detail/${Uri.encode(modId)}/nexus") },
                onModClick = { uniqueId ->
                    navController.navigate("installed_mod/${Uri.encode(uniqueId)}")
                }
            )
        }

        // UX-06: preserve established Settings controls and explicit opt-ins.
        // Secondary route never starts an elevated operation by navigation alone.
        composable("more_advanced") { entry ->
            val area by entry.savedStateHandle.getStateFlow("cbfinal10.settings.area", "ALL").collectAsState()
            SettingsScreen(
                area = com.sdvsync.ui.screens.SettingsArea.from(area),
                onBack = { navController.popBackStack() },
                onLogout = {
                    navController.popBackStack("main", inclusive = false).let { mainExists ->
                        if (!mainExists) navController.navigate("main")
                    }
                    navController.currentBackStackEntry?.savedStateHandle?.set("switchToTab", "home")
                },
                onOpenDeveloperDiagnostics = { navController.navigate("steam_diagnostics") },
                onOpenInstallationHealth = { navController.navigate("installation_health") },
                onOpenOperationCenter = { navController.navigate("operation_center") }
            )
        }
        composable("more_help") {
            ApprovedMoreInfoScreen(topic = "help", onBack = { navController.popBackStack() })
        }
        composable("more_about") {
            ApprovedMoreInfoScreen(topic = "about", onBack = { navController.popBackStack() })
        }

        // UX-08A: explicit, read-only secondary screens; no permission requests
        // or transfer modifications occur on navigation.
        composable("download_queue") { entry ->
            val openDependencyQueue by entry.savedStateHandle.getStateFlow("openDependencyQueue", false).collectAsState()
            ModDownloadsScreen(
                onBack = { navController.popBackStack() },
                onReview = { navController.navigate("mods_advanced") },
                onOpenMod = { modId -> navController.navigate("mod_detail/${Uri.encode(modId)}/nexus") },
                onOpenOperations = { navController.openWorkspaceGlobal("operation_center") },
                selectedJobId = highlightedDownloadJobId,
                openDependencyQueue = openDependencyQueue,
                onDependencyQueueOpened = { entry.savedStateHandle["openDependencyQueue"] = false },
                onOpenExactFile = { modId, fileId ->
                    navController.navigate("mod_detail/${Uri.encode(modId)}/nexus")
                    navController.currentBackStackEntry?.savedStateHandle?.set("cbnx01_selected_file_id", fileId)
                }
            )
        }
        composable("smapi_console") {
            com.sdvsync.ui.screens.SmapiConsoleScreen(onBack = { navController.popBackStack() })
        }
        composable("file_access_overview") {
            ApprovedDeepStatusScreen(
                area = DeepStatusArea.FILE_ACCESS,
                onBack = { navController.popBackStack() },
                onOpenAdvancedSettings = {
                    navController.navigate("more_advanced")
                    navController.currentBackStackEntry?.savedStateHandle?.set("cbfinal10.settings.area", "STORAGE")
                },
                onOpenOperations = { navController.navigate("operation_center") },
                onOpenHealth = { navController.navigate("installation_health") }
            )
        }

        // UX-08B: read-only SMAPI/recovery/profile summaries. All real operations
        // stay behind the existing reviewed flows.
        composable("smapi_overview") {
            ApprovedGameDeepScreen(
                area = DeepGameArea.SMAPI,
                onBack = { navController.popBackStack() },
                onOpenInstallationHealth = { navController.navigate("installation_health") },
                onReviewAdvancedSetup = { navController.navigate("game_setup_advanced") },
                onOpenOperations = { navController.navigate("operation_center") }
            )
        }
        composable("recovery_overview") {
            ApprovedGameDeepScreen(
                area = DeepGameArea.RECOVERY,
                onBack = { navController.popBackStack() },
                onOpenInstallationHealth = { navController.navigate("installation_health") },
                onReviewAdvancedSetup = { navController.navigate("game_setup_advanced") },
                onOpenOperations = { navController.navigate("operation_center") }
            )
        }
        composable(
            route = "profile_detail/{profileId}",
            arguments = listOf(navArgument("profileId") { type = NavType.StringType })
        ) { entry ->
            val profileId = entry.arguments?.getString("profileId") ?: return@composable
            ApprovedProfileDetailScreen(
                profileId = profileId,
                onBack = { navController.popBackStack() },
                onReviewAdvancedManager = { navController.navigate("mods_advanced") }
            )
        }

        // Main section with bottom bar
        composable("main") { entry ->
            MainScreen(parentNavController = navController, workspaceOwner = entry)
        }

        // UX-08C: read-only local save and backup review. The original viewer,
        // sync, and backup restore routes remain unchanged and guarded.
        composable(
            route = "save_review/{saveFolderName}",
            arguments = listOf(navArgument("saveFolderName") { type = NavType.StringType })
        ) { entry ->
            val name = entry.arguments?.getString("saveFolderName") ?: return@composable
            ApprovedSaveDeepScreen(
                area = SaveDeepArea.SAVE_REVIEW,
                saveFolderName = name,
                onBack = { navController.popBackStack() },
                onOpenViewer = { navController.navigate("save_viewer/${Uri.encode(name)}") },
                onOpenBackupReview = { navController.navigate("backup_review/${Uri.encode(name)}") },
                onOpenLegacyBackups = { navController.navigate("backups/${Uri.encode(name)}") },
                onOpenLoadout = { navController.navigate("save_loadout/${Uri.encode(name)}") },
                onReviewSync = { cloud, local ->
                    navController.navigate("sync_detail/${Uri.encode(name)}/$cloud/$local")
                }
            )
        }
        composable(
            route = "save_loadout/{saveFolderName}",
            arguments = listOf(navArgument("saveFolderName") { type = NavType.StringType })
        ) { entry ->
            val name = entry.arguments?.getString("saveFolderName") ?: return@composable
            val model: ModManagerViewModel = koinViewModel()
            AdvancedLoadoutsDialog(model, onClose = { navController.popBackStack() },
                onManage = { navController.navigate("mods_advanced") }, initialSave = name)
        }
        composable(
            route = "backup_review/{saveFolderName}",
            arguments = listOf(navArgument("saveFolderName") { type = NavType.StringType })
        ) { entry ->
            val name = entry.arguments?.getString("saveFolderName") ?: return@composable
            ApprovedSaveDeepScreen(
                area = SaveDeepArea.BACKUP_REVIEW,
                saveFolderName = name,
                onBack = { navController.popBackStack() },
                onOpenViewer = { navController.navigate("save_viewer/${Uri.encode(name)}") },
                onOpenBackupReview = { navController.navigate("backup_review/${Uri.encode(name)}") },
                onOpenLegacyBackups = { navController.navigate("backups/${Uri.encode(name)}") },
                onReviewSync = { cloud, local ->
                    navController.navigate("sync_detail/${Uri.encode(name)}/$cloud/$local")
                }
            )
        }

        // Saves sub-screens (outside bottom bar scaffold for clean back stack)
        composable(
            route = "sync_detail/{saveFolderName}/{hasCloud}/{hasLocal}",
            arguments = listOf(
                navArgument("saveFolderName") { type = NavType.StringType },
                navArgument("hasCloud") { type = NavType.BoolType },
                navArgument("hasLocal") { type = NavType.BoolType }
            )
        ) { backStackEntry ->
            val saveFolderName = backStackEntry.arguments?.getString("saveFolderName") ?: return@composable
            val hasCloud = backStackEntry.arguments?.getBoolean("hasCloud") ?: false
            val hasLocal = backStackEntry.arguments?.getBoolean("hasLocal") ?: false
            SyncDetailScreen(
                saveFolderName = saveFolderName,
                hasCloud = hasCloud,
                hasLocal = hasLocal,
                onBack = { navController.popBackStack() },
                onBackupsClick = { navController.navigate("backups/$saveFolderName") },
                onViewSaveClick = { navController.navigate("save_viewer/$saveFolderName") },
                onNavigateToSettings = {
                    navController.previousBackStackEntry
                        ?.savedStateHandle?.set("switchToTab", "settings")
                    navController.popBackStack("main", inclusive = false)
                }
            )
        }

        // Backup list screen
        composable(
            route = "backups/{saveFolderName}",
            arguments = listOf(
                navArgument("saveFolderName") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val saveFolderName = backStackEntry.arguments?.getString("saveFolderName") ?: return@composable
            BackupListScreen(
                saveFolderName = saveFolderName,
                onBack = { navController.popBackStack() }
            )
        }

        // Save viewer screen
        composable(
            route = "save_viewer/{saveFolderName}",
            arguments = listOf(
                navArgument("saveFolderName") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val saveFolderName = backStackEntry.arguments?.getString("saveFolderName") ?: return@composable
            SaveViewerScreen(
                saveFolderName = saveFolderName,
                onBack = { navController.popBackStack() }
            )
        }

        composable("sync_log") {
            SyncLogScreen(
                onBack = { navController.popBackStack() }
            )
        }

        // Mod sub-screens
        composable(
            route = "installed_mod/{uniqueId}",
            arguments = listOf(
                navArgument("uniqueId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val uniqueId = backStackEntry.arguments?.getString("uniqueId") ?: return@composable
            val viewModel: InstalledModDetailViewModel = koinViewModel { parametersOf(uniqueId) }
            InstalledModDetailScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() },
                onOpenNexusMod = { modId -> navController.navigate("mod_detail/${Uri.encode(modId)}/nexus") }
            )
        }

        // Discover has its own back-stack entry and never constructs the local manager.
        composable("discover") {
            ApprovedDiscoverScreen(
                onBack = { navController.popBackStack() },
                onBrowseMods = { navController.navigate("mods_browse") },
                onOpenRemoteMod = { modId, source ->
                    navController.navigate("mod_detail/${Uri.encode(modId)}/${Uri.encode(source)}")
                },
                onOpenExactNexusSelection = { modId, fileId ->
                    navController.navigate("mod_detail/${Uri.encode(modId)}/nexus")
                    navController.currentBackStackEntry?.savedStateHandle
                        ?.set("cbnx01_selected_file_id", fileId)
                },
                onOpenQueue = { navController.navigate("download_queue") },
                onOpenOperationCenter = { navController.navigate("operation_center") }
            )
        }

        composable("mods_browse") {
            val viewModel: ModBrowseViewModel = koinViewModel()
            ModBrowseScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = "mod_detail/{modId}/{source}",
            arguments = listOf(
                navArgument("modId") { type = NavType.StringType },
                navArgument("source") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val modId = backStackEntry.arguments?.getString("modId") ?: return@composable
            val source = backStackEntry.arguments?.getString("source") ?: return@composable
            // A saved-state selection keeps the established detail route unchanged.
            // State is scoped to this destination and survives configuration changes.
            val selectedNexusFileId by backStackEntry.savedStateHandle
                .getStateFlow("cbnx01_selected_file_id", "").collectAsState()
            val viewModel: ModDetailViewModel = koinViewModel { parametersOf(modId, source) }
            ApprovedModDetailScreen(
                viewModel = viewModel,
                showLegacyBottomBar = false,
                requestedFileId = selectedNexusFileId
                    .takeIf { com.sdvsync.mods.api.NexusIdJumpPolicy.parse(modId, it)?.fileId == it },
                onBack = { navController.popBackStack() },
                onReviewFiles = {
                    navController.navigate("mod_detail_advanced/" + Uri.encode(modId) + "/" + Uri.encode(source))
                },
                onOpenDownloads = { navController.navigate("download_queue") },
                onSelectTab = { tab ->
                    navController.popBackStack("main", inclusive = false).let { hadMain ->
                        if (!hadMain) navController.navigate("main")
                    }
                    navController.currentBackStackEntry?.savedStateHandle?.set("switchToTab", tab.route)
                }
            )
        }
        // Existing guarded file/download interaction remains available by explicit choice.
        composable(
            route = "mod_detail_advanced/{modId}/{source}",
            arguments = listOf(
                navArgument("modId") { type = NavType.StringType },
                navArgument("source") { type = NavType.StringType }
            )
        ) { entry ->
            val modId = entry.arguments?.getString("modId") ?: return@composable
            val source = entry.arguments?.getString("source") ?: return@composable
            val viewModel: ModDetailViewModel = koinViewModel { parametersOf(modId, source) }
            ModDetailScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
        }
    }
}

@Composable
fun MainScreen(parentNavController: NavHostController, workspaceOwner: NavBackStackEntry) {
    val updateViewModel: AppUpdateViewModel = koinViewModel()
    val updateState by updateViewModel.state.collectAsState()
    val migrationViewModel: CinderboxMigrationViewModel = koinViewModel()
    val migrationState by migrationViewModel.state.collectAsState()


    val steamClientManager: SteamClientManager = org.koin.compose.koinInject()
    val steamConnection by steamClientManager.connectionState.collectAsState()
    val mainNavController = rememberNavController()
    // The outer destination entry owns all cached workspace models.

    val context = LocalContext.current
    val workspacePrefs = remember(context) { context.getSharedPreferences("workspace_navigation_v1", Context.MODE_PRIVATE) }
    val startupRoute = rememberSaveable {
        PrimaryNavigationPolicy.startupRoute(workspacePrefs.getString("active", null))
    }
    var startupApplied by rememberSaveable { mutableStateOf(false) }
    val mainBackStackEntry by mainNavController.currentBackStackEntryAsState()
    val mainCurrentRoute = mainBackStackEntry?.destination?.route
    val activeTab = WorkspaceNavigationPolicy.tabForRoute(mainCurrentRoute)
    val activePrimary = PrimaryNavigationPolicy.owner(mainCurrentRoute)
    val steamAuthenticator: SteamAuthenticator = org.koin.compose.koinInject()
    LifecycleResumeEffect(activeTab) {
        if (activeTab == WorkspaceTab.CLOUD || activeTab == WorkspaceTab.ACCOUNT) steamAuthenticator.activateWorkspace()
        if (activeTab?.workspace == Workspace.LOCAL || activeTab?.workspace == Workspace.STEAM)
            migrationViewModel.check()
        onPauseOrDispose {}
    }
    fun rememberRoute(route: String) {
        if (PrimaryNavigationPolicy.owner(route) != null)
            workspacePrefs.edit().putString("active", route).apply()
    }

    var requestedBackupSave by rememberSaveable { mutableStateOf<String?>(null) }
    val navigateToPrimaryTab: (String) -> Unit = { requested ->
        WorkspaceNavigationPolicy.primaryRoute(requested)?.let { route ->
            val targetPrimary = PrimaryNavigationPolicy.owner(route)
            if (targetPrimary != null) {
                // Overview and Settings are overlays, not part of a workspace's
                // saved stack. Otherwise restoring a tab can restore an overlay
                // above it, even though the user explicitly selected the tab.
                while (mainNavController.currentDestination?.route in
                    setOf(WorkspaceNavigationPolicy.OVERVIEW, WorkspaceNavigationPolicy.SETTINGS)) {
                    if (!mainNavController.popBackStack()) break
                }
            }
            if (route != mainNavController.currentDestination?.route) {
                rememberRoute(route)
                if (targetPrimary != null && route == startupRoute) {
                    // The root entry is already live. Navigation's saveState
                    // also associates popped stacks with the non-inclusive
                    // popUpTo destination, so restoring the root can bring
                    // back a different workspace. Pop to the live root instead.
                    mainNavController.popBackStack(startupRoute, inclusive = false, saveState = true)
                } else {
                    mainNavController.navigate(route) {
                        if (targetPrimary != null) {
                            popUpTo(mainNavController.graph.findStartDestination().id) { saveState = true }
                            restoreState = true
                        }
                        launchSingleTop = true
                    }
                }
                // Navigation may restore a saved stack whose key is the requested
                // destination but whose top is a contextual route. An explicit
                // root/tool tap must land on that exact route, not just its owner.
                // Keep a valid restored stack; discard only a mismatched restore.
                if (targetPrimary != null && mainNavController.currentDestination?.route != route) {
                    mainNavController.popBackStack(route, inclusive = false, saveState = false)
                    if (mainNavController.currentDestination?.route != route) {
                        mainNavController.navigate(route) {
                            popUpTo(mainNavController.graph.findStartDestination().id) { saveState = false }
                            restoreState = false
                            launchSingleTop = true
                        }
                    }
                }
            }
        }
    }
    val parentEntry by parentNavController.currentBackStackEntryAsState()
    val mainEntry = parentEntry?.takeIf { it.destination.route == "main" }
    val switchRequests = remember(mainEntry) { mainEntry?.savedStateHandle?.getStateFlow<String?>("switchToTab", null) }
    val switchToTab = switchRequests?.collectAsState()?.value
    // A typed parent request wins over startup restoration, including a cold
    // activity recreation. Consume only after the nested graph is ready.
    LaunchedEffect(mainEntry, mainCurrentRoute, startupApplied, switchToTab) {
        if (mainCurrentRoute == null || mainEntry == null) return@LaunchedEffect
        if (switchToTab != null) {
            navigateToPrimaryTab(switchToTab)
            startupApplied = true
            mainEntry.savedStateHandle.set<String?>("switchToTab", null)
        } else if (!startupApplied) {
            navigateToPrimaryTab(startupRoute)
            startupApplied = true
        } else if (activePrimary != null && mainNavController.currentDestination?.route == mainCurrentRoute) {
            rememberRoute(mainCurrentRoute)
        }
    }

    Column(Modifier.fillMaxSize()) {
        PrimaryTopBar(active = activePrimary, currentRoute = mainCurrentRoute,
            onTool = { navigateToPrimaryTab(it.route) },
            onQueue = { parentNavController.openWorkspaceGlobal("download_queue") },
            onSettings = { navigateToPrimaryTab("settings") },
            onOverview = { navigateToPrimaryTab("home") },
            onOperations = { parentNavController.openWorkspaceGlobal("operation_center") },
            onInstallations = { parentNavController.navigate("installation_health") { launchSingleTop = true } },
            onCheckUpdates = updateViewModel::checkForUpdate)
        NavHost(
            navController = mainNavController,
            startDestination = startupRoute,
            modifier = Modifier
                .weight(1f)
                .testTag("cinderbox.shell.content")
                .consumeWindowInsets(WindowInsets.navigationBars),
            enterTransition = { fadeIn(tween(NAV_ANIM_DURATION)) },
            exitTransition = { fadeOut(tween(NAV_ANIM_DURATION)) },
            popEnterTransition = { fadeIn(tween(NAV_ANIM_DURATION)) },
            popExitTransition = { fadeOut(tween(NAV_ANIM_DURATION)) }
        ) {
            // Home is an explicit, navigation-only entry point.
            composable("home") {
                HomeScreen(
                    onOpenGame = { navigateToPrimaryTab("game_download") },
                    onOpenSaves = { navigateToPrimaryTab("saves") },
                    onOpenMods = { navigateToPrimaryTab("mods") },
                    onOpenDiscover = { navigateToPrimaryTab(WorkspaceTab.EXPLORE.route) },
                    onOpenMore = { navigateToPrimaryTab("settings") },
                    onOpenInstallationHealth = {
                        parentNavController.navigate("installation_health")
                    },
                    onOpenOperationCenter = {
                        parentNavController.navigate("operation_center")
                    },
                    isSteamConnected = steamConnection == ConnectionState.LOGGED_IN,
                    onConnectSteam = { parentNavController.navigate("login") }
                )
            }

            // UX-04: approved local-first Saves tab, no automatic sync.
            composable("saves") {
                ApprovedSavesScreen(
                    workspaceTab = WorkspaceTab.SAVES,
                    onFixAccess = { parentNavController.navigate("file_access_overview") },
                    viewModel = koinViewModel<DashboardViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-saves-local"),
                    onOpenCloud = { navigateToPrimaryTab(WorkspaceTab.CLOUD.route) },
                    onOpenBackupsWorkspace = { navigateToPrimaryTab(WorkspaceTab.SAVE_BACKUPS.route) },
                    isSteamConnected = steamConnection == ConnectionState.LOGGED_IN,
                    onConnectSteam = { parentNavController.navigate("login") },
                    onOpenSave = { folderName -> parentNavController.navigate("save_viewer/${Uri.encode(folderName)}") },
                    onOpenBackups = { folderName -> requestedBackupSave = folderName; navigateToPrimaryTab(WorkspaceTab.SAVE_BACKUPS.route) },
                    onOpenSyncDetail = { folderName, hasCloud, hasLocal ->
                        parentNavController.navigate("sync_detail/${Uri.encode(folderName)}/$hasCloud/$hasLocal")
                    },
                    onOpenSyncHistory = { parentNavController.navigate("sync_log") },
                    onOpenOperationCenter = { parentNavController.navigate("operation_center") },
                    onOpenAdvancedSaves = { parentNavController.navigate("saves_advanced") },
                    onOpenSaveReview = { name ->
                        parentNavController.navigate("save_review/${Uri.encode(name)}")
                    }
                )
            }

            // Stable legacy library route plus independent, state-restored tab entries.
            listOf(WorkspaceTab.LIBRARY, WorkspaceTab.PROFILES, WorkspaceTab.UPDATES).forEach { tab ->
                composable(tab.route) {
                    ApprovedModsScreen(
                        workspaceTab = tab,
                        viewModel = koinViewModel<ModManagerViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-local"),
                        onOpenDiscover = { navigateToPrimaryTab(WorkspaceTab.EXPLORE.route) },
                        onOpenNexusMod = { modId ->
                            navigateToPrimaryTab(WorkspaceTab.EXPLORE.route)
                            parentNavController.navigate("mod_detail/${Uri.encode(modId)}/nexus")
                        },
                        onOpenInstalledMod = { uniqueId ->
                            parentNavController.navigate("installed_mod/${Uri.encode(uniqueId)}")
                        },
                        onOpenAdvancedMods = { parentNavController.navigate("mods_advanced") },
                        onOpenBackups = { navigateToPrimaryTab(WorkspaceTab.MOD_BACKUPS.route) },
                        onFixAccess = { parentNavController.navigate("file_access_overview") },
                        onOpenQueue = { parentNavController.navigate("download_queue") },
                        onOpenOperationCenter = { parentNavController.navigate("operation_center") },
                        onOpenProfileDetail = { profileId ->
                            parentNavController.navigate("profile_detail/${Uri.encode(profileId)}")
                        }
                    )
                }
            }
            composable(WorkspaceTab.HEALTH.route) { WorkspaceHealthScreen(koinViewModel<ModManagerViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-local")) }
            composable(WorkspaceTab.MOD_BACKUPS.route) { WorkspaceModBackupsScreen(koinViewModel<ModManagerViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-local")) }

            listOf(WorkspaceTab.EXPLORE, WorkspaceTab.SEARCH, WorkspaceTab.CATEGORIES, WorkspaceTab.SAVED).forEach { tab ->
                composable(tab.route) {
                    ApprovedDiscoverScreen(
                        workspaceTab = tab,
                        onOpenSearch = { navigateToPrimaryTab(WorkspaceTab.SEARCH.route) },
                        browseViewModel = koinViewModel<ModBrowseViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-discover-${tab.name}"),
                        onBack = { mainNavController.popBackStack() },
                        onBrowseMods = { parentNavController.navigate("mods_browse") },
                        onOpenRemoteMod = { modId, source ->
                            parentNavController.navigate("mod_detail/${Uri.encode(modId)}/${Uri.encode(source)}")
                        },
                        onOpenExactNexusSelection = { modId, fileId ->
                            parentNavController.navigate("mod_detail/${Uri.encode(modId)}/nexus")
                            parentNavController.currentBackStackEntry?.savedStateHandle
                                ?.set("cbnx01_selected_file_id", fileId)
                        },
                        onOpenQueue = { parentNavController.navigate("download_queue") },
                        onOpenOperationCenter = { parentNavController.navigate("operation_center") }
                    )
                }
            }
            composable(WorkspaceTab.COLLECTIONS.route) {
                WorkspaceCollectionsScreen(
                    model = koinViewModel<ModBrowseViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-discover-COLLECTIONS"),
                    onConfigure = { parentNavController.navigate("mods_browse") })
            }
            composable(WorkspaceTab.CLOUD.route) {
                ApprovedSavesScreen(
                    workspaceTab = WorkspaceTab.CLOUD,
                    onFixAccess = { parentNavController.navigate("file_access_overview") },
                    viewModel = koinViewModel<DashboardViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-saves-cloud"),
                    isSteamConnected = steamConnection == ConnectionState.LOGGED_IN,
                    onConnectSteam = { parentNavController.navigate("login") },
                    onOpenSave = { name -> parentNavController.navigate("save_viewer/${Uri.encode(name)}") },
                    onOpenBackups = { name -> requestedBackupSave = name; navigateToPrimaryTab(WorkspaceTab.SAVE_BACKUPS.route) },
                    onOpenSyncDetail = { name, cloud, local ->
                        parentNavController.navigate("sync_detail/${Uri.encode(name)}/$cloud/$local")
                    },
                    onOpenSyncHistory = { parentNavController.navigate("sync_log") },
                    onOpenAdvancedSaves = { parentNavController.navigate("saves_advanced") },
                    onOpenSaveReview = { name -> parentNavController.navigate("save_review/${Uri.encode(name)}") }
                )
            }
            composable(WorkspaceTab.SAVE_BACKUPS.route) {
                WorkspaceSaveBackupsScreen(
                    model = koinViewModel<BackupListViewModel>(viewModelStoreOwner = workspaceOwner, key = "workspace-save-backups"),
                    requestedSave = requestedBackupSave,
                    onClearSelection = { requestedBackupSave = null },
                    onOpenSaves = { navigateToPrimaryTab(WorkspaceTab.SAVES.route) })
            }
            composable(WorkspaceTab.ACCOUNT.route) {
                WorkspaceSteamAccountScreen(
                    onConnect = { parentNavController.navigate("login") },
                    onOpenCloud = { navigateToPrimaryTab(WorkspaceTab.CLOUD.route) })
            }

            // UX-03: approved dark Game tab, read-only state; Steam sign-in optional.
            // All existing service-layer download and filesystem checks remain intact.
            composable("game_download") {
                ApprovedGameScreen(
                    workspaceMode = true,
                    isSteamConnected = steamConnection == ConnectionState.LOGGED_IN,
                    onConnectSteam = { parentNavController.navigate("login") },
                    onOpenInstallationHealth = { parentNavController.navigate("installation_health") },
                    onOpenGameSetup = { parentNavController.navigate("game_setup_advanced") },
                    onOpenOperationCenter = { parentNavController.navigate("operation_center") },
                    onOpenSmapi = { parentNavController.navigate("smapi_overview") },
                    onOpenRecovery = { parentNavController.navigate("recovery_overview") },
                    onFixAccess = { parentNavController.navigate("file_access_overview") }
                )
            }

            // Console is an actual primary destination, not a modal or external route.
            composable(PrimaryNavigationPolicy.CONSOLE) {
                com.sdvsync.ui.screens.SmapiConsoleScreen(onBack = null)
            }

            // UX-06: approved native dark More hub, no privileged action from this view.
            composable("settings") {
                ApprovedMoreScreen(
                    onConnectSteam = { parentNavController.navigate("login") },
                    onOpenSettings = { parentNavController.navigate("more_advanced") },
                    onOpenOperationCenter = { parentNavController.navigate("operation_center") },
                    onOpenInstallationHealth = { parentNavController.navigate("installation_health") },
                    onOpenHelp = { parentNavController.navigate("more_help") },
                    onOpenAbout = { parentNavController.navigate("more_about") },
                    onOpenFileAccess = { parentNavController.navigate("file_access_overview") },
                    onOpenNexus = { parentNavController.navigate("mods_browse") },
                    onOpenAccount = { navigateToPrimaryTab(WorkspaceTab.ACCOUNT.route) },
                    onOpenStorageSettings = {
                        parentNavController.navigate("more_advanced")
                        parentNavController.currentBackStackEntry?.savedStateHandle?.set("cbfinal10.settings.area", "STORAGE")
                    },
                    onOpenSaveSettings = {
                        parentNavController.navigate("more_advanced")
                        parentNavController.currentBackStackEntry?.savedStateHandle?.set("cbfinal10.settings.area", "SAVES")
                    },
                    onOpenModSettings = {
                        parentNavController.navigate("more_advanced")
                        parentNavController.currentBackStackEntry?.savedStateHandle?.set("cbfinal10.settings.area", "MODS")
                    },
                    onOpenAppSettings = {
                        parentNavController.navigate("more_advanced")
                        parentNavController.currentBackStackEntry?.savedStateHandle?.set("cbfinal10.settings.area", "APP")
                    }
                )
            }
        }

        PrimaryBottomBar(activePrimary, onSelect = { navigateToPrimaryTab(it.route) })
    }

    if (migrationState.showDialog) {
        CinderboxMigrationDialog(
            state = migrationState,
            onMove = migrationViewModel::migrate,
            onLater = migrationViewModel::remindLater,
            onDontAsk = migrationViewModel::dontAskAgain,
            onDismissResult = migrationViewModel::dismissResult
        )
    }

    val updateInfo = updateState.updateInfo
    if (!migrationState.showDialog && updateState.showDialog && updateInfo != null) {
        AppUpdateDialog(
            updateInfo = updateInfo,
            state = updateState,
            onDismiss = updateViewModel::dismiss,
            onCancelDownload = updateViewModel::cancelDownload,
            onSkipVersion = updateViewModel::skipVersion,
            onUpdate = if (updateState.downloadError != null) {
                updateViewModel::retryDownload
            } else {
                updateViewModel::startDownload
            },
            onInstallPermissionGranted = updateViewModel::onInstallPermissionGranted
        )
    }
}
