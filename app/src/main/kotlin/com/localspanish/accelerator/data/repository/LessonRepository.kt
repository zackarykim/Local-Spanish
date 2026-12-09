package com.localspanish.accelerator.data.repository

import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.FsrsState
import com.localspanish.accelerator.data.db.SentenceCardEntity
import com.localspanish.accelerator.data.db.WordEntity
import com.localspanish.accelerator.domain.lesson.LessonPlanner
import java.util.UUID

data class LessonPlanItem(
    val id: String,
    val title: String,
    val focus: String,
    val targetVocabularyCount: Int,
    val completedCount: Int,
    val masteredCount: Int,
    val completed: Boolean,
    val focusWords: List<String>
) {
    val progressPercent: Int get() = if (targetVocabularyCount <= 0) 0 else (completedCount * 100 / targetVocabularyCount).coerceIn(0, 100)
}

data class LessonItem(
    val card: SentenceCardEntity,
    val targetWord: WordEntity,
    val spanishText: String,
    val englishText: String,
    val grammarNote: String,
    val audioWavPath: String
)

data class LessonSession(
    val id: String,
    val items: List<LessonItem>,
    val knownWords: List<WordEntity>,
    val focusWords: List<WordEntity>
)

class LessonRepository(private val database: AppDatabase) {

    /** Clear lesson-plan previews built from current FSRS + matching seeded sentence coverage. */
    suspend fun loadLessonPlan(unitCount: Int = 5): List<LessonPlanItem> {
        val wordDao = database.wordDao()
        val sentenceDao = database.sentenceCardDao()
        val itemsPerSession = LessonPlanner.ITEMS_PER_SESSION
        val unitTotal = unitCount.coerceIn(1, 12)

        val allWords = wordDao.getAll()
        val allWordsById = allWords.associateBy { it.id }
        val validTargetIds = (sentenceDao.getUnused(240) + sentenceDao.getRecent(240))
            .filter { it.spanishText.isNotBlank() && it.englishText.isNotBlank() }
            .map { it.targetWordId }
            .toSet()
        val preferredWords = wordDao.getDueOrNew(System.currentTimeMillis(), unitTotal * itemsPerSession)
        val preferredIds = preferredWords.map { it.id }.toSet()
        val validWords = allWords.filter { it.id in validTargetIds }
        val orderedWords = (preferredWords.filter { it.id in validTargetIds } + validWords + preferredWords + allWords)
            .distinctBy { it.id }

        val titles = listOf(
            "Everyday basics",
            "People + family",
            "Food + travel",
            "Daily routine",
            "Conversation replies",
            "Shopping + prices",
            "Work + schedules",
            "Weather + plans",
            "Questions + answers",
            "Past + future",
            "Corrections + recasts",
            "Real-world review"
        )

        return (0 until unitTotal).map { unitIndex ->
            val chunk = orderedWords.drop(unitIndex * itemsPerSession).take(itemsPerSession).ifEmpty {
                orderedWords.take(itemsPerSession)
            }
            val chunkWords = chunk.ifEmpty { allWords.drop(unitIndex * itemsPerSession).take(itemsPerSession) }
            val wordStates = chunkWords.mapNotNull { allWordsById[it.id]?.fsrsState ?: it.fsrsState }
            val completedCount = chunkWords.count { (allWordsById[it.id] ?: it).fsrsState != FsrsState.NEW }
            val masteredCount = chunkWords.count { (allWordsById[it.id] ?: it).fsrsState == FsrsState.MASTERED }
            val focusWords = chunkWords.take(4).map { it.spanish }.ifEmpty { listOf("Everyday Spanish") }
            val title = titles.getOrElse(unitIndex) { "Lesson ${unitIndex + 1}" }
            val focus = when (unitIndex) {
                0 -> "Core vocabulary + natural recasts"
                1 -> focusWords.joinToString(", ") + " + people"
                else -> focusWords.joinToString(", ").ifBlank { title }
            }
            LessonPlanItem(
                id = "unit-${unitIndex + 1}",
                title = title,
                focus = focus,
                targetVocabularyCount = chunkWords.size.coerceAtLeast(1),
                completedCount = completedCount,
                masteredCount = masteredCount,
                completed = chunkWords.isNotEmpty() && completedCount == chunkWords.size,
                focusWords = focusWords
            )
        }
    }

    suspend fun loadNextSession(): LessonSession? {
        val sentenceDao = database.sentenceCardDao()
        val wordDao = database.wordDao()
        val itemsPerSession = LessonPlanner.ITEMS_PER_SESSION

        // A lesson never waits for LLM output or pre-rendered WAV files. Blank
        // `audioWavPath` is valid; SentenceAudioPlayer synthesizes on demand.
        // Prefer unused sentence cards, then matching recent cards as a safe
        // replay/filler source when the buffer has fewer than 12 fresh cards.
        val unusedCards = sentenceDao.getUnused(count = itemsPerSession * 8)
        val recentCards = sentenceDao.getRecent(count = itemsPerSession * 8)
        val rawAvailableCards = (unusedCards + recentCards)
            .distinctBy { it.id }
            .filter { it.spanishText.isNotBlank() && it.englishText.isNotBlank() }

        val targetWordsById = wordDao.getByIds(rawAvailableCards.map { it.targetWordId }.distinct())
            .associateBy { it.id }
        val availableCards = rawAvailableCards.filter { it.targetWordId in targetWordsById.keys }

        if (availableCards.size < itemsPerSession) return null

        // Pull due + NEW target words first. Matching sentence cards for those
        // words are promoted, then any valid seeded sentence card can fill.
        val dueOrNewFocus = wordDao.getDueOrNew(
            nowMs = System.currentTimeMillis(),
            count = itemsPerSession * 3
        )
        val focusWordIds = dueOrNewFocus.map { it.id }.toSet()
        val matchingFocusCards = availableCards.filter { it.targetWordId in focusWordIds }
        val selectedCards = (matchingFocusCards + availableCards)
            .distinctBy { it.id }
            .take(itemsPerSession)

        if (selectedCards.size < itemsPerSession) return null

        val items = selectedCards.map { card ->
            val target = targetWordsById[card.targetWordId] ?: return@map null
            LessonItem(
                card = card,
                targetWord = target,
                spanishText = card.spanishText.trim(),
                englishText = card.englishText.trim(),
                grammarNote = card.grammarNote.trim(),
                audioWavPath = card.audioWavPath.ifBlank { "" }
            )
        }.filterNotNull()

        if (items.size < itemsPerSession) return null

        val chosenItems = items.take(itemsPerSession)
        val knownWords = (wordDao.getKnownWords(240) + wordDao.getRankRange(1, 50) + chosenItems.map { it.targetWord } + dueOrNewFocus)
            .distinctBy { it.id }

        return LessonSession(
            id = UUID.randomUUID().toString(),
            items = chosenItems,
            knownWords = knownWords,
            focusWords = (dueOrNewFocus + chosenItems.map { it.targetWord })
                .distinctBy { it.id }
                .take(itemsPerSession)
        )
    }
}
