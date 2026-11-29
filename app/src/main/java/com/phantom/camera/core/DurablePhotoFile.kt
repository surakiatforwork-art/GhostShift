package com.phantom.camera.core

import java.io.File
import java.io.RandomAccessFile

/** Persist image bytes before publishing a database reference. Not a backup. */
internal object DurablePhotoFile {
    fun sync(file: File) {
        require(file.isFile && file.length() > 0L) { "Image file is missing or empty" }
        RandomAccessFile(file, "rw").use { handle -> handle.fd.sync() }
    }
}
