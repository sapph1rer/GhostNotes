package app.ghostnotes

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

class PanelAction(val icon: ImageVector, val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/** Actions for the selected notes, in a panel at the bottom, as in GhostAuth. */
@Composable
fun SelectionPanel(count: Int, allSelected: Boolean, onSelectAll: () -> Unit, onClear: () -> Unit, actions: List<PanelAction>) = Surface(
    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    color = MaterialTheme.colorScheme.surfaceContainer,
    shadowElevation = 12.dp,
) {
    Column(Modifier.navigationBarsPadding().padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!allSelected) {
                AssistChip(onClick = onSelectAll, label = { Text(tr("Select all")) }, leadingIcon = { Icon(Icons.Filled.DoneAll, null, Modifier.size(18.dp)) }, shape = CircleShape)
            }
            Spacer(Modifier.weight(1f))
            InputChip(
                selected = true, onClick = onClear, label = { Text(tr("%d selected", count)) },
                trailingIcon = { Icon(Icons.Filled.Close, tr("Cancel"), Modifier.size(18.dp)) }, shape = CircleShape,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEach { a ->
                val tint = if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                Surface(
                    onClick = a.onClick, shape = RoundedCornerShape(20.dp),
                    color = if (a.danger) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.weight(1f).height(76.dp),
                ) {
                    Column(Modifier.padding(horizontal = 2.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                        Icon(a.icon, null, tint = tint)
                        Text(a.label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** Asks before something that can't be undone. */
@Composable
fun ConfirmDelete(title: String, text: String, button: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(button, color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onDismiss) { Text(tr("Cancel")) } },
)
