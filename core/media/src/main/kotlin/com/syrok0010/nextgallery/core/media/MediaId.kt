package com.syrok0010.nextgallery.core.media

import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class MediaId(val value: String) {
    init {
        require(value.isNotBlank()) { "MediaId must not be blank" }
    }

    companion object {
        fun generate(): MediaId = MediaId(UUID.randomUUID().toString())
    }
}
