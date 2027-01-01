package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.UploadSource
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import java.io.IOException
import java.io.InputStream

/** OkHttp can propagate an IOException from the request body back to the queue. */
internal class SourceUnavailable(cause: Throwable? = null) : IOException(cause)

internal class PhoneUploadSource(
    private val phone: PhoneFiles,
    private val selection: UploadSelection,
) : UploadSource {
    private val uri = selection.contentUri

    fun length() = readSource { phone.originalLength(uri) }

    override fun open(): InputStream {
        // A replacement may only read the original version the user confirmed.
        if (selection.replacement != null) checkUnchanged()
        return readSource { phone.openOriginal(uri) }
    }

    override fun checkUnchanged() {
        val expected = selection.stamp ?: throw SourceUnavailable()
        if (readSource { phone.version(uri) } != expected) throw SourceUnavailable()
    }

    private inline fun <T> readSource(open: () -> T): T =
        try {
            open()
        } catch (error: IOException) {
            throw SourceUnavailable(error)
        } catch (error: UnsupportedOperationException) {
            throw SourceUnavailable(error)
        } catch (error: IllegalArgumentException) {
            throw SourceUnavailable(error)
        } catch (error: SecurityException) {
            throw SourceUnavailable(error)
        }
}
