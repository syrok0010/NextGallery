package com.syrok0010.nextgallery.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Durable store for canonical media identities and explicit upload/download copy links.
 * Kept separate from [NextGalleryDatabase] so cache schema resets never wipe exact links
 * relied on by active upload and download journals.
 */
@Database(
    entities = [MediaIdentityEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class MediaIdentityDatabase : RoomDatabase() {
    abstract fun mediaIdentityDao(): MediaIdentityDao

    companion object {
        fun open(context: Context): MediaIdentityDatabase =
            Room
                .databaseBuilder(
                    context,
                    MediaIdentityDatabase::class.java,
                    DATABASE_NAME,
                ).fallbackToDestructiveMigration(true)
                .build()

        private const val DATABASE_NAME = "media-identities.db"
    }
}
