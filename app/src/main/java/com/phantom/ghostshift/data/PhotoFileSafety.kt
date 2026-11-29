package com.phantom.ghostshift.data

import java.io.File

/** Restrict cleanup to known GhostShift-owned JPEG names directly under filesDir. */
internal object PhotoFileSafety {
    private val ownedName = Regex("(?:p_[0-9]+|pic_[0-9]+)\\.jpg")
    fun isOwnedPhoto(root: File, candidate: File): Boolean = runCatching {
        candidate.isFile && ownedName.matches(candidate.name) &&
            !java.nio.file.Files.isSymbolicLink(candidate.toPath()) &&
            candidate.canonicalFile.name == candidate.name &&
            candidate.canonicalFile.parentFile == root.canonicalFile
    }.getOrDefault(false)
}
