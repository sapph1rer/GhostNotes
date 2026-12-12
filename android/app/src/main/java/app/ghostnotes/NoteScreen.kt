package app.ghostnotes

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.AttachmentView
import uniffi.ghostnotes_ffi.NoteView

private val editedFmt = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.ENGLISH)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteScreen(state: AppState, activity: MainActivity, id: String) {
    val v = state.vault ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val initial = remember(id) { runCatching { v.note(id) }.getOrNull() }
    if (initial == null) {
        LaunchedEffect(Unit) { state.screen = Screen.Home }
        return
    }
    var draft by remember(id) { mutableStateOf(initial) }
    var saved by remember(id) { mutableStateOf(initial) }
    var editing by remember(id) { mutableStateOf(initial.body.isEmpty() && !initial.readOnly) }
    var menu by remember { mutableStateOf(false) }
    var addingTag by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<AttachmentView?>(null) }
    var attachments by remember(id) { mutableStateOf(v.attachments(id)) }

    fun save() {
        if (draft == saved) return
        state.attempt { saved = v.saveNote(draft) }
        // Keep what the user is typing; take only what Rust decides (dates, cleaned tags).
        draft = draft.copy(updated = saved.updated, tags = saved.tags)
    }

    fun close() {
        save()
        state.screen = Screen.Home
        state.refresh()
    }

    LaunchedEffect(draft) {
        delay(700)
        save()
    }
    DisposableEffect(id) { onDispose { save() } }
    BackHandler(onBack = ::close)

    val attach = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            bg { readPicked(ctx, uri).let { f -> v.addAttachment(id, f.name, f.mime, f.bytes) } }
                .onSuccess { attachments = v.attachments(id) }
                .onFailure { state.message = it.message }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(::close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Spacer(Modifier.weight(1f))
            Surface(shape = RoundedCornerShape(10.dp), color = Ink.card, border = BorderStroke(1.dp, Ink.line)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, null, Modifier.size(16.dp), tint = Ink.dim)
                    Spacer(Modifier.width(6.dp))
                    Text(if (draft.readOnly) "Read-only" else "E2EE", color = Ink.dim, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.width(10.dp))
            Surface(shape = RoundedCornerShape(12.dp), color = Ink.field, border = BorderStroke(1.dp, Ink.line)) {
                Row(Modifier.padding(3.dp)) {
                    ModeButton(Icons.Outlined.Edit, "Edit", editing) {
                        if (draft.readOnly) state.message = "This note is read-only. Turn it off in the ⋯ menu to edit." else editing = true
                    }
                    ModeButton(Icons.Outlined.Visibility, "Preview", !editing) { editing = false; save() }
                }
            }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreHoriz, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(if (draft.starred) "Unstar" else "Star") }, { menu = false; draft = draft.copy(starred = !draft.starred) })
                    DropdownMenuItem({ Text(if (draft.readOnly) "Allow editing" else "Make read-only") }, {
                        menu = false
                        save()
                        draft = draft.copy(readOnly = !draft.readOnly)
                        if (draft.readOnly) editing = false
                    })
                    DropdownMenuItem({ Text("Copy text") }, { menu = false; SecureClipboard.copy(ctx, draft.body, state.clipboardSeconds) })
                    if (!draft.readOnly) DropdownMenuItem({ Text("Attach file") }, { menu = false; attach.launch(arrayOf("*/*")) })
                    DropdownMenuItem({ Text("Move to notebook…") }, { menu = false; moving = true })
                    DropdownMenuItem({ Text("Share encrypted…") }, { menu = false; save(); sharing = true })
                    DropdownMenuItem({ Text("Move to trash") }, { menu = false; draft = draft.copy(trashed = true); close() })
                }
            }
        }
        HorizontalDivider(color = Ink.line)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val titleStyle = TextStyle(color = Ink.text, fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp)
                if (editing) BasicTextField(
                    draft.title, { draft = draft.copy(title = it) }, Modifier.fillMaxWidth(), textStyle = titleStyle,
                    cursorBrush = SolidColor(Ink.accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    decorationBox = { inner -> Box { if (draft.title.isEmpty()) Text("Title", style = titleStyle.copy(color = Ink.dim)); inner() } },
                ) else Text(draft.title.ifBlank { "Untitled" }, style = titleStyle)

                MetaRow(Icons.Outlined.Folder) {
                    Text(state.notebookName(draft.notebook), Modifier.clickable { moving = true }, color = Ink.dim, fontSize = 17.sp)
                }
                MetaRow(Icons.AutoMirrored.Outlined.Label) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        draft.tags.forEach { t ->
                            TagChip(t, onRemove = if (draft.readOnly) null else ({ draft = draft.copy(tags = draft.tags - t) }))
                        }
                        if (!draft.readOnly) Surface(
                            Modifier.clip(RoundedCornerShape(50)).clickable { addingTag = true },
                            shape = RoundedCornerShape(50), color = Color.Transparent, border = BorderStroke(1.dp, Ink.line),
                        ) { Text("+ Add tag", Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = Ink.dim, fontSize = 14.sp) }
                    }
                }
                MetaRow(Icons.Outlined.CalendarMonth) {
                    Text("Edited ${editedFmt.format(Date(saved.updated))}", color = Ink.dim, fontSize = 15.sp)
                }
            }
            HorizontalDivider(color = Ink.line)
            Box(Modifier.padding(20.dp)) {
                if (editing) {
                    val bodyStyle = TextStyle(color = Ink.text, fontSize = 16.sp, lineHeight = 25.sp, fontFamily = FontFamily.Monospace)
                    BasicTextField(
                        draft.body, { draft = draft.copy(body = it) }, Modifier.fillMaxWidth().heightIn(min = 300.dp),
                        textStyle = bodyStyle, cursorBrush = SolidColor(Ink.accent),
                        decorationBox = { inner ->
                            Box {
                                if (draft.body.isEmpty()) Text("Write in Markdown: # heading, **bold**, - [ ] task, ```code```, | table |", style = bodyStyle.copy(color = Ink.dim))
                                inner()
                            }
                        },
                    )
                } else {
                    Markdown(draft.body, state.clipboardSeconds, onToggle = if (draft.readOnly) null else { at ->
                        val b = StringBuilder(draft.body)
                        if (at + 1 < b.length) {
                            b.setCharAt(at + 1, if (b[at + 1] == ' ') 'x' else ' ')
                            draft = draft.copy(body = b.toString())
                        }
                    })
                }
            }
            if (attachments.isNotEmpty()) {
                HorizontalDivider(color = Ink.line)
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Encrypted attachments", color = Ink.dim, style = MaterialTheme.typography.labelLarge)
                    attachments.forEach { a ->
                        Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { viewing = a }, color = Ink.card) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, null, tint = Ink.dim)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(a.name, maxLines = 1)
                                    Text(sizeText(a.size.toLong()), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (addingTag) TagDialog(onDismiss = { addingTag = false }) { t -> draft = draft.copy(tags = draft.tags + t); addingTag = false }
    if (moving) MoveDialog(state, draft, onDismiss = { moving = false }) { nb ->
        save()
        if (state.attempt { v.moveNote(id, nb) }) {
            saved = v.note(id)
            draft = draft.copy(notebook = saved.notebook)
            state.refresh()
        }
        moving = false
    }
    if (sharing) ShareDialog(state, draft) { sharing = false }
    viewing?.let { a ->
        AttachmentViewer(state, a, draft.readOnly, onDismiss = { viewing = null }) { attachments = v.attachments(id); viewing = null }
    }
}

fun sizeText(b: Long) = when {
    b < 1024 -> "$b B"
    b < 1 shl 20 -> "${b / 1024} KB"
    else -> "%.1f MB".format(b / 1048576.0)
}

@Composable
private fun ModeButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)).background(if (selected) Color(0xFF3A3A3E) else Color.Transparent).clickable(onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center,
) { Icon(icon, label, Modifier.size(22.dp), tint = if (selected) Ink.text else Ink.dim) }

@Composable
private fun MetaRow(icon: ImageVector, content: @Composable () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(22.dp), tint = Ink.dim)
    Spacer(Modifier.width(14.dp))
    content()
}

@Composable
private fun TagDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add tag") },
        text = {
            androidx.compose.material3.OutlinedTextField(
                t, { t = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Tag") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { if (t.isNotBlank()) onAdd(t.trim()) }),
            )
        },
        confirmButton = { TextButton({ onAdd(t.trim()) }, enabled = t.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MoveDialog(state: AppState, note: NoteView, onDismiss: () -> Unit, onMove: (String) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Move to notebook") },
    text = {
        Column {
            state.notebooks.filter { it.open }.forEach { b ->
                Row(Modifier.fillMaxWidth().clickable { onMove(b.id) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (b.protected) Icons.Outlined.Lock else Icons.Outlined.Folder, null, tint = Ink.dim)
                    Spacer(Modifier.width(12.dp))
                    Text(b.name, fontWeight = if (b.id == note.notebook) FontWeight.Bold else null)
                }
            }
            Text("Locked notebooks must be unlocked first.", color = Ink.dim, style = MaterialTheme.typography.bodySmall)
        }
    },
    confirmButton = { TextButton(onDismiss) { Text("Cancel") } },
)

/** Seals the note and its files under a password and saves the file wherever the user picks. */
@Composable
private fun ShareDialog(state: AppState, note: NoteView, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sealed by remember { mutableStateOf<ByteArray?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = sealed
        if (uri != null && bytes != null) runCatching { writeTo(ctx, uri, bytes) }.onFailure { state.message = it.message }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share encrypted") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Creates a .gnote file with this note and its attachments, encrypted with a password. Send the file and tell the password another way.", color = Ink.dim)
                PasswordField(pw, "Share password (8+ characters)") { pw = it }
                PasswordField(pw2, "Confirm password", ImeAction.Done) { pw2 = it }
                StrengthMeter(pw)
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = passwordProblem(pw, pw2)
                if (error == null) scope.launch {
                    busy = true
                    bg { state.vault!!.exportNote(note.id, pw) }
                        .onSuccess { sealed = it; save.launch(note.title.ifBlank { "note" }.replace(Regex("[^\\w -]"), "") + ".gnote") }
                        .onFailure { error = it.message }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) "Encrypting…" else "Save file") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Shows an attachment from memory: images and (Android 11+) PDFs in-app; anything else can be saved out on request. */
@Composable
private fun AttachmentViewer(state: AppState, a: AttachmentView, readOnly: Boolean, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val v = state.vault!!
    var data by remember { mutableStateOf<ByteArray?>(null) }
    var confirmExport by remember { mutableStateOf(false) }
    LaunchedEffect(a.id) { bg { v.attachmentData(a.id) }.onSuccess { data = it }.onFailure { state.message = it.message; onDismiss() } }
    DisposableEffect(a.id) { onDispose { data?.fill(0) } }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(a.mime)) { uri ->
        val bytes = data
        if (uri != null && bytes != null) runCatching { writeTo(ctx, uri, bytes) }.onFailure { state.message = it.message }
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink.bg) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onDismiss) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close") }
                    Text(a.name, Modifier.weight(1f), maxLines = 1)
                    TextButton({ confirmExport = true }) { Text("Save copy") }
                    if (!readOnly) TextButton({ if (state.attempt { v.deleteAttachment(a.id) }) onDeleted() }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                val bytes = data
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        bytes == null -> Text("Decrypting…", color = Ink.dim)
                        a.mime.startsWith("image/") -> {
                            val bmp = remember(bytes) { decodeImage(bytes) }
                            if (bmp != null) Image(bmp.asImageBitmap(), a.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else Text("Can't show this image.", color = Ink.dim)
                        }
                        a.mime == "application/pdf" && Build.VERSION.SDK_INT >= 30 -> PdfPages(bytes)
                        a.mime.startsWith("text/") && bytes.size < 2 shl 20 -> Text(
                            String(bytes), Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            fontFamily = FontFamily.Monospace, fontSize = 14.sp,
                        )
                        else -> Text("This file type can't be shown inside GhostNotes.\nUse “Save copy” to open it elsewhere.", Modifier.padding(24.dp), color = Ink.dim)
                    }
                }
            }
        }
    }
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text("Save an unencrypted copy?") },
        text = { Text("The copy you save is not protected by GhostNotes. Anyone or any app with access to that folder can read it.") },
        confirmButton = { TextButton({ confirmExport = false; export.launch(a.name) }) { Text("Save copy") } },
        dismissButton = { TextButton({ confirmExport = false }) { Text("Cancel") } },
    )
}

@Composable
private fun PdfPages(bytes: ByteArray) {
    val renderer = remember(bytes) { runCatching { PdfRenderer(memoryFile(bytes)) }.getOrNull() }
    DisposableEffect(renderer) { onDispose { renderer?.close() } }
    if (renderer == null) {
        Text("Can't open this PDF.", color = Ink.dim)
        return
    }
    val width = LocalContext.current.resources.displayMetrics.widthPixels
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(renderer.pageCount) { i ->
            val bmp = remember(i) {
                synchronized(renderer) {
                    renderer.openPage(i).use { p ->
                        Bitmap.createBitmap(width, width * p.height / p.width, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(android.graphics.Color.WHITE)
                            p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
            Image(bmp.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxWidth().height((bmp.height / LocalContext.current.resources.displayMetrics.density).dp))
        }
    }
}
