package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.feature.collection.MediaSlot

data class TimelineUiState(
    val slots: List<MediaSlot> = emptyList(),
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
    val loadMoreError: UiText? = null,
)
