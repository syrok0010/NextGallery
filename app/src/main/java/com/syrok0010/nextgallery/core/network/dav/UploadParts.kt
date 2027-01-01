package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.RequestBody

/**
 * Sends [length] bytes to [target] in parts of [partSize] under upload [id]. Both modes
 * resume the parts of this journalled job and check the destination at commit.
 * [part] streams one range of the file. [onSent] is called once every part is on the server,
 * before it joins them. Stored parts
 * of another size belong to another layout, so they are dropped and every part is sent again.
 *
 * An upload the server lost meanwhile is dropped and fails as temporary, so the next attempt
 * starts a new one. Object storage keeps the state of an upload apart from its folder: when it is
 * lost, the folder stays and only deleting it lets the upload start over.
 */
internal suspend fun uploadInParts(
    uploads: UploadsDavClient,
    id: String,
    target: DavFilePath,
    length: Long,
    partSize: Long,
    part: (offset: Long, size: Long) -> RequestBody,
    modifiedAtEpochSeconds: Long? = null,
    mode: UploadMode = UploadMode.Create,
    onSent: () -> Unit = {},
): WriteFileResult {
    require(length > 0L && partSize > 0L)
    val count = ((length + partSize - 1) / partSize).toInt()
    fun size(number: Int) = minOf(partSize, length - (number - 1) * partSize)
    val listed = uploads.parts(id)
    fun sameLayout(parts: Map<Int, Long>) =
        parts.all { (number, bytes) -> number in 1..count && bytes == size(number) }
    val stored = if (listed != null && sameLayout(listed)) {
        listed
    } else {
        if (listed != null) uploads.cancel(id)
        uploads.start(id, target, mode)
        emptyMap()
    }
    fun lostUpload(): Nothing = throw IOException("The server lost the upload")

    // A transport failure leaves the parts available for the same job.
    for (number in 1..count) {
        if (stored[number] == size(number)) continue
        val body = part((number - 1) * partSize, size(number))
        if (!uploads.putPart(id, number, target, length, body)) {
            uploads.cancel(id)
            lostUpload()
        }
    }
    try {
        onSent()
    } catch (error: IOException) {
        // The local source is no longer valid for assembly.
        uploads.cancel(id)
        throw error
    }
    currentCoroutineContext().ensureActive()
    val result = uploads.finish(id, target, length, modifiedAtEpochSeconds, mode)
    if (result !is WriteFileResult.Written) uploads.cancel(id)
    return result ?: lostUpload()
}
