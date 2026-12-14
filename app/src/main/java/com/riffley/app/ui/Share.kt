package com.riffley.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Authority of the FileProvider in AndroidManifest.xml. */
private fun shareAuthority(context: Context) = "${context.packageName}.share"

/**
 * Opens Android's share sheet for an exported idea (WhatsApp, email, Drive,
 * Save to Files...). The receiving app gets read access to that one file only.
 */
fun openShareSheet(context: Context, request: ShareRequest) {
    val uri = FileProvider.getUriForFile(context, shareAuthority(context), File(request.path))
    val send = Intent(Intent.ACTION_SEND).apply {
        type = request.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, request.title)
        putExtra(Intent.EXTRA_SUBJECT, request.title)
        clipData = ClipData.newRawUri(request.title, uri)  // lets the sheet preview it
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(send, "Share “${request.title}”"))
    } catch (_: ActivityNotFoundException) {
        // No app can take audio; nothing else to do.
    }
}
