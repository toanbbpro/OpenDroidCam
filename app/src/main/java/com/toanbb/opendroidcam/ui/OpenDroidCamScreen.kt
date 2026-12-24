package com.toanbb.opendroidcam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.toanbb.opendroidcam.BuildConfig
import com.toanbb.opendroidcam.R
import com.toanbb.opendroidcam.model.AppLanguage
import com.toanbb.opendroidcam.model.BackgroundMode
import com.toanbb.opendroidcam.model.LensRole
import com.toanbb.opendroidcam.model.StreamOrientation
import com.toanbb.opendroidcam.model.StreamState
import com.toanbb.opendroidcam.model.VideoResolution
import com.toanbb.opendroidcam.model.WhiteBalance
import com.toanbb.opendroidcam.service.StreamingService
import com.toanbb.opendroidcam.util.AppUpdateChecker
import com.toanbb.opendroidcam.util.AppUpdateInfo
import com.toanbb.opendroidcam.util.QrCodeGenerator
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenDroidCamScreen(
    state: StreamState,
    hasPermissions: Boolean,
    isInPipMode: Boolean = false,
    onRequestPermissions: () -> Unit,
    onPickBackgroundImage: () -> Unit,
    onEnterPip: () -> Unit = {},
    service: StreamingService?
) {
    val baseContext = LocalContext.current
    val localizedCtx = remember(baseContext, state.language) {
        baseContext.localizedContext(state.language)
    }

    CompositionLocalProvider(LocalAppStringsContext provides localizedCtx) {
        var showTuning by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var showLensPicker by remember { mutableStateOf(false) }
        var showQrDialog by remember { mutableStateOf(false) }
        var isScanningPcQr by remember { mutableStateOf(false) }
        var showGuideOverride by remember { mutableStateOf(false) }
        var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
        val coroutineScope = rememberCoroutineScope()

        LaunchedEffect(Unit) {
            AppUpdateChecker.checkLatestRelease().onSuccess { info ->
                if (info != null) {
                    updateInfo = info
                }
            }
        }

        val pairedTemplate = tr(R.string.scan_pc_qr_connected, "__HOST__")
        DisposableEffect(service, isScanningPcQr) {
            if (service != null && isScanningPcQr) {
                service.setQrScanListener { raw ->
                    val pairedHost = service.connectFromPcQr(raw)
                    if (pairedHost != null) {
                        isScanningPcQr = false
                        service.setQrScanListener(null)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Toast.makeText(
                                baseContext,
                                pairedTemplate.replace("__HOST__", pairedHost),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } else {
                service?.setQrScanListener(null)
            }
            onDispose {
                service?.setQrScanListener(null)
            }
        }

        if (!hasPermissions) {
            PermissionGate(onRequestPermissions = onRequestPermissions)
            return@CompositionLocalProvider
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (!state.blackoutMode && service != null) {
                CameraPreviewSurface(
                    service = service,
                    modifier = Modifier.fillMaxSize()
                )
                if (state.backgroundMode != BackgroundMode.OFF) {
                    val processedBmp by service.processedPreview.collectAsState()
                    processedBmp?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = tr(R.string.virtual_background),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            if (!isInPipMode) {
                TopStatusBar(
                    state = state,
                    onShowQr = {
                        showTuning = false
                        showQrDialog = true
                    },
                    onScanPcQr = {
                        showTuning = false
                        isScanningPcQr = !isScanningPcQr
                    },
                    onOpenSettings = {
                        showTuning = false
                        showSettings = true
                    },
                    onEnterPip = {
                        showTuning = false
                        onEnterPip()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xCC07090E), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )

                // Tap anywhere outside the tuning panel (on preview or chrome) to dismiss it
                if (showTuning) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { showTuning = false }
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xE607090E))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (state.thermalWarning) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF78350F).copy(alpha = 0.92f),
                            border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = tr(R.string.thermal_warning_fmt, String.format(Locale.US, "%.1f", state.batteryTempC)),
                                color = Color(0xFFFDE68A),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    state.errorMessage?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF7F1D1D).copy(alpha = 0.92f),
                            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                color = Color(0xFFFCA5A5),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = showTuning,
                        enter = fadeIn() + slideInVertically { it / 3 },
                        exit = fadeOut() + slideOutVertically { it / 3 }
                    ) {
                        CameraTuningPanel(
                            state = state,
                            onResolutionSelected = { service?.onSetResolution(it) },
                            onBackgroundSelected = { service?.setBackgroundMode(it) },
                            onPickBackgroundImage = onPickBackgroundImage,
                            onWhiteBalanceSelected = { service?.setWhiteBalance(it) },
                            onManualFocusToggle = { service?.setManualFocus(it) },
                            onFocusDistanceChange = { service?.setFocusDistance(it) },
                            onAeLockToggle = { service?.setAeLock(!state.aeLock) },
                            onAwbLockToggle = { service?.setAwbLock(!state.awbLock) },
                            onStabilizationToggle = { service?.setStabilization(!state.stabilization) },
                            onZoomChange = { service?.setZoom(it) },
                            onExposureChange = { service?.setExposure(it) },
                            onMirrorHToggle = { service?.setMirrorHorizontal(!state.mirrorHorizontal) },
                            onMirrorVToggle = { service?.setMirrorVertical(!state.mirrorVertical) },
                            onNoiseSuppressionToggle = { service?.setNoiseSuppression(!state.noiseSuppression) },
                            onPrivacyToggle = { service?.setPrivacyPaused(!state.privacyPaused) },
                            onBrightnessChange = { service?.setBrightness(it) },
                            onContrastChange = { service?.setContrast(it) }
                        )
                    }

                    if (!showTuning) {
                        FloatingAdBanner(
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }

                    QuickControlsRow(
                        state = state,
                        tuningOpen = showTuning,
                        onToggleStream = {
                            showTuning = false
                            service?.toggleStreaming()
                        },
                        onSwitchCamera = {
                            showTuning = false
                            if (state.availableCameras.size > 2) {
                                showLensPicker = true
                            } else {
                                service?.switchCamera(null)
                            }
                        },
                        onToggleTorch = {
                            showTuning = false
                            service?.toggleTorch()
                        },
                        onToggleMic = {
                            showTuning = false
                            service?.toggleMic()
                        },
                        onToggleTuning = { showTuning = !showTuning },
                        onToggleBlackout = {
                            showTuning = false
                            service?.toggleBlackoutMode()
                        }
                    )
                }

                if (state.blackoutMode) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                            .clickable { service?.toggleBlackoutMode() },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (state.isStreaming) tr(R.string.blackout_streaming) else tr(R.string.blackout_idle),
                                color = Color(0xFF475569),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = tr(R.string.blackout_tap_wake),
                                color = Color(0xFF334155),
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            } // end if (!isInPipMode)

            if (!isInPipMode && isScanningPcQr) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF0F172A).copy(alpha = 0.94f),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 68.dp, start = 20.dp, end = 20.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = tr(R.string.scan_pc_qr_hint),
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { isScanningPcQr = false }) {
                            Text(tr(R.string.btn_cancel))
                        }
                    }
                }
            }
        }

        if (!isInPipMode && updateInfo != null) {
            val info = updateInfo!!
            AlertDialog(
                onDismissRequest = { updateInfo = null },
                title = { Text(tr(R.string.update_title)) },
                text = {
                    Text(
                        tr(R.string.update_message_fmt, info.latestVersion, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { updateInfo = null }) {
                            Text(tr(R.string.update_later))
                        }
                        OutlinedButton(onClick = {
                            val target = info.apkDownloadUrl ?: info.releaseUrl
                            runCatching {
                                baseContext.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                            updateInfo = null
                        }) {
                            Text(tr(R.string.update_github_apk))
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            baseContext.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(info.playStoreUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        updateInfo = null
                    }) {
                        Text(tr(R.string.update_google_play))
                    }
                }
            )
        }

        if (!isInPipMode && (!state.onboardingSeen || showGuideOverride)) {
            QuickStartGuideDialog(
                selectedLanguage = state.language,
                onLanguageSelected = { service?.setLanguage(it) },
                onDismiss = {
                    showGuideOverride = false
                    service?.markOnboardingSeen(true)
                }
            )
        }

        if (showQrDialog) {
            QuickConnectQrDialog(
                state = state,
                onDismiss = { showQrDialog = false }
            )
        }

        if (showLensPicker) {
            ModalBottomSheet(onDismissRequest = { showLensPicker = false }) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr(R.string.select_lens), style = MaterialTheme.typography.titleMedium)
                    state.availableCameras.forEach { lens ->
                        val selected = lens.cameraId == state.selectedCameraId
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    service?.switchCamera(lens.cameraId)
                                    showLensPicker = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val lensTitle = when (lens.role) {
                                    LensRole.MAIN -> tr(R.string.lens_main)
                                    LensRole.FRONT -> tr(R.string.lens_front)
                                    LensRole.WIDE -> tr(R.string.lens_wide)
                                }
                                Text(lensTitle, fontWeight = FontWeight.Medium)
                                Text(
                                    text = "ID ${lens.cameraId}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }

        if (showSettings) {
            SettingsBottomSheet(
                state = state,
                onDismiss = { showSettings = false },
                onLanguageChange = { service?.setLanguage(it) },
                onPortChange = { service?.setPort(it) },
                onFpsChange = { service?.setTargetFps(it) },
                onQualityChange = { service?.setJpegQuality(it) },
                onBitrateChange = { service?.setH264BitrateMbps(it) },
                onOrientationChange = { service?.setOrientation(it) },
                onKeepScreenOnChange = { service?.setKeepScreenOn(it) },
                onIdlePowerSaveChange = { service?.setIdlePowerSave(it) },
                onUsbOnlyChange = { service?.setUsbOnlyMode(it) },
                onAuthEnabledChange = { service?.setAuthEnabled(it) },
                onAuthTokenChange = { service?.setAuthToken(it) },
                onRegeneratePin = { service?.regeneratePin() },
                onSavePreset = { service?.savePreset(it) },
                onLoadPreset = { service?.loadPreset(it) },
                onShowGuide = {
                    showSettings = false
                    showGuideOverride = true
                },
                onCheckUpdate = {
                    val upToDateMsg = localizedCtx.getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
                    val failedMsg = localizedCtx.getString(R.string.update_check_failed)
                    coroutineScope.launch {
                        AppUpdateChecker.checkLatestRelease()
                            .onSuccess { info ->
                                if (info != null) {
                                    showSettings = false
                                    updateInfo = info
                                } else {
                                    Toast.makeText(baseContext, upToDateMsg, Toast.LENGTH_SHORT).show()
                                }
                            }
                            .onFailure {
                                Toast.makeText(baseContext, failedMsg, Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onResetDefaults = { service?.resetToDefaults() }
            )
        }
    }
}

@Composable
private fun CameraPreviewSurface(
    service: StreamingService,
    modifier: Modifier = Modifier
) {
    val previewView = remember {
        PreviewView(service).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }

    DisposableEffect(service, previewView) {
        service.attachPreview(previewView.surfaceProvider)
        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                service.focusAt(previewView.meteringPointFactory, event.x, event.y)
            }
            true
        }
        onDispose {
            service.attachPreview(null)
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

@Composable
private fun TopStatusBar(
    state: StreamState,
    onShowQr: () -> Unit,
    onScanPcQr: () -> Unit,
    onOpenSettings: () -> Unit,
    onEnterPip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val totalClients = state.activeVideoClients + state.activeH264Clients
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Row 1: Live/Standby on left, Telemetry + Battery pill on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (state.isStreaming) Color(0xFFEF4444).copy(alpha = 0.22f) else Color(0xFF0E1118).copy(alpha = 0.78f),
                    border = BorderStroke(
                        1.dp,
                        if (state.isStreaming) Color(0xFFEF4444).copy(alpha = 0.7f) else Color(0xFF263044)
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (state.isStreaming) Color(0xFFEF4444) else Color(0xFF64748B))
                        )
                        Text(
                            text = if (state.isStreaming) tr(R.string.status_live) else tr(R.string.status_standby),
                            color = if (state.isStreaming) Color(0xFFFCA5A5) else Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (state.authEnabled) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0E1118).copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, Color(0xFF263044)),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = tr(R.string.require_pin_auth),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xFF0E1118).copy(alpha = 0.72f),
                border = BorderStroke(1.dp, Color(0xFF263044))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${state.resolution.label} • ${state.actualFps} FPS • ${tr(R.string.clients_count, totalClients)}",
                        color = Color(0xFFE2E8F0),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryStd,
                            contentDescription = tr(R.string.cd_battery),
                            tint = Color(0xFF4ADE80),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "${state.batteryPercent}%",
                            color = Color(0xFFE2E8F0),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // Row 2: Action buttons (QR Scan, Show QR, PiP, Settings) aligned right below telemetry
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF0E1118).copy(alpha = 0.80f),
                    border = BorderStroke(1.dp, Color(0xFF263044)),
                    modifier = Modifier.size(36.dp)
                ) {
                    IconButton(onClick = onScanPcQr) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = tr(R.string.cd_scan_pc_qr),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xFF0E1118).copy(alpha = 0.80f),
                    border = BorderStroke(1.dp, Color(0xFF263044)),
                    modifier = Modifier.size(36.dp)
                ) {
                    IconButton(onClick = onShowQr) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = tr(R.string.cd_show_qr),
                            tint = Color(0xFFE2E8F0),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (state.isStreaming) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0E1118).copy(alpha = 0.80f),
                        border = BorderStroke(1.dp, Color(0xFF263044)),
                        modifier = Modifier.size(36.dp)
                    ) {
                        IconButton(onClick = onEnterPip) {
                            Icon(
                                imageVector = Icons.Default.PictureInPictureAlt,
                                contentDescription = tr(R.string.cd_pip),
                                tint = Color(0xFFE2E8F0),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xFF0E1118).copy(alpha = 0.80f),
                    border = BorderStroke(1.dp, Color(0xFF263044)),
                    modifier = Modifier.size(36.dp)
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = tr(R.string.cd_settings),
                            tint = Color(0xFFE2E8F0),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickConnectQrDialog(
    state: StreamState,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var includePin by remember { mutableStateOf(false) }
    val host = if (state.usbOnlyMode) "127.0.0.1" else state.ipAddress
    val tokenSuffix = if (includePin && state.authEnabled && state.authToken.isNotBlank()) {
        "?token=${Uri.encode(state.authToken)}"
    } else {
        ""
    }
    val dashboardUrl = "http://$host:${state.port}/$tokenSuffix"
    val copiedTemplate = tr(R.string.copied_toast, "__URL__")
    val qrBitmap = remember(dashboardUrl) { QrCodeGenerator.generateBitmap(dashboardUrl, 512) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.qr_dialog_title)) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = tr(R.string.qr_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (qrBitmap != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White,
                        modifier = Modifier.size(200.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = tr(R.string.cd_show_qr),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp)
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = dashboardUrl,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("OpenDroidCam URL", dashboardUrl))
                            Toast.makeText(
                                context,
                                copiedTemplate.replace("__URL__", dashboardUrl),
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = tr(R.string.cd_copy_url),
                            tint = Color(0xFFE2E8F0),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (state.authEnabled && state.authToken.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = tr(R.string.qr_include_pin),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(checked = includePin, onCheckedChange = { includePin = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(tr(R.string.btn_close))
            }
        }
    )
}

@Composable
private fun QuickControlsRow(
    state: StreamState,
    tuningOpen: Boolean,
    onToggleStream: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onToggleMic: () -> Unit,
    onToggleTuning: () -> Unit,
    onToggleBlackout: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = Color(0xFF0E1118).copy(alpha = 0.88f),
        border = BorderStroke(1.dp, Color(0xFF263044)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DockIconButton(
                onClick = onSwitchCamera,
                active = false
            ) {
                Icon(
                    Icons.Default.Cameraswitch,
                    contentDescription = tr(R.string.cd_switch_camera),
                    tint = Color(0xFFE2E8F0),
                    modifier = Modifier.size(21.dp)
                )
            }

            DockIconButton(
                onClick = onToggleTorch,
                enabled = state.hasFlash,
                active = state.torchEnabled
            ) {
                Icon(
                    imageVector = if (state.torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                    contentDescription = tr(R.string.cd_toggle_flash),
                    tint = if (!state.hasFlash) Color(0xFF475569) else if (state.torchEnabled) Color(0xFFFACC15) else Color(0xFFE2E8F0),
                    modifier = Modifier.size(21.dp)
                )
            }

            // Broadcast Shutter / Stream CTA
            Surface(
                shape = CircleShape,
                color = Color.Transparent,
                border = BorderStroke(
                    2.5.dp,
                    if (state.isStreaming) Color(0xFFEF4444).copy(alpha = 0.85f) else Color(0xFFEA580C).copy(alpha = 0.85f)
                ),
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleStream)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(4.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(if (state.isStreaming) Color(0xFFEF4444) else Color(0xFFEA580C))
                    ) {
                        Icon(
                            imageVector = if (state.isStreaming) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = if (state.isStreaming) tr(R.string.cd_stop_stream) else tr(R.string.cd_start_stream),
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            DockIconButton(
                onClick = onToggleMic,
                active = !state.micEnabled,
                danger = !state.micEnabled
            ) {
                Icon(
                    imageVector = if (state.micEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                    contentDescription = tr(R.string.cd_toggle_mic),
                    tint = if (state.micEnabled) Color(0xFFE2E8F0) else Color(0xFFF87171),
                    modifier = Modifier.size(21.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DockIconButton(
                    onClick = onToggleTuning,
                    active = tuningOpen
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = tr(R.string.cd_camera_tuning),
                        tint = if (tuningOpen) Color(0xFFFDBA74) else Color(0xFFE2E8F0),
                        modifier = Modifier.size(21.dp)
                    )
                }
                DockIconButton(
                    onClick = onToggleBlackout,
                    active = state.blackoutMode
                ) {
                    Icon(
                        Icons.Default.DarkMode,
                        contentDescription = tr(R.string.cd_blackout_mode),
                        tint = Color(0xFFE2E8F0),
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DockIconButton(
    onClick: () -> Unit,
    active: Boolean,
    enabled: Boolean = true,
    danger: Boolean = false,
    content: @Composable () -> Unit
) {
    val bg = when {
        active && danger -> Color(0xFFEF4444).copy(alpha = 0.2f)
        active -> Color(0xFFEA580C).copy(alpha = 0.22f)
        else -> Color(0xFF151A24)
    }
    val border = when {
        active && danger -> Color(0xFFEF4444).copy(alpha = 0.6f)
        active -> Color(0xFFEA580C).copy(alpha = 0.65f)
        else -> Color(0xFF263044)
    }
    Surface(
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier.size(44.dp)
    ) {
        IconButton(onClick = onClick, enabled = enabled) {
            content()
        }
    }
}

@Composable
private fun backgroundModeLabel(mode: BackgroundMode): String = when (mode) {
    BackgroundMode.OFF -> tr(R.string.bg_off)
    BackgroundMode.BLUR -> tr(R.string.bg_blur)
    BackgroundMode.GREEN_SCREEN -> tr(R.string.bg_green)
    BackgroundMode.OFFICE -> tr(R.string.bg_office)
    BackgroundMode.STUDIO -> tr(R.string.bg_studio)
    BackgroundMode.SUNSET -> tr(R.string.bg_sunset)
    BackgroundMode.CUSTOM -> tr(R.string.bg_custom)
}

@Composable
private fun whiteBalanceLabel(wb: WhiteBalance): String = when (wb) {
    WhiteBalance.AUTO -> tr(R.string.wb_auto)
    WhiteBalance.INCANDESCENT -> tr(R.string.wb_incandescent)
    WhiteBalance.FLUORESCENT -> tr(R.string.wb_fluorescent)
    WhiteBalance.DAYLIGHT -> tr(R.string.wb_daylight)
    WhiteBalance.CLOUDY -> tr(R.string.wb_cloudy)
    WhiteBalance.SHADE -> tr(R.string.wb_shade)
}

@Composable
private fun CameraTuningPanel(
    state: StreamState,
    onResolutionSelected: (VideoResolution) -> Unit,
    onBackgroundSelected: (BackgroundMode) -> Unit,
    onPickBackgroundImage: () -> Unit,
    onWhiteBalanceSelected: (WhiteBalance) -> Unit,
    onManualFocusToggle: (Boolean) -> Unit,
    onFocusDistanceChange: (Float) -> Unit,
    onAeLockToggle: () -> Unit,
    onAwbLockToggle: () -> Unit,
    onStabilizationToggle: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onExposureChange: (Int) -> Unit,
    onMirrorHToggle: () -> Unit,
    onMirrorVToggle: () -> Unit,
    onNoiseSuppressionToggle: () -> Unit,
    onPrivacyToggle: () -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onContrastChange: (Float) -> Unit
) {
    var activeTab by remember { mutableStateOf(0) }
    val tabLabels = listOf(
        "Video",
        if (state.language == AppLanguage.VI) "Quang học" else "Optics",
        if (state.language == AppLanguage.VI) "Hiệu ứng" else "Effects"
    )
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = Color(0xFFEA580C).copy(alpha = 0.22f),
        selectedLabelColor = Color(0xFFFDBA74),
        containerColor = Color(0xFF151A24),
        labelColor = Color(0xFFCBD5E1)
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF0E1118).copy(alpha = 0.94f),
        border = BorderStroke(1.dp, Color(0xFF263044)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 330.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {}
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 3-tab segmented switcher
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF07090E))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabLabels.forEachIndexed { idx, title ->
                    val selected = activeTab == idx
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) Color(0xFF1E2636) else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { activeTab = idx }
                    ) {
                        Text(
                            text = title,
                            color = if (selected) Color.White else Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 7.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (activeTab) {
                    0 -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VideoResolution.entries.forEach { res ->
                                FilterChip(
                                    selected = state.resolution == res,
                                    onClick = { onResolutionSelected(res) },
                                    colors = chipColors,
                                    label = { Text(res.label, fontSize = 12.sp) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = state.mirrorHorizontal,
                                onClick = onMirrorHToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.mirror_h), fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = state.mirrorVertical,
                                onClick = onMirrorVToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.mirror_v), fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = state.noiseSuppression,
                                onClick = onNoiseSuppressionToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.noise_suppress), fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = state.privacyPaused,
                                onClick = onPrivacyToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.privacy_pause), fontSize = 12.sp) }
                            )
                        }
                    }

                    1 -> {
                        if (state.maxZoom > state.minZoom) {
                            Text(
                                text = tr(R.string.zoom_label, String.format(Locale.US, "%.1fx", state.zoomRatio)),
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp
                            )
                            Slider(
                                value = state.zoomRatio,
                                onValueChange = onZoomChange,
                                valueRange = state.minZoom..state.maxZoom
                            )
                        }

                        if (state.maxExposure > state.minExposure) {
                            Text(
                                text = tr(R.string.exposure_label, state.exposureIndex),
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp
                            )
                            Slider(
                                value = state.exposureIndex.toFloat(),
                                onValueChange = { onExposureChange(it.toInt()) },
                                valueRange = state.minExposure.toFloat()..state.maxExposure.toFloat()
                            )
                        }

                        Text(
                            text = tr(R.string.brightness_fmt, String.format(Locale.US, "%+.2f", state.brightness)),
                            color = Color(0xFFE2E8F0),
                            fontSize = 12.sp
                        )
                        Slider(
                            value = state.brightness,
                            onValueChange = onBrightnessChange,
                            valueRange = -0.5f..0.5f
                        )

                        Text(
                            text = tr(R.string.contrast_fmt, String.format(Locale.US, "%.2fx", state.contrast)),
                            color = Color(0xFFE2E8F0),
                            fontSize = 12.sp
                        )
                        Slider(
                            value = state.contrast,
                            onValueChange = onContrastChange,
                            valueRange = 0.5f..1.8f
                        )

                        if (state.supportsManualFocus) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(tr(R.string.auto_focus), color = Color(0xFFE2E8F0), fontSize = 13.sp)
                                Switch(
                                    checked = !state.manualFocus,
                                    onCheckedChange = { isAuto -> onManualFocusToggle(!isAuto) }
                                )
                            }
                            if (state.manualFocus) {
                                Text(
                                    text = tr(R.string.focus_distance, String.format(Locale.US, "%.2f", state.focusDistance)),
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 12.sp
                                )
                                Slider(
                                    value = state.focusDistance,
                                    onValueChange = onFocusDistanceChange,
                                    valueRange = 0f..1f
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            WhiteBalance.entries.forEach { wb ->
                                FilterChip(
                                    selected = state.whiteBalance == wb,
                                    onClick = { onWhiteBalanceSelected(wb) },
                                    colors = chipColors,
                                    label = { Text(whiteBalanceLabel(wb), fontSize = 12.sp) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = state.aeLock,
                                onClick = onAeLockToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.ae_lock), fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = state.awbLock,
                                onClick = onAwbLockToggle,
                                colors = chipColors,
                                label = { Text(tr(R.string.awb_lock), fontSize = 12.sp) }
                            )
                            if (state.supportsStabilization) {
                                FilterChip(
                                    selected = state.stabilization,
                                    onClick = onStabilizationToggle,
                                    colors = chipColors,
                                    label = { Text(tr(R.string.stabilize), fontSize = 12.sp) }
                                )
                            }
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                tr(R.string.virtual_background),
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            OutlinedButton(
                                onClick = onPickBackgroundImage,
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(tr(R.string.pick_bg_photo), fontSize = 11.sp)
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BackgroundMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.backgroundMode == mode,
                                    onClick = { onBackgroundSelected(mode) },
                                    colors = chipColors,
                                    label = { Text(backgroundModeLabel(mode), fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsBottomSheet(
    state: StreamState,
    onDismiss: () -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onPortChange: (Int) -> Unit,
    onFpsChange: (Int) -> Unit,
    onQualityChange: (Int) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onOrientationChange: (StreamOrientation) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onIdlePowerSaveChange: (Boolean) -> Unit,
    onUsbOnlyChange: (Boolean) -> Unit,
    onAuthEnabledChange: (Boolean) -> Unit,
    onAuthTokenChange: (String) -> Unit,
    onRegeneratePin: () -> Unit,
    onSavePreset: (Int) -> Unit,
    onLoadPreset: (Int) -> Unit,
    onShowGuide: () -> Unit,
    onCheckUpdate: () -> Unit,
    onResetDefaults: () -> Unit
) {
    var portInput by remember(state.port) { mutableStateOf(state.port.toString()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.size(34.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_brand_logo),
                        contentDescription = tr(R.string.app_name),
                        modifier = Modifier.padding(3.dp)
                    )
                }
                Text(tr(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
            }

            Text(tr(R.string.language_label), fontSize = 14.sp)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppLanguage.entries.forEach { lang ->
                    val label = when (lang) {
                        AppLanguage.SYSTEM -> tr(R.string.lang_system)
                        AppLanguage.EN -> tr(R.string.lang_en)
                        AppLanguage.VI -> tr(R.string.lang_vi)
                    }
                    FilterChip(
                        selected = state.language == lang,
                        onClick = { onLanguageChange(lang) },
                        label = { Text(label) }
                    )
                }
            }

            OutlinedTextField(
                value = portInput,
                onValueChange = { value ->
                    portInput = value.filter { it.isDigit() }
                    portInput.toIntOrNull()?.let(onPortChange)
                },
                enabled = !state.isStreaming,
                label = { Text(tr(R.string.http_port_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            Text(tr(R.string.target_fps_label, state.targetFps), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 24, 30, 60).forEach { fps ->
                    FilterChip(
                        selected = state.targetFps == fps,
                        onClick = { onFpsChange(fps) },
                        label = { Text("$fps") }
                    )
                }
            }

            Text(tr(R.string.jpeg_quality_label, state.jpegQuality), fontSize = 14.sp)
            Slider(
                value = state.jpegQuality.toFloat(),
                onValueChange = { onQualityChange(it.toInt()) },
                valueRange = 30f..98f
            )

            Text(tr(R.string.h264_bitrate_label, state.h264BitrateMbps), fontSize = 14.sp)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(2, 4, 8, 16, 25).forEach { mbps ->
                    FilterChip(
                        selected = state.h264BitrateMbps == mbps,
                        onClick = { onBitrateChange(mbps) },
                        label = { Text("${mbps}M") }
                    )
                }
            }

            Text(tr(R.string.orientation_label), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StreamOrientation.entries.forEach { orient ->
                    val label = when (orient) {
                        StreamOrientation.AUTO -> tr(R.string.orient_auto)
                        StreamOrientation.LANDSCAPE -> tr(R.string.orient_landscape)
                        StreamOrientation.PORTRAIT -> tr(R.string.orient_portrait)
                    }
                    FilterChip(
                        selected = state.orientation == orient,
                        onClick = { onOrientationChange(orient) },
                        label = { Text(label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr(R.string.keep_screen_on))
                Switch(
                    checked = state.keepScreenOn,
                    onCheckedChange = onKeepScreenOnChange
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr(R.string.idle_power_save), modifier = Modifier.weight(1f))
                Switch(
                    checked = state.idlePowerSave,
                    onCheckedChange = onIdlePowerSaveChange
                )
            }

            HorizontalDivider()
            Text(tr(R.string.security_section), style = MaterialTheme.typography.titleMedium)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr(R.string.usb_only_mode), modifier = Modifier.weight(1f))
                Switch(
                    checked = state.usbOnlyMode,
                    onCheckedChange = onUsbOnlyChange
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr(R.string.require_pin_auth), modifier = Modifier.weight(1f))
                Switch(
                    checked = state.authEnabled,
                    onCheckedChange = onAuthEnabledChange
                )
            }

            if (state.authEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.authToken,
                        onValueChange = onAuthTokenChange,
                        label = { Text(tr(R.string.stream_pin_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = onRegeneratePin) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = tr(R.string.regenerate_pin),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(tr(R.string.regenerate_pin), fontSize = 12.sp)
                    }
                }
            }

            HorizontalDivider()
            Text(tr(R.string.presets_title), style = MaterialTheme.typography.titleMedium)

            (1..3).forEach { slot ->
                val hasSlot = state.presetSlots.getOrElse(slot - 1) { false }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(tr(R.string.slot_label, slot), fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onSavePreset(slot) }) {
                            Text(tr(R.string.btn_save))
                        }
                        Button(
                            onClick = { onLoadPreset(slot) },
                            enabled = hasSlot
                        ) {
                            Text(tr(R.string.btn_load))
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onShowGuide) {
                    Text(tr(R.string.show_quick_guide))
                }
                OutlinedButton(onClick = onCheckUpdate) {
                    Text(tr(R.string.check_update))
                }
            }

            TextButton(
                onClick = onResetDefaults,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text(tr(R.string.reset_defaults))
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun QuickStartGuideDialog(
    selectedLanguage: AppLanguage,
    onLanguageSelected: (AppLanguage) -> Unit,
    onDismiss: () -> Unit
) {
    var step by remember { mutableStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.size(30.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_brand_logo),
                        contentDescription = tr(R.string.app_name),
                        modifier = Modifier.padding(3.dp)
                    )
                }
                Text(
                    text = if (step == 0) tr(R.string.onboarding_choose_lang) else tr(R.string.onboarding_title)
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step == 0) {
                    AppLanguage.entries.forEach { lang ->
                        val label = when (lang) {
                            AppLanguage.SYSTEM -> tr(R.string.lang_system)
                            AppLanguage.EN -> tr(R.string.lang_en)
                            AppLanguage.VI -> tr(R.string.lang_vi)
                        }
                        val selected = selectedLanguage == lang
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onLanguageSelected(lang) }
                        ) {
                            Text(
                                text = label,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                            )
                        }
                    }
                } else {
                    listOf(
                        tr(R.string.onboarding_step1),
                        tr(R.string.onboarding_step2),
                        tr(R.string.onboarding_step3)
                    ).forEach { line ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (step > 0) {
                TextButton(onClick = { step = 0 }) {
                    Text(tr(R.string.onboarding_back))
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (step == 0) {
                    step = 1
                } else {
                    onDismiss()
                }
            }) {
                Text(if (step == 0) tr(R.string.onboarding_next) else tr(R.string.onboarding_done))
            }
        }
    )
}

@Composable
private fun PermissionGate(onRequestPermissions: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                modifier = Modifier.size(96.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_brand_logo),
                    contentDescription = tr(R.string.app_name),
                    modifier = Modifier.padding(8.dp)
                )
            }
            Text(
                text = tr(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = tr(R.string.perm_description),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onRequestPermissions,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text(tr(R.string.perm_grant))
            }
        }
    }
}
