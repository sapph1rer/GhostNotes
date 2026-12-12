package app.ghostnotes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uniffi.ghostnotes_ffi.MdBlock
import uniffi.ghostnotes_ffi.Span
import uniffi.ghostnotes_ffi.parseMarkdown

private val codeBg = Color(0xFF16161A)
private val codeDim = Color(0xFF9A9AA0)

fun spans(list: List<Span>): AnnotatedString = buildAnnotatedString {
    for (s in list) {
        val style = SpanStyle(
            fontWeight = if (s.bold) FontWeight.Bold else null,
            fontStyle = if (s.italic) FontStyle.Italic else null,
            fontFamily = if (s.code) FontFamily.Monospace else null,
            background = if (s.code) Color.Gray.copy(alpha = 0.2f) else Color.Unspecified,
            // Links are shown, not opened: GhostNotes has no network and never launches a browser.
            color = if (s.link != null) Color(0xFF3B82F6) else Color.Unspecified,
            textDecoration = when {
                s.strike -> TextDecoration.LineThrough
                s.link != null -> TextDecoration.Underline
                else -> null
            },
        )
        withStyle(style) { append(s.text) }
    }
}

/**
 * Renders Markdown natively. `onToggle` gets the UTF-16 offset of a task's `[ ]` marker; null = read-only.
 */
@Composable
fun Markdown(source: String, clipboardSeconds: Int, onToggle: ((Int) -> Unit)?) {
    val blocks = remember(source) { parseMarkdown(source) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (b in blocks) when (b) {
            is MdBlock.Heading -> Text(
                spans(b.spans),
                Modifier.padding(top = 10.dp),
                fontSize = when (b.level.toInt()) { 1 -> 30.sp; 2 -> 26.sp; 3 -> 22.sp; else -> 19.sp },
                fontWeight = FontWeight.Bold, color = Ink.text,
            )
            is MdBlock.Paragraph -> if (b.quote) {
                Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(Ink.accent))
                    Text(spans(b.spans), Modifier.padding(start = 12.dp), fontSize = 17.sp, lineHeight = 27.sp, color = Ink.dim)
                }
            } else Text(spans(b.spans), fontSize = 17.sp, lineHeight = 27.sp, color = Ink.text)
            is MdBlock.Item -> Row(Modifier.padding(start = (b.depth.toInt() * 22 + 6).dp), verticalAlignment = Alignment.Top) {
                val checked = b.checked
                val at = b.markerAt
                when {
                    checked != null -> Checkbox(
                        checked, onCheckedChange = if (onToggle != null && at != null) { _ -> onToggle(at.toInt()) } else null,
                        Modifier.size(28.dp), colors = CheckboxDefaults.colors(checkedColor = Ink.accent),
                    )
                    b.number != null -> Text("${b.number}.", fontSize = 17.sp, lineHeight = 27.sp, color = Ink.text)
                    else -> Text("•", fontSize = 17.sp, lineHeight = 27.sp, color = Ink.text)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    spans(b.spans), fontSize = 17.sp, lineHeight = 27.sp,
                    color = if (checked == true) Ink.dim else Ink.text,
                    textDecoration = if (checked == true) TextDecoration.LineThrough else null,
                )
            }
            is MdBlock.Code -> CodeBlock(b.lang, b.text, clipboardSeconds)
            is MdBlock.Table -> Table(b.rows)
            else -> HorizontalDivider(color = Ink.line)
        }
    }
}

@Composable
private fun CodeBlock(lang: String, text: String, clipboardSeconds: Int) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(codeBg)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { "code" }, Modifier.weight(1f), color = codeDim, fontSize = 13.sp)
            IconButton({ SecureClipboard.copy(ctx, text, clipboardSeconds) }) {
                Icon(Icons.Outlined.ContentCopy, tr("Copy"), Modifier.size(18.dp), tint = codeDim)
            }
        }
        Text(
            remember(lang, text) { highlight(lang, text) },
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 21.sp, color = Color(0xFFE6E6E6), softWrap = false,
        )
    }
}

@Composable
private fun Table(rows: List<List<List<Span>>>) {
    val cols = rows.maxOfOrNull { it.size } ?: return
    Column(Modifier.horizontalScroll(rememberScrollState()).border(1.dp, Ink.line, RoundedCornerShape(8.dp))) {
        rows.forEachIndexed { r, row ->
            Row(Modifier.background(if (r == 0) Ink.card else Color.Transparent)) {
                for (c in 0 until cols) {
                    Text(
                        spans(row.getOrElse(c) { emptyList() }),
                        Modifier.widthIn(min = 90.dp, max = 260.dp).border(0.5.dp, Ink.line).padding(10.dp),
                        fontSize = 15.sp, fontWeight = if (r == 0) FontWeight.SemiBold else null, color = Ink.text,
                    )
                }
            }
        }
    }
}

private val KEYWORDS = setOf(
    "fn", "let", "mut", "pub", "struct", "enum", "impl", "use", "mod", "match", "if", "else", "for", "while", "loop", "return",
    "break", "continue", "in", "as", "const", "static", "trait", "where", "self", "Self", "true", "false", "null", "nil", "None",
    "Some", "Ok", "Err", "def", "class", "import", "from", "func", "function", "var", "val", "fun", "object", "interface",
    "package", "new", "this", "try", "catch", "finally", "throw", "throws", "async", "await", "public", "private", "protected",
    "void", "int", "bool", "string", "type", "struct", "switch", "case", "default", "do", "with", "lambda", "yield", "export",
    "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "AND", "OR", "NOT",
)
private val HASH_COMMENTS = setOf("python", "py", "sh", "bash", "zsh", "shell", "yaml", "yml", "toml", "ruby", "rb", "r", "perl", "dockerfile", "ini", "conf")
private val tokenC = Regex("""(//[^\n]*|/\*[\s\S]*?\*/)|("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\\n])*'|`[^`]*`)|(\b\d[\w.]*)|([A-Za-z_]\w*)""")
private val tokenHash = Regex("""(#[^\n]*)|("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\\n])*'|`[^`]*`)|(\b\d[\w.]*)|([A-Za-z_]\w*)""")

/** A small language-agnostic highlighter: comments, strings, numbers and common keywords. */
fun highlight(lang: String, code: String): AnnotatedString = buildAnnotatedString {
    append(code)
    val re = if (lang.lowercase() in HASH_COMMENTS) tokenHash else tokenC
    for (m in re.findAll(code)) {
        val color = when {
            m.groups[1] != null -> Color(0xFF6A9955)
            m.groups[2] != null -> Color(0xFFCE9178)
            m.groups[3] != null -> Color(0xFFB5CEA8)
            m.value in KEYWORDS -> Color(0xFF569CD6)
            m.value.first().isUpperCase() -> Color(0xFF4EC9B0)
            else -> continue
        }
        addStyle(SpanStyle(color = color), m.range.first, m.range.last + 1)
    }
}
