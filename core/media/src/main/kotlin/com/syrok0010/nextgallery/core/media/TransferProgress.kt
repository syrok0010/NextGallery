package com.syrok0010.nextgallery.core.media

/** Byte progress of the file currently being transferred. */
data class TransferProgress(val id: String, val sentBytes: Long, val totalBytes: Long?) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it >= 0L }?.let { total ->
            if (total == 0L) 0f else (sentBytes.toFloat() / total).coerceIn(0f, 1f)
        }

    val percent: Int? get() = fraction?.let { (it * 100f).toInt() }
    val saving: Boolean get() = totalBytes != null && totalBytes > 0L && sentBytes >= totalBytes
}
