package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.VerifiedContent
import com.syrok0010.nextgallery.core.network.dav.WriteFileResult
import com.syrok0010.nextgallery.core.network.dav.compareVerified
import java.io.InputStream

/**
 * Puts [selection] at [path] or, while that name holds a different file, at the first free
 * neighbour `name (2).ext`, the way the Nextcloud server names copies. A file already at a name
 * counts as this upload only when its bytes equal the phone file: then its id links both copies
 * (ADR 0002). Returns null when every name up to [MAX_NAMES] holds a different file.
 *
 * Each name is checked before [create] sends the [length] bytes without overwriting: a web server
 * takes the whole body before Nextcloud answers `412`, so probing with `PUT` would send the file
 * once per taken name.
 */
internal suspend fun placeUpload(
    dav: FilesDavClient,
    path: DavFilePath,
    selection: UploadSelection,
    length: Long,
    create: suspend (DavFilePath) -> WriteFileResult,
    openLocal: () -> InputStream,
): UploadedFile? {
    var index = 1
    var changes = 0
    while (index <= MAX_NAMES) {
        val candidate = if (index == 1) {
            path
        } else {
            path.copy(
                segments = path.segments.dropLast(1) + neighbourName(path.name, index),
            )
        }
        val existing = dav.properties(candidate)
        val outcome = if (existing == null) {
            when (val created = create(candidate)) {
                is WriteFileResult.Written ->
                    return UploadedFile(selection, candidate, created = true, created.fileId)

                // Taken between the check and the upload.
                WriteFileResult.Conflict -> Existing.Changed
            }
        } else {
            compare(dav, DavFile(candidate, existing), length, openLocal)
        }
        when (outcome) {
            is Existing.Same ->
                return UploadedFile(selection, candidate, created = false, outcome.fileId)

            Existing.Different -> index++

            // The name keeps changing under us: give it up rather than loop.
            Existing.Changed -> if (++changes > MAX_CHANGES) index++
        }
    }
    return null
}

/** `IMG_1.jpg` → `IMG_1 (2).jpg`; a leading dot is part of the name, not an extension. */
internal fun neighbourName(name: String, index: Int): String {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: return "$name ($index)"
    return "${name.substring(0, dot)} ($index)${name.substring(dot)}"
}

private sealed interface Existing {
    data class Same(val fileId: Long) : Existing

    data object Different : Existing

    data object Changed : Existing
}

private suspend fun compare(
    dav: FilesDavClient,
    file: DavFile,
    length: Long,
    openLocal: () -> InputStream,
): Existing {
    val remote = file.properties
    if (length >= 0L && remote.size != null && remote.size != length) {
        return Existing.Different
    }
    // Without both we cannot tie the result to the object we would link.
    val id = remote.fileId ?: throw UploadException(UploadProblem.Unexpected)
    if (remote.etag == null) throw UploadException(UploadProblem.Unexpected)
    return when (dav.compareVerified(file, length, openLocal)) {
        VerifiedContent.Same -> Existing.Same(id)
        VerifiedContent.Different -> Existing.Different
        VerifiedContent.Changed -> Existing.Changed
        VerifiedContent.LocalReadFailed -> throw UploadException(UploadProblem.Source)
    }
}

/** The original name plus `(2)`…`(100)`. */
private const val MAX_NAMES = 100
private const val MAX_CHANGES = 3
