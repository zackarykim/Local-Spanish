package com.localspanish.accelerator.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        WordEntity::class,
        SentenceCardEntity::class,
        PodcastEpisodeEntity::class,
        MistakeLogEntity::class,
        DailyMetricsEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun wordDao(): WordDao
    abstract fun sentenceCardDao(): SentenceCardDao
    abstract fun podcastEpisodeDao(): PodcastEpisodeDao
    abstract fun mistakeLogDao(): MistakeLogDao
    abstract fun dailyMetricsDao(): DailyMetricsDao

    companion object {
        private const val DATABASE_NAME = "local_spanish_accelerator.db"

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                val again = instance
                if (again != null) {
                    again
                } else {
                    val created = Room.databaseBuilder(
                        context.applicationContext,
                        AppDatabase::class.java,
                        DATABASE_NAME
                    )
                        .fallbackToDestructiveMigration()
                        .build()
                    instance = created
                    created
                }
            }
        }
    }
}
