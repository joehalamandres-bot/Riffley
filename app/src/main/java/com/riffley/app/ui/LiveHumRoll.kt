package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import com.riffley.app.data.noteName
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val BLACK_KEYS = setOf(1, 3, 6, 8, 10)

/**
 * The piano roll drawn live while a hum is recorded: what you hum appears as
 * notes, scrolling with the song. A preview only; the finished notes come
 * from the full analysis after Stop.
 */
@Composable
fun LiveHumRoll(state: RecorderUiState) {
    val hum = state.hum
    val points = hum.livePitch
    val notes = hum.liveNotes
    val beatSeconds = 60.0 / state.settings.bpm
    val barSeconds = state.settings.beatsPerBar * beatSeconds
    val window = max(4.0, 2 * barSeconds)
    val now = max(state.positionSeconds, points.lastOrNull()?.seconds ?: 0.0)
    // The playhead sits three quarters across, so the next moment has room.
    val from = max(0.0, now - window * 0.75)
    val to = from + window

    // Pitch range: fits every note so far (so the view doesn't jump), at least an octave and a half.
    val current = points.lastOrNull()?.midi?.takeIf { it > 0f }
    val lowNote = min(notes.minOfOrNull { it.midi }?.toFloat() ?: 62f, current ?: 99f)
    val highNote = max(notes.maxOfOrNull { it.midi }?.toFloat() ?: 62f, current ?: 0f)
    val mid = (lowNote + highNote) / 2f
    val span = max(18f, highNote - lowNote + 4f)
    val low = floor(mid - span / 2f)
    val high = low + ceil(span)

    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Color.Black.copy(alpha = 0.7f), fontSize = FontSizes.tiny)

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(Sizes.liveRollHeight).clip(RiffleyShapes.panel).background(SurfaceHigh),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val keysWidth = Sizes.liveRollKeys.toPx()
                val rollWidth = size.width - keysWidth
                val rowHeight = size.height / (high - low)
                fun x(seconds: Double) = keysWidth + ((seconds - from) / window * rollWidth).toFloat()
                fun y(midi: Float) = size.height - (midi - low + 0.5f) * rowHeight

                // Rows: black-key rows darker, like a DAW's piano roll; a line at every C.
                var m = low.toInt()
                while (m < high) {
                    val top = y(m.toFloat()) - rowHeight / 2
                    val black = (m % 12 + 12) % 12 in BLACK_KEYS
                    if (black) drawRect(Color.Black.copy(alpha = 0.18f), Offset(keysWidth, top), Size(rollWidth, rowHeight))
                    if ((m % 12 + 12) % 12 == 0) {
                        drawLine(Color.White.copy(alpha = 0.16f), Offset(keysWidth, top + rowHeight), Offset(size.width, top + rowHeight))
                    }
                    // The keyboard down the side.
                    drawRect(Color(0xFFEDEDED), Offset(0f, top), Size(keysWidth, rowHeight))
                    if (black) drawRect(Color(0xFF2A2A2A), Offset(0f, top), Size(keysWidth * 0.62f, rowHeight))
                    if (!black) drawLine(Color.Black.copy(alpha = 0.25f), Offset(0f, top + rowHeight), Offset(keysWidth, top + rowHeight))
                    m++
                }
                // Beat and bar lines.
                var beat = ceil(from / beatSeconds).toInt()
                while (beat * beatSeconds <= to) {
                    val bx = x(beat * beatSeconds)
                    val isBar = beat % state.settings.beatsPerBar == 0
                    drawLine(Color.White.copy(alpha = if (isBar) 0.22f else 0.07f), Offset(bx, 0f), Offset(bx, size.height))
                    beat++
                }
                // Notes, then the raw pitch over them.
                for (n in notes) {
                    if (n.end < from || n.start > to) continue
                    val x0 = max(keysWidth, x(n.start))
                    val x1 = x(n.end)
                    if (x1 <= x0) continue
                    val yy = y(n.midi.toFloat())
                    drawRoundRect(
                        Accent.copy(alpha = 0.9f),
                        topLeft = Offset(x0, yy - rowHeight * 0.45f),
                        size = Size(max(2f, x1 - x0 - 1f), rowHeight * 0.9f),
                        cornerRadius = CornerRadius(3f, 3f),
                    )
                    // Highlight the key being sung.
                    if (n === notes.last() && current != null && now - n.end < 0.2) {
                        drawRect(Accent, Offset(0f, yy - rowHeight / 2), Size(keysWidth * 0.3f, rowHeight))
                    }
                }
                for (p in points) {
                    if (p.midi <= 0f || p.seconds < from) continue
                    drawCircle(Beat.copy(alpha = 0.8f), radius = 2f, center = Offset(x(p.seconds), y(p.midi)))
                }
                // C labels on the keys.
                var c = (ceil(low / 12f) * 12f).toInt()
                while (c < high) {
                    val label = measurer.measure(noteName(c), labelStyle)
                    drawText(label, topLeft = Offset(keysWidth - label.size.width - 2f, y(c.toFloat()) - label.size.height / 2f))
                    c += 12
                }
                // Playhead.
                val px = x(now)
                drawLine(Color.White, Offset(px, 0f), Offset(px, size.height), strokeWidth = 3f)
            }
            Text(
                current?.let { noteName(it.roundToInt()) } ?: "–",
                color = if (current != null) Accent else TextDim,
                fontSize = FontSizes.title,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.s),
            )
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            "Live preview. The guitar can show up here too; the finished notes appear when you stop.",
            color = TextDim,
            fontSize = FontSizes.tiny,
        )
    }
}
