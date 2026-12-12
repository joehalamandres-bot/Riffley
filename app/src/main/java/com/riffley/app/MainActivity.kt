package com.riffley.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riffley.app.ui.RecorderScreen
import com.riffley.app.ui.RiffleyViewModel
import com.riffley.app.ui.theme.RiffleyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: RiffleyViewModel by viewModels()

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Reopen the streams, now with or without the mic.
        viewModel.startEngine(micPermission = granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RiffleyTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                RecorderScreen(
                    state = state,
                    actions = viewModel,
                    onAskMic = { askMic.launch(Manifest.permission.RECORD_AUDIO) },
                )
            }
        }
        if (!hasMic()) askMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onStart() {
        super.onStart()
        viewModel.startEngine(micPermission = hasMic())
    }

    override fun onStop() {
        viewModel.stopEngine()
        super.onStop()
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}
