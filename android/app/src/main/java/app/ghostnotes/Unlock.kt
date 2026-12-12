package app.ghostnotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.NotesVault
import uniffi.ghostnotes_ffi.generatePassphrase
import uniffi.ghostnotes_ffi.passwordStrength

@Composable
fun GhostApp(state: AppState, activity: MainActivity) {
    when {
        state.vault == null -> SetupScreen(state, activity)
        !state.unlocked -> UnlockScreen(state, activity)
        else -> when (val s = state.screen) {
            Screen.Home -> HomeScreen(state, activity)
            Screen.Settings -> SettingsScreen(state, activity)
            is Screen.Note -> NoteScreen(state, activity, s.id)
        }
    }
}

@Composable
fun CenteredColumn(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) { content() }

@Composable
fun PasswordField(value: String, label: String, ime: ImeAction = ImeAction.Next, onDone: () -> Unit = {}, onChange: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ime, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = {
            IconButton({ show = !show }) { Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "Hide" else "Show") }
        },
    )
}

@Composable
fun ErrorText(msg: String?) {
    if (msg != null) Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

@Composable
fun StrengthMeter(pw: String) {
    if (pw.isEmpty()) return
    val s = remember(pw) { passwordStrength(pw) }
    val (label, color) = when {
        s.common -> "Too common" to MaterialTheme.colorScheme.error
        s.level.toInt() == 0 -> "Weak" to MaterialTheme.colorScheme.error
        s.level.toInt() == 1 -> "Fair" to Color(0xFFE0A100)
        s.level.toInt() == 2 -> "Good" to Color(0xFF8FC1FF)
        else -> "Strong" to Color(0xFF4CC38A)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(progress = { s.bits.coerceAtMost(80u).toFloat() / 80f }, color = color, modifier = Modifier.fillMaxWidth())
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** The password rules for a master or notebook password. Null when fine. */
fun passwordProblem(pw: String, pw2: String): String? = when {
    pw.length < 8 -> "Use at least 8 characters."
    !passwordStrength(pw).acceptable -> "That password is too easy to guess. Try a longer one or a generated passphrase."
    pw != pw2 -> "Passwords do not match."
    else -> null
}

@Composable
private fun Hero(title: String, text: String) {
    Icon(Icons.Outlined.Shield, null, Modifier.size(56.dp), tint = Ink.accent)
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.dim, textAlign = TextAlign.Center)
}

@Composable
fun SetupScreen(state: AppState, activity: MainActivity) {
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun create() {
        error = passwordProblem(pw, pw2)
        if (error != null) return
        scope.launch {
            busy = true
            bg { NotesVault.create(state.path, pw).let { it to it.createRecovery() } }
                .onSuccess { (it, phrase) ->
                    state.recoveryToShow = phrase
                    BiometricKey.reset(activity) // a key from an older vault would not open this one
                    state.vault = it
                    state.onUnlocked()
                    BiometricKey.offerSetup(activity, { it.dataKey() }) { e -> if (e != null) state.message = e }
                }
                .onFailure { error = it.message }
            busy = false
        }
    }

    CenteredColumn {
        Hero(
            "Welcome to GhostNotes",
            "Everything stays on this phone, encrypted. No account, no cloud. Create a master password: it can't be reset, " +
                "but you'll also get a recovery phrase to write down.",
        )
        PasswordField(pw, "Master password (8+ characters)") { pw = it }
        PasswordField(pw2, "Confirm master password", ImeAction.Done, ::create) { pw2 = it }
        StrengthMeter(pw)
        TextButton({ generatePassphrase(6u).let { pw = it; pw2 = it } }) { Text("Suggest a passphrase") }
        if (pw.isNotEmpty() && pw == pw2 && pw.count { it == '-' } >= 5) {
            Text(pw, style = MaterialTheme.typography.titleMedium, color = Ink.accent, textAlign = TextAlign.Center)
            Text("Write this down before you continue.", style = MaterialTheme.typography.bodySmall, color = Ink.dim)
        }
        ErrorText(error)
        Button(::create, Modifier.fillMaxWidth().height(52.dp), enabled = !busy) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("Create vault")
        }
    }
}

@Composable
fun UnlockScreen(state: AppState, activity: FragmentActivity) {
    val vault = state.vault ?: return
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(state.message) }
    var recovering by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val quick = BiometricKey.isEnabled(activity)

    fun quickUnlock() {
        val cipher = BiometricKey.decryptCipher(activity) ?: run {
            error = "Quick unlock was reset (screen lock or biometrics changed). Use your master password."
            return
        }
        BiometricKey.prompt(activity, "Unlock GhostNotes", cipher, onSuccess = { c ->
            val key = BiometricKey.load(activity, c)
            try {
                if (state.attempt { vault.unlockWithKey(key) }) state.onUnlocked() else error = state.message
            } finally {
                key.fill(0)
            }
        }, onError = { error = it })
    }

    fun unlock() {
        if (pw.isEmpty()) return
        scope.launch {
            busy = true
            bg { vault.unlock(pw) }
                .onSuccess {
                    pw = ""
                    state.onUnlocked()
                    BiometricKey.offerSetup(activity, { vault.dataKey() }) { e -> if (e != null) state.message = e }
                }
                .onFailure { error = it.message }
            busy = false
        }
    }

    LaunchedEffect(Unit) { if (quick) quickUnlock() }

    CenteredColumn {
        Hero("GhostNotes is locked", "Enter your master password.")
        PasswordField(pw, "Master password", ImeAction.Done, ::unlock) { pw = it }
        ErrorText(error)
        Button(::unlock, Modifier.fillMaxWidth().height(52.dp), enabled = !busy) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("Unlock")
        }
        if (quick) OutlinedButton(::quickUnlock, Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Filled.Fingerprint, null)
            Spacer(Modifier.size(8.dp))
            Text("Use biometrics")
        }
        TextButton({ recovering = true }) { Text("Forgot it? Use your recovery phrase") }
    }
    if (recovering) RecoveryDialog(state, vault) { recovering = false }
}

@Composable
private fun RecoveryDialog(state: AppState, vault: NotesVault, onDismiss: () -> Unit) {
    var phrase by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recover your vault") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Type the 24 words, then choose a new master password. Notebooks with their own password still need it.", color = Ink.dim)
                OutlinedTextField(
                    phrase, { phrase = it }, Modifier.fillMaxWidth(), label = { Text("Recovery phrase") }, minLines = 3,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
                PasswordField(pw, "New master password") { pw = it }
                PasswordField(pw2, "Confirm new password", ImeAction.Done) { pw2 = it }
                StrengthMeter(pw)
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = passwordProblem(pw, pw2)
                if (error == null) scope.launch {
                    busy = true
                    bg { vault.unlockWithRecovery(phrase, pw) }
                        .onSuccess { onDismiss(); state.onUnlocked() }
                        .onFailure { error = it.message }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) "Checking…" else "Recover") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Shows a new recovery phrase once, numbered, so it can be written down. */
@Composable
fun RecoveryPhraseDialog(phrase: String, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Your recovery phrase") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Write these 24 words on paper and keep them somewhere safe. They open your vault if you forget the " +
                        "master password. Anyone who has them can do the same. They won't be shown again.",
                    color = Ink.dim,
                )
                Text(
                    phrase.split(' ').mapIndexed { i, w -> "${i + 1}. $w" }.chunked(2).joinToString("\n") { it.joinToString("    ") },
                    style = MaterialTheme.typography.bodyLarge, color = Ink.text,
                )
            }
        },
        confirmButton = { Button(onDone) { Text("I wrote it down") } },
    )
}
