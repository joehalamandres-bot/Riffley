package com.riffley.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import com.riffley.app.BuildConfig
import com.riffley.app.data.SOUND_CREDITS
import com.riffley.app.audio.Transport
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim
import java.text.DateFormat
import java.util.Date

/** The song title: tap it to rename the open idea. */
@Composable
fun IdeaTitle(state: RecorderUiState, actions: RecorderActions) {
    var renaming by remember { mutableStateOf(false) }
    Text(
        state.ideas.currentName.ifEmpty { "New idea" },
        fontWeight = FontWeight.Bold,
        fontSize = FontSizes.title,
        modifier = Modifier.clickable { renaming = true },
    )
    if (renaming) {
        NameDialog(
            title = "Name this idea",
            initial = state.ideas.currentName,
            onDone = { name -> actions.renameIdea(state.ideas.currentId, name) },
            onDismiss = { renaming = false },
        )
    }
}

/** Save (names it and confirms), New idea, the Ideas list and Share. Only when stopped. */
@Composable
fun IdeaButtons(state: RecorderUiState, actions: RecorderActions) {
    val idle = state.transport == Transport.Idle && !state.exporting
    var saving by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(state.share) {
        state.share?.let {
            openShareSheet(context, it)
            actions.shareOpened()
        }
    }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            TextButton(onClick = { saving = true }, enabled = idle) { Text("Save") }
            TextButton(onClick = actions::newIdea, enabled = idle) { Text("New idea") }
            TextButton(onClick = actions::openIdeas, enabled = idle) { Text("Ideas") }
            // The click alone may be running: Share stops it.
            TextButton(
                onClick = actions::shareIdea,
                enabled = (idle || state.transport == Transport.ClickOnly) && !state.exporting,
            ) { Text(if (state.exporting) "Mixing…" else "Share") }
        }
        // Which build this is (PR number or main, and commit), for phone testing.
        // Tapping it opens About, which holds the sound credits.
        Text(
            "Build: ${BuildConfig.BUILD_LABEL} · v${BuildConfig.VERSION_NAME} · About",
            color = TextDim, fontSize = FontSizes.small,
            modifier = Modifier.clickable { about = true }.padding(horizontal = Spacing.s, vertical = Spacing.xs),
        )
    }
    if (about) AboutDialog(onDismiss = { about = false })
    if (saving) {
        NameDialog(
            title = "Save idea",
            initial = state.ideas.currentName,
            onDone = { name -> actions.saveIdea(name) },
            onDismiss = { saving = false },
        )
    }
}

/** Every saved idea: tap to open, rename, delete (asks first). */
@Composable
fun IdeasCard(state: RecorderUiState, actions: RecorderActions) {
    var renamingId by remember { mutableStateOf<String?>(null) }
    var deletingId by remember { mutableStateOf<String?>(null) }
    RCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Ideas", fontWeight = FontWeight.Bold, fontSize = FontSizes.title)
            TextButton(onClick = actions::closeIdeas) { Text("Close") }
        }
        for (idea in state.ideas.list) {
            val open = idea.id == state.ideas.currentId
            Row(
                Modifier.fillMaxWidth().clickable { actions.openIdea(idea.id) }.padding(vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(idea.name + if (open) "  (open)" else "", fontWeight = if (open) FontWeight.Bold else FontWeight.Normal)
                    if (idea.updatedMillis > 0) {
                        Text(
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(idea.updatedMillis)),
                            color = TextDim, fontSize = FontSizes.small,
                        )
                    }
                }
                TextButton(onClick = { renamingId = idea.id }) { Text("Rename") }
                TextButton(onClick = { deletingId = idea.id }) { Text("Delete") }
            }
        }
        Spacer(Modifier.height(Spacing.s))
        TextButton(onClick = actions::newIdea) { Text("New idea") }
    }
    renamingId?.let { id ->
        NameDialog(
            title = "Rename idea",
            initial = state.ideas.list.firstOrNull { it.id == id }?.name ?: "",
            onDone = { name -> actions.renameIdea(id, name) },
            onDismiss = { renamingId = null },
        )
    }
    deletingId?.let { id ->
        val name = state.ideas.list.firstOrNull { it.id == id }?.name ?: "this idea"
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("Delete “$name”?") },
            text = { Text("Its recordings and notes are deleted for good.") },
            confirmButton = { TextButton(onClick = { actions.deleteIdea(id); deletingId = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val done = { onDone(text); onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(40) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
            )
        },
        confirmButton = { TextButton(onClick = done, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * About: version and the credits the sample licences ask for. The piano is
 * CC BY 3.0 and the drum grooves CC BY 4.0, so these must stay reachable here.
 */
@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("About Riffley") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_LABEL})", color = TextDim, fontSize = FontSizes.small)
                Text("Sounds", fontWeight = FontWeight.Bold)
                Text(SOUND_CREDITS, fontSize = FontSizes.small)
                Text("Drums", fontWeight = FontWeight.Bold)
                Text(DRUM_CREDITS, fontSize = FontSizes.small)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
