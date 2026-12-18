package com.syrok0010.nextgallery.core.media

import java.security.MessageDigest

data class MediaAliases(val auid: String, val buid: String)

object MemoriesMediaIdentity {
    private val md5Digest = ThreadLocal.withInitial { MessageDigest.getInstance("MD5") }
    private val hexChars = "0123456789abcdef".toCharArray()

    fun calculate(
        baseName: String,
        sizeBytes: Long,
        dateTakenMillis: Long,
        imageUniqueId: String?,
    ): MediaAliases {
        val identityEpochSeconds = dateTakenMillis / 1_000
        val buidSuffix = imageUniqueId
            ?.let { "iuid=$it" }
            ?: "size=$sizeBytes"
        return MediaAliases(
            auid = auid(identityEpochSeconds, sizeBytes),
            buid = md5("$baseName$buidSuffix"),
        )
    }

    /** Memories does not return AUID, so server files get it from `epoch` and `size` too. */
    fun auid(epochSeconds: Long, sizeBytes: Long): String = md5("$epochSeconds$sizeBytes")

    private fun md5(value: String): String {
        val digest = md5Digest.get()
        digest.reset()
        val bytes = digest.digest(value.toByteArray())
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            chars[i * 2] = hexChars[b ushr 4]
            chars[i * 2 + 1] = hexChars[b and 0x0F]
        }
        return String(chars)
    }
}
