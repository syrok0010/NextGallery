package com.syrok0010.nextgallery.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.feature.library.local.LocalMediaBatch
import com.syrok0010.nextgallery.feature.library.local.LocalMediaChangeObserver
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import com.syrok0010.nextgallery.feature.library.local.LocalMediaMetadata
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaReader
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The JVM LocalMediaSourceTest uses in-memory stores; this runs the same rescan on Room. */
@RunWith(AndroidJUnit4::class)
class LocalMediaIndexingRegressionTest {
    private lateinit var context: Context
    private lateinit var database: NextGalleryDatabase
    private lateinit var identityDatabase: MediaIdentityDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE_NAME)
        context.deleteDatabase(IDENTITY_DATABASE_NAME)
        database = Room
            .databaseBuilder(
                context,
                NextGalleryDatabase::class.java,
                DATABASE_NAME,
            ).build()
        identityDatabase = Room
            .databaseBuilder(
                context,
                MediaIdentityDatabase::class.java,
                IDENTITY_DATABASE_NAME,
            ).build()
    }

    @After
    fun tearDown() {
        database.close()
        identityDatabase.close()
        context.deleteDatabase(DATABASE_NAME)
        context.deleteDatabase(IDENTITY_DATABASE_NAME)
    }

    @Test
    fun unchangedRescanFromRoomPublishesOnceAndResolvesNothingAgain() =
        runBlocking {
            val registry = CountingMediaIdentityRegistry(RoomMediaIdentityRegistry(identityDatabase))
            val source = LocalMediaSource(
                reader = LocalMediaReader {
                    flowOf(
                        *Array(BATCH_COUNT) { batchIndex ->
                            val indexedCount = (batchIndex + 1) * BATCH_SIZE
                            LocalMediaBatch(
                                metadata = List(BATCH_SIZE) { itemIndex ->
                                    metadata(batchIndex * BATCH_SIZE + itemIndex)
                                },
                                progress = LocalMediaIndexProgress(
                                    indexedCount,
                                    BATCH_COUNT * BATCH_SIZE,
                                ),
                            )
                        },
                    )
                },
                projectionStore = LocalMediaProjectionRepository(database, registry),
                identityRegistry = registry,
                changeObserver = LocalMediaChangeObserver { emptyFlow() },
                batchSize = BATCH_SIZE,
            )

            suspend fun scan(): Int {
                var previous: List<MediaItem>? = null
                var publications = 0
                source.updates(emptyFlow()).take(BATCH_COUNT + 1).collect { state ->
                    if (previous !== state.items) publications++
                    previous = state.items
                }
                return publications
            }
            scan()
            assertEquals(BATCH_COUNT * BATCH_SIZE, registry.resolvedCandidateCount)
            assertEquals(1, scan())
            assertEquals(BATCH_COUNT * BATCH_SIZE, registry.resolvedCandidateCount)
        }

    @Test
    fun captureInstantAndExifCalendarDaySurviveDatabaseReopen() = runBlocking {
        val epoch = Instant.parse("2026-11-07T22:02:00Z").epochSecond
        val dayId = LocalDate.parse("2026-11-08").toEpochDay().toInt()
        val registry = RoomMediaIdentityRegistry(identityDatabase)
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(LocalMediaBatch(listOf(metadata(1).copy(
                    dateTakenMillis = epoch * 1_000,
                    captureEpochSeconds = epoch,
                    captureDayId = dayId,
                )), LocalMediaIndexProgress(1, 1)))
            },
            projectionStore = LocalMediaProjectionRepository(database, registry),
            identityRegistry = registry,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )
        val indexed = source.updates().take(2).toList().last().items.single()
        assertEquals(epoch, indexed.takenAtEpochSeconds)
        assertEquals(dayId, indexed.dayId)
        database.close()
        identityDatabase.close()
        database = Room.databaseBuilder(context, NextGalleryDatabase::class.java, DATABASE_NAME).build()
        identityDatabase = Room.databaseBuilder(context, MediaIdentityDatabase::class.java, IDENTITY_DATABASE_NAME).build()
        val restored = LocalMediaProjectionRepository(database, RoomMediaIdentityRegistry(identityDatabase))
            .loadLocalMediaProjection()
            .single()
        assertEquals(indexed, restored)
    }

    @Test fun trashedCopyIsGoneFromRoomBeforeAnotherScan() = runBlocking {
        val registry = RoomMediaIdentityRegistry(identityDatabase)
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(LocalMediaBatch(listOf(metadata(1), metadata(2)), LocalMediaIndexProgress(2, 2)))
            },
            projectionStore = LocalMediaProjectionRepository(database, registry),
            identityRegistry = registry,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )
        source.updates().take(2).toList()
        source.removeLocalCopies(setOf(metadata(1).contentUri))
        database.close()
        database = Room.databaseBuilder(context, NextGalleryDatabase::class.java, DATABASE_NAME).build()
        assertEquals(listOf(metadata(2).contentUri), database.localMediaDao().contentUris())
    }

    private fun metadata(index: Int) =
        LocalMediaMetadata(
            contentUri = "content://media/external/images/media/$index",
            displayName = "IMG_$index.jpg",
            mimeType = "image/jpeg",
            width = 4_032,
            height = 3_024,
            sizeBytes = 4_000_000,
            dateTakenMillis = 1_728_000_000_000L + index * 1_000L,
            captureEpochSeconds = null,
            imageUniqueId = null,
            dateModifiedSeconds = 1_728_000_000L + index,
            dateAddedSeconds = 1_728_000_000L + index,
            durationMillis = null,
            isVideo = false,
        )

    private class CountingMediaIdentityRegistry(private val delegate: MediaIdentityRegistry) :
        MediaIdentityRegistry by delegate {
        var resolvedCandidateCount = 0

        override suspend fun resolve(
            candidates: List<MediaIdentityCandidate>,
        ): MediaIdentityResolution {
            resolvedCandidateCount += candidates.size
            return delegate.resolve(candidates)
        }
    }

    private companion object {
        const val DATABASE_NAME = "local-media-indexing-regression.db"
        const val IDENTITY_DATABASE_NAME = "local-media-indexing-regression-identities.db"
        const val BATCH_COUNT = 100
        const val BATCH_SIZE = 200
    }
}
