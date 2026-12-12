package app.ghostnotes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.QrCode
import uniffi.ghostnotes_ffi.qrCodes

/** Seals the chosen notes under a password, then shows them as QR codes or saves them as a file. */
@Composable
fun ShareDialog(state: AppState, ids: List<String>, fileName: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sealed by remember { mutableStateOf<ByteArray?>(null) }
    var codes by remember { mutableStateOf<List<QrCode>?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = sealed
        if (uri != null && bytes != null) runCatching { writeTo(ctx, uri, bytes) }.onFailure { state.message = errorText(it) }
        onDismiss()
    }
    codes?.let { QrShowDialog(it, onDismiss); return }

    fun go(asQr: Boolean) {
        error = passwordProblem(pw, pw2)
        if (error != null || busy) return
        scope.launch {
            busy = true
            val v = state.vault!!
            if (asQr) bg { qrCodes(v.exportNotes(ids, pw, false)) }.onSuccess { codes = it }.onFailure { error = errorText(it) }
            else bg { v.exportNotes(ids, pw, true) }
                .onSuccess { sealed = it; save.launch(fileName.replace(Regex("[^\\w -]"), "").ifBlank { "notes" } + ".gnote") }
                .onFailure { error = errorText(it) }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Share %d notes", ids.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Set a password for this share. The other side needs it to open the notes."), color = Ink.dim)
                PasswordField(pw, tr("Share password (8+ characters)")) { pw = it }
                PasswordField(pw2, tr("Confirm password"), ImeAction.Done) { pw2 = it }
                StrengthMeter(pw)
                ErrorText(error)
                Button({ go(true) }, Modifier.fillMaxWidth(), enabled = !busy) {
                    Icon(Icons.Outlined.QrCode2, null)
                    Text("  " + if (busy) tr("Encrypting…") else tr("Show QR code"))
                }
                OutlinedButton({ go(false) }, Modifier.fillMaxWidth(), enabled = !busy) {
                    Icon(Icons.Outlined.InsertDriveFile, null)
                    Text("  " + tr("Save file"))
                }
                Text(tr("QR codes carry text only. Use a file to include attachments."), color = Ink.dim)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
    )
}

/** Cycles through the codes so the other phone can just keep its camera on the screen. */
@Composable
private fun QrShowDialog(codes: List<QrCode>, onDismiss: () -> Unit) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    var i by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(true) }
    LaunchedEffect(auto) {
        while (auto && codes.size > 1) {
            delay(900)
            i = (i + 1) % codes.size
        }
    }
    BackScaffold(tr("Export as QR codes"), onDismiss) {
        Text(tr("On the other phone open GhostNotes, tap the scan icon and point it here. Then enter the share password."), style = MaterialTheme.typography.bodyLarge)
        QrImage(codes[i])
        if (codes.size > 1) {
            LinearProgressIndicator({ (i + 1f) / codes.size }, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ auto = false; i = (i + codes.size - 1) % codes.size }) { Text(tr("Previous")) }
                Text(tr("%d of %d", i + 1, codes.size), style = MaterialTheme.typography.titleMedium)
                Button({ auto = false; i = (i + 1) % codes.size }) { Text(tr("Next")) }
            }
            if (!auto) TextButton({ auto = true }, Modifier.fillMaxWidth()) { Text(tr("Play automatically")) }
        }
        Button(onDismiss, Modifier.fillMaxWidth()) { Text(tr("Done")) }
    }
}

/** Always black on white with a quiet border, whatever the theme. */
@Composable
private fun QrImage(code: QrCode) = Canvas(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color.White)) {
    val n = code.size.toInt()
    val cell = size.width / (n + 8)
    for (y in 0 until n) for (x in 0 until n) {
        if (code.modules[y * n + x] != 0.toByte()) drawRect(Color.Black, Offset((x + 4) * cell, (y + 4) * cell), Size(cell + 0.5f, cell + 0.5f))
    }
}

/** Asks for the share password and adds the notes to the first open notebook. */
@Composable
fun ImportDialog(state: AppState, bytes: ByteArray, onDismiss: () -> Unit) {
    val target = state.notebooks.firstOrNull { it.open && !it.protected } ?: state.notebooks.firstOrNull { it.open }
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (target == null) {
        LaunchedEffect(Unit) { state.message = tr("Unlock a notebook first."); onDismiss() }
        return
    }
    fun go() = scope.launch {
        busy = true
        bg { state.vault!!.importNotes(bytes, pw, target.id) }
            .onSuccess { state.refresh(); state.message = tr("%d notes imported into “%s”.", it, target.name); onDismiss() }
            .onFailure { error = errorText(it) }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Import shared notes")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("Enter the share password. The notes go into “%s”.", target.name))
                PasswordField(pw, tr("Password"), ImeAction.Done, { go() }) { pw = it }
                ErrorText(error)
            }
        },
        confirmButton = { TextButton({ go() }, enabled = !busy && pw.isNotEmpty()) { Text(if (busy) tr("Working…") else tr("Import")) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
    )
}
