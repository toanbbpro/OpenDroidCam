package com.toanbb.opendroidcam

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.android.gms.ads.MobileAds
import com.toanbb.opendroidcam.BuildConfig
import com.toanbb.opendroidcam.model.AppLanguage
import com.toanbb.opendroidcam.model.StreamState
import com.toanbb.opendroidcam.service.StreamingService
import com.toanbb.opendroidcam.ui.OpenDroidCamScreen
import com.toanbb.opendroidcam.ui.isTestOrEmptyAdUnit
import com.toanbb.opendroidcam.ui.localizedContext
import com.toanbb.opendroidcam.ui.theme.OpenDroidCamTheme

class MainActivity : ComponentActivity() {

    private var streamingService by mutableStateOf<StreamingService?>(null)
    private var isBound = false
    private var hasPermissions by mutableStateOf(false)
    private var autostartPending = false
    private var isInPipMode by mutableStateOf(false)

    private val requiredPermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasPermissions = checkAllPermissions()
        if (hasPermissions) {
            streamingService?.initializePreviewIfPermitted()
            maybeAutostart()
        }
    }

    private val bgImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val svc = streamingService
            val ok = svc?.setCustomBackgroundFromUri(uri) == true
            val lCtx = localizedContext(svc?.state?.value?.language ?: AppLanguage.SYSTEM)
            Toast.makeText(
                this,
                lCtx.getString(if (ok) R.string.bg_applied else R.string.bg_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val localBinder = binder as? StreamingService.LocalBinder ?: return
            streamingService = localBinder.getService()
            isBound = true
            if (hasPermissions) {
                streamingService?.initializePreviewIfPermitted()
                maybeAutostart()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            streamingService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!isTestOrEmptyAdUnit(BuildConfig.ADMOB_BANNER_UNIT_ID)) {
            runCatching { MobileAds.initialize(this) {} }
        }
        autostartPending = BuildConfig.DEBUG && intent?.getBooleanExtra("autostart", false) == true
        hasPermissions = checkAllPermissions()

        val serviceIntent = Intent(this, StreamingService::class.java)
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        if (!hasPermissions) {
            permissionLauncher.launch(requiredPermissions)
        }

        setContent {
            OpenDroidCamTheme {
                val stateFlow = streamingService?.state
                val state = stateFlow?.collectAsState()?.value ?: StreamState()

                LaunchedEffect(state.keepScreenOn) {
                    if (state.keepScreenOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                LaunchedEffect(state.blackoutMode) {
                    val attrs = window.attributes
                    attrs.screenBrightness = if (state.blackoutMode) {
                        0.01f
                    } else {
                        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                    window.attributes = attrs
                }

                OpenDroidCamScreen(
                    state = state,
                    hasPermissions = hasPermissions,
                    isInPipMode = isInPipMode,
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions) },
                    onPickBackgroundImage = { bgImagePickerLauncher.launch("image/*") },
                    onEnterPip = { enterPipMode() },
                    service = streamingService
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (streamingService?.state?.value?.isStreaming == true) {
            enterPipMode()
        }
    }

    @Suppress("DEPRECATION")
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autostart", false)) {
            autostartPending = true
            maybeAutostart()
        }
    }

    private fun maybeAutostart() {
        val svc = streamingService ?: return
        if (autostartPending && hasPermissions) {
            autostartPending = false
            svc.startStreaming()
        }
    }

    private fun checkAllPermissions(): Boolean {
        return requiredPermissions.all { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
        super.onDestroy()
    }
}
