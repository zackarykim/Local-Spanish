package com.localspanish.accelerator.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class FsrsState { NEW, LEARNING, REVIEW, MASTERED }

enum class FsrsRating(val value: Int) {
    AGAIN(1), HARD(2), GOOD(3), EASY(4)
}

@Entity(
    tableName = "words",
    indices = [
        Index(value = ["rank"], unique = true),
        Index(value = ["fsrsState", "dueAtEpochMs"])
    ]
)
data class WordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rank: Int,
    val spanish: String,
    val english: String,
    val pos: String,
    val fsrsState: FsrsState = FsrsState.NEW,
    val stability: Float = 0f,
    val difficulty: Float = 5f,
    val reps: Int = 0,
    val lapses: Int = 0,
    val dueAtEpochMs: Long = 0L,
    val lastReviewedAt: Long? = null
)

@Entity(
    tableName = "sentence_cards",
    indices = [Index(value = ["targetWordId"]), Index(value = ["isUsed"])]
)
data class SentenceCardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val targetWordId: Long,
    val spanishText: String,
    val englishText: String,
    val grammarNote: String = "",
    val audioWavPath: String,
    val difficultyTier: Int = 1,
    val isUsed: Boolean = false
)

@Entity(tableName = "podcast_episodes")
data class PodcastEpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val topicTag: String,
    val focusWordIdsJson: String,
    val knownRatioPercent: Int,
    val durationMs: Long,
    val audioFilePath: String,
    val segmentsJson: String,
    val createdAt: Long
)

@Entity(tableName = "mistake_logs")
data class MistakeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userSpokenText: String,
    val correctedSpanishText: String,
    val explanationShort: String,
    val sourceScreen: String,
    val createdAt: Long,
    val resolved: Boolean = false
)

@Entity(tableName = "daily_metrics")
data class DailyMetricsEntity(
    @PrimaryKey val dateIso: String,
    val sessionsCompleted: Int = 0,
    val wordsMastered: Int = 0,
    val listeningSeconds: Int = 0,
    val speakingSeconds: Int = 0
)
