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
    val xl = 16.dp
    val xxl = 20.dp
    val xxxl = 24.dp
}

/** Corner shapes. */
object RiffleyShapes {
    val card = RoundedCornerShape(20.dp)   // the big cards (metronome, tempo, tracks)
    val panel = RoundedCornerShape(12.dp)  // waveform and piano roll panels
    val badge = RoundedCornerShape(8.dp)   // track number badges
    val small = RoundedCornerShape(4.dp)   // stop square
    val meter = RoundedCornerShape(3.dp)   // level meter
}

/** Fixed component sizes. */
object Sizes {
    val beatDot = 34.dp
    val beatDotAccent = 40.dp
    val trackBadge = 28.dp
    val recordingDot = 12.dp
    val transportButton = 76.dp
    val recordGlyph = 26.dp
    val stopGlyph = 24.dp
    val playGlyph = 40.dp
    val waveformHeight = 96.dp
    val pianoRollHeight = 150.dp
    val meterHeight = 6.dp
    val meterLabelWidth = 56.dp
    val sliderLabelWidth = 72.dp
    val sliderValueWidth = 52.dp
    val octaveValueWidth = 36.dp
    val progress = 20.dp
    val progressStroke = 2.dp
    val trimHandleGrab = 32.dp // how close to the cut handle a drag must start
    val mixButton = 32.dp      // the M and S buttons in a track header
    val drumPad = 120.dp       // height of the Kick and Snare tap pads
}

/** Font sizes. */
object FontSizes {
    val tiny = 11.sp
    val caption = 12.sp
    val small = 13.sp
    val body = 14.sp
    val title = 22.sp
    val brand = 28.sp
    val big = 40.sp
    val bpm = 44.sp
    val countIn = 64.sp
}

/**
 * Typefaces. To use a custom font, put the .ttf files in res/font and use
 * FontFamily(Font(R.font.my_font)) here.
 */
object RiffleyFonts {
    val body: FontFamily = FontFamily.Default
    val display: FontFamily = FontFamily.Default // big numbers and the app name
}
