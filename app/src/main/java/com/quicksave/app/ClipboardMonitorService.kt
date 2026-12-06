package com.quicksave.app

import android.app.*
import android.content.ClipboardManager
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.*
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.quicksave.app.data.DatabaseHelper
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ClipboardMonitorService : Service() {

    private var clipboardManager: ClipboardManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private val activeDownloads = ConcurrentHashMap<Int, Job>()
    private lateinit var dbHelper: DatabaseHelper

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        serviceScope.launch {
            handleClipboardChange()
        }
    }

    override fun onCreate() {
        super.onCreate()
        dbHelper = DatabaseHelper(this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        
        // Register clipboard listener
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
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID_SERVICE, createServiceNotification(), fgsType)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground state: ${e.message}", e)
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached for type=$fgsType; stopping gracefully.")
        stopSelf(startId)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Handle manual download trigger from the UI
        intent?.let {
            if (it.action == ACTION_DOWNLOAD_MANUAL) {
                val url = it.getStringExtra(EXTRA_URL)
                if (url != null) {
                    val platform = detectPlatform(url) ?: "Media Link"
                    triggerVideoDownload(url, platform)
                }
            } else if (it.action == ACTION_CANCEL_DOWNLOAD) {
                val nid = it.getIntExtra("notificationId", -1)
                if (nid != -1) {
                    activeDownloads[nid]?.cancel()
                    activeDownloads.remove(nid)
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.cancel(nid)
                    showFailureNotification(nid, "Download Canceled 🛑")
                }
            }
        }

        // Re-register clipboard listener to be absolutely safe
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
            clipboardManager?.addPrimaryClipChangedListener(clipListener)
        } catch (e: Exception) {
            // Safe ignore
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
        } catch (e: Exception) {
            // Ignore
        }
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        serviceJob.cancel()
    }

    private suspend fun handleClipboardChange() {
        val clipData = clipboardManager?.primaryClip
        if (clipData != null && clipData.itemCount > 0) {
            val text = clipData.getItemAt(0).text?.toString()?.trim() ?: return
            
            // Check if it is a valid video URL
            val platform = detectPlatform(text)
            if (platform != null) {
                // Check duplicate detection
                if (dbHelper.isVideoDownloaded(text)) {
                    Log.i(TAG, "Duplicate URL detected, skipping download: $text")
                    return
                }

                // Satisfy 1-2 second delay requested to avoid bot detection and let clipboard finalize
                delay(1500)
                
                // Trigger download
                triggerVideoDownload(text, platform)
            }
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
        val notificationId = (System.currentTimeMillis() % 100000).toInt() + 1000
        
        // Run on background thread
        val job = serviceScope.launch(Dispatchers.IO) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            val downloadWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuickSave::DownloadTaskWakeLock").apply {
                setReferenceCounted(false)
            }
            
            showProgressNotification(notificationId, "Downloading video...", 0)

            try {
                downloadWakeLock.acquire(5 * 60 * 1000L) // 5 min timeout per download task

                // Run yt-dlp via Chaquopy
                val python = com.chaquo.python.Python.getInstance()
                val downloaderModule = python.getModule("downloader")
                
                // Notify user that engine is processing
                showProgressNotification(notificationId, "video is downloading...", 50)
                
                // Call download_video with cacheDir and filesDir
                val filesDirPath = getExternalFilesDir(null)?.absolutePath ?: filesDir.absolutePath
                val resultObj = downloaderModule.callAttr("download_video", videoUrl, cacheDir.absolutePath, filesDirPath)
                val jsonString = resultObj?.toString() ?: "{}"
                val json = JSONObject(jsonString)
                
                val downloads = json.optJSONArray("downloads")
                if (downloads != null && downloads.length() > 0) {
                    var savedCount = 0
                    for (i in 0 until downloads.length()) {
                        if (!isActive) break // Check for cancellation
                        
                        val item = downloads.getJSONObject(i)
                        val filepath = item.optString("filepath", "")
                        var rawTitle = item.optString("title", "QuickSave_Media")
                        if (downloads.length() > 1) rawTitle += "_${i+1}"
                        val videoTitle = rawTitle.replace(Regex("[^a-zA-Z0-9_\\-\\s]"), "_").trim()

                        val actualFile = File(filepath)
                        if (!actualFile.exists()) {
                            Log.e(TAG, "File not found at $filepath")
                            continue
                        }

                        if (!isActive) { // Cancelled before save
                            actualFile.delete()
                            continue
                        }

                        // Check extension to decide image vs video
                        val ext = actualFile.extension.lowercase()
                        val isImage = ext == "jpg" || ext == "jpeg" || ext == "png" || ext == "webp" || ext == "gif"

                        // Save to MediaStore Gallery
                        val savedUri = if (isImage) {
                            saveImageToGallery(actualFile, videoTitle)
                        } else {
                            saveToGallery(actualFile, videoTitle)
                        }
                        
                        actualFile.delete()

                        if (savedUri != null) {
                            dbHelper.insertVideo(videoUrl, videoTitle, platform, savedUri.toString())
                            savedCount++
                        }
                    }
                    
                    if (isActive && savedCount > 0) {
                        showSuccessNotification(notificationId, "Saved $savedCount item(s) to QuickSave ✅")
                        val intent = Intent("com.quicksave.app.REFRESH_HISTORY")
                        sendBroadcast(intent)
                    } else if (isActive) {
                        throw Exception("Failed to write any files to MediaStore")
                    }
                } else {
                    if (isActive) throw Exception("No files were returned by downloader")
                }

            } catch (e: CancellationException) {
                // Job was cancelled, do nothing
            } catch (e: Exception) {
                if (isActive) {
                    Log.e(TAG, "Error downloading video: ${e.message}", e)
                    val errorMsg = e.message?.take(60) ?: "Unknown Error"
                    showFailureNotification(notificationId, "Failed: $errorMsg ❌")
                }
            } finally {
                if (downloadWakeLock.isHeld) {
                    downloadWakeLock.release()
                }
                activeDownloads.remove(notificationId)
            }
        }
        activeDownloads[notificationId] = job
    }

    private fun saveToGallery(sourceFile: File, title: String): Uri? {
        val resolver = contentResolver
        val extension = sourceFile.extension.ifEmpty { "mp4" }.lowercase()
        val mimeType = when (extension) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }

        // Android 10+ (API 29+): use RELATIVE_PATH for scoped storage album
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$title.$extension")
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.TITLE, title)
                put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/$ALBUM_NAME")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = resolver.insert(collectionUri, contentValues) ?: return null
            return try {
                resolver.openOutputStream(itemUri).use { outputStream ->
                    if (outputStream == null) return null
                    sourceFile.inputStream().use { it.copyTo(outputStream) }
                }
                contentValues.clear()
                contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(itemUri, contentValues, null, null)
                itemUri
            } catch (e: Exception) {
                Log.e(TAG, "Error writing video to MediaStore (Q+)", e)
                resolver.delete(itemUri, null, null)
                null
            }
        }

        // Android 8/9 (API 26–28): write to a named subfolder and set DATA column
        @Suppress("DEPRECATION")
        val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        val albumDir = File(moviesDir, ALBUM_NAME).also { it.mkdirs() }
        val destFile = File(albumDir, "$title.$extension")
        return try {
            sourceFile.copyTo(destFile, overwrite = true)
            @Suppress("DEPRECATION")
            val contentValues = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$title.$extension")
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.TITLE, title)
                put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
                put(MediaStore.Video.Media.DATA, destFile.absolutePath)
            }
            val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)
            if (itemUri == null) {
                destFile.delete()
                null
            } else {
                itemUri
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error writing video to MediaStore (pre-Q)", e)
            destFile.delete()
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

        // Android 10+ (API 29+): use RELATIVE_PATH for scoped storage album
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$title.$extension")
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.TITLE, title)
                put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ALBUM_NAME")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collectionUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = resolver.insert(collectionUri, contentValues) ?: return null
            return try {
                resolver.openOutputStream(itemUri).use { outputStream ->
                    if (outputStream == null) return null
                    sourceFile.inputStream().use { it.copyTo(outputStream) }
                }
                contentValues.clear()
                contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(itemUri, contentValues, null, null)
                itemUri
            } catch (e: Exception) {
                Log.e(TAG, "Error writing image to MediaStore (Q+)", e)
                resolver.delete(itemUri, null, null)
                null
            }
        }

        // Android 8/9 (API 26–28): write to a named subfolder and set DATA column
        @Suppress("DEPRECATION")
        val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val albumDir = File(picturesDir, ALBUM_NAME).also { it.mkdirs() }
        val destFile = File(albumDir, "$title.$extension")
        return try {
            sourceFile.copyTo(destFile, overwrite = true)
            @Suppress("DEPRECATION")
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$title.$extension")
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.TITLE, title)
                put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
                put(MediaStore.Images.Media.DATA, destFile.absolutePath)
            }
            val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            if (itemUri == null) {
                destFile.delete()
                null
            } else {
                itemUri
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error writing image to MediaStore (pre-Q)", e)
            destFile.delete()
            null
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            
            // Channel for foreground service
            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE,
                "Clipboard Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the clipboard background listener active"
                setShowBadge(false)
            }
            manager.createNotificationChannel(serviceChannel)

            // Channel for download tasks - HIGH importance so it pops up on screen
            val downloadChannel = NotificationChannel(
                CHANNEL_DOWNLOADS,
                "Download Notifications",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shows download progress and status"
                enableVibration(false)  // No vibration, just visual heads-up popup
                setShowBadge(false)
            }
            manager.createNotificationChannel(downloadChannel)
        }
    }

    private fun createServiceNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setContentTitle("QuickSave")
            .setContentText("QuickSave is ready")
            .setSmallIcon(android.R.drawable.stat_sys_download) // Use standard system icon for absolute compatibility
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun showProgressNotification(notificationId: Int, message: String, progress: Int) {
        val cancelIntent = Intent(this, ClipboardMonitorService::class.java).apply {
            action = ACTION_CANCEL_DOWNLOAD
            putExtra("notificationId", notificationId)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this, notificationId, cancelIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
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

    private fun showSuccessNotification(notificationId: Int, message: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Cancel the progress notification first to ensure ongoing/progress state is cleared
        manager.cancel(notificationId)

        val notification = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setContentTitle("Download Complete")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(false)
            .setProgress(0, 0, false) // Clear the progress bar
            .setAutoCancel(true)
            .build()

        manager.notify(notificationId, notification)
    }

    private fun showFailureNotification(notificationId: Int, message: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Cancel the progress notification first to ensure ongoing/progress state is cleared
        manager.cancel(notificationId)

        val notification = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setContentTitle("Download Failed")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setOngoing(false)
            .setProgress(0, 0, false) // Clear the progress bar
            .setAutoCancel(true)
            .build()

        manager.notify(notificationId, notification)
    }

    companion object {
        private const val TAG = "QuickSaveService"
        private const val NOTIFICATION_ID_SERVICE = 88
        private const val CHANNEL_SERVICE = "quicksave_service_channel"
        private const val CHANNEL_DOWNLOADS = "quicksave_download_channel_v2" // v2: IMPORTANCE_HIGH for heads-up popups

        /** Name of the dedicated gallery album/folder for all QuickSave downloads. */
        private const val ALBUM_NAME = "QuickSave"

        const val ACTION_DOWNLOAD_MANUAL = "com.quicksave.app.DOWNLOAD_MANUAL"
        const val ACTION_CANCEL_DOWNLOAD = "com.quicksave.app.CANCEL_DOWNLOAD"
        const val EXTRA_URL = "extra_url"

        // Manual external download hook safely starting the foreground service with Intent extras
        fun downloadManual(context: Context, url: String) {
            val intent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ACTION_DOWNLOAD_MANUAL
                putExtra(EXTRA_URL, url)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start service for manual download: ${e.message}")
            }
        }
    }
}
