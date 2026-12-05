package com.supaspeed.pro

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.supaspeed.pro.data.download.DownloadRepository
import com.supaspeed.pro.data.download.DownloadStatus
import com.supaspeed.pro.data.ytdlp.YtDlpBridge
import com.supaspeed.pro.settings.SettingsRepository
import com.supaspeed.pro.ui.browser.BrowserScreen
import com.supaspeed.pro.ui.components.VideoItem
import com.supaspeed.pro.ui.components.VyroConfirmSheet
import com.supaspeed.pro.ui.details.VideoDetailsScreen
import com.supaspeed.pro.ui.downloads.DownloadsScreen
import com.supaspeed.pro.ui.downloads.FormatSheet
import com.supaspeed.pro.ui.downloads.TrashScreen
import com.supaspeed.pro.ui.downloads.WatchLaterScreen
import com.supaspeed.pro.ui.explore.ExploreScreen
import com.supaspeed.pro.ui.home.HomeScreen
import com.supaspeed.pro.ui.library.LibraryScreen
import com.supaspeed.pro.ui.notifications.NotificationsScreen
import com.supaspeed.pro.ui.onboarding.OnboardingScreen
import com.supaspeed.pro.ui.onboarding.SplashScreen
import com.supaspeed.pro.ui.player.PlayerScreen
import com.supaspeed.pro.ui.playlists.PlaylistsScreen
import com.supaspeed.pro.ui.profile.ProfileScreen
import com.supaspeed.pro.ui.settings.AboutScreen
import com.supaspeed.pro.ui.settings.DownloadSettingsScreen
import com.supaspeed.pro.ui.settings.PlayerSettingsScreen
import com.supaspeed.pro.ui.settings.SettingsScreen
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * App shell: VYRO bottom navigation (Home / Explore / Downloads / Library /
 * Profile), splash + first-run onboarding, all secondary screens, the
 * player, and the All-files-access prompt.
 *
 * BOTTOM NAV — why it is written this plainly: the previous handler
 * navigated with popUpTo("home") { saveState = true } +
 * launchSingleTop + restoreState, and on the user's phone (run #23)
 * taps on the tabs visibly did nothing. The saveState/restoreState
 * dance can restore a saved back-stack entry instead of switching to
 * the tapped tab, and the guard read the destination from a captured
 * composition value. The handler below reads the current route straight
 * from the NavController at tap time, never re-navigates to the tab
 * already on screen, and uses a plain popUpTo("home") + launchSingleTop
 * with no state save/restore — there is nothing left that can swallow
 * the tap or restore a stale destination.
 *
 * BUG 3 (permission prompt) — the old code asked once via a system
 * AlertDialog and recorded asked_all_files=true even on dismiss, so the
 * user was never asked again and downloads stayed hidden in the
 * app-private folder. Now: no "asked" flag is ever recorded. The prompt
 * is an in-app VyroConfirmSheet, shown on launch and again on EVERY
 * download start until All-files access is actually granted. "Use app
 * folder" still starts that download (into the app folder) but does not
 * stop the next ask; only a real grant stops the asking.
 *
 * Notifications are ON by default: the POST_NOTIFICATIONS permission is
 * requested on first launch so progress / finished / failed download
 * notifications actually appear.
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_DOWNLOADS = "downloads"
    }

    private val openTabFlow = MutableStateFlow<String?>(null)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Result recorded implicitly: if denied, notifications stay
            // silent until the user enables them in system settings.
        }

    /** Returns from the system All-files-access settings screen. */
    private val allFilesSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // The pending download (if any) is resumed from the sheet state
            // in MainNavHost via allFilesGrantedFlow.
            allFilesGrantedFlow.value = Environment.isExternalStorageManager()
        }

    /** Set to true when the user comes back from system settings with the
     *  permission granted; MainNavHost consumes it to resume a pending
     *  download. */
    private val allFilesGrantedFlow = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openTabFlow.value = intent?.getStringExtra(EXTRA_OPEN_TAB)
        requestNotificationPermissionIfNeeded()
        // Resume any queued downloads now that the app is in the foreground.
        DownloadRepository.get(this).kickQueue()

        setContent {
            val settingsRepo = remember { SettingsRepository(applicationContext) }
            val settings by settingsRepo.settings.collectAsState(initial = null)
            VyroTheme(themeMode = settings?.theme ?: com.supaspeed.pro.settings.ThemeMode.SYSTEM) {
                MainNavHost(
                    openTabFlow = openTabFlow,
                    allFilesGrantedFlow = allFilesGrantedFlow,
                    onOpenAllFilesSettings = { intent ->
                        allFilesSettingsLauncher.launch(intent)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openTabFlow.value = intent.getStringExtra(EXTRA_OPEN_TAB)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
}

private data class BottomTab(val route: String, val label: String, val iconRes: Int)

private val BOTTOM_TABS = listOf(
    BottomTab("home", "Home", R.drawable.ic_vyro_home),
    BottomTab("explore", "Explore", R.drawable.ic_vyro_search),
    BottomTab("downloads", "Downloads", R.drawable.ic_vyro_download),
    BottomTab("library", "Library", R.drawable.ic_vyro_folder),
    BottomTab("profile", "Profile", R.drawable.ic_vyro_user),
)

/** A download waiting on the All-files-access decision. */
private data class PendingDownload(
    val video: VideoItem,
    val formatId: String,
    val qualityLabel: String,
    val audioMode: Boolean,
    val cookies: String? = null,
)

private fun allFilesSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
        data = Uri.parse("package:${context.packageName}")
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainNavHost(
    openTabFlow: MutableStateFlow<String?>,
    allFilesGrantedFlow: MutableStateFlow<Boolean>,
    onOpenAllFilesSettings: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    val repository = remember { DownloadRepository.get(context.applicationContext) }
    // Real download progress for Home's grid cards: video id -> 0f..1f,
    // from the Room task flow. Only active (queued / downloading / paused)
    // tasks appear; finished or failed ones drop out, so the grid spinner
    // and red progress line stop when the download ends.
    val tasks by repository.tasks.collectAsState()
    val downloadingProgress = remember(tasks) {
        tasks.filter {
            it.statusEnum == DownloadStatus.QUEUED ||
                it.statusEnum == DownloadStatus.DOWNLOADING ||
                it.statusEnum == DownloadStatus.PAUSED ||
                it.statusEnum == DownloadStatus.MERGING
        }.associate { it.videoId to it.progress }
    }
    // Videos in the merge/render phase (ROUND 10): the video+audio
    // streams finished downloading and are being joined into one file.
    // The grid card shows the SAME red line sweeping again under a
    // "Rendering…" label, so the two steps read as one video's
    // resources — not a stuck download.
    val mergingVideos = remember(tasks) {
        tasks.filter { it.statusEnum == DownloadStatus.MERGING }.map { it.videoId }.toSet()
    }
    val bridge = remember { YtDlpBridge() }
    var browserStartUrl by remember { mutableStateOf<String?>(null) }
    var showAllFilesPrompt by remember { mutableStateOf(false) }
    var pendingDownload by remember { mutableStateOf<PendingDownload?>(null) }
    // Browser download: the video the format sheet is open for (resolved
    // from the page URL first), plus the WebView cookies for signed-in
    // content. Null when no sheet is open.
    var browserSheetVideo by remember { mutableStateOf<VideoItem?>(null) }
    var browserSheetCookies by remember { mutableStateOf<String?>(null) }
    val browserSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Video opened in the details screen (held in memory; the route also
    // carries its URL so the screen can resolve it again if needed).
    var detailsVideo by remember { mutableStateOf<VideoItem?>(null) }

    val openTab by openTabFlow.collectAsState()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val currentRoute = currentDestination?.route

    // Notification deep-link to Downloads. Keyed on the current route too,
    // so a tap that arrives during splash is applied once a tab is on
    // screen instead of being dropped.
    LaunchedEffect(openTab, currentRoute) {
        if (openTab == MainActivity.TAB_DOWNLOADS) {
            // Only act once a tab is on screen (not during splash).
            if (currentDestination?.hierarchy?.any { it.route in BOTTOM_TABS.map { t -> t.route } } == true) {
                navController.navigate("downloads") {
                    popUpTo("home")
                    launchSingleTop = true
                }
                openTabFlow.value = null
            }
        }
    }

    // ROUND 11 — Python warm-up REMOVED: starting Chaquopy during the
    // splash was the one new native call at launch since the last
    // working build, and the app began closing on launch after it.
    // Python now starts lazily on first use again, exactly like the
    // working build #30. (The crash log in SupaspeedApp will prove
    // the real cause if it still closes.)

    // First-run prompt for All files access: without it downloads land in
    // the app-specific folder instead of public Downloads/VYRO. No
    // "asked" flag is recorded anywhere — dismissing never stops the ask.
    LaunchedEffect(Unit) {
        if (!Environment.isExternalStorageManager()) {
            showAllFilesPrompt = true
        }
    }

    // The user came back from system settings with All-files access
    // granted: resume the download that was waiting on the decision.
    val allFilesGranted by allFilesGrantedFlow.collectAsState()
    LaunchedEffect(allFilesGranted) {
        if (allFilesGranted) {
            allFilesGrantedFlow.value = false
            pendingDownload?.let { pending ->
                pendingDownload = null
                showAllFilesPrompt = false
                doEnqueue(repository, navController, context, pending)
            }
        }
    }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun playerRoute(uriString: String, title: String, videoId: String, audioUriString: String? = null): String =
        "player?uri=${Uri.encode(uriString)}" +
            "&title=${Uri.encode(title)}&videoId=${Uri.encode(videoId)}" +
            "&audioUri=${Uri.encode(audioUriString.orEmpty())}"

    /** Resolves a video to a playable direct stream and opens the player.
     *  ROUND 9: the audio URL travels with the video URL. YouTube 720p+
     *  video streams carry NO audio — playing the video URL alone gave
     *  a silent picture, which is why "ভিডিওর সাউন্ড নেই".
     *  ROUND 10: prefer a single COMBINED stream at or below 720p
     *  (itag 22 etc.) — one stream to buffer, sound included, smooth
     *  playback even on a slow connection. The merged video+audio plan
     *  is only the fallback when no combined stream exists. */
    fun playVideo(video: VideoItem) {
        scope.launch {
            runCatching {
                val info = bridge.resolveUrl(video.videoUrl)
                info.bestCombinedFormat(720)?.let { it.url to null }
                    ?: run {
                        val plan = info.pickVideoDownload()
                            ?: error("No playable stream found for this video")
                        plan.video.url to plan.audio?.url
                    }
            }.onSuccess { (videoUrl, audioUrl) ->
                navController.navigate(playerRoute(videoUrl, video.title, video.id, audioUrl))
            }.onFailure {
                // Friendly line only — never a raw engine error in a toast.
                toast("Could not play this video")
            }
        }
    }

    fun openDetails(video: VideoItem) {
        detailsVideo = video
        navController.navigate("details?url=${Uri.encode(video.videoUrl)}")
    }

    /** Enqueues a download, gated on All-files access (bug 3): without the
     *  permission the in-app sheet is shown again instead of silently
     *  saving into the hidden app-private folder. */
    fun enqueueDownload(
        video: VideoItem,
        formatId: String,
        qualityLabel: String,
        audioMode: Boolean,
        cookies: String? = null,
    ) {
        if (!Environment.isExternalStorageManager()) {
            pendingDownload = PendingDownload(video, formatId, qualityLabel, audioMode, cookies)
            showAllFilesPrompt = true
            return
        }
        // STAGE C (audit 3.16): doEnqueue is suspend now — launched in the
        // NavHost's coroutine scope (Main, so the toast + navigation below
        // run on the main thread as before).
        scope.launch {
            doEnqueue(
                repository, navController, context,
                PendingDownload(video, formatId, qualityLabel, audioMode, cookies),
            )
        }
    }

    fun navigateTab(tab: BottomTab) {
        // Read the route straight from the NavController at tap time
        // (never a captured composition value), no-op on the tab already
        // on screen, and navigate with a plain popUpTo("home") +
        // launchSingleTop — no saveState/restoreState, which could
        // restore a stale entry instead of switching tabs.
        if (navController.currentDestination?.route == tab.route) return
        navController.navigate(tab.route) {
            popUpTo("home")
            launchSingleTop = true
        }
    }

    val showBottomBar = currentDestination?.hierarchy?.any { dest ->
        BOTTOM_TABS.any { it.route == dest.route }
    } == true

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = VyroBackground,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(containerColor = VyroSurface) {
                    BOTTOM_TABS.forEach { tab ->
                        val selected = currentDestination?.hierarchy
                            ?.any { it.route == tab.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateTab(tab) },
                            icon = {
                                Icon(
                                    painterResource(tab.iconRes),
                                    contentDescription = tab.label,
                                    modifier = Modifier.padding(2.dp),
                                )
                            },
                            label = {
                                androidx.compose.material3.Text(tab.label)
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = VyroRed,
                                selectedTextColor = VyroRed,
                                unselectedIconColor = VyroMuted,
                                unselectedTextColor = VyroMuted,
                                indicatorColor = Color.Transparent,
                            ),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "splash",
            modifier = Modifier.padding(innerPadding),
        ) {
            composable("splash") {
                SplashScreen(
                    onFinished = {
                        val prefs = context.getSharedPreferences("vyro_onboarding", Context.MODE_PRIVATE)
                        val done = prefs.getBoolean("onboarding_done", false)
                        navController.navigate(if (done) "home" else "onboarding") {
                            popUpTo("splash") { inclusive = true }
                        }
                    },
                )
            }
            composable("onboarding") {
                OnboardingScreen(
                    onFinished = {
                        context.getSharedPreferences("vyro_onboarding", Context.MODE_PRIVATE)
                            .edit().putBoolean("onboarding_done", true).apply()
                        navController.navigate("home") {
                            popUpTo("onboarding") { inclusive = true }
                        }
                    },
                )
            }
            composable("home") {
                HomeScreen(
                    onOpenPlayer = ::playVideo,
                    onOpenDetails = ::openDetails,
                    onOpenExplore = { navController.navigate("explore") },
                    onOpenNotifications = { navController.navigate("notifications") },
                    onOpenProfile = {
                        navController.navigate("profile") {
                            popUpTo("home")
                            launchSingleTop = true
                        }
                    },
                    onDownloadEnqueue = { video, format, quality, audioMode ->
                        enqueueDownload(
                            video,
                            if (audioMode) format.id else quality.height.toString(),
                            if (audioMode) format.label else quality.label,
                            audioMode,
                        )
                    },
                    downloadingProgress = downloadingProgress,
                    mergingVideos = mergingVideos,
                )
            }
            composable("explore") {
                ExploreScreen(
                    onOpenSite = { url ->
                        browserStartUrl = url
                        navController.navigate("browser") { launchSingleTop = true }
                    },
                    onOpenPlayer = ::playVideo,
                    onOpenDetails = ::openDetails,
                    onDownloadEnqueue = { video, format, quality, audioMode ->
                        enqueueDownload(
                            video,
                            if (audioMode) format.id else quality.height.toString(),
                            if (audioMode) format.label else quality.label,
                            audioMode,
                        )
                    },
                )
            }
            composable("browser") {
                BrowserScreen(
                    onDownloadVideo = { url, cookies ->
                        // Resolve the page URL first so the user gets the
                        // same format sheet (video quality + audio) as on
                        // Home, instead of a blind best-video download
                        // with no audio choice.
                        scope.launch {
                            toast("Loading formats…")
                            runCatching { bridge.resolveUrl(url, cookies) }.onSuccess { info ->
                                browserSheetCookies = cookies
                                browserSheetVideo = VideoItem(
                                    id = info.id.ifBlank { url },
                                    title = info.title,
                                    channel = info.uploader,
                                    views = "",
                                    age = info.uploadDateLabel,
                                    durationSec = info.durationSec,
                                    thumbnailUrl = info.thumbnailUrl,
                                    videoUrl = url,
                                )
                            }.onFailure {
                                toast("Could not read this link")
                            }
                        }
                    },
                    initialUrl = browserStartUrl,
                )
            }
            composable("downloads") {
                DownloadsScreen(
                    onPlay = { filePath, title, videoId ->
                        val uri = Uri.fromFile(File(filePath)).toString()
                        navController.navigate(playerRoute(uri, title, videoId))
                    },
                    onOpenWatchLater = { navController.navigate("watch_later") },
                    onGrantStorageAccess = {
                        onOpenAllFilesSettings(allFilesSettingsIntent(context))
                    },
                )
            }
            composable("library") {
                LibraryScreen(
                    onPlay = { filePath, title, videoId ->
                        val uri = Uri.fromFile(File(filePath)).toString()
                        navController.navigate(playerRoute(uri, title, videoId))
                    },
                    onOpenWatchLater = { navController.navigate("watch_later") },
                    onOpenPlaylists = { navController.navigate("playlists") },
                )
            }
            composable("profile") {
                ProfileScreen(
                    onOpenSite = { url ->
                        browserStartUrl = url
                        navController.navigate("browser") { launchSingleTop = true }
                    },
                    onOpenBrowser = { navController.navigate("browser") },
                    onOpenSettings = { navController.navigate("settings") },
                    onOpenWatchLater = { navController.navigate("watch_later") },
                    onOpenPlaylists = { navController.navigate("playlists") },
                    onOpenAbout = { navController.navigate("about") },
                    onOpenNotifications = { navController.navigate("notifications") },
                )
            }
            composable("settings") {
                SettingsScreen(
                    onOpenDownloadSettings = { navController.navigate("download_settings") },
                    onOpenPlayerSettings = { navController.navigate("player_settings") },
                    onOpenWatchLater = { navController.navigate("watch_later") },
                    onOpenAccounts = { navController.navigate("profile") },
                    onOpenSiteSettings = { navController.navigate("browser") },
                    onOpenTrash = { navController.navigate("trash") },
                    onOpenAbout = { navController.navigate("about") },
                )
            }
            composable("download_settings") { DownloadSettingsScreen() }
            composable("player_settings") { PlayerSettingsScreen() }
            composable("watch_later") {
                WatchLaterScreen(
                    onPlayVideo = ::playVideo,
                    onDownloadEnqueue = { video, format, quality, audioMode ->
                        enqueueDownload(
                            video,
                            if (audioMode) format.id else quality.height.toString(),
                            if (audioMode) format.label else quality.label,
                            audioMode,
                        )
                    },
                )
            }
            composable("playlists") {
                PlaylistsScreen(
                    onOpenWatchLater = { navController.navigate("watch_later") },
                    onOpenLibrary = { navController.navigate("library") },
                )
            }
            composable("notifications") { NotificationsScreen() }
            composable("trash") { TrashScreen() }
            composable("about") { AboutScreen() }
            composable(
                route = "details?url={url}",
                arguments = listOf(
                    navArgument("url") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { backStackEntry ->
                val url = backStackEntry.arguments?.getString("url").orEmpty()
                VideoDetailsScreen(
                    videoUrl = url,
                    initialVideo = detailsVideo?.takeIf { it.videoUrl == url },
                    onDownload = { video ->
                        // Open the quality sheet for this video via the
                        // browser-sheet slot (same sheet Home uses).
                        browserSheetVideo = video
                        browserSheetCookies = null
                    },
                    onPlay = ::playVideo,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(
                route = "player?uri={uri}&title={title}&videoId={videoId}&audioUri={audioUri}",
                arguments = listOf(
                    navArgument("uri") { type = NavType.StringType },
                    navArgument("title") { type = NavType.StringType; defaultValue = "Video" },
                    navArgument("videoId") { type = NavType.StringType; defaultValue = "" },
                    navArgument("audioUri") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { backStackEntry ->
                val uriString = backStackEntry.arguments?.getString("uri").orEmpty()
                val title = backStackEntry.arguments?.getString("title") ?: "Video"
                val videoId = backStackEntry.arguments?.getString("videoId").orEmpty()
                val audioUriString = backStackEntry.arguments?.getString("audioUri").orEmpty()
                PlayerScreen(
                    videoId = videoId,
                    videoUri = Uri.parse(uriString),
                    title = title,
                    onClose = { navController.popBackStack() },
                    audioUri = audioUriString.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                )
            }
        }
    }

    // In-app All-files-access prompt (VyroConfirmSheet, never a system
    // AlertDialog). Confirm opens system settings; dismissing — or picking
    // "Use app folder" — starts any pending download into the app folder
    // and, crucially, records NOTHING: the sheet comes back on the next
    // download start until access is actually granted.
    if (showAllFilesPrompt) {
        VyroConfirmSheet(
            title = "Storage permission",
            body = "To save videos in the public Downloads/VYRO folder so they " +
                "appear in your Gallery and any file manager, grant \"All files access\". " +
                "Without it, videos are saved inside the app's own folder and won't show in your Gallery.",
            confirmText = "Grant access",
            dismissText = "Use app folder",
            onConfirm = {
                showAllFilesPrompt = false
                onOpenAllFilesSettings(allFilesSettingsIntent(context))
            },
            onDismiss = {
                showAllFilesPrompt = false
                // "Use app folder": the pending download still starts —
                // into the app folder — and the sheet will be shown again
                // on the next download until access is granted.
                pendingDownload?.let { pending ->
                    pendingDownload = null
                    // STAGE C (audit 3.16): doEnqueue is suspend now —
                    // launched in the NavHost's coroutine scope.
                    scope.launch {
                        doEnqueue(repository, navController, context, pending)
                    }
                }
            },
        )
    }

    // Format sheet for a video picked in the in-app browser (or from the
    // details screen) — the same sheet Home uses, so audio (MP3 / M4A /
    // Opus) is offered here too.
    browserSheetVideo?.let { video ->
        ModalBottomSheet(
            onDismissRequest = { browserSheetVideo = null; browserSheetCookies = null },
            sheetState = browserSheetState,
            containerColor = VyroSurface,
        ) {
            FormatSheet(
                video = video,
                onDownload = { format, quality, audioMode ->
                    browserSheetVideo = null
                    enqueueDownload(
                        video,
                        if (audioMode) format.id else quality.height.toString(),
                        if (audioMode) format.label else quality.label,
                        audioMode,
                        cookies = browserSheetCookies,
                    )
                    browserSheetCookies = null
                },
                onWatchLater = { browserSheetVideo = null; browserSheetCookies = null },
                onDismiss = { browserSheetVideo = null; browserSheetCookies = null },
            )
        }
    }
}

/** The actual enqueue + toast + jump to Downloads, after the All-files
 *  gate in [MainNavHost] has passed (or the user chose the app folder).
 *  STAGE C (audit 3.16): suspend — repository.enqueue is a suspend fun
 *  now (Room insert without runBlocking). */
private suspend fun doEnqueue(
    repository: DownloadRepository,
    navController: androidx.navigation.NavHostController,
    context: Context,
    pending: PendingDownload,
) {
    val spec = if (pending.audioMode) "a:${pending.formatId}" else "v:${pending.formatId}"
    repository.enqueue(pending.video, spec, pending.qualityLabel, cookies = pending.cookies)
    Toast.makeText(context, "Download started", Toast.LENGTH_SHORT).show()
    navController.navigate("downloads") { launchSingleTop = true }
}
