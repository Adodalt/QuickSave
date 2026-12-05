package com.quicksave.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        val createTable = """
            CREATE TABLE $TABLE_VIDEOS (
                $COLUMN_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COLUMN_URL TEXT UNIQUE,
                $COLUMN_TITLE TEXT,
                $COLUMN_PLATFORM TEXT,
                $COLUMN_TIMESTAMP INTEGER,
                $COLUMN_LOCAL_PATH TEXT
            )
        """.trimIndent()
        db.execSQL(createTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_VIDEOS")
        onCreate(db)
    }

    fun insertVideo(url: String, title: String, platform: String, localPath: String): Long {
        val db = this.writableDatabase
        val values = ContentValues().apply {
            put(COLUMN_URL, url)
            put(COLUMN_TITLE, title)
            put(COLUMN_PLATFORM, platform)
            put(COLUMN_TIMESTAMP, System.currentTimeMillis())
            put(COLUMN_LOCAL_PATH, localPath)
        }
        return try {
            db.insertWithOnConflict(TABLE_VIDEOS, null, values, SQLiteDatabase.CONFLICT_IGNORE)
        } catch (e: Exception) {
            -1L
        }
    }

    fun isVideoDownloaded(url: String): Boolean {
        val db = this.readableDatabase
        val cursor = db.query(
            TABLE_VIDEOS,
            arrayOf(COLUMN_ID),
            "$COLUMN_URL = ?",
            arrayOf(url),
            null, null, null
        )
        val exists = cursor.count > 0
        cursor.close()
        return exists
    }

    fun getAllVideos(): List<SavedVideo> {
        val videos = mutableListOf<SavedVideo>()
        val db = this.readableDatabase
        val selectQuery = "SELECT * FROM $TABLE_VIDEOS ORDER BY $COLUMN_TIMESTAMP DESC"
        val cursor = db.rawQuery(selectQuery, null)

        if (cursor.moveToFirst()) {
            val idIndex = cursor.getColumnIndexOrThrow(COLUMN_ID)
            val urlIndex = cursor.getColumnIndexOrThrow(COLUMN_URL)
            val titleIndex = cursor.getColumnIndexOrThrow(COLUMN_TITLE)
            val platformIndex = cursor.getColumnIndexOrThrow(COLUMN_PLATFORM)
            val timestampIndex = cursor.getColumnIndexOrThrow(COLUMN_TIMESTAMP)
            val pathIndex = cursor.getColumnIndexOrThrow(COLUMN_LOCAL_PATH)

            do {
                val video = SavedVideo(
                    id = cursor.getLong(idIndex),
                    url = cursor.getString(urlIndex),
                    title = cursor.getString(titleIndex),
                    platform = cursor.getString(platformIndex),
                    timestamp = cursor.getLong(timestampIndex),
                    localPath = cursor.getString(pathIndex)
                )
                videos.add(video)
            } while (cursor.moveToNext())
        }
        cursor.close()
        return videos
    }

    fun deleteVideo(id: Long) {
        val db = this.writableDatabase
        db.delete(TABLE_VIDEOS, "$COLUMN_ID = ?", arrayOf(id.toString()))
    }

    companion object {
        private const val DATABASE_VERSION = 1
        private const val DATABASE_NAME = "QuickSave.db"
        const val TABLE_VIDEOS = "downloaded_videos"
        const val COLUMN_ID = "id"
        const val COLUMN_URL = "url"
        const val COLUMN_TITLE = "title"
        const val COLUMN_PLATFORM = "platform"
        const val COLUMN_TIMESTAMP = "timestamp"
        const val COLUMN_LOCAL_PATH = "local_path"
    }
}
