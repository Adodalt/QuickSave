package com.quicksave.app.ui.main

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
import com.quicksave.app.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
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
    val sharedPrefs = remember { context.getSharedPreferences("quicksave_prefs", Context.MODE_PRIVATE) }

    // State holdings
    var serviceEnabled by remember { mutableStateOf(sharedPrefs.getBoolean("service_enabled", false)) }
    var downloadUrlInput by remember { mutableStateOf("") }
    var isBatteryUnrestricted by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var showBatteryDialog by remember {
        mutableStateOf(
            !isIgnoringBatteryOptimizations(context) &&
                !sharedPrefs.getBoolean("battery_prompt_shown", false)
        )
    }

    // Refresh battery optimization status whenever user returns from system Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryUnrestricted = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Auto-fill clipboard text on start if foreground
    LaunchedEffect(Unit) {
        val clipText = clipboardManager.getText()?.text
        if (!clipText.isNullOrEmpty() && clipText.startsWith("http")) {
            downloadUrlInput = clipText
        }
    }

    // Permission launcher
    val permissionsToRequest = mutableListOf<String>().apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            add(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        }
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.all { it.value }
        if (granted) {
            coroutineScope.launch(Dispatchers.IO) {
                GalleryFolderHelper.ensureQuickSaveFolders(context.applicationContext)
            }
            // Permissions granted, toggle service if requested
            startClipboardService(context)
            sharedPrefs.edit().putBoolean("service_enabled", true).apply()
            serviceEnabled = true
            if (!isIgnoringBatteryOptimizations(context)) {
                showBatteryDialog = true
            }
        } else {
            Toast.makeText(context, "Permissions are required for QuickSave background detection.", Toast.LENGTH_LONG).show()
        }
    }

    if (showBatteryDialog && !isBatteryUnrestricted) {
        AlertDialog(
            onDismissRequest = {
                sharedPrefs.edit().putBoolean("battery_prompt_shown", true).apply()
                showBatteryDialog = false
            },
            title = {
                Text(
                    text = "Allow Unrestricted Battery",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Android sets battery usage to \"Optimized\" by default, which can kill QuickSave during background downloads. Switch battery permission to \"Unrestricted\" so shares and background saves run reliably."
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

    // Gradient background brushing
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Background, Color(0xFF0F131D))
                )
            )
    ) {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            // 1. Premium Header
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "QuickSave",
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Bold,
                            color = Primary,
                            letterSpacing = (-0.5).sp
                        )
                        Text(
                            text = "Silently save social media media on copy",
                            fontSize = 12.sp,
                            color = OnSurfaceVariant
                        )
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Custom glowing canvas pulse animation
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
                                        if (serviceEnabled) {
                                            drawCircle(
                                                color = Primary.copy(alpha = pulseAlpha),
                                                radius = 12.dp.toPx() * pulseScale,
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                            drawCircle(
                                                color = Primary,
                                                radius = 7.dp.toPx(),
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                        } else {
                                            drawCircle(
                                                color = Color.Red.copy(alpha = pulseAlpha),
                                                radius = 12.dp.toPx() * pulseScale,
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                            drawCircle(
                                                color = Color.Red,
                                                radius = 7.dp.toPx(),
                                                center = Offset(size.width / 2, size.height / 2)
                                            )
                                        }
                                    }
                            )

                            Spacer(modifier = Modifier.width(16.dp))

                            Column {
                                Text(
                                    text = if (serviceEnabled) "Background Monitoring Active" else "Background Monitoring Paused",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = OnSurface
                                )
                                Text(
                                    text = if (serviceEnabled) "Service is ready to grab URLs" else "Enable service to grab URLs on copy",
                                    fontSize = 11.sp,
                                    color = OnSurfaceVariant
                                )
                            }
                        }

                        Switch(
                            checked = serviceEnabled,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    // Check permissions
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
                                if (downloadUrlInput.trim().startsWith("http")) {
                                    ClipboardMonitorService.downloadManual(context, downloadUrlInput.trim())
                                    Toast.makeText(context, "Download task started! Check status bar ✅", Toast.LENGTH_LONG).show()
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
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(Uri.parse(video.localPath), if (isImage) "image/*" else "video/*")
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
                // Platform tag/chip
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
                    
                    // Format Timestamp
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
    val intent = Intent(context, ClipboardMonitorService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
    } else {
        context.startService(intent)
    }
}

private fun stopClipboardService(context: Context) {
    val intent = Intent(context, ClipboardMonitorService::class.java)
    context.stopService(intent)
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestUnrestrictedBattery(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(directIntent)
    } catch (e: ActivityNotFoundException) {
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
