package com.quicksave.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log

/**
 * Ensures the dedicated QuickSave album directories exist in the device's
 * public Movies and Pictures directories via Scoped Storage (API 29+).
 */
object GalleryFolderHelper {

    private const val TAG = "GalleryFolderHelper"
    const val ALBUM_NAME = "QuickSave"

    fun ensureQuickSaveFolders(context: Context) {
        ensureScopedFolder(
            context = context,
            collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            relativePath = "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME",
            mimeType = "video/mp4",
            fileName = ".quicksave_init.mp4"
        )
        ensureScopedFolder(
            context = context,
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            relativePath = "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME",
            mimeType = "image/jpeg",
            fileName = ".quicksave_init.jpg"
        )
    }

    private fun ensureScopedFolder(
        context: Context,
        collectionUri: Uri,
        relativePath: String,
        mimeType: String,
        fileName: String
    ) {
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
                // Deleting the pending placeholder keeps Gallery clean with no 0-byte item.
                resolver.delete(uri, null, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not pre-create scoped folder $relativePath: ${e.message}")
        }
    }
}
