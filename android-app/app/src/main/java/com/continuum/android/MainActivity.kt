package com.continuum.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.continuum.android.service.ContinuumForegroundService
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.session.MirrorStartParams
import com.continuum.android.session.PendingSharePayload
import com.continuum.android.ui.screens.ContinuumRootScreen
import com.continuum.android.ui.theme.ContinuumAppTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: ContinuumViewModel by viewModels()
    private var pendingMirrorParams = MirrorStartParams()

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            ContinuumForegroundService.startMediaProjection(
                context = this,
                resultCode = result.resultCode,
                data = data,
                maxWidth = pendingMirrorParams.maxWidth,
                fps = pendingMirrorParams.fps,
                quality = pendingMirrorParams.quality
            )
        } else {
            ContinuumApplication.getController(this)
                .onMirrorPermissionDenied("Screen capture request was cancelled.")
        }
    }

    private val postNotificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshCapabilities()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                postNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.pendingMirrorPermissionRequest.collect { params ->
                    if (params != null) {
                        pendingMirrorParams = params
                        viewModel.consumeMirrorPermissionRequest()
                        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                    }
                }
            }
        }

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

    override fun onResume() {
        super.onResume()
        viewModel.refreshCapabilities()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val tab = intent.getIntExtra("continuum_tab", -1)
        if (tab in 0..4) {
            viewModel.selectTab(tab)
            intent.removeExtra("continuum_tab")
        }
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
