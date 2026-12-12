package app.ghostnotes

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.FilledIconButton
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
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
    var scanning by remember { mutableStateOf(false) }
    var received by remember { mutableStateOf<ByteArray?>(null) }
    var selected by remember(state.pane) { mutableStateOf(setOf<String>()) }
    LaunchedEffect(state.query, state.sort) { state.refresh() }
    BackHandler(state.pane != Pane.All) { state.show(Pane.All) }

    fun newNote() {
        val books = state.notebooks.filter { it.open }
        val target = (state.pane as? Pane.Notebook)?.id?.takeIf { id -> books.any { it.id == id } }
            ?: books.firstOrNull { !it.protected }?.id ?: books.firstOrNull()?.id ?: return
        state.attempt { state.screen = Screen.Note(state.vault!!.createNote(target)) }
    }

    fun openBook(b: NotebookView) = if (b.open) state.show(Pane.Notebook(b.id)) else askPassword = b

    val chosen = state.notes.filter { it.id in selected }
    // Registered after the pane's handler, so Back leaves selection first.
    BackHandler(chosen.isNotEmpty()) { selected = emptySet() }

    Column(Modifier.fillMaxSize()) {
    // The selection panel covers the navigation bar area itself.
    val sides = if (chosen.isEmpty()) WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom else WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    Row(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(sides))) {
        Column(
            Modifier.width(68.dp).fillMaxHeight().background(Ink.rail).padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledIconButton(::newNote, Modifier.size(52.dp), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Outlined.Edit, tr("New note")) }
            Spacer(Modifier.height(8.dp))
            RailButton(Icons.Outlined.Search, tr("Search"), false) {
                if (state.pane == Pane.Notebooks || state.pane == Pane.Tags) state.show(Pane.All)
                runCatching { search.requestFocus() }
            }
            RailButton(Icons.AutoMirrored.Outlined.MenuBook, tr("All notes"), state.pane == Pane.All) { state.show(Pane.All) }
            RailButton(Icons.Outlined.StarOutline, tr("Starred"), state.pane == Pane.Starred) { state.show(Pane.Starred) }
            RailButton(Icons.Outlined.Folder, tr("Notebooks"), state.pane == Pane.Notebooks || state.pane is Pane.Notebook) { state.show(Pane.Notebooks) }
            RailButton(Icons.AutoMirrored.Outlined.Label, tr("Tags"), state.pane == Pane.Tags || state.pane is Pane.Tag) { state.show(Pane.Tags) }
            RailButton(Icons.Outlined.DeleteOutline, tr("Trash"), state.pane == Pane.Trash) { state.show(Pane.Trash) }
            Spacer(Modifier.weight(1f))
            RailButton(Icons.Outlined.Lock, tr("Panic lock"), false, activity::panic)
            RailButton(Icons.Outlined.Settings, tr("Settings"), false) { state.screen = Screen.Settings }
        }
        VerticalDivider(color = Ink.line)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.padding(start = 18.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.logo), null, Modifier.size(32.dp))
                Spacer(Modifier.width(10.dp))
                Text("GhostNotes", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Ink.text)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Box(Modifier.weight(1f)) {
                when (val p = state.pane) {
                    Pane.Notebooks -> NotebooksPane(state, ::openBook)
                    Pane.Tags -> TagsPane(state)
                    else -> NotesPane(state, p, search, ::newNote, ::openBook, { scanning = true }, chosen.mapTo(mutableSetOf()) { it.id }) { id ->
                        selected = if (id in selected) selected - id else selected + id
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = Ink.dim)
                Spacer(Modifier.width(8.dp))
                Text(tr("Encrypted · Offline"), color = Ink.dim, style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    AnimatedVisibility(chosen.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        SelectionActions(state, chosen, { selected = state.notes.mapTo(mutableSetOf()) { it.id } }) { selected = emptySet() }
    }
    }

    if (scanning) ScanDialog({ scanning = false }) { scanning = false; received = it }
    received?.let { ImportDialog(state, it) { received = null } }

    askPassword?.let { b ->
        NotebookPasswordDialog(state, b, onDismiss = { askPassword = null }) {
            askPassword = null
            state.show(Pane.Notebook(b.id))
        }
    }
}

@Composable
fun MessageDialog(state: AppState) {
    val m = state.message ?: return
    AlertDialog(onDismissRequest = { state.message = null }, text = { Text(m) }, confirmButton = { TextButton({ state.message = null }) { Text("OK") } })
}

@Composable
private fun RailButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "rail")
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(bg).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(26.dp), tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else Ink.dim) }
}

private fun paneTitle(state: AppState, p: Pane) = when (p) {
    Pane.All -> tr("All notes")
    Pane.Starred -> tr("Starred")
    Pane.Trash -> tr("Trash")
    is Pane.Notebook -> state.notebookName(p.id)
    is Pane.Tag -> "#${p.name}"
    else -> ""
}

@Composable
private fun NotesPane(
    state: AppState, p: Pane, search: FocusRequester, newNote: () -> Unit, openBook: (NotebookView) -> Unit, scan: () -> Unit,
    selected: Set<String>, toggle: (String) -> Unit,
) {
    var sortMenu by remember { mutableStateOf(false) }
    var emptying by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Fade and lift the list in when switching panes.
    val appear = remember(p) { Animatable(0f) }
    LaunchedEffect(p) { appear.animateTo(1f, tween(220)) }
    if (emptying) ConfirmDelete(
        tr("Empty the trash?"), tr("Every note in the trash and its files are deleted for good. This can't be undone."), tr("Delete forever"),
        { emptying = false },
    ) { state.attempt { state.vault!!.emptyTrash() }; state.refresh() }
    Column(Modifier.fillMaxSize().graphicsLayer { alpha = appear.value; translationY = (1f - appear.value) * 24.dp.toPx() }) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(paneTitle(state, p), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("%d notes", state.notes.size), style = MaterialTheme.typography.bodySmall, color = Ink.dim)
            }
            Box {
                IconButton({ sortMenu = true }) { Icon(Icons.Outlined.SwapVert, tr("Sort"), tint = Ink.dim) }
                AppMenu(sortMenu, { sortMenu = false }) {
                    listOf(SortBy.UPDATED to "Last edited", SortBy.CREATED to "Created", SortBy.TITLE to "Title").forEach { (s, label) ->
                        DropdownMenuItem({ Text(tr(label)) }, { state.sort = s; sortMenu = false },
                            trailingIcon = { if (state.sort == s) Icon(Icons.Outlined.Check, null, tint = Ink.accent) })
                    }
                }
            }
            if (p == Pane.Trash) {
                FilledTonalButton(
                    { emptying = true }, Modifier.padding(end = 8.dp), enabled = state.notes.isNotEmpty(),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) {
                    Icon(Icons.Outlined.DeleteForever, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Empty"))
                }
            } else {
                IconButton(scan) { Icon(Icons.Outlined.QrCodeScanner, tr("Scan QR code"), tint = Ink.dim) }
                IconButton(newNote) { Icon(Icons.AutoMirrored.Outlined.NoteAdd, tr("New note"), tint = Ink.dim) }
            }
        }
        SearchField(state.query, { state.query = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(search))
        if (p == Pane.Trash && state.notes.isNotEmpty()) {
            Text(tr("Kept here until you delete them. Press and hold to select."), Modifier.padding(horizontal = 20.dp, vertical = 2.dp), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
        }
        val book = (p as? Pane.Notebook)?.let { b -> state.notebooks.firstOrNull { it.id == b.id } }
        if (book != null && !book.open) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(40.dp), tint = Ink.dim)
                Text(tr("This notebook is locked"), color = Ink.dim)
                TextButton({ openBook(book) }) { Text(tr("Unlock notebook")) }
            }
            return
        }
        if (state.notes.isEmpty()) {
            EmptyState(
                if (p == Pane.Trash) Icons.Outlined.DeleteOutline else Icons.AutoMirrored.Outlined.NoteAdd,
                if (state.query.isNotBlank()) tr("No notes match.") else if (p == Pane.Trash) tr("Trash is empty.") else tr("No notes yet."),
            )
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.notes, key = { it.id }) { n ->
                NoteCard(state, n, n.id in selected, selected.isNotEmpty(), Modifier.animateItem()) {
                    if (selected.isEmpty()) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    toggle(n.id)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(icon: ImageVector, text: String) = Column(
    Modifier.fillMaxWidth().padding(top = 64.dp, start = 24.dp, end = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
) {
    Box(Modifier.size(72.dp).clip(CircleShape).background(Ink.card), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(32.dp), tint = Ink.dim)
    }
    Text(text, color = Ink.dim, textAlign = TextAlign.Center)
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) = BasicTextField(
    value, onChange, modifier.fillMaxWidth(), singleLine = true,
    textStyle = TextStyle(color = Ink.text, fontSize = 17.sp), cursorBrush = SolidColor(Ink.accent),
    decorationBox = { inner ->
        Row(
            Modifier.fillMaxWidth().clip(CircleShape).background(Ink.field).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = Ink.dim)
            Spacer(Modifier.width(10.dp))
            Box {
                if (value.isEmpty()) Text(tr("Search notes…"), color = Ink.dim, fontSize = 17.sp)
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

@Composable
private fun SelectionActions(state: AppState, chosen: List<NoteView>, onSelectAll: () -> Unit, clear: () -> Unit) {
    val v = state.vault ?: return
    var tagging by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<List<String>?>(null) }
    var deleting by remember { mutableStateOf(false) }

    fun each(block: (NoteView) -> Unit) {
        state.attempt { chosen.forEach(block) }
        state.refresh()
        clear()
    }
    val allStarred = chosen.all { it.starred }
    val actions = if (state.pane == Pane.Trash) listOf(
        PanelAction(Icons.Outlined.Restore, tr("Restore")) { each { v.saveNote(it.copy(trashed = false)) } },
        PanelAction(Icons.Outlined.DeleteForever, tr("Delete"), danger = true) { deleting = true },
    ) else listOf(
        PanelAction(if (allStarred) Icons.Filled.Star else Icons.Outlined.StarOutline, if (allStarred) tr("Unstar") else tr("Star")) {
            each { v.saveNote(it.copy(starred = !allStarred)) }
        },
        PanelAction(Icons.AutoMirrored.Outlined.Label, tr("Tag")) { tagging = true },
        PanelAction(Icons.Outlined.Folder, tr("Move")) { moving = true },
        PanelAction(Icons.Outlined.Share, tr("Share")) { sharing = chosen.map { it.id } },
        PanelAction(Icons.Outlined.DeleteOutline, tr("Trash"), danger = true) { each { v.saveNote(it.copy(trashed = true)) } },
    )
    SelectionPanel(chosen.size, chosen.size == state.notes.size, onSelectAll, clear, actions)

    // Read-only notes keep their tags.
    if (tagging) TagDialog({ tagging = false }) { t -> tagging = false; each { if (!it.readOnly) v.saveNote(it.copy(tags = it.tags + t)) } }
    if (moving) MoveDialog(state, null, { moving = false }) { nb -> moving = false; each { v.moveNote(it.id, nb) } }
    sharing?.let { ids -> ShareDialog(state, ids, chosen.singleOrNull()?.title ?: "notes") { sharing = null; clear() } }
    if (deleting) ConfirmDelete(
        tr("Delete forever?"), tr("%d notes and their files can't be brought back.", chosen.size), tr("Delete forever"), { deleting = false },
    ) { each { v.deleteNote(it.id) } }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(state: AppState, n: NoteView, selected: Boolean, selecting: Boolean, modifier: Modifier, toggle: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val container by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer else Ink.card, label = "card")
    val v = state.vault!!
    fun save(change: NoteView) { menu = false; state.attempt { v.saveNote(change) }; state.refresh() }
    if (deleting) ConfirmDelete(
        tr("Delete forever?"), tr("This note and its files can't be brought back."), tr("Delete forever"), { deleting = false },
    ) { state.attempt { v.deleteNote(n.id) }; state.refresh() }
    Surface(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).combinedClickable(
            onClick = { if (selecting) toggle() else state.screen = Screen.Note(n.id) }, onLongClick = toggle,
        ),
        color = container, shape = RoundedCornerShape(20.dp),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    n.title.ifBlank { tr("Untitled") }, Modifier.weight(1f),
                    fontSize = 17.sp, fontWeight = FontWeight.Medium, color = if (n.title.isBlank()) Ink.dim else Ink.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (n.starred) Icon(Icons.Filled.Star, tr("Starred"), Modifier.size(18.dp), tint = Ink.star)
                if (selecting) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, if (selected) tr("Selected") else null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else Ink.dim,
                    )
                } else Box {
                    IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, tr("More"), tint = Ink.dim) }
                    AppMenu(menu, { menu = false }) {
                        if (!n.trashed) {
                            MenuItem(if (n.starred) Icons.Filled.Star else Icons.Outlined.StarOutline, if (n.starred) tr("Unstar") else tr("Star")) { save(n.copy(starred = !n.starred)) }
                            MenuItem(Icons.Outlined.DeleteOutline, tr("Move to trash"), danger = true) { save(n.copy(trashed = true)) }
                        } else {
                            MenuItem(Icons.Outlined.Restore, tr("Restore")) { save(n.copy(trashed = false)) }
                            MenuItem(Icons.Outlined.DeleteForever, tr("Delete forever"), danger = true) { menu = false; deleting = true }
                        }
                    }
                }
            }
            if (n.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                n.tags.forEach { TagChip(it) }
            }
            Text(shortDate(n.updated), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val tagColors = listOf(
    Color(0xFFF2C14E) to Color(0xFF7A5300), Color(0xFFF28B82) to Color(0xFF9B1C12), Color(0xFFB9A6FF) to Color(0xFF4B2FA8),
    Color(0xFF7FD6A0) to Color(0xFF12663A), Color(0xFF8FC1FF) to Color(0xFF0B4F9C), Color(0xFF7FD1D1) to Color(0xFF0B6060),
)

@Composable
fun TagChip(tag: String, onRemove: (() -> Unit)? = null) {
    val (onDark, onLight) = tagColors[Math.floorMod(tag.lowercase().hashCode(), tagColors.size)]
    val fg = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) onDark else onLight
    Surface(shape = CircleShape, color = fg.copy(alpha = 0.16f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tag, color = fg, style = MaterialTheme.typography.labelMedium)
            if (onRemove != null) Text("  ✕", color = fg, modifier = Modifier.clickable(onClickLabel = tr("Remove"), onClick = onRemove))
        }
    }
}

@Composable
private fun NotebooksPane(state: AppState, openBook: (NotebookView) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NotebookView?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Notebooks"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton({ creating = true }) { Icon(Icons.Outlined.Add, tr("New notebook"), tint = Ink.dim) }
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
                            Text(if (b.open) tr("%d notes", b.notes) else tr("Locked"), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ editing = b }) { Icon(Icons.Outlined.MoreVert, tr("Notebook options"), tint = Ink.dim) }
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
    Text(tr("Tags"), Modifier.padding(start = 20.dp, top = 18.dp), style = MaterialTheme.typography.titleMedium)
    if (state.tags.isEmpty()) Text(tr("No tags yet. Add them from a note."), Modifier.padding(20.dp), color = Ink.dim)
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
        bg { state.vault!!.openNotebook(b.id, pw) }.onSuccess { state.refresh(); onOpened() }.onFailure { error = errorText(it) }
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Unlock “%s”", b.name)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { PasswordField(pw, tr("Notebook password"), onDone = { open() }) { pw = it }; ErrorText(error) } },
        confirmButton = { TextButton({ open() }, enabled = !busy && pw.isNotEmpty()) { Text(if (busy) tr("Unlocking…") else tr("Unlock")) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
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
        title = { Text(tr("New notebook")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(tr("Name")) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(protect, { protect = it })
                    Text(tr("Lock with its own password"))
                }
                if (protect) {
                    PasswordField(pw, tr("Notebook password")) { pw = it }
                    PasswordField(pw2, tr("Confirm password"), androidx.compose.ui.text.input.ImeAction.Done) { pw2 = it }
                    StrengthMeter(pw)
                    Text(tr("This password can't be recovered, not even with the recovery phrase."), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton({
                error = if (protect) passwordProblem(pw, pw2) else null
                if (error == null) scope.launch {
                    busy = true
                    bg { state.vault!!.createNotebook(name, pw.takeIf { protect }) }.onSuccess { state.refresh(); onDismiss() }.onFailure { error = errorText(it) }
                    busy = false
                }
            }, enabled = !busy && name.isNotBlank()) { Text(if (busy) tr("Creating…") else tr("Create")) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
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
        bg(block).onSuccess { state.refresh(); onDismiss() }.onFailure { error = errorText(it) }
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
                        if (b.open) Item(tr("Rename")) { mode = "rename" }
                        if (b.open) Item(if (b.protected) tr("Change password") else tr("Lock with a password")) { mode = "password" }
                        if (b.open && b.protected) Item(tr("Remove password")) { run { v.setNotebookPassword(b.id, null) } }
                        if (b.open && b.protected) Item(tr("Lock now")) { run { v.closeNotebook(b.id) } }
                        Item(tr("Delete notebook…")) { mode = "delete" }
                    }
                    "rename" -> OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(tr("Name")) }, singleLine = true)
                    "password" -> {
                        PasswordField(pw, tr("New notebook password")) { pw = it }
                        PasswordField(pw2, tr("Confirm password")) { pw2 = it }
                        StrengthMeter(pw)
                        Text(tr("Only this password opens the notebook. It can't be recovered."), color = Ink.dim, style = MaterialTheme.typography.bodySmall)
                    }
                    "delete" -> Text(tr("Delete “%s” and every note and file in it? This can't be undone.", b.name))
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            when (mode) {
                "rename" -> TextButton({ run { v.renameNotebook(b.id, text) } }, enabled = !busy) { Text(tr("Save")) }
                "password" -> TextButton({
                    error = passwordProblem(pw, pw2)
                    if (error == null) run { v.setNotebookPassword(b.id, pw) }
                }, enabled = !busy) { Text(if (busy) tr("Saving…") else tr("Save")) }
                "delete" -> TextButton({
                    run { v.deleteNotebook(b.id) }
                    if (state.pane == Pane.Notebook(b.id)) state.pane = Pane.Notebooks
                }, enabled = !busy) { Text(tr("Delete"), color = MaterialTheme.colorScheme.error) }
                else -> {}
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
    )
}
