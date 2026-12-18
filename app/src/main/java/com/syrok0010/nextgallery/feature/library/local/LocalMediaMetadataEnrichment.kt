package com.syrok0010.nextgallery.feature.library.local

import com.syrok0010.nextgallery.core.database.LocalMediaMetadataDao
import com.syrok0010.nextgallery.core.database.LocalMediaMetadataEntity
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/** One scan owns the cache view; failed file reads are retried on the next scan. */
internal class LocalMediaMetadataEnrichment(
    private val cache: LocalMediaMetadataDao?,
    private val versions: Map<String, String>,
    private val readExif: suspend (LocalMediaMetadata) -> LocalMediaMetadata?,
) {
    private var cached = emptyMap<String, LocalMediaMetadataEntity>()
    private val seen = mutableSetOf<String>()
    var unavailableUris: Set<String> = emptySet()
        private set
    private val timeZone = TimeZone.getDefault().id

    suspend fun load() {
        cached = cache?.load().orEmpty().associateBy { it.contentUri }
        unavailableUris = cached.values.filter { entry ->
            val volume = Json.decodeFromString<LocalMediaMetadata>(entry.metadataJson).volumeName
            volume != null && volume !in versions
        }.mapTo(mutableSetOf()) { it.contentUri }
        seen.addAll(unavailableUris)
    }

    suspend fun enrich(
        batch: List<LocalMediaMetadata>,
        fallback: (LocalMediaMetadata) -> LocalMediaMetadata,
    ): List<LocalMediaMetadata> {
        if (batch.isEmpty()) return emptyList()
        val slots = arrayOfNulls<EnrichmentResult>(batch.size)
        val nextIndex = AtomicInteger(0)
        val workerCount = minOf(EXIF_CONCURRENCY, batch.size)
        coroutineScope {
            repeat(workerCount) {
                launch {
                    while (true) {
                        val index = nextIndex.getAndIncrement()
                        if (index >= batch.size) break
                        slots[index] = enrichOne(batch[index], fallback)
                    }
                }
            }
        }
        val results = ArrayList<EnrichmentResult>(batch.size)
        for (slot in slots) {
            results += checkNotNull(slot)
        }
        val entries = results.mapNotNull { it.cacheUpdate }
        if (entries.isNotEmpty()) cache?.upsert(entries)
        seen.addAll(batch.map { it.contentUri })
        return results.map { it.metadata }
    }

    private suspend fun enrichOne(
        metadata: LocalMediaMetadata,
        fallback: (LocalMediaMetadata) -> LocalMediaMetadata,
    ): EnrichmentResult {
        val version = versions[metadata.volumeName]
        val fingerprint = metadata.fingerprint(version, timeZone)
        val previous = cached[metadata.contentUri]
        val reusable = version != null && metadata.generationModified != null
        val unchanged = reusable && previous?.fingerprint == fingerprint && previous.exifComplete
        val enriched = if (unchanged) {
            Json.decodeFromString<LocalMediaMetadata>(previous.metadataJson)
        } else {
            readExif(metadata)
        }
        val result = enriched ?: fallback(metadata)
        val entry = if (reusable && (previous?.fingerprint != fingerprint || !previous.exifComplete)) {
            LocalMediaMetadataEntity(
                metadata.contentUri, fingerprint, Json.encodeToString(result), enriched != null,
            )
        } else null
        return EnrichmentResult(result, entry)
    }

    suspend fun finish() {
        cached.keys.filterNot { it in seen }.forEach { cache?.delete(it) }
    }

    private companion object {
        const val EXIF_CONCURRENCY = 4
    }
}

private fun LocalMediaMetadata.fingerprint(version: String?, timeZone: String): String =
    buildString(128) {
        append(contentUri).append('|')
        append(displayName).append('|')
        append(mimeType).append('|')
        append(width).append('x').append(height).append('|')
        append(sizeBytes).append('|')
        append(dateTakenMillis).append('|')
        append(dateModifiedSeconds).append('|')
        append(dateAddedSeconds).append('|')
        append(durationMillis).append('|')
        append(isVideo).append('|')
        append(generationModified).append('|')
        append(volumeName).append('|')
        append(relativePath).append('|')
        append(version).append('|')
        append(timeZone)
    }

private data class EnrichmentResult(
    val metadata: LocalMediaMetadata,
    val cacheUpdate: LocalMediaMetadataEntity?,
)
