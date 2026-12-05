package com.quicksave.app.data

data class SavedVideo(
    val id: Long,
    val url: String,
    val title: String,
    val platform: String,
    val timestamp: Long,
    val localPath: String
)
