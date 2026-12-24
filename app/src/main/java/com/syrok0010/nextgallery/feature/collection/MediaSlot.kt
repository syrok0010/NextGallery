package com.syrok0010.nextgallery.feature.collection

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy

data class MediaSlot(
    val key: MediaSlotKey,
    val dayId: Int,
    val indexInDay: Int,
    val mediaId: MediaId?,
    val takenAtEpochSeconds: Long?,
    val hasLocalCopy: Boolean,
) {
    constructor(key: MediaSlotKey, dayId: Int, indexInDay: Int, mediaItem: MediaItem?) : this(
        key,
        dayId,
        indexInDay,
        mediaItem?.mediaId,
        mediaItem?.takenAtEpochSeconds,
        mediaItem?.hasLocalCopy == true,
    )
}

data class MediaSlotKey(val dayId: Int, val indexInDay: Int)
