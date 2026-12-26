package com.riffley.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Every size, spacing, shape and font size the screens use lives here, next to
// the colours in Theme.kt, so the look can be changed in one place. Screens
// should use these tokens rather than literal numbers.

/** Gaps and padding. */
object Spacing {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 6.dp
    val m = 8.dp
    val ml = 10.dp
    val l = 12.dp
    val sheetInset = 14.dp
    val beatGap = 4.dp
    val xl = 16.dp
    val xxl = 20.dp
    val xxxl = 24.dp
}

/** Corner shapes. */
object RiffleyShapes {
    val card = RoundedCornerShape(12.dp)   // the big cards (metronome, tempo, tracks)
    val panel = RoundedCornerShape(6.dp)   // waveform and piano roll panels
    val badge = RoundedCornerShape(6.dp)   // track number badges
    val small = RoundedCornerShape(4.dp)   // stop square
    val meter = RoundedCornerShape(3.dp)   // level meter
}

/** Fixed component sizes. */
object Sizes {
    val beatDot = 76.dp
    val beatOutline = 2.dp
    val tempoButton = 48.dp
    val trackBadge = 28.dp
    val recordingDot = 12.dp
    val transportButton = 92.dp
    val recordGlyph = 26.dp
    val stopGlyph = 24.dp
    val playGlyph = 40.dp
    /** Round Preview / Stop button on a groove row. */
    val previewButton = 40.dp
    val previewGlyph = 24.dp
    val waveformHeight = 96.dp
    /** The bar-number ruler over the guitar waveform. */
    val barRuler = 48.dp
    /** The one bar ruler over the whole arrangement (a 48 dp touch height for its bar numbers). */
    val sharedRuler = 48.dp
    /** Width of each bar number's touch target on the shared ruler. */
    val rulerTarget = 48.dp
    /** The drum row's loop strip and the guitar row's chord names. */
    val drumStrip = 28.dp
    val chordStrip = 22.dp
    val rulerTick = 10.dp
    val chordTouchHeight = 48.dp
    val pianoRollHeight = 220.dp
    /** The enlarged note editor's grid where the screen has room, and the least it shrinks to. */
    val noteGridHeight = 300.dp
    val noteGridMinHeight = 168.dp
    /** A note narrower than this is still touched as if it were this wide, so short notes can be grabbed. */
    val noteMinTouchWidth = 48.dp
    /** The round handle on each end of the picked note: drawn this big (a little less) and caught within this. */
    val noteHandleRadius = 10.dp
    /** How close to a note's end a touch stretches it instead of moving it. */
    val noteEdgeGrab = 14.dp
    /** Notes are at least this tall to touch, however far the graph is zoomed out. */
    val noteTouchHeight = 28.dp
    /** How far a finger moves before a touch counts as a drag. */
    val dragSlop = 6.dp
    val liveRollHeight = 200.dp // the piano roll drawn while humming
    val liveRollKeys = 26.dp // its keyboard down the side
    val meterHeight = 6.dp
    val meterLabelWidth = 56.dp
    val sliderLabelWidth = 72.dp
    val sliderValueWidth = 52.dp
    val octaveValueWidth = 36.dp
    val progress = 20.dp
    val progressStroke = 2.dp
    val trimHandleGrab = 32.dp // how close to the cut handle a drag must start
    val drumPad = 168.dp
    val padArt = 92.dp
    val trackRow = 62.dp
    val trackTitle = 76.dp
    val noteStrip = 36.dp
    val noteStroke = 3.dp
    val mixButton = 32.dp      // the M and S buttons in a track header
    val armDot = 12.dp         // the dot inside the record-arm button
}

/** Font sizes. */
object FontSizes {
    val tiny = 11.sp
    val caption = 13.sp
    val small = 14.sp
    val body = 16.sp
    val title = 22.sp
    val brand = 38.sp
    val brandTracking = (-1).sp
    val big = 40.sp
    val bpm = 32.sp
    val countIn = 64.sp
}

/**
 * Typefaces. To use a custom font, put the .ttf files in res/font and use
 * FontFamily(Font(R.font.my_font)) here.
 */
object RiffleyFonts {
    val body: FontFamily = FontFamily.Default
    val display: FontFamily = FontFamily.SansSerif
    val numbers = FontFamily.SansSerif
}
