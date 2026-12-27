package com.continuum.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.session.PendingSharePayload
import com.continuum.android.ui.screens.ContinuumRootScreen
import com.continuum.android.ui.theme.ContinuumAppTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ContinuumViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)

        setContent {
            val prefs by viewModel.preferences.collectAsState()
            LaunchedEffect(prefs.keepAwakeForeground) {
                if (prefs.keepAwakeForeground) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            ContinuumAppTheme {
                ContinuumRootScreen(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForeground()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = extractStreamUri(intent)
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (streamUri != null) {
                    viewModel.setPendingShare(PendingSharePayload(uris = listOf(streamUri)))
                } else if (!sharedText.isNullOrBlank()) {
                    val trimmed = sharedText.trim()
                    val isUrl = trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)
                    viewModel.setPendingShare(
                        if (isUrl) PendingSharePayload(url = trimmed, text = trimmed)
                        else PendingSharePayload(text = trimmed)
                    )
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = extractStreamUris(intent)
                if (uris.isNotEmpty()) {
                    viewModel.setPendingShare(PendingSharePayload(uris = uris))
                }
            }
        }
    }

    private fun extractStreamUri(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    private fun extractStreamUris(intent: Intent): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
    }
}
