# Local Spanish Accelerator

Offline Spanish learning app foundation for Android / Pixel 9 Pro XL, built in Kotlin + Jetpack Compose + Material 3 + Room + Coroutines/Flow + WorkManager + Media3. Targets `arm64-v8a`, SDK 35+, optimized configuration for 16 GB RAM / Tensor G4.

## What is implemented

### Step 1 — Project setup, Room, FSRS-4.5, Top-1,000 lexicon
- Gradle Kotlin DSL, Kotlin 2.4.0, KSP, Compose BOM, Material 3, Room 2.8.5, Coroutines/Flow, WorkManager, Media3.
- LiteRT-LM `com.google.ai.edge.litertlm:litertlm-android:latest.release`.
- Sherpa-ONNX `com.github.k2-fsa:sherpa-onnx:v1.12.21` (AAR + JNI; `arm64-v8a` only).
- `WordEntity`, `SentenceCardEntity`, `PodcastEpisodeEntity`, `MistakeLogEntity`, `DailyMetricsEntity`.
- `WordDao`, `SentenceCardDao`, `PodcastEpisodeDao`, `MistakeLogDao`, `DailyMetricsDao`.
- `FsrsScheduler` FSRS-4.5 (`Again`, `Hard`, `Good`, `Easy`, `markAlreadyKnown`) + unit tests.
- `app/src/main/res/raw/spanish_top_1000.json`: 1,000 ranked Spanish words + English + POS + starter sentences for ranks #1–#50; starter sentences for ranks #1–#50. Extra spoken connectors/chunks such as `o sea`, `por si acaso`, `por ejemplo`, `tal vez`, `por supuesto`, `aunque`, `mientras`, `entonces`.
- `LexiconSeeder`.
- `SentenceBufferWorker` + `SentenceBufferScheduler`: pre-generate/cache 24+ unused sentence cards with WAV audio when all models are ready, using i+1 known-word filtering helpers.
- `MistakeLogRepository`, `DailyMetricsRepository`.

### Step 2 — Local AI runtime + model setup
- `ModelStorageManager` scans:
  - app external files: `context.getExternalFilesDir("models")`
  - shared Download: `Download/spanish_ai_models/` (`/sdcard/Download/spanish_ai_models/`, plus Android public Downloads path)
  - `.litertlm`, Kokoro/Piper TTS, Whisper/Parakeet ASR, Silero VAD.
- First-Run Model Setup screen:
  - `Ready` / `Missing` per model
  - expected file layouts
  - app + shared search directories
  - device RAM total/available/low-memory status, low-RAM status, `arm64-v8a`, Pixel 9 Pro XL detection
  - Android SAF `OpenDocument` / `OpenDocumentTree`
  - copy-to-app-storage (single file + recursive folder)
  - microphone permission
  - optional all-files access for shared Download scanning
- `LocalAiRuntime : AutoCloseable` on `Dispatchers.IO.limitedParallelism(1)`.
  - `generateSentences(word, knownWords, count = 4)`
  - `generatePodcastScript(focusWords, knownWords, topicHint)`
  - `generateTutorReply(userTranscriptEs, knownWords, focusWords, history)`
  - `synthesizeSpeech(text, voiceId, outputWavFile)`
  - `transcribeAudioFile(wavFile)`
  - `transcribeSamples`
  - real-time mic transcription + Silero VAD via `RealTimeMicTranscriber` / `createRealTimeMicTranscriber`
- LiteRT-LM `EngineConfig`, `ConversationConfig`, `Conversation`, `Message`, `Contents`, `SamplerConfig`; `Engine.initialize()` is only called on the single-owner background dispatcher.
- Engine/Conversation `SafeEngine` / `SafeConversation` wrappers with `AtomicBoolean`, close-once, `IllegalStateException` suppression.
- `SafeTts`, `SafeAsrRecognizer`, `SafeVad`.
- LLM prompts constrain natural everyday adult Spanish, no absurd/surreal content, i+1 **85–92% known-word overlap**, target focus words, correct accents, 1–2 spoken tutor sentences, 2.5–3.5 minute podcasts, two alternating speakers, English glosses.
- Strict JSON output validation:
  - strip markdown ```` ```json ```` fences
  - extract outermost `{...}` while respecting strings/escapes
  - validate required fields + types
  - optional fields
  - sentence count checks
  - podcast speaker + timing checks
  - tutor sentence count checks
  - **retry once** on malformed output
- Kokoro multilingual Spanish (`lang = es`, Spanish/English lexicons if present, voice id numeric or `sid:N`, `female`, `male`) or Piper Spanish VITS fallback.
- Whisper Spanish transcription or NeMo Parakeet transducer transcription (`modelType = nemo_transducer`) + Silero VAD 512-sample windows, 16 kHz mono, VAD flush, auto-turn hooks.
- WAV output writer: PCM16 mono, correct RIFF header, accent-safe files, local `.wav` cache.
- `PodcastPlaybackService`: complete Media3 `MediaSessionService` background playback service.
- OLED dark Compose theme: canvas `#0B0D10`, elevated `#151921`, amber `#F59E0B`, emerald `#10B981`, off-white `#F3F4F6`; bottom-priority constants for Pixel 9 Pro XL thumb-zone layouts.

## Models are not bundled
No multi-GB model weights are placed in `assets/`, `res/`, or the APK. Put models in app `models/` or shared `Download/spanish_ai_models/`, or pick them with SAF.

Suggested shared folder:
```text
/sdcard/Download/spanish_ai_models/
  your-model.litertlm
  kokoro-multi-lang-v1_0/
    model.onnx
    voices.bin
    tokens.txt
    lexicon-es.txt
    lexicon-en.txt
    ...
  whisper-es/
    *-encoder.int8.onnx
    *-decoder.int8.onnx
    tokens.txt
  # or Parakeet:
  parakeet/
    encoder.int8.onnx
    decoder.int8.onnx
    joiner.int8.onnx
    tokens.txt
  silero_vad.onnx
```

Piper alternative under `piper-es/`:
```text
es_ES-davefx-medium.onnx
es_ES-davefx-medium.onnx.json
tokens.txt
espeak-ng-data/       # when supplied by the Piper package
lexicon-es.txt        # optional
```

## Build
```powershell
$env:JAVA_HOME="C:\Program Files\Android\Android Studio1\jbr"
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat testDebugUnitTest assembleDebug
```
On macOS/Linux:
```bash
./gradlew testDebugUnitTest assembleDebug
```
Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## 100% offline after model setup
Network is used **only** for optional initial model downloads (`INTERNET` + `ACCESS_NETWORK_STATE` in the manifest). After models are present: no cloud APIs, no remote servers, no telemetry, no network required for lessons, podcasts, or voice tutor. `networkSecurityConfig` disables cleartext; `MANAGE_EXTERNAL_STORAGE`, when granted, is only for scanning shared `Download/spanish_ai_models/`; SAF copying does not require it.

## Steps 3 & 4 implemented

### `Learn` tab
- `LessonRepository`, `LessonSession`, `LessonItem`
- `LessonPlanner`: **12 items, ~4–6 minutes, four escalating stages**
- **Stage 1:** blind active listening; auto-play; 1.0x; 0.75x slow; Replay; reveal Spanish + target highlight; reveal English; `Again` / `Hard` / `Good` / `Easy`; `Already Know (Skip)`
- **Stage 2:** shadowing; hold-to-speak local mic; `transcribeSamples`; accent/case/punctuation-normalized token diff; emerald matched; amber missed; red off; extra; Retry / Continue
- **Stage 3:** cloze recall; one key word or connector masked; speak answer or choose 1 of 3 local options; immediate correct/answer feedback
- **Stage 4:** `generateMicroResponseQuestion`; spoken answer; `generateTutorReply`; concise recast/feedback; `MistakeLogEntity`
- `FsrsScheduler.schedule`, `markAlreadyKnown`, `SentenceCardDao.markUsed`, `WordDao.update`
- `DailyMetricsRepository`: sessions, words mastered, listening seconds, speaking seconds
- Session Summary: items, words leveled up, mastered, listening/speaking, mistakes, already-known, elapsed, `Start Another 5-Min Session`
- `SentenceBufferScheduler`, `PodcastAutoScheduler` top-up

### `Podcasts` tab
- `PodcastRepository`, `PodcastViewModel`, `PodcastScreen`
- `LocalAiRuntime.generatePodcastScript`
- **12 most recently learned words** + known words; topic hint; focus-word IDs
- `PodcastRenderer`: **two-voice PCM16 WAV**, female + male local voices, `300ms` inter-segment silence
- **Exact sample-derived `startMs` / `endMs`; measured `durationMs`**; temporary per-segment WAV cleanup
- `PodcastEpisodeEntity` persistence; `knownRatioPercent`; rendered segments JSON
- `PodcastAutoWorker` + `PodcastAutoScheduler`: auto-generate when **10+ words advance**; `+ Generate Episode`; optional topic
- `PodcastPlayerController` → `PodcastPlaybackService`
- Media3 background + lock-screen `MediaSessionService`
- `0.8x / 1.0x / 1.2x`; `-10s`, Play/Pause, `+10s`
- **Auto-scrolling synchronized transcript**; active segment highlighting; per-segment English gloss
- **Tap-any-word lookup** pauses; local Room `rank` + English + accent-insensitive match; local-LLM `defineWord` for unknown words; example; `+ Add to Drills`
- `+ Add to Drills` resets/queues Room FSRS words, inserts unknown local words, requests sentence-audio buffering
- `decodePodcastSegments`, `activeSegmentIndex`, `WordLookupRepository`

### `Converse` tab (Step 5A — local voice tutor)
- `ConverseScreen`, `ConverseViewModel`, `ConverseSessionController` as the third bottom bar tab (`Learn | Podcasts | Converse`)
- **Voice-call UI state machine:** `Listening` → `Thinking Locally` → `Speaking` → `Paused`, animated waveform orb, reactive phase color (emerald/amber/blue/subtle)
- **Hands-free Silero VAD loop:** 16 kHz mic + `acceptVadWaveform` / `flushVad`; turns auto-finalize on natural speech pause
- **Tap-to-Interrupt / Push-to-Send** in the bottom thumb zone; cuts TTS mid-utterance or sends early
- **Subtitles hidden by default:** swipe-up expandable bottom drawer (`Show Subtitles`); live subtitles collapsed for ear-first practice; 1-tap `Replay Last Reply`
- **Vocabulary-constrained tutor:** `generateTutorReply(knownWords, focusWords, history)` — 1–2 Spanish sentences + optional gentle recast
- **Sentence-chunked TTS:** replies split at `.` `?` `!` boundaries; sentence #1 synthesizes/plays immediately while sentence #2 renders
- Recasts/phrasing tips persisted to `MistakeLogEntity` (`sourceScreen = "Converse"`)
- Scenario pills: `Everyday Errands`, `Travel & Food`, `Family & Weekend`, `Free Chat`
- `End Call` → **Call Summary + Mistake Review** sheet (turns, listening/speaking seconds, mistakes logged, elapsed)

### Mistake Review workflow (Step 5B)
- Top bar badge shows unresolved mistake count; opens `MistakeReviewSheet`
- Also reachable from `Learn` Session Summary and `Converse` Call Summary
- Row: `userSpokenText` → `correctedSpanishText` + `explanationShort`
- `Play Native Audio` (local TTS of the correction), `Practice in Drills` (extracts key words/chunks into Room with `dueAtEpochMs = 0`, unknown words inserted via local LLM `defineWord`), `Mark Resolved` (`MistakeLogDao`)
- `MistakeReviewRepository` + `MistakeDrillExtractor`

### Shared shell & ergonomics (Step 5C)
- `SpanishAcceleratorRoot`: consistent top bar across all three tabs — Daily Streak, `Words Mastered (X / 1,000)`, Unresolved Mistakes pill, `Offline Ready` / `Models Missing` Local AI badge
- `AudioFocusCoordinator`: Learn drills and Converse calls pause `PodcastPlaybackService`; mic/player released on stop, background (`ON_STOP`/`ON_PAUSE`), and dispose
- `ConverseTurnStateMachine`, `SentenceChunker`, `DailyStreakCalculator` unit tested
- OLED canvas `#0B0D10`, elevated `#151921`, amber `#F59E0B`, emerald `#10B981`, off-white `#F3F4F6`; all primary controls (`Replay`, `0.75x`, `Reveal`, `Hold to Speak`, FSRS, `Play/Pause`, `Interrupt/Mute`, `End Call`) in bottom 45%, ≥52 dp targets
- bottom bar `Learn`, `Podcasts`, `Converse`

### Visual & UX Polish Pass (flagship tactile studio)
- **Theme tokens:** stepped surface luminance (`CanvasBackground` `#0E1116`, `SurfaceContainerLow` `#151A22`, `SurfaceContainerHigh` `#1E2530`, `OutlineSubtle` white α=0.08 hairline borders), refined accents (`AccentPrimary` `#F59E0B` + glow α=0.14, `AccentSecondary` `#38BDF8` sky cyan for audio, `SuccessEmerald` `#10B981`), `TextPrimary` `#F4F6F9` / `TextSecondary` `#9CA3AF`, tabular-figure numbers (`tnum`) so timers/streaks/counters never jitter.
- **Edge-to-edge:** `MainActivity` enables edge-to-edge with transparent status/navigation bars; content draws behind the Pixel 9 Pro XL punch-hole and gesture pill with clean `windowInsetsPadding`.
- **Shared header & floating pill nav:** sleek single-row header (flame streak pill, mastery `X / 1,000` pill, unresolved-mistakes badge, emerald/amber offline status dot) + translucent floating bottom bar with smooth color transitions and ≥56 dp targets.
- **`Learn` tab:** hero audio card with animated multi-bar equalizer waveform that pulses while Spanish plays; English translation fades in smoothly on reveal; Spanish drill text at `25.sp` SemiBold with target words highlighted; FSRS rating buttons as tactile `56.dp` × `16.dp` radius pill row.
- **`Podcasts` tab:** vocabulary coverage badge (`i+1 88% known`) on episode cards; interactive scrubbable progress slider; `-10s` / glowing central `Play-Pause` / `+10s`; speed chips (`0.8x/1.0x/1.2x`); synchronized transcript with active-line highlight, dimmed inactive lines, dotted underlines on tappable words.
- **`Converse` tab:** layered glowing breathing orb shifting Sky Cyan (`Listening`) → Warm Amber (`Thinking`) → Emerald (`Speaking`); subtitles hidden by default in swipe-up drawer.
- **`Model Setup`:** technical file paths / RAM stats hidden behind a collapsible "Technical Details & Paths" section; clean human-friendly model cards up front.
- All business logic, Room schemas, `FsrsScheduler`, `LocalAiRuntime`, `ModelDownloadManager`, `PodcastPlaybackService`, and unit tests are untouched.

### Automatic offline model detection & download (Step 6)
- `AndroidManifest.xml`: `INTERNET` + `ACCESS_NETWORK_STATE` added **for model downloads only**; `usesCleartextTraffic="false"` retained; all inference/FSRS/TTS/ASR/LLM remains 100% local after models are present
- `ModelDownloadManager` + `ModelStorageManager.rescan()` detect installed models in `getExternalFilesDir("models")` and `/sdcard/Download/spanish_ai_models/` (plus SAF imports) on launch and in Model Setup
- `ModelManifest` / `ModelAssetSpec` per slot: `LLM_LITERTLM`, `TTS_SPANISH`, `ASR_SPEECH`, `VAD_SILERO` — expected filenames/layouts, `ModelSourcesConfig` HTTPS URLs (one place to edit), expected byte size, optional SHA-256
- **Check-before-download:** never re-downloads a present, valid model
- Resumable pipeline: staging `.part` files under `models/.downloads`, 32 KB streaming buffers, HTTP `Range` resume, size + SHA-256 verification, `.zip` / `.tar.bz2` extraction, atomic move into `models/<slot>/`, staging cleanup
- Model Setup UI: per-slot **Download** button alongside SAF pickers, `Download All Missing`, per-slot progress bars (MB, %, Wi-Fi/cellular indicator, status), Pause/Resume/Cancel, error + Retry
- After completion: auto `rescan()` and `LocalAiRuntime` warm-up on `Dispatchers.IO.limitedParallelism(1)`

### Verification
- `./gradlew testDebugUnitTest assembleDebug` → **BUILD SUCCESSFUL**, **63 tests, 0 failures**
- Coverage: FSRS-4.5 scheduling, JSON payload stripping/retry, lexicon seed validation, sentence chunking, VAD turn state machine, cloze generation/validation, shadowing diff, two-voice PCM16 rendering + exact sample timestamps, daily streak, mistake-log resolution, model manifest missing-slot detection, HTTP `Range` headers, content-range parsing, atomic staging + path-traversal rejection, SHA-256 verification
- APK: `app/build/outputs/apk/debug/app-debug.apk`

Remaining manual device steps: install the debug APK on the Pixel 9 Pro XL, grant RECORD_AUDIO, run First-Run Model Setup (Detect → Download missing models via SAF or HTTPS), verify offline-only behavior with airplane mode on, and exercise Learn → Podcasts → Converse end-to-end.

All runtime inference/audio rendering remains local; no cloud APIs or remote servers are used for learning. Network is used exclusively for optional initial model downloads.
