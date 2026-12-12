package app.ghostnotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** The new phrase, full screen. Only the button closes it, so it can't be lost to a stray tap. */
@Composable
fun RecoveryPhraseDialog(phrase: String, onDone: () -> Unit) {
    var why by remember { mutableStateOf(false) }
    Dialog({}, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnBackPress = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(12.dp))
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(Icons.Outlined.Key, null, Modifier.padding(18.dp).size(32.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(tr("Your recovery phrase"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    Text(tr("Write the words down in order. They are shown only once."), color = Ink.dim, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    // Two columns, read top to bottom like a paper list.
                    val words = phrase.split(' ')
                    val half = (words.size + 1) / 2
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(0 until half, half until words.size).forEach { range ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                range.forEach { i ->
                                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text("${i + 1}", Modifier.width(26.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                                            Text(words[i], style = MaterialTheme.typography.titleMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TextButton({ why = true }) {
                        Icon(Icons.Outlined.HelpOutline, null, Modifier.size(18.dp))
                        Text("  " + tr("Why is it important?"))
                    }
                }
                Button(onDone, Modifier.fillMaxWidth().height(52.dp)) { Text(tr("I wrote it down")) }
            }
        }
    }
    if (why) AlertDialog(
        onDismissRequest = { why = false },
        title = { Text(tr("Why is it important?")) },
        text = { Text(tr("It is the only way back in if you forget your master password. No one can reset it for you.\n\nKeep it on paper, away from this phone. Don't photograph it. Anyone who has these words can open your notes.")) },
        confirmButton = { TextButton({ why = false }) { Text("OK") } },
    )
}
