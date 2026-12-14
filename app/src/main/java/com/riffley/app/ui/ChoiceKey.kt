package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh

/** Equal-height choices. Selection changes the ink and surface without moving the label. */
@Composable
internal fun ChoiceKey(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier.fillMaxHeight().heightIn(min = Sizes.controlHeight)
            .alpha(if (enabled) 1f else 0.48f)
            .clip(RiffleyShapes.panel)
            .background(if (selected) Beat else SurfaceHigh)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Spacing.xs, vertical = Spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (selected) Background else Cream,
            fontWeight = FontWeight.SemiBold, fontSize = FontSizes.small,
            textAlign = TextAlign.Center,
        )
    }
}
