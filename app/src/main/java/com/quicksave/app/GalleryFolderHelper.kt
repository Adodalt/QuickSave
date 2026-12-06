package com.quicksave.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Ensures the dedicated QuickSave album directories exist in the device's
 * public Movies and Pictures directories right after install/first launch.
 */
object GalleryFolderHelper {

    private const val TAG = "GalleryFolderHelper"
    const val ALBUM_NAME = "QuickSave"

    fun ensureQuickSaveFolders(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ensureScopedFolder(
                context = context,
                collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME",
                mimeType = "video/mp4",
                fileName = ".quicksave_init.mp4"
            )
            ensureScopedFolder(
                context = context,
                collectionUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME",
                mimeType = "image/jpeg",
                fileName = ".quicksave_init.jpg"
            )
            // Also try direct directory creation where permitted (e.g. Android 10 legacy storage)
            createLegacyDir(Environment.DIRECTORY_MOVIES)
            createLegacyDir(Environment.DIRECTORY_PICTURES)
        } else {
            val hasWrite = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasWrite) return

            val moviesDir = createLegacyDir(Environment.DIRECTORY_MOVIES)
            val picturesDir = createLegacyDir(Environment.DIRECTORY_PICTURES)
            val paths = listOfNotNull(moviesDir?.absolutePath, picturesDir?.absolutePath)
            if (paths.isNotEmpty()) {
                MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
            }
        }
    }

    private fun ensureScopedFolder(
        context: Context,
        collectionUri: android.net.Uri,
        relativePath: String,
        mimeType: String,
        fileName: String
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val resolver = context.contentResolver
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collectionUri, values)
            if (uri != null) {
                // Deleting the pending placeholder keeps the Gallery clean with no 0-byte item.
                resolver.delete(uri, null, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not pre-create scoped folder $relativePath: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun createLegacyDir(publicType: String): File? {
        return try {
            val base = Environment.getExternalStoragePublicDirectory(publicType)
            val dir = File(base, ALBUM_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            dir
        } catch (e: Exception) {
            Log.w(TAG, "Could not create legacy folder in $publicType: ${e.message}")
            null
        }
    }
}
