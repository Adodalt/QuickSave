package com.quicksave.app

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.quicksave.app.data.DatabaseHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ClipboardMonitorService : Service() {

    private var clipboardManager: ClipboardManager? = null
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private val activeDownloads = ConcurrentHashMap<Int, Job>()
    private val activeWakeLocks = ConcurrentHashMap<Int, PowerManager.WakeLock>()
    private lateinit var dbHelper: DatabaseHelper

    @Volatile
    private var persistentMonitorRequested = false

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        serviceScope.launch {
            handleClipboardChange()
        }
    }

    override fun onCreate() {
        super.onCreate()
        dbHelper = DatabaseHelper(this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        try {
            clipboardManager?.addPrimaryClipChangedListener(clipListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register clipboard listener: ${e.message}")
        }

        createNotificationChannels()
        serviceScope.launch(Dispatchers.IO) {
            GalleryFolderHelper.ensureQuickSaveFolders(applicationContext)
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID_SERVICE,
                createServiceNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground state: ${e.message}", e)
            stopSelf()
        }
    }

    // Android 15 (API 35+) cumulative 6h/24h dataSync timeout callback.
    // Overriding without calling super.onTimeout is safe on API 29-34.
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached for type=$fgsType (startId=$startId); stopping immediately.")
        cancelAllActiveDownloadsAndReleaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_DOWNLOAD_MANUAL -> {
                val url = intent.getStringExtra(EXTRA_URL)
                if (!url.isNullOrBlank()) {
                    val platform = detectPlatform(url) ?: "Media Link"
                    triggerVideoDownload(url, platform)
                } else {
                    stopServiceIfIdle()
                }
            }
            ACTION_CANCEL_DOWNLOAD -> {
                val nid = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
                if (nid != -1) {
                    activeDownloads.remove(nid)?.cancel()
                    releaseWakeLock(nid)
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.cancel(nid)
                    showFailureNotification(nid, "Download canceled")
                }
                stopServiceIfIdle()
            }
            ACTION_START_MONITOR -> {
                // On Android 15+ (API 35+), avoid keeping a dataSync FGS alive indefinitely
                // because of the 6-hour/24h quota and OS background clipboard restrictions.
                persistentMonitorRequested = Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
                if (!persistentMonitorRequested && activeDownloads.isEmpty()) {
                    stopServiceIfIdle()
                }
            }
            else -> {
                val prefs = getSharedPreferences("quicksave_prefs", Context.MODE_PRIVATE)
                val userEnabled = prefs.getBoolean("service_enabled", false)
                persistentMonitorRequested =
                    userEnabled && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
                if (!persistentMonitorRequested && activeDownloads.isEmpty()) {
                    stopServiceIfIdle()
                }
            }
        }

        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
            clipboardManager?.addPrimaryClipChangedListener(clipListener)
        } catch (_: Exception) {
        }

        return if (persistentMonitorRequested) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
        } catch (_: Exception) {
        }
        cancelAllActiveDownloadsAndReleaseLocks()
        serviceJob.cancel()
    }

    private fun cancelAllActiveDownloadsAndReleaseLocks() {
        activeDownloads.values.forEach { it.cancel() }
        activeDownloads.clear()
        activeWakeLocks.keys.toList().forEach { releaseWakeLock(it) }
    }

    private fun releaseWakeLock(notificationId: Int) {
        activeWakeLocks.remove(notificationId)?.let { wl ->
            try {
                if (wl.isHeld) wl.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun stopServiceIfIdle() {
        serviceScope.launch(Dispatchers.Main) {
            val keepRunning = persistentMonitorRequested &&
                Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
            if (activeDownloads.isEmpty() && !keepRunning) {
                Log.i(TAG, "No active downloads; stopping foreground service promptly.")
                ServiceCompat.stopForeground(this@ClipboardMonitorService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private suspend fun handleClipboardChange() {
        val clipData = clipboardManager?.primaryClip
        if (clipData != null && clipData.itemCount > 0) {
            val text = clipData.getItemAt(0).text?.toString()?.trim() ?: return
            val url = UrlExtractor.extractHttpUrl(text) ?: return
            val platform = detectPlatform(url) ?: return

            if (dbHelper.isVideoDownloaded(url)) {
                Log.i(TAG, "Duplicate URL detected, skipping download: $url")
                return
            }

            delay(1500)
            triggerVideoDownload(url, platform)
        }
    }

    private fun detectPlatform(url: String): String? {
        val lower = url.lowercase()
        return when {
            lower.contains("youtube.com") || lower.contains("youtu.be") -> "YouTube"
            lower.contains("tiktok.com") -> "TikTok"
            lower.contains("instagram.com") || lower.contains("instagr.am") -> "Instagram"
            lower.contains("twitter.com") || lower.contains("x.com") -> "Twitter/X"
            lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") || lower.contains("fb.me") -> "Facebook"
            lower.contains("linkedin.com") || lower.contains("lnkd.in") -> "LinkedIn"
            lower.contains("reddit.com") || lower.contains("redd.it") -> "Reddit"
            lower.contains("snapchat.com") -> "Snapchat"
            lower.startsWith("http://") || lower.startsWith("https://") -> "Media Link"
            else -> null
        }
    }

    private fun triggerVideoDownload(videoUrl: String, platform: String) {
        val notificationId = nextNotificationId(videoUrl)
        val expectsVideo = UrlExtractor.isExplicitVideoUrl(videoUrl)

        val job = serviceScope.launch(Dispatchers.IO) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            val downloadWakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "QuickSave::DownloadTaskWakeLock"
            ).apply {
                setReferenceCounted(false)
            }
            activeWakeLocks[notificationId] = downloadWakeLock

            showProgressNotification(notificationId, "Extracting $platform media...", 0)

            try {
                downloadWakeLock.acquire(5 * 60 * 1000L)

                val python = com.chaquo.python.Python.getInstance()
                val downloaderModule = python.getModule("downloader")

                showProgressNotification(notificationId, "Downloading from $platform...", 45)

                val filesDirPath = getExternalFilesDir(null)?.absolutePath ?: filesDir.absolutePath
                val resultObj = downloaderModule.callAttr(
                    "download_video",
                    videoUrl,
                    cacheDir.absolutePath,
                    filesDirPath
                )
                val jsonString = resultObj?.toString() ?: "{}"
                val json = JSONObject(jsonString)

                val downloads = json.optJSONArray("downloads")
                if (downloads == null || downloads.length() == 0) {
                    if (isActive) throw Exception("No playable media returned by extractor")
                    return@launch
                }

                var savedCount = 0
                var lastSavedUri: Uri? = null
                var lastMimeType = "video/*"

                for (i in 0 until downloads.length()) {
                    if (!isActive) break

                    val item = downloads.getJSONObject(i)
                    var rawTitle = item.optString("title", "QuickSave_Media")
                    if (downloads.length() > 1) rawTitle += "_${i + 1}"
                    val sanitizedTitle = rawTitle
                        .replace(Regex("[^a-zA-Z0-9_\\-\\s]"), "_")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .ifEmpty { "QuickSave_${System.currentTimeMillis()}" }

                    val mediaType = item.optString("media_type", "")
                    val videoPath = item.optString("video_path", "")
                    val audioPath = item.optString("audio_path", "")
                    val singleFilePath = item.optString("filepath", "")

                    val tempFilesToClean = mutableListOf<File>()
                    try {
                        val readyFile: File = if (videoPath.isNotEmpty() && audioPath.isNotEmpty()) {
                            val vFile = File(videoPath)
                            val aFile = File(audioPath)
                            tempFilesToClean.add(vFile)
                            tempFilesToClean.add(aFile)

                            if (!vFile.exists() || !aFile.exists()) {
                                throw Exception("Missing separated video or audio stream for muxing")
                            }

                            showProgressNotification(notificationId, "Merging video & audio...", 80)
                            val muxedFile = File(
                                cacheDir,
                                "muxed_${notificationId}_${i}_${System.currentTimeMillis()}.mp4"
                            )
                            tempFilesToClean.add(muxedFile)
                            MediaMuxerHelper.mux(vFile, aFile, muxedFile)

                            if (!muxedFile.exists() || muxedFile.length() < MIN_VIDEO_BYTES) {
                                throw Exception("Muxed MP4 output was empty or invalid")
                            }
                            muxedFile
                        } else if (singleFilePath.isNotEmpty()) {
                            val file = File(singleFilePath)
                            tempFilesToClean.add(file)
                            if (!file.exists() || file.length() <= 0L) {
                                Log.e(TAG, "Downloaded file not found or empty at $singleFilePath")
                                continue
                            }
                            file
                        } else {
                            Log.e(TAG, "Download entry missing filepath and video_path/audio_path")
                            continue
                        }

                        if (!isActive) continue

                        val ext = readyFile.extension.lowercase()
                        val isImage = mediaType == "image" || ext in IMAGE_EXTENSIONS

                        // Defense-in-depth: never save a thumbnail/image for an explicit video URL
                        if (expectsVideo && isImage) {
                            throw Exception("Video extraction failed: received an image/thumbnail instead of video")
                        }

                        val savedUri = if (isImage) {
                            saveImageToGallery(readyFile, sanitizedTitle)
                        } else {
                            saveVideoToGallery(readyFile, sanitizedTitle)
                        }

                        if (savedUri != null) {
                            dbHelper.insertVideo(videoUrl, sanitizedTitle, platform, savedUri.toString())
                            lastSavedUri = savedUri
                            lastMimeType = if (isImage) "image/*" else "video/*"
                            savedCount++
                        }
                    } finally {
                        tempFilesToClean.forEach { file ->
                            try {
                                if (file.exists()) file.delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }

                if (isActive && savedCount > 0 && lastSavedUri != null) {
                    val savedMessage = if (lastMimeType == "image/*") {
                        "Saved $savedCount photo(s) to QuickSave — tap to view"
                    } else {
                        "Saved $savedCount video(s) to QuickSave — tap to watch"
                    }
                    // Notification is fired ONLY after IS_PENDING has been flipped to 0 in saveVideoToGallery
                    showSuccessNotification(
                        notificationId = notificationId,
                        message = savedMessage,
                        mediaUri = lastSavedUri,
                        mimeType = lastMimeType
                    )
                    val refreshIntent = Intent("com.quicksave.app.REFRESH_HISTORY").apply {
                        setPackage(packageName)
                    }
                    sendBroadcast(refreshIntent)
                } else if (isActive) {
                    throw Exception("Failed to write media to Gallery")
                }
            } catch (_: CancellationException) {
                // Canceled explicitly by user or service timeout
            } catch (e: Exception) {
                if (isActive) {
                    Log.e(TAG, "Error downloading video: ${e.message}", e)
                    val cleanMsg = (e.message ?: "Unknown error")
                        .lineSequence()
                        .firstOrNull { it.isNotBlank() }
                        ?.take(90)
                        ?: "Video extraction failed"
                    showFailureNotification(notificationId, cleanMsg)
                }
            } finally {
                releaseWakeLock(notificationId)
                activeDownloads.remove(notificationId)
                stopServiceIfIdle()
            }
        }
        activeDownloads[notificationId] = job
    }

    /**
     * Writes video via Scoped Storage MediaStore (API 29+) into Movies/QuickSave without requiring
     * READ_MEDIA_VIDEO or WRITE_EXTERNAL_STORAGE. Flips IS_PENDING from 1 to 0 before returning the Uri.
     */
    private fun saveVideoToGallery(sourceFile: File, title: String): Uri? {
        val resolver = contentResolver
        val extension = sourceFile.extension.ifEmpty { "mp4" }.lowercase()
        val mimeType = when (extension) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }

        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$title.$extension")
            put(MediaStore.Video.Media.MIME_TYPE, mimeType)
            put(MediaStore.Video.Media.TITLE, title)
            put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return null

        return try {
            resolver.openOutputStream(itemUri).use { outputStream ->
                if (outputStream == null) {
                    resolver.delete(itemUri, null, null)
                    return null
                }
                sourceFile.inputStream().use { input ->
                    input.copyTo(outputStream)
                }
            }
            contentValues.clear()
            contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, contentValues, null, null)
            itemUri
        } catch (e: Exception) {
            Log.e(TAG, "Error writing video to MediaStore", e)
            try {
                resolver.delete(itemUri, null, null)
            } catch (_: Exception) {
            }
            null
        }
    }

    private fun saveImageToGallery(sourceFile: File, title: String): Uri? {
        val resolver = contentResolver
        val extension = sourceFile.extension.ifEmpty { "jpg" }.lowercase()
        val mimeType = when (extension) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }

        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$title.$extension")
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.TITLE, title)
            put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return null

        return try {
            resolver.openOutputStream(itemUri).use { outputStream ->
                if (outputStream == null) {
                    resolver.delete(itemUri, null, null)
                    return null
                }
                sourceFile.inputStream().use { input ->
                    input.copyTo(outputStream)
                }
            }
            contentValues.clear()
            contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(itemUri, contentValues, null, null)
            itemUri
        } catch (e: Exception) {
            Log.e(TAG, "Error writing image to MediaStore", e)
            try {
                resolver.delete(itemUri, null, null)
            } catch (_: Exception) {
            }
            null
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            "QuickSave Background Tasks",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active while downloading media"
            setShowBadge(false)
        }
        manager.createNotificationChannel(serviceChannel)

        val downloadChannel = NotificationChannel(
            CHANNEL_DOWNLOADS,
            "Download Notifications",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Shows download progress and completion alerts"
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(downloadChannel)
    }

    private fun createServiceNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setContentTitle("QuickSave")
            .setContentText("Saving media to your QuickSave folder")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun showProgressNotification(notificationId: Int, message: String, progress: Int) {
        val cancelIntent = Intent(this, ClipboardMonitorService::class.java).apply {
            action = ACTION_CANCEL_DOWNLOAD
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            notificationId,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setContentTitle("Downloading Media")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, notification)
    }

    private fun buildGalleryViewIntent(mediaUri: Uri, mimeType: String): Intent {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(mediaUri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri("QuickSave Media", mediaUri)
        }

        val matchingHandlers = packageManager.queryIntentActivities(
            viewIntent,
            PackageManager.MATCH_DEFAULT_ONLY
        )
        if (matchingHandlers.isEmpty()) {
            // Safe fallback if no media viewer exists on device
            return Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        if (matchingHandlers.size > 1) {
            val defaultHandler = packageManager.resolveActivity(
                viewIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            val defaultPkg = defaultHandler?.activityInfo?.packageName
            // If no user-selected default player is set (resolved to system resolver), present a clean chooser
            if (defaultPkg == null || defaultPkg == "android") {
                val chooserTitle = if (mimeType.startsWith("image/")) "Open image with" else "Open video with"
                return Intent.createChooser(viewIntent, chooserTitle).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }

        return viewIntent
    }

    private fun showSuccessNotification(
        notificationId: Int,
        message: String,
        mediaUri: Uri,
        mimeType: String = "video/*"
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(notificationId)

        val targetIntent = buildGalleryViewIntent(mediaUri, mimeType)
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            notificationId,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setContentTitle("Download Complete")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(false)
            .setProgress(0, 0, false)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        manager.notify(notificationId, notification)
    }

    private fun showFailureNotification(notificationId: Int, message: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(notificationId)

        val openAppIntent = PendingIntent.getActivity(
            this,
            notificationId,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setContentTitle("Download Failed")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setOngoing(false)
            .setProgress(0, 0, false)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()

        manager.notify(notificationId, notification)
    }

    companion object {
        private const val TAG = "QuickSaveService"
        private const val NOTIFICATION_ID_SERVICE = 88
        private const val CHANNEL_SERVICE = "quicksave_service_channel"
        private const val CHANNEL_DOWNLOADS = "quicksave_download_channel_v2"
        private const val ALBUM_NAME = "QuickSave"
        private const val MIN_VIDEO_BYTES = 10_240L
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        private val notificationCounter = AtomicInteger(((System.currentTimeMillis() / 1000L) and 0xFFFF).toInt() + 1000)

        private fun nextNotificationId(url: String): Int {
            val seq = notificationCounter.incrementAndGet()
            val mixed = (seq * 31) xor (url.hashCode() and 0x7FFF)
            return ((mixed and 0x7FFFFFFF) % 1_000_000) + 1000
        }

        const val ACTION_DOWNLOAD_MANUAL = "com.quicksave.app.DOWNLOAD_MANUAL"
        const val ACTION_CANCEL_DOWNLOAD = "com.quicksave.app.CANCEL_DOWNLOAD"
        const val ACTION_START_MONITOR = "com.quicksave.app.START_MONITOR"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_NOTIFICATION_ID = "notificationId"

        fun downloadManual(context: Context, url: String) {
            val intent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ACTION_DOWNLOAD_MANUAL
                putExtra(EXTRA_URL, url)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    Log.e(TAG, "Foreground service start not allowed from current state: ${e.message}")
                } else {
                    Log.e(TAG, "Failed to start service for manual download: ${e.message}", e)
                }
            }
        }
    }
}
