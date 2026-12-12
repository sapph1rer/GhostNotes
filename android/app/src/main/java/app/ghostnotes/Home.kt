package app.ghostnotes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import uniffi.ghostnotes_ffi.NoteView
import uniffi.ghostnotes_ffi.NotebookView
import uniffi.ghostnotes_ffi.SortBy

@Composable
fun HomeScreen(state: AppState, activity: MainActivity) {
    val search = remember { FocusRequester() }
    var askPassword by remember { mutableStateOf<NotebookView?>(null) }
    LaunchedEffect(state.query, state.sort) { state.refresh() }
    BackHandler(state.pane != Pane.All) { state.show(Pane.All) }

    fun newNote() {
        val books = state.notebooks.filter { it.open }
        val target = (state.pane as? Pane.Notebook)?.id?.takeIf { id -> books.any { it.id == id } }
            ?: books.firstOrNull { !it.protected }?.id ?: books.firstOrNull()?.id ?: return
        state.attempt { state.screen = Screen.Note(state.vault!!.createNote(target)) }
    }

    fun openBook(b: NotebookView) = if (b.open) state.show(Pane.Notebook(b.id)) else askPassword = b

    Row(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(
            Modifier.width(72.dp).fillMaxHeight().background(Ink.rail).padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RailButton(Icons.Outlined.Edit, "New note", false, ::newNote)
            RailButton(Icons.Outlined.Search, "Search", false) {
                if (state.pane == Pane.Notebooks || state.pane == Pane.Tags) state.show(Pane.All)
                runCatching { search.requestFocus() }
            }
            RailButton(Icons.AutoMirrored.Outlined.MenuBook, "All notes", state.pane == Pane.All) { state.show(Pane.All) }
            RailButton(Icons.Outlined.StarOutline, "Starred", state.pane == Pane.Starred) { state.show(Pane.Starred) }
            RailButton(Icons.Outlined.Folder, "Notebooks", state.pane == Pane.Notebooks || state.pane is Pane.Notebook) { state.show(Pane.Notebooks) }
            RailButton(Icons.AutoMirrored.Outlined.Label, "Tags", state.pane == Pane.Tags || state.pane is Pane.Tag) { state.show(Pane.Tags) }
            RailButton(Icons.Outlined.DeleteOutline, "Trash", state.pane == Pane.Trash) { state.show(Pane.Trash) }
            Spacer(Modifier.weight(1f))
            RailButton(Icons.Outlined.Lock, "Panic lock", false, activity::panic)
            RailButton(Icons.Outlined.Settings, "Settings", false) { state.screen = Screen.Settings }
        }
        VerticalDivider(color = Ink.line)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text(
                "GhostNotes", Modifier.padding(start = 20.dp, top = 18.dp, bottom = 14.dp),
                fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ink.text,
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Box(Modifier.weight(1f)) {
                when (val p = state.pane) {
                    Pane.Notebooks -> NotebooksPane(state, ::openBook)
                    Pane.Tags -> TagsPane(state)
                    else -> NotesPane(state, p, search, ::newNote, ::openBook)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = Ink.dim)
                Spacer(Modifier.width(8.dp))
                Text("Encrypted · Offline", color = Ink.dim, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    askPassword?.let { b ->
        NotebookPasswordDialog(state, b, onDismiss = { askPassword = null }) {
            askPassword = null
            state.show(Pane.Notebook(b.id))
        }
    }
    state.recoveryToShow?.let { RecoveryPhraseDialog(it) { state.recoveryToShow = null } }
    MessageDialog(state)
}

@Composable
fun MessageDialog(state: AppState) {
    val m = state.message ?: return
    AlertDialog(onDismissRequest = { state.message = null }, text = { Text(m) }, confirmButton = { TextButton({ state.message = null }) { Text("OK") } })
}

@Composable
private fun RailButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(if (selected) Ink.card else Color.Transparent).clickable(onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center,
) { Icon(icon, label, Modifier.size(26.dp), tint = if (selected) Ink.text else Ink.dim) }

private fun paneTitle(state: AppState, p: Pane) = when (p) {
    Pane.All -> "All Notes"
    Pane.Starred -> "Starred"
    Pane.Trash -> "Trash"
    is Pane.Notebook -> state.notebookName(p.id)
    is Pane.Tag -> "#${p.name}"
    else -> ""
}

@Composable
private fun NotesPane(state: AppState, p: Pane, search: FocusRequester, newNote: () -> Unit, openBook: (NotebookView) -> Unit) {
    var sortMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(paneTitle(state, p), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box {
                IconButton({ sortMenu = true }) { Icon(Icons.Outlined.SwapVert, "Sort", tint = Ink.dim) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    listOf(SortBy.UPDATED to "Last edited", SortBy.CREATED to "Created", SortBy.TITLE to "Title").forEach { (s, label) ->
                        DropdownMenuItem({ Text(label) }, { state.sort = s; sortMenu = false },
                            trailingIcon = { if (state.sort == s) Icon(Icons.Outlined.Check, null) })
                    }
                }
            }
            if (p == Pane.Trash) {
                TextButton({ state.attempt { state.vault!!.emptyTrash() }; state.refresh() }, enabled = state.notes.isNotEmpty()) { Text("Empty") }
            } else {
                IconButton(newNote) { Icon(Icons.AutoMirrored.Outlined.NoteAdd, "New note", tint = Ink.dim) }
            }
        }
        SearchField(state.query, { state.query = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(search))
        val book = (p as? Pane.Notebook)?.let { b -> state.notebooks.firstOrNull { it.id == b.id } }
        if (book != null && !book.open) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(40.dp), tint = Ink.dim)
                Text("This notebook is locked", color = Ink.dim)
                TextButton({ openBook(book) }) { Text("Unlock notebook") }
            }
            return
        }
        if (state.notes.isEmpty()) {
            Text(
                if (state.query.isNotBlank()) "No notes match." else if (p == Pane.Trash) "Trash is empty." else "No notes yet.",
                Modifier.padding(24.dp), color = Ink.dim,
            )
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.notes, key = { it.id }) { n -> NoteCard(state, n) }
        }
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) = BasicTextField(
    value, onChange, modifier.fillMaxWidth(), singleLine = true,
    textStyle = TextStyle(color = Ink.text, fontSize = 17.sp), cursorBrush = SolidColor(Ink.accent),
    decorationBox = { inner ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.field).padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = Ink.dim)
            Spacer(Modifier.width(10.dp))
            Box {
                if (value.isEmpty()) Text("Search notes...", color = Ink.dim, fontSize = 17.sp)
                inner()
            }
        }
    },
)

private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
private val timeFmt = SimpleDateFormat("yyyy-MM-dd, HH:mm", Locale.ROOT)

fun shortDate(ms: Long): String {
    val today = dayFmt.format(Date())
    val d = Date(ms)
    return if (dayFmt.format(d) == today) timeFmt.format(d) else dayFmt.format(d)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteCard(state: AppState, n: NoteView) {
    var menu by remember { mutableStateOf(false) }
    val v = state.vault!!
    fun save(change: NoteView) { state.attempt { v.saveNote(change) }; state.refresh() }
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { state.screen = Screen.Note(n.id) },
        color = Ink.card,
    ) {
        Column(Modifier.padding(start = 18.dp, top = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    n.title.ifBlank { "Untitled" }, Modifier.weight(1f).padding(top = 4.dp),
                    fontSize = 18.sp, color = if (n.title.isBlank()) Ink.dim else Ink.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (n.starred) Icon(Icons.Filled.Star, "Starred", Modifier.padding(top = 6.dp).size(20.dp), tint = Ink.star)
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "More", tint = Ink.dim) }
                    DropdownMenu(menu, { menu = false }) {
                        if (!n.trashed) {
                            DropdownMenuItem({ Text(if (n.starred) "Unstar" else "Star") }, { menu = false; save(n.copy(starred = !n.starred)) })
                            DropdownMenuItem({ Text("Move to trash") }, { menu = false; save(n.copy(trashed = true)) })
                        } else {
                            DropdownMenuItem({ Text("Restore") }, { menu = false; save(n.copy(trashed = false)) })
                            DropdownMenuItem({ Text("Delete forever") }, { menu = false; state.attempt { v.deleteNote(n.id) }; state.refresh() })
                        }
                    }
                }
            }
            if (n.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                n.tags.forEach { TagChip(it) }
            }
            Text(shortDate(n.updated), color = Ink.dim, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private val tagColors = listOf(
    Color(0xFF3A2E10) to Color(0xFFF2C14E), Color(0xFF3B1A1A) to Color(0xFFF28B82), Color(0xFF2A2342) to Color(0xFFB9A6FF),
    Color(0xFF14301F) to Color(0xFF7FD6A0), Color(0xFF152A40) to Color(0xFF8FC1FF), Color(0xFF0F3333) to Color(0xFF7FD1D1),
)

@Composable
fun TagChip(tag: String, onRemove: (() -> Unit)? = null) {
    val (bg, fg) = tagColors[Math.floorMod(tag.lowercase().hashCode(), tagColors.size)]
    Surface(shape = RoundedCornerShape(50), color = bg, border = BorderStroke(1.dp, fg.copy(alpha = 0.35f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tag, color = fg, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (onRemove != null) Text("  ✕", color = fg, modifier = Modifier.clickable(onClickLabel = "Remove $tag", onClick = onRemove))
        }
    }
}

@Composable
private fun NotebooksPane(state: AppState, openBook: (NotebookView) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NotebookView?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Notebooks", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton({ creating = true }) { Icon(Icons.Outlined.Add, "New notebook", tint = Ink.dim) }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(state.notebooks, key = { it.id }) { b ->
                Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { openBook(b) }, color = Ink.card) {
                    Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (!b.protected) Icons.Outlined.Folder else if (b.open) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                            null, tint = if (b.protected) Ink.accent else Ink.dim,
                        )
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(b.name, fontSize = 17.sp)
                            Text(if (b.open) "${b.notes} notes" else "Locked", color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ editing = b }) { Icon(Icons.Outlined.MoreVert, "Notebook options", tint = Ink.dim) }
                    }
                }
            }
        }
    }
    if (creating) NewNotebookDialog(state) { creating = false }
    editing?.let { NotebookOptions(state, it) { editing = null } }
}

@Composable
private fun TagsPane(state: AppState) = Column(Modifier.fillMaxSize()) {
    Text("Tags", Modifier.padding(start = 20.dp, top = 18.dp), style = MaterialTheme.typography.titleMedium)
    if (state.tags.isEmpty()) Text("No tags yet. Add them from a note.", Modifier.padding(20.dp), color = Ink.dim)
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(state.tags) { t -> Box(Modifier.clickable { state.show(Pane.Tag(t)) }) { TagChip(t) } }
    }
}

@Composable
private fun NotebookPasswordDialog(state: AppState, b: NotebookView, onDismiss: () -> Unit, onOpened: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun open() = scope.launch {
        busy = true
        bg { state.vault!!.openNotebook(b.id, pw) }.onSuccess { state.refresh(); onOpened() }.onFailure { error = it.message }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unlock “${b.name}”") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { PasswordField(pw, "Notebook password", onDone = { open() }) { pw = it }; ErrorText(error) } },
        confirmButton = { TextButton({ open() }, enabled = !busy && pw.isNotEmpty()) { Text(if (busy) "Unlocking…" else "Unlock") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewNotebookDialog(state: AppState, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var protect by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New notebook") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(protect, { protect = it })
                    Text("Lock with its own password")
                }
                if (protect) {
                    PasswordField(pw, "Notebook password") { pw = it }
                    PasswordField(pw2, "Confirm password", androidx.compose.ui.text.input.ImeAction.Done) { pw2 = it }
                    StrengthMeter(pw)
                    Text("This password can't be recovered, not even with the recovery phrase.", color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = if (protect) passwordProblem(pw, pw2) else null
                if (error == null) scope.launch {
                    busy = true
                    bg { state.vault!!.createNotebook(name, pw.takeIf { protect }) }.onSuccess { state.refresh(); onDismiss() }.onFailure { error = it.message }
                    busy = false
                }
            }, enabled = !busy && name.isNotBlank()) { Text(if (busy) "Creating…" else "Create") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NotebookOptions(state: AppState, b: NotebookView, onDismiss: () -> Unit) {
    val v = state.vault!!
    var mode by remember { mutableStateOf("menu") }
    var text by remember { mutableStateOf(b.name) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun run(block: () -> Unit) = scope.launch {
        busy = true
        bg(block).onSuccess { state.refresh(); onDismiss() }.onFailure { error = it.message }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(b.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (mode) {
                    "menu" -> {
                        @Composable fun Item(label: String, onClick: () -> Unit) =
                            Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), fontSize = 16.sp)
                        if (b.open) Item("Rename") { mode = "rename" }
                        if (b.open) Item(if (b.protected) "Change password" else "Lock with a password") { mode = "password" }
                        if (b.open && b.protected) Item("Remove password") { run { v.setNotebookPassword(b.id, null) } }
                        if (b.open && b.protected) Item("Lock now") { run { v.closeNotebook(b.id) } }
                        Item("Delete notebook…") { mode = "delete" }
                    }
                    "rename" -> OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    "password" -> {
                        PasswordField(pw, "New notebook password") { pw = it }
                        PasswordField(pw2, "Confirm password") { pw2 = it }
                        StrengthMeter(pw)
                        Text("Only this password opens the notebook. It can't be recovered.", color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                    }
                    "delete" -> Text("Delete “${b.name}” and every note and file in it? This can't be undone.")
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            when (mode) {
                "rename" -> TextButton({ run { v.renameNotebook(b.id, text) } }, enabled = !busy) { Text("Save") }
                "password" -> TextButton({
                    error = passwordProblem(pw, pw2)
                    if (error == null) run { v.setNotebookPassword(b.id, pw) }
                }, enabled = !busy) { Text(if (busy) "Saving…" else "Save") }
                "delete" -> TextButton({
                    run { v.deleteNotebook(b.id) }
                    if (state.pane == Pane.Notebook(b.id)) state.pane = Pane.Notebooks
                }, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                else -> {}
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
