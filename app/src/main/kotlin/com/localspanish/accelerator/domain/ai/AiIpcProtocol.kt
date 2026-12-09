package com.localspanish.accelerator.domain.ai

/** Messenger IPC protocol for native inference running in the `:ai` process. */
object AiIpcProtocol {
    const val OP_INITIALIZE_LLM = 1
    const val OP_GENERATE_SENTENCES = 2
    const val OP_GENERATE_PODCAST_SCRIPT = 3
    const val OP_GENERATE_MICRO_RESPONSE_QUESTION = 4
    const val OP_DEFINE_WORD = 5
    const val OP_GENERATE_TUTOR_REPLY = 6
    const val OP_SYNTHESIZE_SPEECH = 7
    const val OP_TRANSCRIBE_AUDIO_FILE = 8
    const val OP_TRANSCRIBE_SAMPLES = 9
    const val OP_ACCEPT_VAD_WAVEFORM = 10
    const val OP_IS_SPEECH_DETECTED = 11
    const val OP_RESET_VAD = 12
    const val OP_FLUSH_VAD = 13
    const val OP_RESET = 98
    const val OP_CLOSE = 99

    const val KEY_OK = "ok"
    const val KEY_MESSAGE = "message"
    const val KEY_RETRYABLE = "retryable"
    const val KEY_VALUE = "value"
    const val KEY_CAUSE = "cause"

    const val KEY_WORD_JSON = "wordJson"
    const val KEY_WORD_TEXT = "wordText"
    const val KEY_KNOWN_WORDS_JSON = "knownWordsJson"
    const val KEY_FOCUS_WORDS_JSON = "focusWordsJson"
    const val KEY_COUNT = "count"
    const val KEY_TOPIC_HINT = "topicHint"
    const val KEY_USER_TRANSCRIPT = "userTranscriptEs"
    const val KEY_HISTORY_JSON = "historyJson"
    const val KEY_TEXT = "text"
    const val KEY_VOICE_ID = "voiceId"
    const val KEY_OUTPUT_WAV_FILE = "outputWavFile"
    const val KEY_WAV_FILE = "wavFile"
    // Audio is passed as a cache-file path (never raw float arrays over Binder).
    const val KEY_SAMPLES_FILE = "samplesFile"
    const val KEY_SEGMENTS_FILE = "segmentsFile"
    const val KEY_SAMPLE_RATE = "sampleRate"

    /** Hard cap for Binder Bundle payloads. Anything larger risks TransactionTooLargeException. */
    const val MAX_BUNDLE_BYTES = 48 * 1024
    const val MAX_TEXT_CHARS = 500
    const val MAX_TRANSCRIPT_CHARS = 500
    const val MAX_TOPIC_CHARS = 120
    const val MAX_HISTORY_TURNS = 4
    const val MAX_KNOWN_WORDS = 24
    const val MAX_FOCUS_WORDS = 8
}
