package app.ghostnotes

import uniffi.ghostnotes_ffi.NoteFilter
import uniffi.ghostnotes_ffi.NotesVault
import uniffi.ghostnotes_ffi.SortBy

/** Starting points offered on an empty note. Titles and field names follow the app language. */
class Template(val name: String, val body: () -> String)

private fun fields(vararg names: String) = names.joinToString("\n") { "- **${tr(it)}:** " }

val TEMPLATES = listOf(
    Template("Wi-Fi") { fields("Network name", "Password", "Notes") },
    Template("Login") { fields("Website", "User name", "Password", "Notes") },
    Template("Card") { fields("Name on card", "Card number", "Expiry date", "Notes") },
    Template("Recovery codes") { "- [ ] \n- [ ] \n- [ ] \n- [ ] \n- [ ] \n- [ ] " },
    Template("Checklist") { "- [ ] \n- [ ] \n- [ ] " },
)

fun isTextNote(name: String) = name.substringAfterLast('.', "").lowercase() in listOf("md", "markdown", "txt")

private const val MAX_TEXT = 1 shl 20

/** Adds each text file as a note in the first notebook that is open. All are checked before any is added. */
fun importTextNotes(state: AppState, v: NotesVault, files: List<PickedFile>) {
    val book = v.notebooks().firstOrNull { it.open && !it.`protected` } ?: v.notebooks().first { it.open }
    val texts = files.map {
        require(it.bytes.size <= MAX_TEXT) { "Text files over 1 MB can't be imported" }
        val text = runCatching { it.bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        requireNotNull(text) { "The file is not UTF-8 text" }
        it.name.substringBeforeLast('.') to text.removePrefix("\uFEFF")
    }
    texts.forEach { (title, body) ->
        val id = v.createNote(book.id)
        v.saveNote(v.note(id).copy(title = title, body = body))
    }
    state.refresh()
}
