package app.ghostnotes

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.BackupReport
import uniffi.ghostnotes_ffi.NotesVault
import uniffi.ghostnotes_ffi.restoreBackup
import uniffi.ghostnotes_ffi.verifyBackup

/** A dialog that asks for one password, runs `work` off the main thread and reports errors in place. */
private class PasswordAsk(val title: String, val text: String, val confirm: String, val work: (String) -> Unit)

@Composable
fun SettingsScreen(state: AppState, activity: MainActivity) {
    val v = state.vault ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var quick by remember { mutableStateOf(BiometricKey.isEnabled(activity)) }
    var hasRecovery by remember { mutableStateOf(runCatching { v.hasRecovery() }.getOrDefault(false)) }
    var ask by remember { mutableStateOf<PasswordAsk?>(null) }
    var changing by remember { mutableStateOf(false) }
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    var report by remember { mutableStateOf<Pair<BackupReport, (() -> Unit)?>?>(null) }
    BackHandler { state.screen = Screen.Home }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val b = pendingBytes
        pendingBytes = null
        if (uri != null && b != null) runCatching { writeTo(ctx, uri, b) }
            .onSuccess { state.message = "Encrypted backup saved. Use “Test a backup” to check it opens." }
            .onFailure { state.message = it.message }
    }

    fun read(uri: Uri?, then: (ByteArray) -> Unit) {
        if (uri != null) runCatching { readPicked(ctx, uri).bytes }.onSuccess(then).onFailure { state.message = it.message }
    }

    val testBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        read(uri) { bytes ->
            ask = PasswordAsk("Test backup", "Enter the master password the backup was made with. Nothing in your vault changes.", "Test") { pw ->
                val r = verifyBackup(bytes, pw)
                scope.launch { report = r to null }
            }
        }
    }

    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        read(uri) { bytes ->
            ask = PasswordAsk("Restore backup", "Enter the master password the backup was made with. It is checked before anything is replaced.", "Check") { pw ->
                val r = verifyBackup(bytes, pw)
                scope.launch {
                    report = r to {
                        // Replace the vault only after a full restore test passed.
                        state.lock()
                        v.destroy()
                        state.vault = null
                        scope.launch {
                            val result = bg { restoreBackup(bytes, pw, state.path) }
                            BiometricKey.reset(activity) // the backup may hold a different data key
                            state.message = result.fold({ "Backup restored. Unlock with the backup's master password." }, { it.message })
                            state.vault = NotesVault.open(state.path)
                        }
                    }
                }
            }
        }
    }

    val importNote = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        read(uri) { bytes ->
            val target = state.notebooks.firstOrNull { it.open && !it.protected } ?: state.notebooks.firstOrNull { it.open }
            if (target == null) state.message = "Unlock a notebook first." else
                ask = PasswordAsk("Import shared note", "Enter the password the note was shared with. It goes into “${target.name}”.", "Import") { pw ->
                    v.importNote(bytes, pw, target.id)
                    scope.launch { state.refresh(); state.message = "Note imported into “${target.name}”." }
                }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ state.screen = Screen.Home }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Settings", fontSize = 22.sp)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Section("Unlock")
            val canQuick = BiometricKey.available(activity) || quick
            Toggle(
                "Biometric unlock",
                if (BiometricKey.available(activity)) "Fingerprint, face or screen lock, through Android Keystore" else "Set a screen lock on this phone to use it",
                quick, canQuick,
            ) { on ->
                if (!on) { BiometricKey.disable(activity); quick = false }
                else BiometricKey.prompt(activity, "Turn on biometric unlock", BiometricKey.encryptCipher(), onSuccess = { c ->
                    if (state.attempt { BiometricKey.save(activity, c, v.dataKey()) }) quick = true
                }, onError = { state.message = it })
            }
            Choice("Auto-lock", listOf(0 to "Immediately", 1 to "After 1 minute", 5 to "After 5 minutes", 15 to "After 15 minutes"), state.autoLockMinutes, state::setAutoLock)
            Toggle("Lock when the screen turns off", null, state.lockOnScreenOff, true, state::changeLockOnScreenOff)
            Item("Change master password") { changing = true }

            Section("Privacy")
            Choice("Clear copied text after", listOf(15 to "15 seconds", 30 to "30 seconds", 60 to "1 minute"), state.clipboardSeconds, state::changeClipboardSeconds)
            Toggle("Allow screenshots", "Off keeps notes out of screenshots, screen recording and the app switcher", state.allowScreenshots, true) {
                state.setAllowScreenshots(activity, it)
            }

            Section("Recovery phrase")
            Text(
                if (hasRecovery) "A recovery phrase is set. Making a new one stops the old one from working."
                else "No recovery phrase: if you forget the master password, your notes are gone.",
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp), color = Ink.dim, style = MaterialTheme.typography.bodyMedium,
            )
            Item(if (hasRecovery) "Make a new recovery phrase" else "Create a recovery phrase") {
                state.attempt { state.recoveryToShow = v.createRecovery(); hasRecovery = true }
            }
            if (hasRecovery) Item("Remove recovery phrase") { state.attempt { v.removeRecovery(); hasRecovery = false } }

            Section("Backup")
            Item("Export encrypted backup", "The whole vault, encrypted, sealed again under your master password") {
                ask = PasswordAsk("Export backup", "Enter your master password.", "Export") { pw ->
                    val bytes = v.exportBackup(pw)
                    scope.launch {
                        pendingBytes = bytes
                        saveBackup.launch("GhostNotes-${SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())}.gnbak")
                    }
                }
            }
            Item("Test a backup", "Decrypts every note and file in it to prove it can be restored") { testBackup.launch(arrayOf("*/*")) }
            Item("Restore from backup", "Replaces everything in this vault") { restore.launch(arrayOf("*/*")) }

            Section("Sharing")
            Item("Import shared note", "Open a .gnote file someone sent you") { importNote.launch(arrayOf("*/*")) }

            Section("About")
            Text(
                "GhostNotes has no internet permission, no account and no analytics. Master password → Argon2id → key that wraps " +
                    "the data key → per-notebook keys → AES-256-GCM for every note, tag, title and file. Search runs only " +
                    "on this phone, over notes decrypted in memory.",
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Ink.dim, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    ask?.let { a -> PasswordAskDialog(a) { ask = null } }
    if (changing) ChangePasswordDialog(v) { ok -> changing = false; if (ok) state.message = "Master password changed." }
    report?.let { (r, apply) ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text(if (apply == null) "Backup is good" else "Restore this backup?") },
            text = {
                Text(
                    "Verified: ${r.notebooks} notebooks, ${r.notes} notes and ${r.attachments} files decrypted without errors." +
                        (if (r.protected > 0u) "\n${r.protected} password-protected notebooks were counted but need their own passwords to open." else "") +
                        (if (apply != null) "\n\nEverything now in this vault will be replaced." else ""),
                )
            },
            confirmButton = {
                TextButton({ report = null; apply?.invoke() }) {
                    Text(if (apply == null) "OK" else "Replace vault", color = if (apply == null) Ink.accent else MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { if (apply != null) TextButton({ report = null }) { Text("Cancel") } },
        )
    }
    MessageDialog(state)
}

@Composable
private fun PasswordAskDialog(a: PasswordAsk, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun go() = scope.launch {
        busy = true
        bg { a.work(pw) }.onSuccess { onDismiss() }.onFailure { error = it.message }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(a.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(a.text, color = Ink.dim)
                PasswordField(pw, "Password", ImeAction.Done, { go() }) { pw = it }
                ErrorText(error)
            }
        },
        confirmButton = { TextButton({ go() }, enabled = !busy && pw.isNotEmpty()) { Text(if (busy) "Working…" else a.confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChangePasswordDialog(v: NotesVault, onDone: (Boolean) -> Unit) {
    var old by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Change master password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PasswordField(old, "Current password") { old = it }
                PasswordField(pw, "New password") { pw = it }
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
                    bg { v.changePassword(old, pw) }.onSuccess { onDone(true) }.onFailure { error = it.message }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) "Changing…" else "Change") }
        },
        dismissButton = { TextButton({ onDone(false) }) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp), color = Ink.line)
    Text(title, Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp), color = Ink.accent, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun Item(title: String, sub: String? = null, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
) {
    Text(title, fontSize = 17.sp)
    if (sub != null) Text(sub, color = Ink.dim, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Toggle(title: String, sub: String?, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(enabled) { onChange(!on) }.padding(horizontal = 20.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 17.sp, color = if (enabled) Ink.text else Ink.dim)
        if (sub != null) Text(sub, color = Ink.dim, style = MaterialTheme.typography.bodySmall)
    }
    Switch(on, onChange, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = Ink.accent))
}

@Composable
private fun Choice(title: String, options: List<Pair<Int, String>>, value: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Item(title, options.firstOrNull { it.first == value }?.second ?: "") { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (v, label) ->
                    Text(
                        (if (v == value) "●  " else "○  ") + label,
                        Modifier.fillMaxWidth().clickable { onChange(v); open = false }.padding(vertical = 12.dp), fontSize = 16.sp,
                    )
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Close") } },
    )
}
