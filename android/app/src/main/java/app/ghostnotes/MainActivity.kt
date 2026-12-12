package app.ghostnotes

import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import java.io.File
import uniffi.ghostnotes_ffi.GhostException
import uniffi.ghostnotes_ffi.NoteFilter
import uniffi.ghostnotes_ffi.NoteView
import uniffi.ghostnotes_ffi.NotebookView
import uniffi.ghostnotes_ffi.NotesVault
import uniffi.ghostnotes_ffi.SortBy
import uniffi.ghostnotes_ffi.vaultExists

/** What the list pane shows. */
sealed interface Pane {
    data object All : Pane
    data object Starred : Pane
    data object Trash : Pane
    data object Notebooks : Pane
    data object Tags : Pane
    data class Notebook(val id: String) : Pane
    data class Tag(val name: String) : Pane
}

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Note(val id: String) : Screen
}

class AppState(ctx: Context) {
    private val app = ctx.applicationContext
    val path: String = File(ctx.filesDir, "vault.db").absolutePath
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var vault: NotesVault? by mutableStateOf(if (vaultExists(path)) NotesVault.open(path) else null)
    var unlocked by mutableStateOf(false)
    var screen: Screen by mutableStateOf(Screen.Home)
    var pane: Pane by mutableStateOf(Pane.All)
    var query by mutableStateOf("")
    var sort by mutableStateOf(SortBy.UPDATED)
    var notes by mutableStateOf(listOf<NoteView>())
    var notebooks by mutableStateOf(listOf<NotebookView>())
    var tags by mutableStateOf(listOf<String>())
    var message by mutableStateOf<String?>(null)
    /** A recovery phrase that was just made and must be shown once. */
    var recoveryToShow by mutableStateOf<String?>(null)
    /** A restore is replacing the vault file. */
    var busy by mutableStateOf(false)

    var theme by mutableStateOf(runCatching { ThemeMode.valueOf(prefs.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM))
        private set

    init {
        Lang.pref = prefs.getString("lang", "system")!!.takeIf { it in Lang.options } ?: "system"
    }

    fun setThemeMode(mode: ThemeMode) { theme = mode; prefs.edit().putString("theme", mode.name).apply() }
    fun setLanguage(option: String) { Lang.pref = option; prefs.edit().putString("lang", option).apply() }
    /** The app is in the background or another window is in front: content is covered. */
    var inactive by mutableStateOf(false)

    var autoLockMinutes by mutableIntStateOf(prefs.getInt("auto_lock_minutes", 1))
        private set
    var lockOnScreenOff by mutableStateOf(prefs.getBoolean("lock_on_screen_off", true))
        private set
    var clipboardSeconds by mutableIntStateOf(prefs.getInt("clipboard_seconds", 30))
        private set
    var allowScreenshots by mutableStateOf(prefs.getBoolean("allow_screenshots", false))
        private set

    fun setAutoLock(m: Int) { autoLockMinutes = m; prefs.edit().putInt("auto_lock_minutes", m).apply() }
    fun changeLockOnScreenOff(on: Boolean) { lockOnScreenOff = on; prefs.edit().putBoolean("lock_on_screen_off", on).apply() }
    fun changeClipboardSeconds(s: Int) { clipboardSeconds = s; prefs.edit().putInt("clipboard_seconds", s).apply() }

    fun setAllowScreenshots(activity: android.app.Activity, allow: Boolean) {
        allowScreenshots = allow
        prefs.edit().putBoolean("allow_screenshots", allow).apply()
        applySecureFlag(activity)
    }

    /** FLAG_SECURE blocks screenshots, screen recording and the recent-apps preview; dialogs inherit it. */
    fun applySecureFlag(activity: android.app.Activity) {
        if (allowScreenshots) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    var backupFolder by mutableStateOf(prefs.getString("backup_folder", null))
        private set
    var lastBackup by mutableStateOf(prefs.getLong("backup_at", 0))
        private set
    private val backupWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun changeBackupFolder(uri: String?) {
        backupFolder = uri
        lastBackup = 0
        prefs.edit().putString("backup_folder", uri).remove("backup_at").apply()
    }

    /**
     * Writes an encrypted backup to the chosen folder if the vault changed since the last one.
     * The vault says whether it is on, so a vault emptied by the duress password never overwrites real backups.
     */
    fun backupNow() {
        val tree = backupFolder ?: return
        val v = vault?.takeIf { unlocked } ?: return
        if (File(path).lastModified() <= lastBackup) return
        val at = System.currentTimeMillis()
        // shortcut: the whole vault is built in memory; stream it if vaults with large attachments run out.
        val bytes = runCatching { if (v.hasAutoBackup()) v.autoBackup() else null }.getOrNull() ?: return
        backupWriter.execute {
            runCatching { AutoBackup.write(app, android.net.Uri.parse(tree), bytes) }.onSuccess {
                prefs.edit().putLong("backup_at", at).apply()
                Handler(Looper.getMainLooper()).post { lastBackup = at }
            }
        }
    }

    fun refresh() {
        val v = vault?.takeIf { unlocked } ?: return
        notebooks = v.notebooks()
        tags = v.allTags()
        val p = pane
        notes = v.notes(
            NoteFilter(
                notebook = (p as? Pane.Notebook)?.id,
                tag = (p as? Pane.Tag)?.name,
                starred = p == Pane.Starred,
                trash = p == Pane.Trash,
                query = query,
                sort = sort,
            ),
        )
    }

    fun show(p: Pane) {
        pane = p
        refresh()
    }

    fun onUnlocked() {
        unlocked = true
        message = null
        screen = Screen.Home
        pane = Pane.All
        refresh()
    }

    /**
     * Drops every key and decrypted note in Rust and every copy the UI holds.
     * A lock while the app is away keeps the clipboard, or nothing could be pasted elsewhere.
     */
    fun lock(clearClipboard: Boolean = true) {
        backupNow() // while the keys are still here
        vault?.lock()
        unlocked = false
        screen = Screen.Home
        pane = Pane.All
        query = ""
        message = null
        notes = emptyList()
        notebooks = emptyList()
        tags = emptyList()
        recoveryToShow = null
        if (clearClipboard) SecureClipboard.clearNow(app)
    }

    /** Runs a vault call and shows its error instead of crashing. */
    fun attempt(block: () -> Unit): Boolean = try {
        block()
        message = null
        true
    } catch (e: GhostException) {
        message = errorText(e)
        false
    } catch (e: IllegalArgumentException) {
        message = errorText(e)
        false
    }

    fun notebookName(id: String) = notebooks.firstOrNull { it.id == id }?.name ?: ""
}

class MainActivity : FragmentActivity() {
    private lateinit var state: AppState
    private var stoppedAt = 0L
    /** A system file or photo picker we opened is in front. */
    private var picking = false
    private val handler = Handler(Looper.getMainLooper())
    private val lockAway = Runnable { if (state.unlocked) state.lock(clearClipboard = false) }
    /** Text copied or cut inside a text field gets the same flag and timer as the copy buttons. */
    private val clipGuard = ClipboardManager.OnPrimaryClipChangedListener {
        if (!state.unlocked || state.inactive) return@OnPrimaryClipChangedListener
        val cm = getSystemService(ClipboardManager::class.java)
        // Compose text fields label their clips "plain text". Checking first means other apps' clips are never read.
        if (cm.primaryClipDescription?.label != "plain text") return@OnPrimaryClipChangedListener
        val text = cm.primaryClip?.getItemAt(0)?.text
        if (!text.isNullOrEmpty()) SecureClipboard.copy(this, text.toString(), state.clipboardSeconds)
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (state.lockOnScreenOff) state.lock()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        state = AppState(this)
        state.applySecureFlag(this)
        // The recent-apps thumbnail never shows notes, even with screenshots allowed.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        // Ignore taps that pass through another app's overlay (tapjacking).
        window.decorView.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        // Autofill services never see what is typed here.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // Only real accessibility tools may read the screen, not any app holding an accessibility service.
        if (Build.VERSION.SDK_INT >= 34) window.decorView.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        getSystemService(ClipboardManager::class.java).addPrimaryClipChangedListener(clipGuard)
        setContent {
            GhostTheme(state.theme) {
                IncognitoKeyboard {
                    Box(Modifier.fillMaxSize()) {
                        GhostApp(state, this@MainActivity)
                        if (state.inactive && state.unlocked) PrivacyCover()
                    }
                }
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Panic lock: wipe keys, clear the clipboard and drop the task from recent apps. */
    fun panic() {
        state.lock()
        finishAndRemoveTask()
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        getSystemService(ClipboardManager::class.java).removePrimaryClipChangedListener(clipGuard)
        handler.removeCallbacks(lockAway)
        state.lock(clearClipboard = false)
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        state.inactive = true
    }

    override fun onResume() {
        super.onResume()
        picking = false
        state.inactive = false
    }

    @Deprecated("Every activity result launcher ends up here")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        picking = true
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    /** Choosing a file takes a while and must not lock under the user's feet; screen-off still locks. */
    private fun awayLimit() = maxOf(state.autoLockMinutes, if (picking) 5 else 0) * 60_000L

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
        // Lock while still away, so keys don't sit in memory until the user returns.
        handler.postDelayed(lockAway, awayLimit())
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(lockAway)
        val away = SystemClock.elapsedRealtime() - stoppedAt
        if (stoppedAt != 0L && away >= awayLimit()) state.lock(clearClipboard = false)
    }
}

/**
 * Asks every keyboard for incognito mode: no learning from what is typed, no personalised suggestions.
 * Keyboards that honour IME_FLAG_NO_PERSONALIZED_LEARNING (Gboard, AOSP and most others) keep nothing.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IncognitoKeyboard(content: @Composable () -> Unit) = InterceptPlatformTextInput(
    interceptor = { request, next ->
        next.startInputMethod(object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo) =
                request.createInputConnection(outAttributes).also {
                    outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
        })
    },
    content = content,
)

@Composable
private fun PrivacyCover() = Box(Modifier.fillMaxSize().background(Ink.bg), contentAlignment = Alignment.Center) {
    Icon(Icons.Filled.Lock, null, Modifier.size(48.dp), tint = Ink.dim)
}

/** Colour roles used across the app, taken from the active Material theme. */
object Ink {
    val bg: Color @Composable get() = MaterialTheme.colorScheme.background
    val rail: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
    val card: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer
    val field: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
    val line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
    val text: Color @Composable get() = MaterialTheme.colorScheme.onSurface
    val dim: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val accent: Color @Composable get() = MaterialTheme.colorScheme.primary
    val star = Color(0xFFF5B400)
}

/** Light or dark, with the phone's wallpaper colours on Android 12+, like GhostAuth. */
@Composable
fun GhostTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val ctx = LocalContext.current
    val view = LocalView.current
    // Status and navigation bar icons follow the app theme, not the system one.
    SideEffect {
        val window = (ctx as? android.app.Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    }
}
