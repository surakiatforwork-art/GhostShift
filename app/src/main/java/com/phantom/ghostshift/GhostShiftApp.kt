package com.phantom.ghostshift

import android.app.Application
import com.phantom.ghostshift.data.AppContainer
import com.phantom.ghostshift.data.DefaultAppContainer

class GhostShiftApp : Application(), com.phantom.camera.core.CaptureQueueOwner {
    override val persistentCaptureQueue get() = container.captureController.queue
    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)
        persistentCaptureQueue.kick()
    }
}
