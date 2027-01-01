package com.quicksave.app.ui.main

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import com.quicksave.app.ClipboardMonitorService
import com.quicksave.app.GalleryFolderHelper
import com.quicksave.app.data.DefaultDataRepository
import com.quicksave.app.data.SavedVideo
import com.quicksave.app.theme.Background
import com.quicksave.app.theme.FacebookBlue
import com.quicksave.app.theme.GenericPlatform
import com.quicksave.app.theme.InstagramPink
import com.quicksave.app.theme.OnPrimary
import com.quicksave.app.theme.OnSurface
import com.quicksave.app.theme.OnSurfaceVariant
import com.quicksave.app.theme.Primary
import com.quicksave.app.theme.RedditOrange
import com.quicksave.app.theme.SnapchatYellow
import com.quicksave.app.theme.Surface
import com.quicksave.app.theme.SurfaceVariant
import com.quicksave.app.theme.TiktokBlack
import com.quicksave.app.theme.TwitterBlue
import com.quicksave.app.theme.YoutubeRed
import com.quicksave.app.update.UpdateCheckResult
import com.quicksave.app.update.UpdateManager
import com.quicksave.app.update.UpdateManifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MainScreen(
    onItemClick: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewModel: MainScreenViewModel = viewModel {
        MainScreenViewModel(DefaultDataRepository(context.applicationContext))
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Register broadcast receiver to refresh when downloads complete in background
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                viewModel.refreshHistory()
            }
        }
        val filter = IntentFilter("com.quicksave.app.REFRESH_HISTORY")
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            context.unregisterReceiver(receiver)
        }
    }

    when (state) {
        MainScreenUiState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Primary)
            }
        }
        is MainScreenUiState.Success -> {
            MainContent(
                videos = (state as MainScreenUiState.Success).data,
                onDelete = { viewModel.deleteVideo(it) },
                onRefresh = { viewModel.refreshHistory() },
                modifier = modifier
            )
        }
        is MainScreenUiState.Error -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Error: ${(state as MainScreenUiState.Error).throwable.localizedMessage}",
                    color = Color.Red
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainContent(
    videos: List<SavedVideo>,
    onDelete: (Long) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val layoutDirection = LocalLayoutDirection.current
    val sharedPrefs = remember { context.getSharedPreferences("quicksave_prefs", Context.MODE_PRIVATE) }
    val currentVersionName = remember { UpdateManager.getCurrentVersionName(context) }

    // Service & Battery state
    var serviceEnabled by remember { mutableStateOf(sharedPrefs.getBoolean("service_enabled", false)) }
    var downloadUrlInput by remember { mutableStateOf("") }
    var isBatteryUnrestricted by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var showBatteryDialog by remember {
        mutableStateOf(
            !isIgnoringBatteryOptimizations(context) &&
                !sharedPrefs.getBoolean("battery_prompt_shown", false)
        )
    }

    // In-app Updater state
    var availableUpdate by remember { mutableStateOf<UpdateManifest?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateDownloadProgress by remember { mutableFloatStateOf(0f) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var pendingVerifiedApk by remember { mutableStateOf<File?>(null) }
    var showUnknownSourcesDialog by remember { mutableStateOf(false) }

    // Refresh battery status & resume pending APK install if user just enabled unknown sources
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryUnrestricted = isIgnoringBatteryOptimizations(context)
                val apk = pendingVerifiedApk
                if (apk != null && apk.exists() && UpdateManager.canRequestPackageInstalls(context)) {
                    pendingVerifiedApk = null
                    showUnknownSourcesDialog = false
                    showUpdateDialog = false
                    UpdateManager.installApk(context, apk)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Auto-fill clipboard text and run silent non-blocking update check on launch
    LaunchedEffect(Unit) {
        val clipText = clipboardManager.getText()?.text
        if (!clipText.isNullOrEmpty() && clipText.startsWith("http")) {
            downloadUrlInput = clipText
        }
        when (val result = UpdateManager.checkForUpdate(context)) {
            is UpdateCheckResult.UpdateAvailable -> {
                availableUpdate = result.manifest
                showUpdateDialog = true
            }
            else -> {
                // Silent failure when offline or already up to date
            }
        }
    }

    // Permission launcher (only POST_NOTIFICATIONS on Android 13+ is needed at runtime;
    // MediaStore writes to Movies/QuickSave on API 29+ require no storage permission).
    val permissionsToRequest = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            results[Manifest.permission.POST_NOTIFICATIONS] ?: true
        } else {
            true
        }
        if (!notifGranted) {
            Toast.makeText(
                context,
                "Notifications disabled — downloads will still save to your QuickSave folder.",
                Toast.LENGTH_LONG
            ).show()
        }
        coroutineScope.launch(Dispatchers.IO) {
            GalleryFolderHelper.ensureQuickSaveFolders(context.applicationContext)
        }
        startClipboardService(context)
        sharedPrefs.edit().putBoolean("service_enabled", true).apply()
        serviceEnabled = true
        if (!isIgnoringBatteryOptimizations(context)) {
            showBatteryDialog = true
        }
    }

    // Battery Optimization Dialog
    if (showBatteryDialog && !isBatteryUnrestricted) {
        AlertDialog(
            onDismissRequest = {
                sharedPrefs.edit().putBoolean("battery_prompt_shown", true).apply()
                showBatteryDialog = false
            },
            title = { Text(text = "Allow Unrestricted Battery", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Android sets battery usage to \"Optimized\" by default, which can interrupt background downloads. Switch battery permission to \"Unrestricted\" so shares and background saves run reliably."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        sharedPrefs.edit().putBoolean("battery_prompt_shown", true).apply()
                        showBatteryDialog = false
                        requestUnrestrictedBattery(context)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Primary)
                ) {
                    Text("Set Unrestricted", color = OnPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        sharedPrefs.edit().putBoolean("battery_prompt_shown", true).apply()
                        showBatteryDialog = false
                    }
                ) {
                    Text("Later")
                }
            }
        )
    }

    // Unknown App Sources permission prompt for In-App Updates
    if (showUnknownSourcesDialog) {
        AlertDialog(
            onDismissRequest = { showUnknownSourcesDialog = false },
            title = { Text("Allow App Updates", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "To install the verified QuickSave update, enable \"Allow from this source\" for QuickSave in Android Settings, then return here."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnknownSourcesDialog = false
                        try {
                            context.startActivity(UpdateManager.createUnknownSourcesSettingsIntent(context))
                        } catch (_: Exception) {
                            Toast.makeText(
                                context,
                                "Open Settings > Apps > QuickSave > Install unknown apps.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Primary)
                ) {
                    Text("Open Settings", color = OnPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnknownSourcesDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // In-App Update Available Dialog
    val updateManifest = availableUpdate
    if (showUpdateDialog && updateManifest != null) {
        AlertDialog(
            onDismissRequest = { if (!isDownloadingUpdate) showUpdateDialog = false },
            title = {
                Text(
                    text = "Update Available (v${updateManifest.versionName})",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (updateManifest.changelog.isNotBlank()) {
                        Text(text = updateManifest.changelog, fontSize = 13.sp)
                    } else {
                        Text(text = "A newer version of QuickSave is ready to install.", fontSize = 13.sp)
                    }
                    if (isDownloadingUpdate) {
                        LinearProgressIndicator(
                            progress = { updateDownloadProgress },
                            modifier = Modifier.fillMaxWidth(),
                            color = Primary
                        )
                        Text(
                            text = if (updateDownloadProgress >= 0.99f) {
                                "Verifying SHA-256 checksum..."
                            } else {
                                "Downloading update... ${(updateDownloadProgress * 100).toInt()}%"
                            },
                            fontSize = 12.sp,
                            color = OnSurfaceVariant
                        )
                    }
                    if (updateError != null) {
                        Text(text = updateError!!, color = Color(0xFFEF4444), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isDownloadingUpdate,
                    onClick = {
                        updateError = null
                        isDownloadingUpdate = true
                        updateDownloadProgress = 0f
                        coroutineScope.launch {
                            try {
                                val verifiedApk = UpdateManager.downloadAndVerifyApk(
                                    context = context,
                                    manifest = updateManifest,
                                    onProgress = { progress -> updateDownloadProgress = progress }
                                )
                                isDownloadingUpdate = false
                                if (UpdateManager.canRequestPackageInstalls(context)) {
                                    showUpdateDialog = false
                                    UpdateManager.installApk(context, verifiedApk)
                                } else {
                                    pendingVerifiedApk = verifiedApk
                                    showUnknownSourcesDialog = true
                                }
                            } catch (e: Exception) {
                                isDownloadingUpdate = false
                                updateError = e.localizedMessage ?: "Failed to download update"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Primary)
                ) {
                    Text(
                        text = if (isDownloadingUpdate) "Downloading..." else "Download & Install",
                        color = OnPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                if (!isDownloadingUpdate) {
                    TextButton(onClick = { showUpdateDialog = false }) {
                        Text("Later")
                    }
                }
            }
        )
    }

    // Edge-to-edge layout: gradient fills behind system bars while content respects WindowInsets.safeDrawing
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Background, Color(0xFF0F131D))
                )
            )
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(
                    start = innerPadding.calculateStartPadding(layoutDirection) + 16.dp,
                    end = innerPadding.calculateEndPadding(layoutDirection) + 16.dp,
                    top = innerPadding.calculateTopPadding() + 12.dp,
                    bottom = innerPadding.calculateBottomPadding() + 24.dp
                )
            ) {
                // 1. Header with version & manual Check for Updates button
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "QuickSave",
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                color = Primary,
                                letterSpacing = (-0.5).sp
                            )
                            Text(
                                text = "v$currentVersionName · Share or paste any link to save",
                                fontSize = 12.sp,
                                color = OnSurfaceVariant
                            )
                        }

                        OutlinedButton(
                            enabled = !isCheckingUpdate,
                            onClick = {
                                isCheckingUpdate = true
                                coroutineScope.launch {
                                    when (val result = UpdateManager.checkForUpdate(context)) {
                                        is UpdateCheckResult.UpdateAvailable -> {
                                            availableUpdate = result.manifest
                                            updateError = null
                                            showUpdateDialog = true
                                        }
                                        is UpdateCheckResult.UpToDate -> {
                                            Toast.makeText(
                                                context,
                                                "QuickSave v${result.currentVersionName} is up to date",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        is UpdateCheckResult.Error -> {
                                            Toast.makeText(
                                                context,
                                                "Update check failed: ${result.message}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                    isCheckingUpdate = false
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SystemUpdate,
                                contentDescription = "Check for updates",
                                tint = Primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isCheckingUpdate) "Checking..." else "Updates",
                                color = OnSurface,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // 1b. Update available banner if dismissed earlier
                if (availableUpdate != null && !showUpdateDialog) {
                    item {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showUpdateDialog = true },
                            colors = CardDefaults.cardColors(containerColor = Surface),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SystemUpdate,
                                        contentDescription = null,
                                        tint = Primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "QuickSave v${availableUpdate!!.versionName} available",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = OnSurface
                                        )
                                        Text(
                                            text = "Tap to view changelog & install",
                                            fontSize = 11.sp,
                                            color = OnSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    text = "Update",
                                    color = Primary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                }

                // 2. Pulse Background Service Status Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Surface),
                        shape = RoundedCornerShape(20.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                val infiniteTransition = rememberInfiniteTransition(label = "glow")
                                val pulseScale by infiniteTransition.animateFloat(
                                    initialValue = 1.0f,
                                    targetValue = 2.2f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(1500, easing = LinearEasing),
                                        repeatMode = RepeatMode.Restart
                                    ),
                                    label = "pulseScale"
                                )
                                val pulseAlpha by infiniteTransition.animateFloat(
                                    initialValue = 0.8f,
                                    targetValue = 0.0f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(1500, easing = LinearEasing),
                                        repeatMode = RepeatMode.Restart
                                    ),
                                    label = "pulseAlpha"
                                )

                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .drawBehind {
                                            val dotColor = if (serviceEnabled) Primary else Color.Red
                                            drawCircle(
                                                color = dotColor.copy(alpha = pulseAlpha),
                                                radius = 12.dp.toPx() * pulseScale,
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                            drawCircle(
                                                color = dotColor,
                                                radius = 7.dp.toPx(),
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                        }
                                )

                                Spacer(modifier = Modifier.width(16.dp))

                                Column {
                                    Text(
                                        text = if (serviceEnabled) "QuickSave Ready" else "Background Service Paused",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = OnSurface
                                    )
                                    Text(
                                        text = if (serviceEnabled) {
                                            "Share Sheet & link downloads active"
                                        } else {
                                            "Enable notifications & quick background saves"
                                        },
                                        fontSize = 11.sp,
                                        color = OnSurfaceVariant
                                    )
                                }
                            }

                            Switch(
                                checked = serviceEnabled,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        val allGranted = permissionsToRequest.all {
                                            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                                        }
                                        if (allGranted) {
                                            startClipboardService(context)
                                            sharedPrefs.edit().putBoolean("service_enabled", true).apply()
                                            serviceEnabled = true
                                            if (!isIgnoringBatteryOptimizations(context)) {
                                                showBatteryDialog = true
                                            }
                                        } else {
                                            launcher.launch(permissionsToRequest.toTypedArray())
                                        }
                                    } else {
                                        stopClipboardService(context)
                                        sharedPrefs.edit().putBoolean("service_enabled", false).apply()
                                        serviceEnabled = false
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Primary,
                                    checkedTrackColor = Primary.copy(alpha = 0.3f),
                                    uncheckedThumbColor = Color.LightGray,
                                    uncheckedTrackColor = SurfaceVariant
                                )
                            )
                        }
                    }
                }

                // 2b. Battery Optimization Setup Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Surface),
                        shape = RoundedCornerShape(20.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        if (isBatteryUnrestricted) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = Color(0xFF22C55E),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "Battery: Unrestricted",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            color = OnSurface
                                        )
                                        Text(
                                            text = "Background downloads won't be killed by Android",
                                            fontSize = 11.sp,
                                            color = OnSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.BatteryChargingFull,
                                        contentDescription = null,
                                        tint = Color(0xFFF59E0B),
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Battery Mode: Optimized (Action Needed)",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = OnSurface
                                        )
                                        Text(
                                            text = "Set battery permission to \"Unrestricted\" to stop background crashes.",
                                            fontSize = 12.sp,
                                            color = OnSurfaceVariant
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = { requestUnrestrictedBattery(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                                ) {
                                    Text(
                                        text = "Switch Battery to Unrestricted",
                                        color = Color.Black,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Quick-Paste Download Box
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Surface),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                text = "Quick Paste & Download",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = OnSurface
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = downloadUrlInput,
                                    onValueChange = { downloadUrlInput = it },
                                    placeholder = { Text("Paste video URL here...", color = OnSurfaceVariant) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Primary,
                                        unfocusedBorderColor = SurfaceVariant,
                                        focusedTextColor = OnSurface,
                                        unfocusedTextColor = OnSurface
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        val clipText = clipboardManager.getText()?.text
                                        if (!clipText.isNullOrEmpty()) {
                                            downloadUrlInput = clipText
                                            Toast.makeText(context, "Pasted from clipboard!", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "Clipboard is empty!", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp)
                                ) {
                                    Text("Paste", color = Primary, fontWeight = FontWeight.Bold)
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Button(
                                onClick = {
                                    val trimmed = downloadUrlInput.trim()
                                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                                        ClipboardMonitorService.downloadManual(context, trimmed)
                                        Toast.makeText(context, "Download started! Check status bar", Toast.LENGTH_LONG).show()
                                        downloadUrlInput = ""
                                    } else {
                                        Toast.makeText(context, "Please enter a valid URL!", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Primary)
                            ) {
                                Text(
                                    "Download Clip",
                                    color = OnPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // 4. Download History Header
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recently Saved",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = OnSurface
                        )
                        Text(
                            text = "${videos.size} clips",
                            fontSize = 12.sp,
                            color = OnSurfaceVariant
                        )
                    }
                }

                // 5. Empty State or History list
                if (videos.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 40.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No saved videos yet",
                                fontWeight = FontWeight.Medium,
                                color = OnSurfaceVariant,
                                fontSize = 14.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Share a video to QuickSave or paste a link!",
                                color = OnSurfaceVariant.copy(alpha = 0.7f),
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    items(videos, key = { it.id }) { video ->
                        HistoryItem(
                            video = video,
                            onPlay = {
                                try {
                                    val isImage = video.localPath.contains("images")
                                    val uri = Uri.parse(video.localPath)
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, if (isImage) "image/*" else "video/*")
                                        flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Could not open media: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            },
                            onDelete = { onDelete(video.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryItem(
    video: SavedVideo,
    onPlay: () -> Unit,
    onDelete: () -> Unit
) {
    val platformColor = when (video.platform) {
        "YouTube" -> YoutubeRed
        "TikTok" -> TiktokBlack
        "Instagram" -> InstagramPink
        "Twitter/X" -> TwitterBlue
        "Facebook" -> FacebookBlue
        "Reddit" -> RedditOrange
        "Snapchat" -> SnapchatYellow
        else -> GenericPlatform
    }

    val onPlatformColor = if (video.platform == "Snapchat") Color.Black else Color.White

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable { onPlay() },
        colors = CardDefaults.cardColors(containerColor = Surface),
        border = CardDefaults.outlinedCardBorder()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(platformColor)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = video.platform,
                        color = onPlatformColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = video.title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))

                    val date = Date(video.timestamp)
                    val format = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
                    Text(
                        text = format.format(date),
                        fontSize = 11.sp,
                        color = OnSurfaceVariant
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                val isImage = video.localPath.contains("images")
                IconButton(onClick = onPlay) {
                    Icon(
                        imageVector = if (isImage) Icons.Default.Image else Icons.Default.PlayArrow,
                        contentDescription = if (isImage) "View Image" else "Play Video",
                        tint = Primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete from history",
                        tint = Color.Red.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

private fun startClipboardService(context: Context) {
    val intent = Intent(context, ClipboardMonitorService::class.java).apply {
        action = ClipboardMonitorService.ACTION_START_MONITOR
    }
    try {
        context.startForegroundService(intent)
    } catch (_: Exception) {
    }
}

private fun stopClipboardService(context: Context) {
    val intent = Intent(context, ClipboardMonitorService::class.java)
    context.stopService(intent)
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestUnrestrictedBattery(context: Context) {
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(directIntent)
    } catch (_: ActivityNotFoundException) {
        try {
            val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallbackIntent)
        } catch (_: Exception) {
            Toast.makeText(
                context,
                "Open Android Settings > Apps > QuickSave > Battery and choose Unrestricted.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
