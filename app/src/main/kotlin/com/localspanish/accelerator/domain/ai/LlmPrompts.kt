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
Write a short, interesting STORY in Spanish for two people, as a dialogue for an offline podcast. The two speakers ("female" and "male") are CHARACTERS in the story - give them names, a place, and a goal - not hosts explaining words.

THE TOPIC / STORY SUBJECT (this is the heart of the story; stay on it from the first line to the last):
$topic

STORY SHAPE (must have all of these):
- Opening: who they are, where they are, and what they want today.
- Middle: something goes wrong or an unexpected detail appears. They react with real emotion (surprise, worry, laughter).
- Resolution: they solve it together in a satisfying way, and end with a warm closing line.

COHERENCE RULES (most important):
- Every turn must directly answer or react to the PREVIOUS turn: question -> answer, statement -> reaction, problem -> solution. If A asks something, B answers that exact thing.
- Keep the same place, the same two people, and the same problem from the first line to the last. Never jump to a new topic.
- Make it interesting: concrete details (what they see, hear, hold), small surprises, humor, and stakes. No surreal twists, no shocking news, no invented facts about real people or politics.
- Never say "la palabra X significa Y" and never read a vocabulary list.
- Re-read each turn before writing the next: it must make sense with the one before.

FOCUS_WORDS (weave each one naturally into the story if it fits; never list them):
$focusCsv

KNOWN_WORDS_CSV (85-92% of words should come from known words plus focus words; introduce few unknown words):
$knownCsv

LENGTH AND STRUCTURE (strict):
- 10 to 16 alternating dialogue segments (4 is the absolute minimum for very small models).
- Each segment is 12 to 24 Spanish words, a real conversational turn.
- Alternate speaker labels strictly: "female", then "male", then "female", and so on.
- Every Spanish segment needs an accurate concise English gloss.
- estimatedDurationMinutes should be between 3.0 and 5.0.
- Title and topicTag are short plain strings.
- knownRatioPercent should be an integer estimate from 85 to 92.

JSON schema:
{
  "title": "short title",
  "topicTag": "short-tag",
  "estimatedDurationMinutes": 3.5,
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
