package com.riffley.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.riffley.app.audio.Transport
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Spacing

/**
 * The warning for a new recording that couldn't be saved (it lasts only until
 * Riffley closes): stays up until it is saved or discarded. Save tries again;
 * Discard asks first, then goes back to the saved version. Plain placeholder
 * look: ChatGPT/Codex owns its styling (UI_GUIDE.md).
 */
@Composable
fun UnsavedBanner(state: RecorderUiState, actions: RecorderActions) {
    val unsaved = state.unsaved ?: return
    var confirming by remember { mutableStateOf(false) }
    val idle = state.transport == Transport.Idle
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RiffleyShapes.card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.xs),
    ) {
        Column(Modifier.padding(Spacing.l)) {
            Text(unsaved.text, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirming = true }, enabled = idle) { Text("Discard") }
                if (unsaved.canSaveAsNewIdea) {
                    TextButton(onClick = { actions.saveUnsavedAsNewIdea() }, enabled = idle) { Text("Save as new idea") }
                }
                TextButton(onClick = { actions.saveIdea() }, enabled = idle) { Text(unsaved.saveLabel) }
            }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (unsaved.canSaveAsNewIdea) "Discard the new bars?" else "Discard the unsaved recording?") },
            text = {
                Text(
                    if (unsaved.canSaveAsNewIdea) "They go for good, and your saved take stays as it is. Undo can't bring them back."
                    else "It goes for good, and the saved version comes back. Undo can't bring it back.",
                )
            },
            confirmButton = { TextButton(onClick = { actions.discardUnsaved(); confirming = false }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Keep it") } },
        )
    }
}
