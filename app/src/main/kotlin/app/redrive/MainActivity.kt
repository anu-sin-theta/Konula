package app.redrive

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.animation.togetherWith
import androidx.core.content.IntentCompat
import app.redrive.storage.Backends
import app.redrive.storage.LocalIndex
import app.redrive.storage.SecureStore
import app.redrive.storage.githubBackend
import app.redrive.sync.CameraQueue
import app.redrive.sync.Sync
import app.redrive.sync.SyncPrefs
import app.redrive.telegram.Telegram
import app.redrive.ui.AccountsScreen
import app.redrive.ui.HomeScreen
import app.redrive.ui.SetupScreen
import app.redrive.ui.SettingsScreen
import app.redrive.ui.SyncScreen
import app.redrive.ui.TelegramLoginScreen
import app.redrive.ui.theme.ReDriveTheme
import app.redrive.widget.ReCameraWidget
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Screen { Browser, Accounts, Telegram, GitHub, Sync, Settings, People }

class MainActivity : ComponentActivity() {
    /** Files shared into Konula from other apps, waiting to be uploaded. */
    private var shared by mutableStateOf<List<Uri>>(emptyList())

    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                .ifEmpty {
                    // Plain text shares (links, notes) become a .txt file.
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                        val dir = File(cacheDir, "shared").apply { mkdirs() }
                        val f = File(dir, "Note ${SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(Date())}.txt")
                        f.writeText(text)
                        listOf(Uri.fromFile(f))
                    } ?: emptyList()
                }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) shared = shared + uris
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleShare(intent)
        // Kick the Konula Camera outbox in case shots are still waiting (e.g. after a reboot).
        if (CameraQueue.pending(this).isNotEmpty()) CameraQueue.enqueue(this)
        ReCameraWidget.update(this)
        app.redrive.sync.ActivityNotifier.start(this)
        val store = SecureStore(this)
        val index = LocalIndex(this)
        // Smart search is always on: periodic upkeep, a run now, and the one-time model download on Wi-Fi.
        app.redrive.smart.SmartWorker.schedule(this)
        // First launch after the face model changed: re-scan every photo once, in full.
        val rescan = runCatching { app.redrive.smart.SmartIndex(this).faceModelChanged(app.redrive.smart.ModelRegistry.face(this).id) }.getOrDefault(false)
        // Photos embedded with an older recipe (e.g. fewer vision tokens) are stale: redo them in one full run.
        val stale = runCatching { app.redrive.smart.SmartIndex(this).pendingCount(app.redrive.smart.SmartModel.stamp(this)) > 60 }.getOrDefault(false)
        app.redrive.smart.SmartWorker.kick(this, full = rescan || stale)
        // The model downloads only after the user says yes in the popup (or in Settings).
        if (!app.redrive.smart.SmartModel.ready(this) && app.redrive.smart.SmartPrefs.consented(store)) app.redrive.smart.SmartWorker.fetchModel(this)
        setContent {
            var themeMode by remember { mutableStateOf(store.get("theme") ?: "light") }
            ReDriveTheme(themeMode) {
                Surface(Modifier.fillMaxSize()) {
                  Box(Modifier.safeDrawingPadding()) {
                    var gh by remember { mutableStateOf(store.githubBackend()) }
                    var tgEnabled by remember { mutableStateOf(store.get("tg_enabled") == "1") }
                    var channels by remember { mutableStateOf<Telegram.Channels?>(null) }
                    // rememberSaveable: coming back from the GitHub login in the browser must not reset the screen.
                    var screen by androidx.compose.runtime.saveable.rememberSaveable {
                        mutableStateOf(
                            if (app.redrive.storage.GitHubAuth.pending(store) != null || store.get("gh_token_pending") != null) Screen.GitHub
                            else if (gh != null || tgEnabled) Screen.Browser else Screen.Accounts,
                        )
                    }
                    val auth by Telegram.auth.collectAsState()

                    // A previously connected Telegram account resumes silently; channels are looked up once it is ready.
                    LaunchedEffect(tgEnabled) { if (tgEnabled) Telegram.start(this@MainActivity) }
                    LaunchedEffect(tgEnabled, auth) {
                        if (tgEnabled && auth is Telegram.Auth.Ready && channels == null) {
                            channels = runCatching { Telegram.ensureChannels() }.getOrNull()
                        }
                    }

                    val router = remember(gh, channels) { Backends.router(gh, channels) }
                    fun leaveIfEmpty() {
                        if (gh == null && !tgEnabled) {
                            Sync.cancelAll(this@MainActivity)
                            SyncPrefs.setGallery(store, false)
                            SyncPrefs.setFolders(store, emptyList())
                            index.clear()
                        }
                    }

                    BackHandler(enabled = screen == Screen.Accounts && router != null) { screen = Screen.Browser }

                    androidx.compose.animation.AnimatedContent(
                        targetState = screen,
                        transitionSpec = {
                            (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(260)) +
                                androidx.compose.animation.scaleIn(initialScale = 0.97f, animationSpec = androidx.compose.animation.core.tween(260))) togetherWith
                                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
                        },
                        label = "screens",
                    ) { current ->
                    when (current) {
                        Screen.Browser ->
                            if (router != null) {
                                HomeScreen(
                                    router, index, store,
                                    sharedUris = shared, onSharesHandled = { shared = emptyList() },
                                    onSettings = { screen = Screen.Settings },
                                    onOpenSync = { screen = Screen.Sync },
                                    onOpenPeople = { screen = Screen.People },
                                )
                            } else if (!tgEnabled) {
                                screen = Screen.Accounts
                            } else {
                                app.redrive.ui.ConnectingScreen(auth) { screen = Screen.Accounts }
                            }
                        Screen.Sync -> SyncScreen(index, store) { screen = Screen.Browser }
                        Screen.People -> app.redrive.ui.PeopleScreen(remember { app.redrive.smart.SmartIndex(this@MainActivity) }) { screen = Screen.Browser }
                        Screen.Settings -> SettingsScreen(
                            remember { app.redrive.smart.SmartIndex(this@MainActivity) }, store,
                            onBack = { screen = Screen.Browser },
                            onAccounts = { screen = Screen.Accounts },
                            onOpenSync = { screen = Screen.Sync },
                            themeMode = themeMode,
                            onThemeMode = { themeMode = it; store.put("theme", it) },
                        )
                        Screen.Accounts -> AccountsScreen(
                            telegramConnected = tgEnabled,
                            githubConnected = gh != null,
                            onTelegram = { screen = Screen.Telegram },
                            onTelegramLogout = {
                                Telegram.logout(); tgEnabled = false; channels = null; leaveIfEmpty()
                            },
                            onGitHub = { screen = Screen.GitHub },
                            onGitHubDisconnect = {
                                listOf("gh_owner", "gh_repo", "gh_branch", "gh_token").forEach(store::remove)
                                gh = null; leaveIfEmpty()
                            },
                            onDone = if (gh != null || tgEnabled) ({ screen = Screen.Browser }) else null,
                        )
                        Screen.Telegram -> TelegramLoginScreen(
                            onReady = {
                                store.put("tg_enabled", "1")
                                tgEnabled = true
                                screen = Screen.Browser
                            },
                            onBack = { screen = Screen.Accounts },
                        )
                        Screen.GitHub -> SetupScreen(store, onBack = { screen = Screen.Accounts }) { owner, repo, branch, token ->
                            store.put("gh_owner", owner)
                            store.put("gh_repo", repo)
                            store.put("gh_branch", branch)
                            store.put("gh_token", token)
                            gh = store.githubBackend()
                            screen = Screen.Browser
                        }
                    }
                    }
                    app.redrive.ui.UploadPill(
                        Modifier.align(androidx.compose.ui.Alignment.BottomStart).padding(start = 16.dp, bottom = 20.dp)
                    )
                  }
                }
            }
        }
    }
}
