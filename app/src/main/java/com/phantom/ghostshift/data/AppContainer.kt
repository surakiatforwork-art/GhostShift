package com.phantom.ghostshift.data

import android.content.Context

interface AppContainer {
    val captureController: GhostCaptureController
    val photoRepository: PhotoRepository
    val userPreferences: UserPreferences
}

class DefaultAppContainer(private val context: Context) : AppContainer {
    override val photoRepository: PhotoRepository by lazy {
        PhotoRepository(context, AppDatabase.getDatabase(context).photosDao())
    }

    override val captureController: GhostCaptureController by lazy {
        GhostCaptureController(context.applicationContext, AppDatabase.getDatabase(context), photoRepository)
    }

    override val userPreferences: UserPreferences by lazy {
        UserPreferences(context.dataStore)
    }
}
