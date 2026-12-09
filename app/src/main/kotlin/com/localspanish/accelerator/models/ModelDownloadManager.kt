package com.localspanish.accelerator.models

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.ui.safeCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

enum class ModelAssetSlot(val title: String, val kind: ModelKind) {
    LLM_LITERTLM("Quantized LiteRT-LM LLM", ModelKind.LLM),
    TTS_SPANISH("Spanish neural TTS", ModelKind.TTS),
    ASR_SPEECH("Offline speech recognition", ModelKind.ASR),
    VAD_SILERO("Silero VAD", ModelKind.VAD);

    companion object {
        fun forKind(kind: ModelKind): ModelAssetSlot = entries.first { it.kind == kind }
    }
}

enum class ModelArchiveType { NONE, ZIP, TAR_BZ2 }

data class ModelDownloadSource(
    val url: String,
    val targetFileName: String? = null,
    val expectedBytes: Long? = null,
    val sha256: String? = null,
    val archiveType: ModelArchiveType = ModelArchiveType.NONE,
    val archiveRootToStrip: String? = null
) {
    init {
        require(url.startsWith("https://")) { "Only HTTPS model downloads are allowed: $url" }
        require(expectedBytes == null || expectedBytes > 0) { "expectedBytes must be positive" }
        // Blank hashes mean "no published checksum"; verify SHA-256 only when configured.
        require(sha256.isNullOrBlank() || sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "SHA-256 must be blank or 64 hex chars" }
    }
}

data class ModelAssetSpec(
    val slot: ModelAssetSlot,
    val expectedLocalFileNames: List<String>,
    val expectedLocalDirectoryLayouts: List<String>,
    val sources: List<ModelDownloadSource>,
    val targetSubdirectory: String
) {
    init { require(sources.isNotEmpty()) { "At least one HTTPS source is required for ${slot.name}" } }
}

/** First-class LLM download choices. Each preset has a distinct file; any preset can be downloaded and selected independently. */
enum class LlmModelPreset(
    val id: String,
    val title: String,
    val description: String,
    val source: ModelDownloadSource
) {
    GEMMA3_270M_ULTRA_LITE(
        id = "gemma3-270m-it-q8.litertlm",
        title = "Gemma 3 270M · Ultra-Lite",
        description = "~304 MB quantized LiteRT-LM for the fastest low-memory replies; smallest quality trade-off.",
        source = ModelDownloadSource(
            url = "https://huggingface.co/litert-community/gemma-3-270m-it/resolve/main/gemma3-270m-it-q8.litertlm",
            targetFileName = "gemma3-270m-it-q8.litertlm",
            expectedBytes = 304_005_120L
        )
    ),
    QWEN3_0_6B_FAST(
        id = "qwen3-0.6b-fast",
        title = "Qwen 3 0.6B · Ultra-Fast",
        description = "~614 MB quantized LiteRT-LM for the fastest Tensor G4 replies; lowest memory + disk.",
        source = ModelDownloadSource(
            url = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            targetFileName = "Qwen3-0.6B.litertlm",
            expectedBytes = 613_722_264L,
            sha256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"
        )
    ),
    QWEN2_5_1_5B_BALANCED(
        id = "qwen2.5-1.5b-balanced-fast",
        title = "Qwen 2.5 1.5B · Balanced",
        description = "~1.60 GB quantized LiteRT-LM; better quality while remaining fast; no gated license.",
        source = ModelDownloadSource(
            url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            targetFileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            expectedBytes = 1_598_556_720L,
            sha256 = "82968d0a6c3872cf016fdbcfc591571605f4c7fd2b0f64d2533df502cc6596b3"
        )
    ),
    GEMMA4_E2B_QUALITY(
        id = "gemma4-e2b-quality",
        title = "Gemma 4 E2B · Quality",
        description = "~2.59 GB quantized LiteRT-LM for richer replies when memory + download size are acceptable.",
        source = ModelDownloadSource(
            url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            targetFileName = "gemma-4-E2B-it.litertlm",
            expectedBytes = 2_588_147_712L,
            sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
        )
    );

    companion object { val DEFAULT = QWEN3_0_6B_FAST }
}

object ModelSourcesConfig {
    // All URLs are in one place; no URLs are embedded in UI or inference code.
    val LLM_LITERTLM = LlmModelPreset.entries.map { it.source }

    val KOKORO_SPANISH = ModelDownloadSource(
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
        expectedBytes = 349_886_476L,
        archiveType = ModelArchiveType.TAR_BZ2
    )

    val PIPER_SPANISH = ModelDownloadSource(
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_ES-davefx-medium.tar.bz2",
        expectedBytes = 67_184_952L,
        archiveType = ModelArchiveType.TAR_BZ2
    )

    val TTS_SPANISH = listOf(KOKORO_SPANISH, PIPER_SPANISH)

    val ASR_SPEECH = listOf(
        ModelDownloadSource(
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            expectedBytes = 487_211_443L,
            archiveType = ModelArchiveType.TAR_BZ2
        )
    )

    val VAD_SILERO = listOf(
        ModelDownloadSource(
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            targetFileName = "silero_vad.onnx",
            expectedBytes = 643_854L,
            sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
        )
    )
}

object ModelManifest {
    val ASSETS: List<ModelAssetSpec> = listOf(
        ModelAssetSpec(
            slot = ModelAssetSlot.LLM_LITERTLM,
            expectedLocalFileNames = listOf("*.litertlm"),
            expectedLocalDirectoryLayouts = listOf("models/*.litertlm", "Download/spanish_ai_models/*.litertlm", "models/llm/*.litertlm"),
            sources = ModelSourcesConfig.LLM_LITERTLM,
            targetSubdirectory = "llm"
        ),
        ModelAssetSpec(
            slot = ModelAssetSlot.TTS_SPANISH,
            expectedLocalFileNames = listOf("kokoro-multi-lang-v1_0/model.onnx", "kokoro-multi-lang-v1_0/voices.bin", "kokoro-multi-lang-v1_0/tokens.txt", "vits-piper-es_ES-davefx-medium/*.onnx"),
            expectedLocalDirectoryLayouts = listOf("kokoro-multi-lang-v1_0/", "vits-piper-es_ES-davefx-medium/", "kokoro-multi-lang-v1_0/lexicon-es.txt", "piper/es_ES-davefx-medium.onnx"),
            sources = ModelSourcesConfig.TTS_SPANISH,
            targetSubdirectory = "tts_spanish"
        ),
        ModelAssetSpec(
            slot = ModelAssetSlot.ASR_SPEECH,
            expectedLocalFileNames = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt", "*-encoder*.onnx", "*-decoder*.onnx"),
            expectedLocalDirectoryLayouts = listOf("sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/", "whisper-es/encoder.int8.onnx + decoder.int8.onnx + tokens.txt"),
            sources = ModelSourcesConfig.ASR_SPEECH,
            targetSubdirectory = "asr_speech"
        ),
        ModelAssetSpec(
            slot = ModelAssetSlot.VAD_SILERO,
            expectedLocalFileNames = listOf("silero_vad.onnx"),
            expectedLocalDirectoryLayouts = listOf("silero_vad.onnx", "models/vad/silero_vad.onnx"),
            sources = ModelSourcesConfig.VAD_SILERO,
            targetSubdirectory = "vad"
        )
    )

    fun missingSlots(scanResults: List<ModelSlot>): List<ModelAssetSpec> {
        val readyKinds = scanResults.filter { it.ready }.map { it.kind }.toSet()
        return ASSETS.filterNot { it.slot.kind in readyKinds }
    }

    fun find(slot: ModelAssetSlot): ModelAssetSpec = ASSETS.first { it.slot == slot }
}

enum class ModelDownloadStatus(val label: String) {
    CHECKING("Checking local files..."),
    READY("Ready"),
    MISSING("Missing"),
    DOWNLOADING("Downloading..."),
    VERIFYING_EXTRACTING("Verifying & extracting..."),
    PAUSED("Paused"),
    CANCELLED("Cancelled"),
    ERROR("Error")
}

enum class NetworkType(val label: String) { WIFI("Wi-Fi"), CELLULAR("Cellular"), OFFLINE("Offline"), OTHER("Other"), UNKNOWN("Unknown") }

data class ModelDownloadProgress(
    val slot: ModelAssetSlot,
    val status: ModelDownloadStatus = ModelDownloadStatus.MISSING,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val sourceUrl: String? = null,
    val message: String = ""
) {
    val percentage: Int?
        get() = totalBytes?.takeIf { it > 0 }?.let { total ->
            ((downloadedBytes.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        }
    val downloadedMb: Double get() = downloadedBytes / (1024.0 * 1024.0)
    val totalMb: Double? get() = totalBytes?.let { it / (1024.0 * 1024.0) }
}

data class ModelDownloadState(
    val perSlot: Map<ModelAssetSlot, ModelDownloadProgress> = ModelAssetSlot.entries.associateWith { ModelDownloadProgress(it) },
    val overallProgressPercent: Int = 0,
    val networkType: NetworkType = NetworkType.UNKNOWN,
    val message: String = "Checking local files...",
    val scanRevision: Int = 0
)

class ModelDownloadManager(
    private val context: Context,
    private val modelStorageManager: ModelStorageManager,
    private val warmUpRuntime: suspend () -> Unit = {},
    private val resetAiRuntime: suspend () -> Unit = {},
    private val httpScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val _state = MutableStateFlow(ModelDownloadState())
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    private val appContext = context.applicationContext
    private val downloadsDir: File get() = modelStorageManager.appModelsDir.resolve(".downloads").apply { mkdirs() }

    val coroutineExceptionHandler: CoroutineExceptionHandler = safeCoroutineExceptionHandler(
        context = appContext,
        tag = "ModelDownloadManager"
    ) { message -> _state.update { it.copy(message = message) } }

    @Volatile private var currentJob: Job? = null
    @Volatile private var pauseRequested = false
    @Volatile private var cancelRequested = false
    @Volatile private var activeConnection: HttpURLConnection? = null
    @Volatile private var llmPreset: LlmModelPreset = LlmModelPreset.DEFAULT
    private var sessionTargets: Set<ModelAssetSlot> = emptySet()

    init { llmPreset = restorePersistedLlmPreset() }

    private fun restorePersistedLlmPreset(): LlmModelPreset {
        val selectedId = modelStorageManager.selectedLlmPresetId()
        val preferredFile = modelStorageManager.preferredLlmModelFile()
        return LlmModelPreset.entries.firstOrNull { it.id == selectedId }
            ?: LlmModelPreset.entries.firstOrNull { it.source.targetFileName.equals(preferredFile, ignoreCase = true) }
            ?: LlmModelPreset.DEFAULT
    }

    fun setLlmPreset(preset: LlmModelPreset) {
        llmPreset = preset
        modelStorageManager.setPreferredLlmModel(preset.source.targetFileName)
        modelStorageManager.setSelectedLlmPresetId(preset.id)
        reloadAiForModelSwitch()
    }

    fun retryNativeSherpaTts() {
        modelStorageManager.setBypassNativeSherpaTts(false)
        reloadAiForModelSwitch()
    }

    /** Delete any permitted downloaded file/folder inside recognized model roots; never touches paths outside them. */
    suspend fun deleteStorageEntry(filePath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val target = runCatching { File(filePath).canonicalFile }.getOrNull()
            val targetPath = target?.absolutePath
            val activeLlmBefore = modelStorageManager.findLlmModel()
            val activePathBefore = activeLlmBefore?.canonicalPath
            val installedLlmBefore = modelStorageManager.listInstalledLlmModels()
            val preferredLlmBefore = modelStorageManager.preferredLlmModelFile()?.takeIf { it.isNotBlank() }

            val activeModelRemoved = activePathBefore != null && targetPath != null && (
                activePathBefore == targetPath || activePathBefore.startsWith(targetPath + File.separator)
                )
            val preferredWasInstalled = preferredLlmBefore != null && installedLlmBefore.any { it.name.equals(preferredLlmBefore, ignoreCase = true) }

            val targetName = target?.name.orEmpty()
            val deleted = if (targetName.endsWith(".litertlm", ignoreCase = true)) {
                modelStorageManager.deleteModelFile(filePath)
            } else {
                modelStorageManager.deleteStorageEntry(filePath)
            }
            if (deleted) {
                val needsModelReselection = activeModelRemoved ||
                    (preferredWasInstalled && preferredLlmBefore != null &&
                        !modelStorageManager.listInstalledLlmModels().any { it.name.equals(preferredLlmBefore, ignoreCase = true) })
                scheduleRuntimeRecovery(needsModelReselection)
            }
            deleted
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            _state.update { it.copy(message = "Delete failed safely; retry.") }
            com.localspanish.accelerator.domain.ai.CrashLog.init(appContext).record(t, "ModelDownloadManager.deleteStorageEntry")
            false
        }
    }

    private fun scheduleRuntimeRecovery(needsModelReselection: Boolean) {
        httpScope.launch(coroutineExceptionHandler) {
            if (needsModelReselection) {
                val remaining = modelStorageManager.findLlmModel()
                if (remaining != null) {
                    val remainingPreset = LlmModelPreset.entries.firstOrNull {
                        it.source.targetFileName.equals(remaining.name, ignoreCase = true)
                    }
                    modelStorageManager.setPreferredLlmModel(remaining.name)
                    modelStorageManager.setSelectedLlmPresetId(remainingPreset?.id)
                    if (remainingPreset != null) llmPreset = remainingPreset
                } else {
                    modelStorageManager.setPreferredLlmModel(null)
                    modelStorageManager.setSelectedLlmPresetId(null)
                    llmPreset = LlmModelPreset.DEFAULT
                }
            }

            resetAiRuntime() // active model may have been removed; force clean rebind/reset
            checkLocalModels()
            if (modelStorageManager.findLlmModel() != null) warmUpRuntime()
        }
    }

    /** Per-preset removal; removes matching `.part`, resets `:ai`, rescans, reselects, and warms up when possible. */
    suspend fun deleteLlmPreset(presetId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val preset = LlmModelPreset.entries.firstOrNull { it.id == presetId } ?: return@withContext false
            val targetName = preset.source.targetFileName.orEmpty()
            val activeName = modelStorageManager.preferredLlmModelFile()?.takeIf { it.isNotBlank() }
            val activePath = modelStorageManager.findLlmModel()?.canonicalPath
            val matchingCopies = modelStorageManager.listInstalledLlmModelCopies(targetName)
            val matchingPaths = matchingCopies.mapNotNull { runCatching { it.canonicalPath }.getOrNull() }

            val activeModelRemoved = activeName?.equals(targetName, ignoreCase = true) == true ||
                activePath?.let { active ->
                    matchingPaths.any { it == active } ||
                        matchingPaths.any { matching -> active.startsWith(matching + File.separator) }
                } == true

            val deleted = modelStorageManager.deleteLlmPreset(presetId)
            if (deleted) scheduleRuntimeRecovery(needsModelReselection = activeModelRemoved || activeName?.equals(targetName, ignoreCase = true) == true || activeName == null)
            deleted
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            _state.update { it.copy(message = "Delete failed safely; retry.") }
            com.localspanish.accelerator.domain.ai.CrashLog.init(appContext).record(t, "ModelDownloadManager.deleteLlmPreset")
            false
        }
    }

    fun installedLlmPresetSizeBytes(preset: LlmModelPreset): Long {
        val targetName = preset.source.targetFileName.orEmpty()
        return modelStorageManager.listInstalledLlmModelCopies(targetName).sumOf { file ->
            runCatching { file.length() }.getOrDefault(0L).coerceAtLeast(0L)
        }
    }

    /** `Download & Switch` / `Switch Active`: works whether or not another LLM is already ready. */
    fun downloadAndSwitchLlmPreset(preset: LlmModelPreset) {
        setLlmPreset(preset)
        if (modelStorageManager.isLlmModelInstalled(preset.source.targetFileName.orEmpty())) return
        if (currentJob?.isActive == true) return
        cancelRequested = false
        pauseRequested = false
        httpScope.launch(coroutineExceptionHandler) {
            downloadSlot(
                ModelManifest.find(ModelAssetSlot.LLM_LITERTLM).copy(sources = listOf(preset.source)),
                forceSlotCheck = true
            )
            rescanAndWarmUpIfReady()
        }.also { currentJob = it }
    }

    fun currentLlmPreset(): LlmModelPreset = llmPreset

    fun isLlmPresetDownloaded(preset: LlmModelPreset): Boolean =
        modelStorageManager.isLlmModelInstalled(preset.source.targetFileName.orEmpty())

    private fun reloadAiForModelSwitch() {
        httpScope.launch(coroutineExceptionHandler) {
            resetAiRuntime()
            warmUpRuntime()
        }
    }

    suspend fun checkLocalModels(): List<ModelAssetSpec> {
        setPhaseForAll(ModelDownloadStatus.CHECKING, "Checking local files...")
        val scanned = modelStorageManager.rescan()
        val missing = ModelManifest.missingSlots(scanned)
        val readySlots = ModelAssetSlot.entries.filterNot { it in missing.map { m -> m.slot }.toSet() }

        _state.update { current ->
            val progress = current.perSlot.toMutableMap()
            for (slot in ModelAssetSlot.entries) {
                progress[slot] = ModelDownloadProgress(
                    slot = slot,
                    status = if (slot in readySlots) ModelDownloadStatus.READY else ModelDownloadStatus.MISSING,
                    message = if (slot in readySlots) "Found valid local files" else "No valid local files found"
                )
            }
            current.copy(perSlot = progress, scanRevision = current.scanRevision + 1, networkType = currentNetworkType()).withOverall(missing.map { it.slot }.toSet())
        }
        return missing
    }

    fun startDownloadAllMissing() = startDownloadMissingSlots()

    fun startDownloadMissing() = startDownloadMissingSlots()

    fun startDownloadMissingKind(kind: ModelKind) = startDownloadMissingSlots(setOf(ModelAssetSlot.forKind(kind)))

    fun startDownloadMissingSlot(slot: ModelAssetSlot) = startDownloadMissingSlots(setOf(slot))

    /** Explicitly choose the smaller Piper voice pack, even when Kokoro is already ready. */
    fun startDownloadPiperTts() {
        if (currentJob?.isActive == true) return
        cancelRequested = false
        pauseRequested = false
        modelStorageManager.setPreferPiper(true)
        val piperSpec = ModelManifest.find(ModelAssetSlot.TTS_SPANISH).copy(sources = listOf(ModelSourcesConfig.PIPER_SPANISH))
        httpScope.launch(coroutineExceptionHandler) {
            downloadSlot(piperSpec, forceSlotCheck = true)
            rescanAndWarmUpIfReady()
        }.also { currentJob = it }
    }

    fun startDownloadMissingSlots(targetSlots: Set<ModelAssetSlot>? = null) {
        if (currentJob?.isActive == true) return
        cancelRequested = false
        pauseRequested = false
        httpScope.launch(coroutineExceptionHandler) {
            checkAndDownloadMissing(targetSlots)
        }.also { currentJob = it }
    }

    suspend fun checkAndDownloadMissing(targetSlots: Set<ModelAssetSlot>? = null): Boolean {
        val scanned = modelStorageManager.rescan()
        val allMissing = ModelManifest.missingSlots(scanned)
        val requested = targetSlots
        val missing = if (requested == null) allMissing else allMissing.filter { it.slot in requested }

        sessionTargets = missing.map { it.slot }.toSet()

        // Check-before-download: never re-download slots already present anywhere recognized.
        val readyKinds = scanned.filter { it.ready }.map { it.kind }.toSet()
        val filteredMissing = missing.filterNot { it.slot.kind in readyKinds }

        if (filteredMissing.isEmpty()) {
            rescanAndWarmUpIfReady()
            return true
        }

        sessionTargets = filteredMissing.map { it.slot }.toSet()
        _state.update { it.copy(message = "${filteredMissing.size} model slot(s) missing; downloading only missing local models.").withOverall(sessionTargets) }

        for (spec in filteredMissing) {
            if (cancelRequested) throw CancellationException("Model download cancelled")
            if (pauseRequested) {
                markPaused(spec.slot)
                return false
            }
            val downloaded = downloadSlot(spec)
            if (!downloaded) return false
        }

        rescanAndWarmUpIfReady()
        return true
    }

    fun startDownloadMissingSlotNamed(slotName: String) {
        val slot = ModelAssetSlot.entries.firstOrNull { it.name == slotName || it.kind.name == slotName } ?: return
        startDownloadMissingSlot(slot)
    }

    fun pause() {
        pauseRequested = true
        activeConnection?.disconnect()
        _state.update { current ->
            val updated = current.perSlot.mapValues { (_, progress) ->
                if (progress.status == ModelDownloadStatus.DOWNLOADING || progress.status == ModelDownloadStatus.VERIFYING_EXTRACTING) progress.copy(status = ModelDownloadStatus.PAUSED, message = "Paused; partial .part files can resume with HTTP Range") else progress
            }
            current.copy(perSlot = updated, message = "Paused").withOverall(sessionTargets)
        }
    }

    fun resume() {
        if (currentJob?.isActive == true) {
            pauseRequested = false
            return
        }
        pauseRequested = false
        cancelRequested = false
        startDownloadMissingSlots(sessionTargets.ifEmpty { null })
    }

    fun cancel() {
        cancelRequested = true
        pauseRequested = false
        activeConnection?.disconnect()
        currentJob?.cancel()
        currentJob = null
        cleanupDownloadStaging()
        _state.update { current ->
            val updated = current.perSlot.mapValues { (_, progress) ->
                if (progress.status == ModelDownloadStatus.DOWNLOADING || progress.status == ModelDownloadStatus.VERIFYING_EXTRACTING || progress.status == ModelDownloadStatus.PAUSED) {
                    progress.copy(status = ModelDownloadStatus.CANCELLED, message = "Cancelled; staging cleaned up")
                } else progress
            }
            current.copy(perSlot = updated, message = "Cancelled").withOverall(sessionTargets)
        }
    }

    fun retry() {
        cancelRequested = false
        pauseRequested = false
        startDownloadMissingSlots(sessionTargets.ifEmpty { null })
    }

    fun rescan() {
        httpScope.launch(coroutineExceptionHandler) { checkLocalModels() }
    }

    private suspend fun rescanAndWarmUpIfReady() {
        val scanned = modelStorageManager.rescan()
        val ready = scanned.all { it.ready }
        _state.update { current ->
            val updated = current.perSlot.toMutableMap()
            for (slot in ModelAssetSlot.entries) {
                val readySlot = scanned.any { it.kind == slot.kind && it.ready }
                updated[slot] = ModelDownloadProgress(slot, if (readySlot) ModelDownloadStatus.READY else ModelDownloadStatus.MISSING, message = if (readySlot) "Ready" else "Missing")
            }
            current.copy(perSlot = updated, scanRevision = current.scanRevision + 1, message = if (ready) "All offline models ready; warming up local AI runtime." else "Some model slots are still missing.").withOverall(emptySet())
        }
        if (ready) warmUpRuntime()
    }

    private suspend fun downloadSlot(spec: ModelAssetSpec, forceSlotCheck: Boolean = false): Boolean {
        val slot = spec.slot
        val targetDir = modelStorageManager.appModelsDir.resolve(spec.targetSubdirectory).apply { mkdirs() }
        var lastFailure: Throwable? = null

        val sources = if (slot == ModelAssetSlot.LLM_LITERTLM) {
            listOf(llmPreset.source)
        } else {
            spec.sources
        }

        for (source in sources) {
            if (cancelRequested) throw CancellationException("Model download cancelled")
            if (pauseRequested) {
                markPaused(slot)
                return false
            }

            // Check-before-download again for multi-source slots unless the
            // caller explicitly requests an additional local voice pack.
            if (!forceSlotCheck && modelStorageManager.scanModelSlots().firstOrNull { it.kind == slot.kind }?.ready == true) return true

            setProgress(slot, ModelDownloadStatus.DOWNLOADING, source.url, "Connecting; checking local files first...")
            try {
                downloadSource(source, slot, targetDir)
                setProgress(slot, ModelDownloadStatus.READY, source.url, "Ready", downloadedBytes = progressFor(slot).downloadedBytes, totalBytes = progressFor(slot).totalBytes)
                return true
            } catch (paused: DownloadPausedException) {
                markPaused(slot)
                return false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                lastFailure = t
                if (cancelRequested) throw CancellationException("Model download cancelled", t)
                if (pauseRequested) {
                    markPaused(slot)
                    return false
                }
                setProgress(slot, ModelDownloadStatus.ERROR, source.url, t.message ?: t::class.java.simpleName)
            }
        }

        setProgress(slot, ModelDownloadStatus.ERROR, message = lastFailure?.message ?: "No source succeeded")
        return false
    }

    private suspend fun downloadSource(source: ModelDownloadSource, slot: ModelAssetSlot, targetDir: File) {
        val sourceFileName = source.url.substringAfterLast('/').ifBlank { slot.name.lowercase() + ".bin" }
        val partFile = File(downloadsDir, "$sourceFileName.part")
        val stagingRoot = File(downloadsDir, "staging_${UUID.randomUUID()}")
        stagingRoot.mkdirs()
        partFile.parentFile?.mkdirs()

        try {
            downloadToPartFile(source, slot, partFile)
            if (cancelRequested) throw CancellationException("Model download cancelled")

            setProgress(slot, ModelDownloadStatus.VERIFYING_EXTRACTING, source.url, "Verifying size/checksum...", partFile.length(), source.expectedBytes?.toLong())

            // Never move an HTML error page into model storage. Also reject tiny
            // failed payloads for native LLM models; verified model files are much larger.
            val downloadedPrefix = readSmallTextPrefix(partFile, 512).trimStart().lowercase()
            check(!downloadedPrefix.startsWith("<html") && !downloadedPrefix.startsWith("<!doctype")) {
                "Downloaded HTML error response, not a model, from ${source.url}"
            }
            if (slot == ModelAssetSlot.LLM_LITERTLM) {
                check(partFile.length() >= 10L * 1024L * 1024L) {
                    "Downloaded LLM payload is < 10 MB or truncated: ${partFile.length()} bytes from ${source.url}"
                }
            }

            source.expectedBytes?.let { expected ->
                val actual = partFile.length()
                check(actual == expected) { "Size mismatch: expected $expected bytes, got $actual" }
            }
            source.sha256?.takeIf { it.isNotBlank() }?.let { expectedHash ->
                val actualHash = sha256Hex(partFile)
                check(actualHash.equals(expectedHash, ignoreCase = true)) { "SHA-256 mismatch: expected $expectedHash, got $actualHash" }
            }

            when (source.archiveType) {
                ModelArchiveType.NONE -> {
                    val destinationName = source.targetFileName ?: sourceFileName
                    val destination = File(targetDir, sanitizeFileName(destinationName))
                    atomicMoveReplacing(partFile, destination)
                }
                ModelArchiveType.ZIP -> {
                    setProgress(slot, ModelDownloadStatus.VERIFYING_EXTRACTING, source.url, "Extracting ZIP...", partFile.length(), source.expectedBytes?.toLong())
                    val extractedRoot = File(stagingRoot, "extracted").apply { mkdirs() }
                    extractZipSafely(partFile, extractedRoot)
                    mergeExtractedContents(extractedRoot, targetDir, source.archiveRootToStrip)
                    partFile.delete()
                }
                ModelArchiveType.TAR_BZ2 -> {
                    setProgress(slot, ModelDownloadStatus.VERIFYING_EXTRACTING, source.url, "Extracting tar.bz2...", partFile.length(), source.expectedBytes?.toLong())
                    val extractedRoot = File(stagingRoot, "extracted").apply { mkdirs() }
                    extractTarBz2Safely(partFile, extractedRoot)
                    mergeExtractedContents(extractedRoot, targetDir, source.archiveRootToStrip)
                    partFile.delete()
                }
            }
        } finally {
            stagingRoot.deleteRecursively()
            activeConnection = null
        }
    }

    private suspend fun downloadToPartFile(source: ModelDownloadSource, slot: ModelAssetSlot, partFile: File) {
        val existingBytes = if (partFile.isFile) partFile.length() else 0L
        val rangeHeader = rangeHeaderFor(existingBytes)
        val connection = openHttpsWithRedirects(source.url, rangeHeader)
        activeConnection = connection

        try {
            val responseCode = connection.responseCode
            if (responseCode == 416 && existingBytes > 0L) {
                // If server says range cannot be satisfied, restart once from byte zero.
                connection.disconnect()
                partFile.delete()
                downloadToPartFile(source, slot, partFile)
                return
            }
            val actualUrl = connection.url?.toString() ?: source.url
            if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED || responseCode == HttpURLConnection.HTTP_FORBIDDEN || responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                throw IOException("HTTP $responseCode for $actualUrl (requested ${source.url})")
            }
            if (responseCode !in 200..299) throw IOException("HTTP $responseCode for $actualUrl (requested ${source.url})")

            val append = shouldAppendResume(existingBytes, responseCode)
            if (existingBytes > 0 && !append) partFile.delete()
            val startingBytes = if (append) existingBytes else 0L
            val responseLength = connection.contentLengthLong.takeIf { it >= 0 }
            val contentRangeTotal = parseContentRangeTotal(connection.getHeaderField("Content-Range"))
            val totalBytes = contentRangeTotal
                ?: responseLength?.let { if (append) startingBytes + it else it }
                ?: source.expectedBytes
            var downloadedBytes = startingBytes
            var networkType = currentNetworkType()

            setProgress(slot, ModelDownloadStatus.DOWNLOADING, source.url, if (append) "Resuming with HTTP Range..." else "Downloading...", downloadedBytes, totalBytes)

            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(partFile, append)).use { output ->
                    val buffer = ByteArray(32 * 1024) // resumable streaming; no giant in-memory model reads
                    while (true) {
                        if (cancelRequested) throw CancellationException("Model download cancelled")
                        if (pauseRequested) throw DownloadPausedException()

                        val read = try { input.read(buffer) } catch (io: IOException) {
                            if (pauseRequested || cancelRequested) {
                                if (pauseRequested) throw DownloadPausedException()
                                throw CancellationException("Model download cancelled", io)
                            }
                            throw io
                        }
                        if (read == -1) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (downloadedBytes % (1024L * 1024L) < read) networkType = currentNetworkType()
                        emitProgress(slot, source.url, downloadedBytes, totalBytes, networkType, "Downloading...")
                    }
                    output.flush()
                }
            }
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    private fun setProgress(
        slot: ModelAssetSlot,
        status: ModelDownloadStatus,
        sourceUrl: String? = progressFor(slot).sourceUrl,
        message: String,
        downloadedBytes: Long = progressFor(slot).downloadedBytes,
        totalBytes: Long? = progressFor(slot).totalBytes
    ) {
        _state.update { current ->
            val perSlot = current.perSlot.toMutableMap()
            perSlot[slot] = ModelDownloadProgress(slot, status, downloadedBytes, totalBytes, sourceUrl, message)
            current.copy(perSlot = perSlot, message = message, networkType = currentNetworkType()).withOverall(sessionTargets)
        }
    }

    private fun emitProgress(slot: ModelAssetSlot, sourceUrl: String, downloadedBytes: Long, totalBytes: Long?, networkType: NetworkType, message: String) {
        _state.update { current ->
            val perSlot = current.perSlot.toMutableMap()
            perSlot[slot] = ModelDownloadProgress(slot, ModelDownloadStatus.DOWNLOADING, downloadedBytes, totalBytes, sourceUrl, message)
            current.copy(perSlot = perSlot, message = message, networkType = networkType).withOverall(sessionTargets)
        }
    }

    private fun progressFor(slot: ModelAssetSlot): ModelDownloadProgress = _state.value.perSlot[slot] ?: ModelDownloadProgress(slot)

    private fun markPaused(slot: ModelAssetSlot) = setProgress(slot, ModelDownloadStatus.PAUSED, message = "Paused; partial staging kept for resume")

    private fun setPhaseForAll(status: ModelDownloadStatus, message: String) {
        _state.update { current ->
            current.copy(perSlot = current.perSlot.mapValues { (slot, _) -> ModelDownloadProgress(slot, status, message = message) }, message = message, networkType = currentNetworkType())
        }
    }

    private fun ModelDownloadState.withOverall(targets: Set<ModelAssetSlot>): ModelDownloadState {
        val effectiveTargets = if (sessionTargets.isNotEmpty()) sessionTargets else targets
        if (effectiveTargets.isEmpty()) return copy(overallProgressPercent = perSlot.values.count { it.status == ModelDownloadStatus.READY } * 100 / ModelAssetSlot.entries.size)
        val total = effectiveTargets.sumOf { slot ->
            val progress = perSlot[slot]
            when (progress?.status) {
                ModelDownloadStatus.READY -> 100
                ModelDownloadStatus.DOWNLOADING -> progress.percentage ?: 0
                ModelDownloadStatus.VERIFYING_EXTRACTING -> progress.percentage ?: 99
                ModelDownloadStatus.PAUSED -> progress.percentage ?: 0
                ModelDownloadStatus.ERROR -> progress.percentage ?: 0
                else -> 0
            }
        }
        return copy(overallProgressPercent = (total / effectiveTargets.size).coerceIn(0, 100))
    }

    private fun currentNetworkType(): NetworkType {
        val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return NetworkType.UNKNOWN
        val active = connectivity.activeNetwork ?: return NetworkType.OFFLINE
        val capabilities = connectivity.getNetworkCapabilities(active) ?: return NetworkType.UNKNOWN
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkType.OFFLINE
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.CELLULAR
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.OTHER
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkType.OTHER
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> NetworkType.OTHER
            else -> NetworkType.OTHER
        }
    }

    private fun cleanupDownloadStaging() {
        val dir = downloadsDir
        if (!dir.isDirectory) return
        for (child in dir.listFiles().orEmpty()) {
            if (child.name.endsWith(".part") || child.name.startsWith("staging_")) child.deleteRecursively()
        }
    }

    private class DownloadPausedException : Exception()
}

fun rangeHeaderFor(existingBytes: Long): String? = if (existingBytes > 0L) "bytes=$existingBytes-" else null

fun shouldAppendResume(existingBytes: Long, responseCode: Int): Boolean =
    existingBytes > 0L && responseCode == HttpURLConnection.HTTP_PARTIAL

fun parseContentRangeTotal(contentRange: String?): Long? {
    if (contentRange.isNullOrBlank()) return null
    val match = Regex("bytes\\s+\\d+-\\d+/(\\d+|\\*)", RegexOption.IGNORE_CASE).find(contentRange) ?: return null
    val total = match.groupValues[1]
    return total.toLongOrNull()?.takeIf { it > 0 }
}

private fun readSmallTextPrefix(file: File, maxBytes: Int): String = try {
    file.inputStream().use { input ->
        val bytes = ByteArray(maxBytes)
        val read = input.read(bytes).coerceAtLeast(0)
        String(bytes, 0, read, Charsets.UTF_8)
    }
} catch (_: Throwable) {
    ""
}

internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun atomicMoveReplacing(source: File, destination: File) {
    destination.parentFile?.mkdirs()
    try {
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

internal fun safeArchiveOutput(root: File, entryName: String): File {
    val rootCanonical = root.canonicalFile
    val output = File(root, entryName.removePrefix("/")).canonicalFile
    val rootPath = rootCanonical.path
    val outputPath = output.path
    check(outputPath == rootPath || outputPath.startsWith(rootPath + File.separator)) { "Unsafe archive entry path: $entryName" }
    return output
}

internal fun extractZipSafely(archiveFile: File, destinationRoot: File) {
    ZipInputStream(BufferedInputStream(archiveFile.inputStream())).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val output = safeArchiveOutput(destinationRoot, entry.name)
            if (entry.isDirectory) {
                output.mkdirs()
            } else {
                output.parentFile?.mkdirs()
                BufferedOutputStream(output.outputStream()).use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read == -1) break
                        if (read > 0) out.write(buffer, 0, read)
                    }
                }
            }
            zip.closeEntry()
        }
    }
}

internal fun extractTarBz2Safely(archiveFile: File, destinationRoot: File) {
    BufferedInputStream(archiveFile.inputStream()).use { raw ->
        BZip2CompressorInputStream(raw).use { bz2 ->
            TarArchiveInputStream(bz2).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    val output = safeArchiveOutput(destinationRoot, entry.name)
                    when {
                        entry.isDirectory -> output.mkdirs()
                        entry.isFile -> {
                            output.parentFile?.mkdirs()
                            BufferedOutputStream(output.outputStream()).use { out ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    val read = tar.read(buffer)
                                    if (read == -1) break
                                    if (read > 0) out.write(buffer, 0, read)
                                }
                            }
                        }
                        else -> { /* skip links/devices/fifos */ }
                    }
                }
            }
        }
    }
}

internal fun mergeExtractedContents(extractedRoot: File, targetDir: File, archiveRootToStrip: String?) {
    val sourceRoot = if (archiveRootToStrip.isNullOrBlank()) extractedRoot else File(extractedRoot, archiveRootToStrip).takeIf { it.isDirectory } ?: extractedRoot
    targetDir.mkdirs()
    val children = sourceRoot.listFiles().orEmpty()
    if (children.isEmpty()) return
    for (child in children) {
        val destination = File(targetDir, child.name)
        if (destination.exists()) destination.deleteRecursively()
        atomicMoveReplacing(child, destination)
    }
}

internal fun sanitizeFileName(name: String): String = name
    .trim()
    .ifEmpty { "model.bin" }
    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
    .replace("..", "_")
    .take(180)

private fun InputStream.copyTo(output: BufferedOutputStream) {
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val read = read(buffer)
        if (read == -1) break
        if (read > 0) output.write(buffer, 0, read)
    }
}

private fun openHttpsWithRedirects(originalUrl: String, rangeHeader: String?, maxRedirects: Int = 8): HttpURLConnection {
    var currentUrl = originalUrl
    for (redirectCount in 0..maxRedirects) {
        val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 30_000
            readTimeout = 60_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "LocalSpanishAndroid/1.0")
            if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
        }
        val responseCode = connection.responseCode
        if (responseCode in 300..399) {
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location.isNullOrBlank()) throw IOException("HTTP $responseCode redirect without Location for $currentUrl")
            currentUrl = URL(URL(currentUrl), location).toString()
            check(currentUrl.startsWith("https://")) { "Refusing non-HTTPS redirect: $currentUrl" }
            continue
        }
        return connection
    }
    throw IOException("Too many redirects for $originalUrl")
}
