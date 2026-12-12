package app.ghostnotes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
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

    /** Drops every key and decrypted note in Rust and every copy the UI holds. */
    fun lock() {
        vault?.lock()
        unlocked = false
        screen = Screen.Home
        query = ""
        notes = emptyList()
        notebooks = emptyList()
        tags = emptyList()
        recoveryToShow = null
        SecureClipboard.clearNow(app)
    }

    /** Runs a vault call and shows its error instead of crashing. */
    fun attempt(block: () -> Unit): Boolean = try {
        block()
        message = null
        true
    } catch (e: GhostException) {
        message = e.message
        false
    }

    fun notebookName(id: String) = notebooks.firstOrNull { it.id == id }?.name ?: ""
}

class MainActivity : FragmentActivity() {
    private lateinit var state: AppState
    private var stoppedAt = 0L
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
        setContent {
            GhostTheme {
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
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        state.inactive = true
    }

    override fun onResume() {
        super.onResume()
        state.inactive = false
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        val away = SystemClock.elapsedRealtime() - stoppedAt
        if (stoppedAt != 0L && away >= state.autoLockMinutes * 60_000L) state.lock()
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

/** The palette of the dark design. */
object Ink {
    val bg = Color(0xFF000000)
    val rail = Color(0xFF0B0B0C)
    val card = Color(0xFF1C1C1E)
    val field = Color(0xFF111113)
    val line = Color(0xFF26262A)
    val text = Color(0xFFF2F2F2)
    val dim = Color(0xFF9A9AA0)
    val star = Color(0xFFF5B400)
    val accent = Color(0xFFE9B949)
}

@Composable
fun GhostTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Ink.accent, onPrimary = Color.Black,
        background = Ink.bg, onBackground = Ink.text,
        surface = Ink.bg, onSurface = Ink.text,
        surfaceVariant = Ink.card, onSurfaceVariant = Ink.dim,
        surfaceContainer = Ink.card, surfaceContainerHigh = Ink.card, surfaceContainerHighest = Ink.card,
        outline = Ink.line, outlineVariant = Ink.line,
        error = Color(0xFFF28B82),
    )
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = Ink.bg, content = content)
    }
}
