package com.localspanish.accelerator.domain.ai

import com.localspanish.accelerator.data.db.WordEntity

object LlmPrompts {

    const val SPANISH_SYSTEM_INSTRUCTION = """
You are a careful, patient Spanish tutor for an adult English speaker. You run fully offline.
Write natural, everyday, grammatically correct adult Spanish. Avoid absurd, surreal, shocking, explicit, childish, fantastical, or made-up situations. Avoid rare literary words unless required. Keep Spanish accents and punctuation correct.
Reply ONLY with valid JSON, no <think> tags. No markdown fences, no prose outside JSON, no comments.
Do not claim to have used tools, internet, cloud services, or information outside the prompt.
"""

    fun sentenceGeneration(
        word: WordEntity,
        knownWords: List<WordEntity>,
        count: Int
    ): String {
        val knownCsv = knownWordCsv(listOf(word) + knownWords, limit = 16)
        return """
Create exactly $count short-but-natural Spanish sentences for a spaced-repetition i+1 micro-lesson.

TARGET_WORD:
- spanish: ${word.spanish}
- english: ${word.english}
- pos: ${word.pos}
- rank: ${word.rank}

KNOWN_WORDS_CSV:
$knownCsv

CONSTRAINTS:
- Each sentence must contain the target word, or a naturally inflected form if the target is a verb, contraction, clitic, phrase variant, or gender variant.
- At least 85% and at most 92% of words should come from KNOWN_WORDS plus the target; introduce as few extra words as possible.
- Sentences should be 4-9 words, everyday adult situations, useful for conversation, grammatically correct, and non-absurd.
- Do not repeat the same sentence. Do not use English words inside Spanish except names if unavoidable.
- Spanish output must not include markdown. English translations must be concise and accurate.

JSON schema:
{
  "sentences": [
    {
      "spanish": "natural Spanish sentence",
      "english": "accurate English translation",
      "grammarNote": "one short optional note",
      "knownRatioPercent": 90,
      "targetWordUsed": true
    }
  ]
}

The "sentences" array must contain exactly $count items. Required per item: "spanish" string, "english" string. Optional per item: "grammarNote" string, "knownRatioPercent" number, "targetWordUsed" boolean.
""".trimIndent()
    }

    private val PODCAST_SCENARIOS = listOf(
        "ordering breakfast at a small café before work",
        "buying fruit and vegetables at a neighborhood market",
        "asking a neighbor for help with a lost package",
        "making weekend plans with a friend",
        "explaining a simple task to a new coworker",
        "checking into a hotel after a long trip",
        "asking a pharmacist about a minor cold",
        "planning a birthday dinner with family",
        "getting directions to the train station",
        "returning a shirt at a clothing store"
    )

    fun podcastScript(
        focusWords: List<WordEntity>,
        knownWords: List<WordEntity>,
        topicHint: String?
    ): String {
        val knownCsv = knownWordCsv(focusWords + knownWords, limit = 80)
        val focusCsv = focusWords.take(8).joinToString(", ") { "${it.spanish}=${it.english}" }.ifBlank { "(choose from known words)" }
        val topic = topicHint?.trim()?.takeIf { it.isNotEmpty() } ?: PODCAST_SCENARIOS.random()
        return """
Write a complete 4-6 minute offline Spanish podcast script. Two speakers alternate naturally: "female" and "male". It must be ONE simple everyday scene with a clear beginning, middle, and wrap-up. Two friendly hosts act out the scene and react to each other, like a tiny radio story for adult learners.

TOPIC_HINT (stay on this ONE situation the whole episode):
$topic

FOCUS_WORDS (use each one inside a natural sentence about the situation; never list them):
$focusCsv

KNOWN_WORDS_CSV (85-92% of words should come from known words plus focus words; introduce few unknown words):
$knownCsv

COHERENCE RULES (most important):
- Every turn must directly answer or react to the PREVIOUS turn: question -> answer, statement -> reaction, problem -> solution.
- Keep the same place, the same two people, and the same situation from the first line to the last. Do not jump to a new topic.
- Never say "la palabra X significa Y" and never read a vocabulary list. Use the words naturally.
- Concrete and warm: mention what they see, want, need, or decide. No surreal events, no shocking news, no invented facts about real people or politics.
- If something goes wrong in the scene (a small problem), explain and resolve it in the last two turns.
- Re-read each turn before writing the next: it must make sense with the one before.

LENGTH AND STRUCTURE (strict):
- 14 to 20 alternating dialogue segments (4 is the absolute minimum for very small models).
- Each segment is 18 to 28 Spanish words, a real conversational turn, never a one-word or one-line reply.
- The first 2-3 turns set up the situation; the middle develops it with at least one small problem, question, or discovery; the last 2-3 turns resolve it and say goodbye.
- Alternate speaker labels strictly: "female", then "male", then "female", and so on.
- Every Spanish segment needs an accurate concise English gloss.
- estimatedDurationMinutes should be between 4.0 and 6.0.
- Title and topicTag are short plain strings.
- knownRatioPercent should be an integer estimate from 85 to 92.

JSON schema:
{
  "title": "short title",
  "topicTag": "short-tag",
  "estimatedDurationMinutes": 3.0,
  "knownRatioPercent": 88,
  "segments": [
    {"speaker":"female","spanishText":"...","englishText":"..."},
    {"speaker":"male","spanishText":"...","englishText":"..."}
  ]
}

Required fields: title string, topicTag string, segments array. Each segment requires speaker string, spanishText string, englishText string. Optional numeric fields: estimatedDurationMinutes, knownRatioPercent.
""".trimIndent()
    }

    fun microResponseQuestion(focusWords: List<WordEntity>, knownWords: List<WordEntity>): String {
        val focusCsv = focusWords.take(8).joinToString(", ") { it.spanish }.ifBlank { "(session words)" }
        val knownCsv = knownWordCsv(focusWords + knownWords, limit = 24)
        return """
Ask one natural, short, situational Spanish question for a micro-response challenge in a 5-minute lesson.

FOCUS_WORDS:
$focusCsv

KNOWN_WORDS_CSV:
$knownCsv

CONSTRAINTS:
- questionSpanish must contain exactly one natural spoken Spanish sentence and end with a question mark.
- The leading Spanish opening question mark ¿ is recommended when appropriate.
- Include at least one focus word if possible; keep 85-92% known vocabulary; no absurd/surreal scenarios; no markdown.
- englishGloss is optional.
- Prefer a realistic everyday adult situation.

JSON schema:
{"questionSpanish":"¿...?","englishGloss":null}
""".trimIndent()
    }

    fun wordDefinition(word: String, knownWords: List<WordEntity>): String {
        val knownCsv = knownWordCsv(knownWords, limit = 32)
        return """
Define the Spanish word or phrase for an English-speaking learner, and provide one natural everyday Spanish example.

WORD_OR_PHRASE:
${word.trim()}

KNOWN_WORDS_CSV:
$knownCsv

CONSTRAINTS:
- word string should echo the original word/phrase.
- english: concise accurate English meaning.
- exampleSpanish: one short grammatical everyday adult Spanish sentence containing the word or a naturally inflected form.
- exampleEnglish: accurate concise English translation.
- no absurd/surreal content; no markdown.

JSON schema:
{"word":"...","english":"...","exampleSpanish":"...","exampleEnglish":"..."}
""".trimIndent()
    }

    fun tutorReply(
        userTranscriptEs: String,
        knownWords: List<WordEntity>,
        focusWords: List<WordEntity>,
        history: List<TutorTurn>
    ): String {
        val knownCsv = knownWordCsv(focusWords + knownWords, limit = 24)
        val focusCsv = focusWords.take(4).joinToString(", ") { it.spanish }.ifBlank { "(none)" }
        val historyText = history.takeLast(4).joinToString("\n") { turn ->
            val compactText = turn.text.trim().take(140)
            when (turn.role) {
                TutorRole.USER -> "Student: $compactText"
                TutorRole.MODEL -> "Tutor: $compactText"
            }
        }.ifBlank { "(no earlier turns)" }

        return """
Respond to the student's spoken Spanish in a natural local voice-tutor conversation.

RECENT_HISTORY:
$historyText

STUDENT_TRANSCRIPT_ES:
${userTranscriptEs.trim().ifBlank { "(empty)" }}

KNOWN_WORDS_CSV:
$knownCsv

FOCUS_WORDS:
$focusCsv

CONSTRAINTS:
- Reply with only 1-2 short natural spoken Spanish sentences (about 18 words total maximum). Keep it quick and conversational.
- Prefer known words and focus words. Avoid absurd or surreal topics. Use adult everyday Spanish.
- If the student made a mistake, respond naturally and optionally include a gentle correction or recast. Do not shame. Do not list grammar lectures.
- correctionSpanish should contain only the corrected/recast Spanish phrase or sentence, or null.
- explanationShort should be one short English explanation, or null.
- englishGloss is an optional short English translation of replySpanish.
- replySpanish is required and must not contain markdown.

JSON schema:
{
  "replySpanish": "1-2 Spanish sentences",
  "correctionSpanish": null,
  "explanationShort": null,
  "englishGloss": null
}
""".trimIndent()
    }

    private fun knownWordCsv(knownWords: List<WordEntity>, limit: Int): String {
        return knownWords
            .asSequence()
            .map { it.spanish.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(limit)
            .joinToString(",")
            .ifBlank { "(starter words only; keep language very simple)" }
    }
}
