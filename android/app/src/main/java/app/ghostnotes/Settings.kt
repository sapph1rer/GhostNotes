package app.ghostnotes

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.ScreenshotMonitor
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.BackupReport
import uniffi.ghostnotes_ffi.NoteFilter
import uniffi.ghostnotes_ffi.SortBy
import uniffi.ghostnotes_ffi.NotesVault
import uniffi.ghostnotes_ffi.restoreBackup
import uniffi.ghostnotes_ffi.verifyBackup

private const val VERSION = "0.1.0"

/** A dialog that asks for one password, runs `work` off the main thread and reports errors in place. */
private class PasswordAsk(val title: String, val text: String, val confirm: String, val work: (String) -> Unit)

private class Confirm(val title: String, val text: String, val button: String, val danger: Boolean, val run: () -> Unit)

private enum class Sheet { Language, About, Security, ChangePassword, Export, Import, Duress }

@Composable
private fun ChoiceDialog(title: String, onDismiss: () -> Unit, options: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Column { options() } },
    confirmButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
)

@Composable
fun SettingsScreen(state: AppState, activity: MainActivity) {
    val v = state.vault ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var quick by remember { mutableStateOf(BiometricKey.isEnabled(activity)) }
    var hasRecovery by remember { mutableStateOf(runCatching { v.hasRecovery() }.getOrDefault(false)) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var duress by remember { mutableStateOf(runCatching { v.hasDuress() }.getOrDefault(false)) }
    var autoBackup by remember { mutableStateOf(state.backupFolder != null && runCatching { v.hasAutoBackup() }.getOrDefault(false)) }
    var ask by remember { mutableStateOf<PasswordAsk?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    var report by remember { mutableStateOf<Pair<BackupReport, (() -> Unit)?>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<List<String>?>(null) }
    var received by remember { mutableStateOf<ByteArray?>(null) }
    BackHandler { state.screen = Screen.Home }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val b = pendingBytes
        pendingBytes = null
        if (uri != null && b != null) runCatching { writeTo(ctx, uri, b) }
            .onSuccess { state.message = tr("Backup saved. Use “Test a backup” to check it opens.") }
            .onFailure { state.message = errorText(it) }
    }

    fun read(uri: Uri?, then: (ByteArray) -> Unit) {
        if (uri != null) runCatching { readPicked(ctx, uri).bytes }.onSuccess(then).onFailure { state.message = errorText(it) }
    }

    val testBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        read(uri) { bytes ->
            ask = PasswordAsk(tr("Test a backup"), tr("Enter the backup's master password. Nothing in your vault changes."), tr("Test")) { pw ->
                val r = verifyBackup(bytes, pw)
                scope.launch { report = r to null }
            }
        }
    }

    fun restore(bytes: ByteArray) {
        ask = PasswordAsk(tr("Restore from backup"), tr("Enter the backup's master password. It is checked before anything is replaced."), tr("Check")) { pw ->
            val r = verifyBackup(bytes, pw)
            scope.launch {
                report = r to {
                    // The activity's scope: locking removes this screen, and its own scope with it.
                    activity.lifecycleScope.launch {
                        state.busy = true
                        state.lock()
                        v.destroy()
                        state.vault = null
                        val result = bg { restoreBackup(bytes, pw, state.path) }
                        BiometricKey.reset(activity) // the backup may hold a different data key
                        state.vault = NotesVault.open(state.path)
                        state.busy = false
                        state.message = result.fold({ tr("Backup restored. Unlock with the backup's master password.") }, { errorText(it) })
                    }
                }
            }
        }
    }

    // One "file" choice for every kind: a vault backup says so in its first bytes, text by its name.
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        runCatching { uris.map { readPicked(ctx, it) } }.onFailure { state.message = errorText(it) }.onSuccess { files ->
            val first = files.first()
            if (files.all { isTextNote(it.name) }) {
                if (state.attempt { importTextNotes(state, v, files) }) state.message = tr("%d notes imported.", files.size)
            } else if (files.size > 1) state.message = tr("Choose one backup or shared file at a time.")
            else if (first.bytes.size > 8 && first.bytes.decodeToString(0, 8) == "GNBACK01") restore(first.bytes)
            else received = first.bytes
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        ask = PasswordAsk(tr("Automatic backup"), tr("Enter your master password. Backups open with it."), tr("Turn on")) { pw ->
            v.enableAutoBackup(pw)
            scope.launch {
                runCatching {
                    ctx.contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                state.changeBackupFolder(uri.toString())
                autoBackup = true
                state.backupNow()
            }
        }
    }

    fun exportFile() {
        ask = PasswordAsk(tr("Export backup"), tr("Enter your master password."), tr("Export")) { pw ->
            val bytes = v.exportBackup(pw)
            scope.launch {
                pendingBytes = bytes
                saveBackup.launch("GhostNotes-${SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())}.gnbak")
            }
        }
    }

    fun exportQr() {
        val ids = v.notes(NoteFilter(null, null, false, false, "", SortBy.UPDATED)).map { it.id }
        if (ids.isEmpty()) state.message = tr("There are no notes to export.") else sending = ids
    }

    BackScaffold(tr("Settings"), { state.screen = Screen.Home }) {
        Section(tr("Security")) {
            // Asked again on coming back, in case a screen lock was just set in the system settings.
            val lockReady = remember(state.inactive) { BiometricKey.available(activity) }
            fun setQuick(on: Boolean) {
                if (!on) {
                    BiometricKey.disable(activity)
                    quick = false
                } else BiometricKey.prompt(activity, tr("Turn on biometric unlock"), BiometricKey.encryptCipher(), onSuccess = { c ->
                    if (state.attempt { BiometricKey.save(activity, c, v.dataKey()) }) quick = true
                }, onError = { state.message = it })
            }
            SettingRow(
                Icons.Outlined.Fingerprint, tr("Screen lock & biometrics"),
                if (lockReady) tr("Unlock with PIN, pattern, fingerprint or face") else tr("No screen lock on this phone. Tap to set one up."),
                trailing = { Switch(quick, ::setQuick, enabled = lockReady || quick) },
                onClick = {
                    if (lockReady || quick) setQuick(!quick)
                    else activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                },
            )
            SettingRow(Icons.Outlined.Timer, tr("Auto-lock"), tr("After leaving the app"))
            Segmented(listOf(0, 1, 5, 15), state.autoLockMinutes, { if (it == 0) tr("Now") else tr("%d min", it) }, state::setAutoLock)
            SettingRow(
                Icons.Outlined.PhonelinkLock, tr("Lock when the screen turns off"),
                trailing = { Switch(state.lockOnScreenOff, state::changeLockOnScreenOff) },
                onClick = { state.changeLockOnScreenOff(!state.lockOnScreenOff) },
            )
            SettingRow(Icons.Outlined.Key, tr("Change master password"), onClick = { sheet = Sheet.ChangePassword })
            fun setDuress(on: Boolean) {
                if (on) sheet = Sheet.Duress else if (state.attempt { v.setDuress(null) }) duress = false
            }
            SettingRow(
                Icons.Outlined.Warning, tr("Duress password"), tr("A second password that erases everything"),
                trailing = { Switch(duress, ::setDuress) },
                onClick = { setDuress(!duress) },
            )
            fun newPhrase() {
                confirm = Confirm(
                    tr("Recovery phrase"),
                    tr("12 words are shown once. A new phrase cancels the old one."),
                    tr("Show phrase"), false,
                ) {
                    ask = PasswordAsk(tr("Recovery phrase"), tr("Enter your master password."), tr("Show phrase")) { pw ->
                        v.checkPassword(pw)
                        val phrase = v.createRecovery()
                        scope.launch { state.recoveryToShow = phrase; hasRecovery = true }
                    }
                }
            }
            SettingRow(
                Icons.Outlined.TextSnippet, tr("Recovery phrase"),
                if (hasRecovery) tr("On. Tap to make a new one.") else tr("Off. A forgotten password can't be reset."),
                trailing = {
                    Switch(hasRecovery, { on ->
                        if (on) newPhrase() else confirm = Confirm(
                            tr("Remove recovery phrase?"), tr("If you then forget the master password, your notes are gone."), tr("Remove"), true,
                        ) { state.attempt { v.removeRecovery(); hasRecovery = false } }
                    })
                },
                onClick = ::newPhrase,
            )
        }
        Section(tr("Privacy")) {
            SettingRow(Icons.Outlined.ContentPaste, tr("Clear clipboard"), tr("After copying from a note"))
            Segmented(listOf(15, 30, 60), state.clipboardSeconds, { tr("%d sec", it) }, state::changeClipboardSeconds)
            SettingRow(
                Icons.Outlined.ScreenshotMonitor, tr("Allow screenshots"), tr("When off, notes can't be captured or recorded"),
                trailing = { Switch(state.allowScreenshots, { state.setAllowScreenshots(activity, it) }) },
                onClick = { state.setAllowScreenshots(activity, !state.allowScreenshots) },
            )
        }
        Section(tr("Appearance")) {
            SettingRow(Icons.Outlined.Language, tr("Language"), Lang.name(Lang.pref), onClick = { sheet = Sheet.Language })
            SettingRow(Icons.Outlined.Palette, tr("Theme"), tr("Light, dark, or follow the phone"))
            Segmented(ThemeMode.entries, state.theme, { tr(it.label) }, state::setThemeMode)
        }
        Section(tr("Backup & sharing")) {
            SettingRow(Icons.Outlined.Upload, tr("Export"), tr("To a file or QR codes"), onClick = { sheet = Sheet.Export })
            SettingRow(Icons.Outlined.Download, tr("Import"), tr("From a file or a QR scan"), onClick = { sheet = Sheet.Import })
            SettingRow(Icons.Outlined.FactCheck, tr("Test a backup"), tr("Check that a backup can be restored"), onClick = { testBackup.launch(arrayOf("*/*")) })
            fun setAuto(on: Boolean) {
                if (on) pickFolder.launch(null) else if (state.attempt { v.disableAutoBackup() }) {
                    state.changeBackupFolder(null)
                    autoBackup = false
                }
            }
            SettingRow(
                Icons.Outlined.Backup, tr("Automatic backup"),
                when {
                    !autoBackup -> tr("Encrypted copies in a folder you choose")
                    state.lastBackup == 0L -> tr("On. Saved when the app locks.")
                    else -> tr("Last backup: %s", java.text.DateFormat.getDateTimeInstance().format(Date(state.lastBackup)))
                },
                trailing = { Switch(autoBackup, ::setAuto) },
                onClick = { setAuto(!autoBackup) },
            )
        }
        Section(tr("About")) {
            SettingRow(Icons.Outlined.Info, tr("About GhostNotes"), tr("Version %s", VERSION), onClick = { sheet = Sheet.About })
        }
        Spacer(Modifier.height(16.dp))
    }

    when (sheet) {
        Sheet.Language -> AlertDialog(
            onDismissRequest = { sheet = null },
            title = { Text(tr("Language")) },
            text = {
                Column {
                    Lang.options.forEach { o ->
                        val pick = { state.setLanguage(o); sheet = null }
                        Row(Modifier.fillMaxWidth().clickable(onClick = pick), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(Lang.pref == o, pick)
                            Text(Lang.name(o))
                        }
                    }
                }
            },
            confirmButton = { TextButton({ sheet = null }) { Text(tr("Cancel")) } },
        )
        Sheet.About -> AlertDialog(
            onDismissRequest = { sheet = null },
            icon = { Icon(Icons.Outlined.Info, null) },
            title = { Text("GhostNotes $VERSION") },
            text = { Text(tr("Private notes that stay on your phone.\n\nEncrypted with your master password. No account, no cloud, no tracking, no internet permission.")) },
            confirmButton = { TextButton({ sheet = null }) { Text("OK") } },
            dismissButton = { TextButton({ sheet = Sheet.Security }) { Text(tr("How it's protected")) } },
        )
        Sheet.Security -> AlertDialog(
            onDismissRequest = { sheet = null },
            icon = { Icon(Icons.Outlined.Shield, null) },
            title = { Text(tr("How it's protected")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(
                        tr("Keys") to tr("Argon2id turns your master password into a key that unlocks a random data key. Each notebook then has its own key."),
                        tr("Encryption") to tr("AES-256-GCM covers note text, titles, tags, notebook names and files."),
                        tr("On this phone") to tr("Search runs on decrypted notes in memory only. Locking wipes the keys."),
                        tr("Limits") to tr("The file still shows how many items exist and their sizes. Text on screen or in your keyboard is outside the app's control."),
                    ).forEach { (head, body) ->
                        Column {
                            Text(head, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ sheet = null }) { Text("OK") } },
        )
        Sheet.Export -> ChoiceDialog(tr("Export"), { sheet = null }) {
            SettingRow(Icons.Outlined.InsertDriveFile, tr("File"), tr("The whole vault in one encrypted file"), onClick = { sheet = null; exportFile() })
            SettingRow(Icons.Outlined.QrCode2, tr("QR codes"), tr("Move your notes to another phone. No file is saved."), onClick = { sheet = null; exportQr() })
        }
        Sheet.Import -> ChoiceDialog(tr("Import"), { sheet = null }) {
            SettingRow(Icons.Outlined.InsertDriveFile, tr("File"), tr("A backup or shared notes"), onClick = { sheet = null; importFile.launch(arrayOf("*/*")) })
            SettingRow(Icons.Outlined.QrCodeScanner, tr("Scan QR code"), tr("Receive notes from another phone"), onClick = { sheet = null; scanning = true })
        }
        Sheet.ChangePassword -> ChangePasswordDialog(v, { sheet = null }) { phrase ->
            sheet = null
            // The data key changed, so the Keystore copy of the old one is useless.
            BiometricKey.reset(activity)
            val wasQuick = quick
            quick = false
            state.recoveryToShow = phrase
            state.message = tr("Master password changed.") + if (wasQuick) " " + tr("Turn biometric unlock on again.") else ""
            state.backupNow()
        }
        Sheet.Duress -> DuressDialog(v) { on -> sheet = null; if (on) duress = true }
        null -> {}
    }
    if (scanning) ScanDialog({ scanning = false }) { scanning = false; received = it }
    sending?.let { ShareDialog(state, it, "notes") { sending = null } }
    received?.let { ImportDialog(state, it) { received = null } }
    ask?.let { a -> PasswordAskDialog(a) { ask = null } }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(c.title) },
            text = { Text(c.text) },
            confirmButton = {
                TextButton({ confirm = null; c.run() }) {
                    Text(c.button, color = if (c.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("Cancel")) } },
        )
    }
    report?.let { (r, apply) ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text(if (apply == null) tr("Backup is good") else tr("Restore this backup?")) },
            text = {
                Text(
                    tr("Checked: %d notebooks, %d notes and %d files.", r.notebooks, r.notes, r.attachments) +
                        (if (r.protected > 0u) "\n" + tr("%d locked notebooks need their own passwords to open.", r.protected) else "") +
                        (if (apply != null) "\n\n" + tr("Everything now in this vault will be replaced.") else ""),
                )
            },
            confirmButton = {
                TextButton({ report = null; apply?.invoke() }) {
                    Text(
                        if (apply == null) "OK" else tr("Replace vault"),
                        color = if (apply == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = { if (apply != null) TextButton({ report = null }) { Text(tr("Cancel")) } },
        )
    }
}

@Composable
private fun PasswordAskDialog(a: PasswordAsk, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun go() = scope.launch {
        busy = true
        bg { a.work(pw) }.onSuccess { onDismiss() }.onFailure { error = errorText(it) }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(a.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(a.text)
                PasswordField(pw, tr("Password"), ImeAction.Done, { go() }) { pw = it }
                ErrorText(error)
            }
        },
        confirmButton = { TextButton({ go() }, enabled = !busy && pw.isNotEmpty()) { Text(if (busy) tr("Working…") else a.confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun ChangePasswordDialog(v: NotesVault, onCancel: () -> Unit, onDone: (String?) -> Unit) {
    var old by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        // Keys are being replaced while busy; closing now would lose the new recovery phrase.
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(tr("Change master password")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordField(old, tr("Current password")) { old = it }
                PasswordField(pw, tr("New password")) { pw = it }
                PasswordField(pw2, tr("Confirm new password"), ImeAction.Done) { pw2 = it }
                StrengthMeter(pw)
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = passwordProblem(pw, pw2)
                if (error == null) scope.launch {
                    busy = true
                    bg { v.changePassword(old, pw) }.onSuccess(onDone).onFailure { error = errorText(it) }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) tr("Working…") else tr("Change")) }
        },
        dismissButton = { TextButton(onCancel, enabled = !busy) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun DuressDialog(v: NotesVault, onDone: (Boolean) -> Unit) {
    var master by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text(tr("Duress password")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr("Typing this password on the lock screen permanently erases every note and opens an empty vault. Backups you saved elsewhere are not touched. Screen lock and biometric unlock do not trigger it."),
                    color = MaterialTheme.colorScheme.error,
                )
                PasswordField(master, tr("Master password")) { master = it }
                PasswordField(pw, tr("Duress password (8+ characters)")) { pw = it }
                PasswordField(pw2, tr("Confirm duress password"), ImeAction.Done) { pw2 = it }
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = when {
                    pw.length < 8 -> tr("Use at least 8 characters.")
                    pw != pw2 -> tr("Passwords do not match.")
                    else -> null
                }
                if (error == null) scope.launch {
                    busy = true
                    bg { v.checkPassword(master); v.setDuress(pw) }.onSuccess { onDone(true) }.onFailure { error = errorText(it) }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) tr("Working…") else tr("Turn on")) }
        },
        dismissButton = { TextButton({ onDone(false) }) { Text(tr("Cancel")) } },
    )
}
