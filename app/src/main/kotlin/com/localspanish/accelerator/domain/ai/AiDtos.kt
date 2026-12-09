package com.localspanish.accelerator.domain.ai

data class GeneratedSentenceDto(
    val spanish: String,
    val english: String,
    val grammarNote: String = "",
    val knownRatioPercent: Int? = null,
    val targetWordUsed: Boolean? = null
)

data class PodcastSegmentDto(
    val speaker: String, // "female" or "male"
    val spanishText: String,
    val englishText: String,
    val startMs: Long? = null,
    val endMs: Long? = null
)

data class PodcastScriptDto(
    val title: String,
    val topicTag: String,
    val segments: List<PodcastSegmentDto>,
    val estimatedDurationMinutes: Double? = null,
    val knownRatioPercent: Int? = null
)

enum class TutorRole { USER, MODEL }

data class TutorTurn(
    val role: TutorRole,
    val text: String
)

data class TutorReplyDto(
    val replySpanish: String,
    val correctionSpanish: String? = null,
    val explanationShort: String? = null,
    val englishGloss: String? = null
)

data class MicroResponseQuestionDto(
    val questionSpanish: String,
    val englishGloss: String? = null
)

data class WordDefinitionDto(
    val word: String,
    val english: String,
    val exampleSpanish: String,
    val exampleEnglish: String
)

class LocalAiException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

class ModelMissingException(
    message: String
) : Exception(message)
