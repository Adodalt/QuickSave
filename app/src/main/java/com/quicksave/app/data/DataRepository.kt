package com.quicksave.app.data

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

interface DataRepository {
    val data: Flow<List<SavedVideo>>
    fun refresh()
    fun deleteVideo(id: Long)
}

class DefaultDataRepository(context: Context) : DataRepository {
    private val dbHelper = DatabaseHelper(context)
    private val _data = MutableStateFlow<List<SavedVideo>>(emptyList())
    override val data: Flow<List<SavedVideo>> = _data.asStateFlow()

    init {
        refresh()
    }

    override fun refresh() {
        _data.value = dbHelper.getAllVideos()
    }

    override fun deleteVideo(id: Long) {
        dbHelper.deleteVideo(id)
        refresh()
    }
}
