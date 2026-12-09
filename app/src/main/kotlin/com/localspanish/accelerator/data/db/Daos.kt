package com.localspanish.accelerator.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WordDao {
    @Query("SELECT * FROM words ORDER BY rank ASC")
    suspend fun getAll(): List<WordEntity>

    @Query("SELECT * FROM words ORDER BY rank ASC")
    fun observeAll(): Flow<List<WordEntity>>

    @Query("SELECT * FROM words WHERE id = :id")
    suspend fun getById(id: Long): WordEntity?

    @Query("SELECT * FROM words WHERE rank = :rank")
    suspend fun getByRank(rank: Int): WordEntity?

    @Query("SELECT * FROM words WHERE spanish = :spanish COLLATE NOCASE")
    suspend fun getBySpanish(spanish: String): WordEntity?

    @Query("SELECT * FROM words WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<WordEntity>

    @Query("SELECT * FROM words WHERE rank < :rank ORDER BY rank ASC")
    suspend fun getRankedBefore(rank: Int): List<WordEntity>

    @Query("SELECT * FROM words WHERE rank BETWEEN :fromRank AND :toRank ORDER BY rank ASC")
    suspend fun getRankRange(fromRank: Int, toRank: Int): List<WordEntity>

    @Query("SELECT * FROM words WHERE fsrsState = :state ORDER BY dueAtEpochMs ASC, rank ASC LIMIT :count")
    suspend fun getByState(state: FsrsState, count: Int): List<WordEntity>

    @Query(
        """
        SELECT * FROM words
        WHERE fsrsState = 'NEW'
        ORDER BY rank ASC
        LIMIT :count
        """
    )
    suspend fun getNextLearnable(count: Int): List<WordEntity>

    @Query(
        """
        SELECT * FROM words
        WHERE dueAtEpochMs <= :nowMs OR fsrsState = 'NEW'
        ORDER BY
            CASE WHEN fsrsState = 'NEW' THEN 0 ELSE 1 END,
            dueAtEpochMs ASC,
            rank ASC
        LIMIT :count
        """
    )
    suspend fun getDueOrNew(nowMs: Long, count: Int): List<WordEntity>

    @Query("SELECT * FROM words WHERE dueAtEpochMs <= :nowMs AND fsrsState != 'NEW' ORDER BY dueAtEpochMs ASC LIMIT :count")
    suspend fun getDueReviews(nowMs: Long, count: Int): List<WordEntity>

    @Query(
        """
        SELECT * FROM words
        WHERE fsrsState != 'NEW'
        ORDER BY lastReviewedAt DESC, rank ASC
        LIMIT :count
        """
    )
    suspend fun getKnownWords(count: Int): List<WordEntity>

    @Query(
        """
        SELECT * FROM words
        WHERE fsrsState != 'NEW'
        ORDER BY lastReviewedAt DESC, rank ASC
        LIMIT :count
        """
    )
    suspend fun getRecentlyLearned(count: Int): List<WordEntity>

    @Query("SELECT * FROM words WHERE fsrsState = 'MASTERED' ORDER BY lastReviewedAt DESC LIMIT :count")
    suspend fun getMastered(count: Int): List<WordEntity>

    @Query("SELECT COUNT(*) FROM words")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM words WHERE fsrsState != 'NEW'")
    suspend fun countKnown(): Int

    @Query("SELECT COUNT(*) FROM words WHERE fsrsState = 'MASTERED'")
    suspend fun countMastered(): Int

    @Query("SELECT COUNT(*) FROM words WHERE fsrsState != 'NEW'")
    fun observeKnownCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM words WHERE fsrsState = 'MASTERED'")
    fun observeMasteredCount(): Flow<Int>

    /**
     * Conditional state promotion used when a full lesson is completed.
     * Returns the number of rows changed (0 or 1) so callers can count newly
     * mastered words without an extra read/update round trip.
     */
    @Query("UPDATE words SET fsrsState = :state WHERE id = :id AND fsrsState != :state")
    suspend fun updateState(id: Long, state: FsrsState): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(words: List<WordEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(word: WordEntity): Long

    @Update
    suspend fun update(word: WordEntity)

    @Query(
        """
        UPDATE words
        SET fsrsState = :state,
            stability = :stability,
            difficulty = :difficulty,
            reps = :reps,
            lapses = :lapses,
            dueAtEpochMs = :dueAtEpochMs,
            lastReviewedAt = :lastReviewedAt
        WHERE id = :id
        """
    )
    suspend fun updateScheduling(
        id: Long,
        state: FsrsState,
        stability: Float,
        difficulty: Float,
        reps: Int,
        lapses: Int,
        dueAtEpochMs: Long,
        lastReviewedAt: Long?
    )
}

@Dao
interface SentenceCardDao {
    @Query("SELECT * FROM sentence_cards ORDER BY id DESC LIMIT :count")
    suspend fun getRecent(count: Int): List<SentenceCardEntity>

    @Query("SELECT * FROM sentence_cards WHERE id = :id")
    suspend fun getById(id: Long): SentenceCardEntity?

    @Query("SELECT * FROM sentence_cards WHERE targetWordId = :wordId ORDER BY id ASC")
    suspend fun getForWord(wordId: Long): List<SentenceCardEntity>

    @Query("SELECT * FROM sentence_cards WHERE targetWordId = :wordId AND isUsed = 0 ORDER BY id ASC LIMIT :count")
    suspend fun getUnusedForWord(wordId: Long, count: Int): List<SentenceCardEntity>

    @Query("SELECT * FROM sentence_cards WHERE isUsed = 0 ORDER BY id ASC LIMIT :count")
    suspend fun getUnused(count: Int): List<SentenceCardEntity>

    @Query("SELECT * FROM sentence_cards WHERE isUsed = 0 AND audioWavPath != '' ORDER BY id ASC LIMIT :count")
    suspend fun getUnusedReadyWithAudio(count: Int): List<SentenceCardEntity>

    @Query("SELECT COUNT(*) FROM sentence_cards WHERE isUsed = 0")
    suspend fun countUnused(): Int

    @Query("SELECT COUNT(*) FROM sentence_cards WHERE isUsed = 0 AND audioWavPath != ''")
    suspend fun countUnusedReadyWithAudio(): Int

    @Query("SELECT COUNT(*) FROM sentence_cards")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM sentence_cards WHERE targetWordId = :wordId")
    suspend fun countForWord(wordId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(card: SentenceCardEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(cards: List<SentenceCardEntity>): List<Long>

    @Query("UPDATE sentence_cards SET isUsed = 1 WHERE id = :id")
    suspend fun markUsed(id: Long)

    @Query("UPDATE sentence_cards SET audioWavPath = :audioWavPath WHERE id = :id")
    suspend fun setAudioWavPath(id: Long, audioWavPath: String)

    @Query("UPDATE sentence_cards SET isUsed = 0 WHERE id = :id")
    suspend fun markUnused(id: Long)

    @Query("SELECT * FROM sentence_cards ORDER BY id ASC")
    fun observeAll(): Flow<List<SentenceCardEntity>>
}

@Dao
interface PodcastEpisodeDao {
    @Query("SELECT * FROM podcast_episodes ORDER BY createdAt DESC")
    suspend fun getRecent(): List<PodcastEpisodeEntity>

    @Query("SELECT * FROM podcast_episodes ORDER BY createdAt DESC LIMIT :count")
    suspend fun getRecent(count: Int): List<PodcastEpisodeEntity>

    @Query("SELECT * FROM podcast_episodes ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<PodcastEpisodeEntity>>

    @Query("SELECT * FROM podcast_episodes WHERE id = :id")
    suspend fun getById(id: Long): PodcastEpisodeEntity?

    @Query("SELECT COUNT(*) FROM podcast_episodes")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(episode: PodcastEpisodeEntity): Long

    @Query("UPDATE podcast_episodes SET durationMs = :durationMs, segmentsJson = :segmentsJson, knownRatioPercent = :knownRatioPercent WHERE id = :id")
    suspend fun updateRender(id: Long, durationMs: Long, segmentsJson: String, knownRatioPercent: Int)

    @Query("DELETE FROM podcast_episodes WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface MistakeLogDao {
    @Query("SELECT * FROM mistake_logs ORDER BY createdAt DESC LIMIT :count")
    suspend fun getRecent(count: Int): List<MistakeLogEntity>

    @Query("SELECT * FROM mistake_logs WHERE resolved = 0 ORDER BY createdAt DESC")
    fun observeUnresolved(): Flow<List<MistakeLogEntity>>

    @Query("SELECT * FROM mistake_logs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<MistakeLogEntity>>

    @Query("SELECT * FROM mistake_logs WHERE id = :id")
    suspend fun getById(id: Long): MistakeLogEntity?

    @Query("SELECT COUNT(*) FROM mistake_logs WHERE resolved = 0")
    suspend fun countUnresolved(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(mistake: MistakeLogEntity): Long

    @Query("UPDATE mistake_logs SET resolved = 1 WHERE id = :id")
    suspend fun markResolved(id: Long)

    @Query("UPDATE mistake_logs SET resolved = 0 WHERE id = :id")
    suspend fun markUnresolved(id: Long)

    @Query("DELETE FROM mistake_logs WHERE resolved = 1")
    suspend fun deleteResolved()

    @Query("SELECT * FROM mistake_logs WHERE sourceScreen = :sourceScreen ORDER BY createdAt DESC LIMIT :count")
    suspend fun getRecentForScreen(sourceScreen: String, count: Int): List<MistakeLogEntity>
}

@Dao
interface DailyMetricsDao {
    @Query("SELECT * FROM daily_metrics WHERE dateIso = :dateIso")
    suspend fun get(dateIso: String): DailyMetricsEntity?

    @Query("SELECT * FROM daily_metrics WHERE dateIso = :dateIso")
    fun observe(dateIso: String): Flow<DailyMetricsEntity?>

    @Query("SELECT * FROM daily_metrics ORDER BY dateIso DESC LIMIT :count")
    suspend fun getRecent(count: Int): List<DailyMetricsEntity>

    @Query("SELECT * FROM daily_metrics ORDER BY dateIso DESC LIMIT :count")
    fun observeRecent(count: Int): Flow<List<DailyMetricsEntity>>

    @Query("SELECT * FROM daily_metrics WHERE dateIso BETWEEN :fromDateIso AND :toDateIso ORDER BY dateIso ASC")
    suspend fun getRange(fromDateIso: String, toDateIso: String): List<DailyMetricsEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfMissing(metrics: DailyMetricsEntity)

    @Query("UPDATE daily_metrics SET sessionsCompleted = sessionsCompleted + 1 WHERE dateIso = :dateIso")
    suspend fun incrementSessionsCompleted(dateIso: String)

    @Query("UPDATE daily_metrics SET wordsMastered = wordsMastered + :count WHERE dateIso = :dateIso")
    suspend fun incrementWordsMastered(dateIso: String, count: Int)

    @Query("UPDATE daily_metrics SET listeningSeconds = listeningSeconds + :seconds WHERE dateIso = :dateIso")
    suspend fun addListeningSeconds(dateIso: String, seconds: Int)

    @Query("UPDATE daily_metrics SET speakingSeconds = speakingSeconds + :seconds WHERE dateIso = :dateIso")
    suspend fun addSpeakingSeconds(dateIso: String, seconds: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(metrics: DailyMetricsEntity)
}
