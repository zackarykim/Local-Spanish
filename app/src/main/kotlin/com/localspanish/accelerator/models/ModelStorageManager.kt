package com.localspanish.accelerator.models

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class ModelKind(val title: String) {
    LLM("Language model - writes lessons, stories, and tutor replies"),
    TTS("Voice model - speaks Spanish out loud"),
    ASR("Speech recognition - understands what you say"),
    VAD("Voice detection - knows when you stop talking")
}

data class ModelSlot(
    val kind: ModelKind,
    val ready: Boolean,
    val matchedFiles: List<String>,
    val expectedDescription: String,
    val searchDirectories: List<String>,
    val statusLabel: String = if (ready) "Ready" else "Missing"
)

data class ModelStorageEntry(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val rootPath: String
)

data class RamStatus(
    val totalMemoryBytes: Long,
    val availableMemoryBytes: Long,
    val lowMemory: Boolean,
    val isLowRamDevice: Boolean,
    val deviceIsPixel9ProXlTarget: Boolean = Build.MODEL.contains("Pixel 9 Pro XL", ignoreCase = true),
    val supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    val hasArm64V8a: Boolean = Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) }
) {
    val totalMemoryMb: Long get() = totalMemoryBytes / (1024L * 1024L)
    val availableMemoryMb: Long get() = availableMemoryBytes / (1024L * 1024L)
}

data class CopyResult(
    val success: Boolean,
    val message: String,
    val copiedFileCount: Int = 0,
    val destinationPath: String? = null
)

enum class AsrModelType { WHISPER, PARAKEET_TRANSDUCER }

data class AsrModel(
    val type: AsrModelType,
    val tokens: File,
    val encoder: File? = null,
    val decoder: File? = null,
    val joiner: File? = null,
    val rootDir: File
)

class ModelStorageManager(private val context: Context) {

    val appModelsDir: File
        get() = (context.getExternalFilesDir("models") ?: context.filesDir.resolve("models")).apply { mkdirs() }

    val cacheDir: File
        get() = context.cacheDir.resolve("litertlm").apply { mkdirs() }

    val sharedDownloadModelsDir: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SHARED_DOWNLOAD_FOLDER
        )

    val sharedDownloadModelsFallbackDir: File
        get() = File("/sdcard/Download/$SHARED_DOWNLOAD_FOLDER")

    val modelRoots: List<File>
        get() = listOf(appModelsDir, sharedDownloadModelsDir, sharedDownloadModelsFallbackDir)
            .distinctBy { it.absolutePath }

    fun rescan(): List<ModelSlot> {
        return scanModelSlots()
    }

    fun scanModelSlots(): List<ModelSlot> {
        val files = scanAllModelFiles()
        val llmMatches = files.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
        val kokoroDir = findKokoroDir()
        val piperDir = findPiperDir()
        val ttsMatches = mutableListOf<String>()
        kokoroDir?.let { dir ->
            ttsMatches.add("Kokoro: ${dir.absolutePath}")
        }
        piperDir?.let { dir ->
            ttsMatches.add("Piper: ${dir.absolutePath}")
        }
        val asr = findAsrModel()
        val asrMatches = when (asr?.type) {
            AsrModelType.PARAKEET_TRANSDUCER -> listOf(
                asr.encoder?.absolutePath,
                asr.decoder?.absolutePath,
                asr.joiner?.absolutePath,
                asr.tokens.absolutePath
            ).filterNotNull()
            AsrModelType.WHISPER -> listOf(
                asr.encoder?.absolutePath,
                asr.decoder?.absolutePath,
                asr.tokens.absolutePath
            ).filterNotNull()
            null -> emptyList()
        }
        val vad = findSileroVadModel()
        val searchDirs = modelRoots.map { it.absolutePath }

        return listOf(
            ModelSlot(
                kind = ModelKind.LLM,
                ready = llmMatches.isNotEmpty(),
                matchedFiles = llmMatches.map { it.absolutePath }.sorted(),
                expectedDescription = ".litertlm quantized LLM (Gemma 4 E2B, Qwen 3.5 4B, or compatible LiteRT-LM model)",
                searchDirectories = searchDirs
            ),
            ModelSlot(
                kind = ModelKind.TTS,
                ready = kokoroDir != null || piperDir != null,
                matchedFiles = ttsMatches.sorted(),
                expectedDescription = "Kokoro-82M multilingual or Piper Spanish voice directory; Kokoro needs model.onnx + voices.bin + tokens.txt + lexicons; Piper needs .onnx + .onnx.json + tokens.txt",
                searchDirectories = searchDirs
            ),
            ModelSlot(
                kind = ModelKind.ASR,
                ready = asr != null,
                matchedFiles = asrMatches.sorted(),
                expectedDescription = "Whisper Spanish/multilingual encoder+decoder+tokens.txt or NeMo Parakeet encoder+decoder+joiner+tokens.txt",
                searchDirectories = searchDirs
            ),
            ModelSlot(
                kind = ModelKind.VAD,
                ready = vad != null,
                matchedFiles = listOfNotNull(vad?.absolutePath),
                expectedDescription = "silero_vad.onnx (Silero VAD for shadowing + voice chat)",
                searchDirectories = searchDirs
            )
        )
    }

    fun allModelsReady(): Boolean = scanModelSlots().all { it.ready }

    fun missingRequired(requiredKinds: Set<ModelKind>): List<ModelKind> = scanModelSlots()
        .filter { it.kind in requiredKinds && !it.ready }
        .map { it.kind }
        .distinct()

    fun modelStorageDirectoryPaths(): List<String> = modelRoots.map { it.absolutePath }.distinct()

    fun listStorageEntries(): List<ModelStorageEntry> {
        val entries = mutableListOf<ModelStorageEntry>()
        for (root in modelRoots.distinctBy { it.absolutePath }) {
            val rootPath = root.absolutePath
            entries += ModelStorageEntry(rootPath, root.name.ifBlank { rootPath }, directorySize(root), true, rootPath)
            if (!root.isDirectory) continue
            root.walkTopDown().forEach { file ->
                if (file.absolutePath == root.absolutePath) return@forEach
                val size = if (file.isDirectory) directorySize(file) else runCatching { file.length() }.getOrDefault(0L)
                entries += ModelStorageEntry(file.absolutePath, file.name, size, file.isDirectory, rootPath)
            }
        }
        return entries.sortedWith(compareBy<ModelStorageEntry> { it.rootPath }.thenBy { it.path })
    }

    fun totalStorageBytes(): Long = listStorageEntries().filterNot { it.isDirectory }.sumOf { it.sizeBytes }

    fun deleteStorageEntry(filePath: String): Boolean {
        val target = runCatching { File(filePath).canonicalFile }.getOrNull() ?: return false
        if (!target.exists()) return false
        val roots = modelRoots.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        val allowedRoot = roots.any { root ->
            target.absolutePath == root.absolutePath || target.absolutePath.startsWith(root.absolutePath + File.separator)
        }
        if (!allowedRoot) return false
        if (roots.any { it.absolutePath == target.absolutePath }) return false // never delete a model root itself

        val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
        if (deleted) runCatching { rescan() }
        return deleted
    }

    /** Delete one `.litertlm` model plus any matching `.part` staging file; canonical containment checks remain in [deleteStorageEntry]. */
    fun deleteModelFile(filePath: String): Boolean {
        val target = runCatching { File(filePath).canonicalFile }.getOrNull() ?: return false
        if (!target.name.endsWith(".litertlm", ignoreCase = true)) return false

        val matchingParts = scanAllModelFiles()
            .filter { it.name.equals(target.name + ".part", ignoreCase = true) }
        val targetDeleted = if (target.exists()) deleteStorageEntry(target.absolutePath) else false
        var matchingPartDeleted = false
        for (part in matchingParts) {
            matchingPartDeleted = deleteStorageEntry(part.absolutePath) || matchingPartDeleted
        }
        return targetDeleted || matchingPartDeleted
    }

    /** Delete every matching copy of a permitted LLM preset in all recognized roots, plus matching `.part` staging. */
    fun deleteLlmPreset(presetId: String): Boolean {
        val preset = LlmModelPreset.entries.firstOrNull { it.id == presetId } ?: return false
        val targetName = preset.source.targetFileName.orEmpty()
        if (targetName.isBlank()) return false

        val targets = scanAllModelFiles().filter { file ->
            file.isFile && file.name.equals(targetName, ignoreCase = true) && file.name.endsWith(".litertlm", ignoreCase = true)
        }
        var deleted = false
        for (target in targets) deleted = deleteModelFile(target.absolutePath) || deleted

        if (targets.isEmpty()) {
            val matchingParts = scanAllModelFiles().filter { it.name.equals(targetName + ".part", ignoreCase = true) }
            for (part in matchingParts) deleted = deleteStorageEntry(part.absolutePath) || deleted
        }
        return deleted
    }

    fun listInstalledLlmModelCopies(fileName: String): List<File> = scanAllModelFiles()
        .filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) && it.name.equals(fileName, ignoreCase = true) }
        .sortedBy { it.absolutePath.lowercase(Locale.ROOT) }

    private fun directorySize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return runCatching { file.length() }.getOrDefault(0L)
        return runCatching {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    fun listInstalledLlmModels(): List<File> = scanAllModelFiles()
        .filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
        .sortedBy { it.name.lowercase(Locale.ROOT) }
        .distinctBy { it.name.lowercase(Locale.ROOT) }

    fun isLlmModelInstalled(fileName: String): Boolean = listInstalledLlmModels().any { it.name.equals(fileName, ignoreCase = true) }

    fun findLlmModel(): File? {
        val candidates = listInstalledLlmModels()
        val preferredName = choicePrefs().getString(KEY_PREFERRED_LLM_MODEL, null)
        if (!preferredName.isNullOrBlank()) {
            candidates.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }?.let { return it }
        }
        return candidates
            .sortedWith(compareByDescending<File> { it.length() }.thenBy { it.absolutePath })
            .firstOrNull()
    }

    fun setPreferredLlmModel(fileName: String?) {
        choicePrefs().edit().apply {
            if (fileName.isNullOrBlank()) remove(KEY_PREFERRED_LLM_MODEL) else putString(KEY_PREFERRED_LLM_MODEL, fileName)
            apply()
        }
    }

    fun preferredLlmModelFile(): String? = choicePrefs().getString(KEY_PREFERRED_LLM_MODEL, null)

    fun setPreferPiper(enabled: Boolean) { choicePrefs().edit().putBoolean(KEY_PREFER_PIPER, enabled).apply() }
    fun isPreferPiper(): Boolean = choicePrefs().getBoolean(KEY_PREFER_PIPER, false)

    fun setBypassNativeSherpaTts(enabled: Boolean) { choicePrefs().edit().putBoolean(KEY_BYPASS_NATIVE_SHERPA_TTS, enabled).apply() }
    fun isBypassNativeSherpaTts(): Boolean = choicePrefs().getBoolean(KEY_BYPASS_NATIVE_SHERPA_TTS, false)

    fun setSelectedLlmPresetId(presetId: String?) {
        choicePrefs().edit().apply {
            if (presetId.isNullOrBlank()) remove(KEY_SELECTED_LLM_PRESET_ID) else putString(KEY_SELECTED_LLM_PRESET_ID, presetId)
            apply()
        }
    }

    fun selectedLlmPresetId(): String? = choicePrefs().getString(KEY_SELECTED_LLM_PRESET_ID, null)

    fun findSileroVadModel(): File? {
        return scanAllModelFiles()
            .filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            .firstOrNull { file ->
                val name = file.name.lowercase(Locale.ROOT)
                name.contains("silero") && name.contains("vad")
            }
            ?: scanAllModelFiles().firstOrNull { it.isFile && it.name.equals("silero_vad.onnx", ignoreCase = true) }
    }

    fun findKokoroDir(): File? {
        val candidates = scanAllModelFiles()
            .filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            .filter { it.name.equals("model.onnx", ignoreCase = true) || it.name.equals("model.int8.onnx", ignoreCase = true) }
            .mapNotNull { it.parentFile }
            .distinctBy { it.absolutePath }

        return candidates.firstOrNull { dir ->
            File(dir, "voices.bin").isFile && File(dir, "tokens.txt").isFile &&
                (dir.name.contains("kokoro", ignoreCase = true) || kokoroLexiconPresent(dir))
        } ?: candidates.firstOrNull { dir ->
            File(dir, "voices.bin").isFile && File(dir, "tokens.txt").isFile
        }
    }

    fun findPiperDir(): File? {
        val candidates = scanAllModelFiles()
            .filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            .filter { !it.name.equals("model.onnx", ignoreCase = true) }
            .mapNotNull { it.parentFile }
            .distinctBy { it.absolutePath }

        return candidates.firstOrNull { dir ->
            File(dir, "tokens.txt").isFile && hasPiperOnnxJson(dir)
        }
    }

    fun findAsrModel(): AsrModel? {
        val files = scanAllModelFiles().filter { it.isFile }
        val onnxFiles = files.filter { it.name.endsWith(".onnx", ignoreCase = true) }

        // NeMo Parakeet TDT transducer layout: encoder + decoder + joiner + tokens.
        val joinerCandidates = onnxFiles.filter { it.name.contains("joiner", ignoreCase = true) }
        for (joiner in joinerCandidates.sortedBy { it.absolutePath }) {
            val dir = joiner.parentFile ?: continue
            val tokens = findTokensIn(dir) ?: findTokensIn(dir.parentFile) ?: continue
            val encoder = findOnnxInDir(dir, "encoder") ?: findOnnxInDir(dir.parentFile, "encoder") ?: continue
            val decoder = findOnnxInDir(dir, "decoder") ?: findOnnxInDir(dir.parentFile, "decoder") ?: continue
            return AsrModel(
                type = AsrModelType.PARAKEET_TRANSDUCER,
                tokens = tokens,
                encoder = encoder,
                decoder = decoder,
                joiner = joiner,
                rootDir = dir
            )
        }

        // Whisper layout: encoder + decoder + tokens. Prefer int8 quantized sherpa-onnx releases.
        val encoderCandidates = onnxFiles
            .filter { it.name.contains("encoder", ignoreCase = true) }
            .sortedWith(compareByDescending<File> { it.name.contains("int8", ignoreCase = true) }.thenBy { it.absolutePath })
        for (encoder in encoderCandidates) {
            val dir = encoder.parentFile ?: continue
            // Pair the decoder from the SAME model family (matching name prefix)
            // when possible: a mismatched encoder/decoder silently decodes to "".
            val family = encoder.name.substringBeforeLast('-', encoder.name.substringBefore(".onnx", encoder.name))
                .lowercase()
            val decoderCandidates = listOfNotNull(dir, dir.parentFile)
                .filter { it.isDirectory }
                .flatMap { d -> d.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }.orEmpty().toList() }
                .filter { it.name.contains("decoder", ignoreCase = true) }
            val decoder = decoderCandidates.firstOrNull { family.isNotBlank() && it.name.lowercase().startsWith(family) }
                ?: decoderCandidates.firstOrNull { it.name.contains("int8", ignoreCase = true) }
                ?: decoderCandidates.firstOrNull()
                ?: continue
            val tokens = findTokensIn(dir) ?: findTokensIn(dir.parentFile) ?: continue
            return AsrModel(
                type = AsrModelType.WHISPER,
                tokens = tokens,
                encoder = encoder,
                decoder = decoder,
                rootDir = dir
            )
        }

        return null
    }

    fun copyFromDocument(uri: Uri): CopyResult {
        return try {
            val displayName = queryDisplayName(uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "picked_model_${System.currentTimeMillis()}"
            val destination = File(appModelsDir, sanitizeFileName(displayName))
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Could not open picked document" }
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            CopyResult(
                success = true,
                message = "Copied ${destination.name} to app model storage.",
                copiedFileCount = 1,
                destinationPath = destination.absolutePath
            )
        } catch (t: Throwable) {
            CopyResult(success = false, message = "Copy failed: ${t.message}")
        }
    }

    fun copyFromDocumentTree(treeUri: Uri): CopyResult {
        return try {
            val source = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IllegalStateException("Could not open picked folder")
            val sourceName = source.name?.takeIf { it.isNotBlank() } ?: "picked_models"
            val destinationRoot = File(appModelsDir, sanitizeFileName(sourceName))
            destinationRoot.mkdirs()
            val copied = copyDocumentFileTree(source, destinationRoot)
            CopyResult(
                success = true,
                message = "Copied $copied file(s) to ${destinationRoot.absolutePath}.",
                copiedFileCount = copied,
                destinationPath = destinationRoot.absolutePath
            )
        } catch (t: Throwable) {
            CopyResult(success = false, message = "Folder copy failed: ${t.message}")
        }
    }

    fun copyToAppStorage(uri: Uri, tree: Boolean): CopyResult =
        if (tree) copyFromDocumentTree(uri) else copyFromDocument(uri)

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun deviceRamStatus(): RamStatus {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        return RamStatus(
            totalMemoryBytes = memoryInfo.totalMem,
            availableMemoryBytes = memoryInfo.availMem,
            lowMemory = memoryInfo.lowMemory,
            isLowRamDevice = activityManager.isLowRamDevice
        )
    }

    private fun copyDocumentFileTree(source: DocumentFile, destination: File): Int {
        if (source.isDirectory) {
            val childDestination = if (destination == File(appModelsDir, sanitizeFileName(source.name.orEmpty()))) {
                destination
            } else {
                destination
            }
            childDestination.mkdirs()
            var count = 0
            for (child in source.listFiles()) {
                val childName = child.name?.let { sanitizeFileName(it) } ?: "item_${System.currentTimeMillis()}"
                count += copyDocumentFileTree(child, File(childDestination, childName))
            }
            return count
        }

        if (source.isFile) {
            destination.parentFile?.mkdirs()
            context.contentResolver.openInputStream(source.uri).use { input ->
                requireNotNull(input) { "Could not open ${source.name}" }
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            return 1
        }

        return 0
    }

    private fun scanAllModelFiles(): List<File> {
        val all = mutableListOf<File>()
        for (root in modelRoots) {
            if (root.exists()) collectFiles(root, all, depth = 0)
        }
        return all.distinctBy { it.absolutePath }
    }

    private fun collectFiles(file: File, output: MutableList<File>, depth: Int) {
        if (depth > MAX_SCAN_DEPTH) return
        try {
            if (file.isFile) {
                output.add(file)
                return
            }
            if (!file.isDirectory) return
            val children = file.listFiles().orEmpty()
            for (child in children) collectFiles(child, output, depth + 1)
        } catch (_: SecurityException) {
            // Shared Downloads may not be readable without user-granted access or SAF picking.
        }
    }

    private fun findOnnxInDir(dir: File?, marker: String): File? {
        if (dir == null || !dir.isDirectory) return null
        val children = dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }.orEmpty()
        return children
            .filter { it.name.contains(marker, ignoreCase = true) }
            .sortedWith(compareByDescending<File> { it.name.contains("int8", ignoreCase = true) }.thenBy { it.name })
            .firstOrNull()
    }

    private fun findTokensIn(dir: File?): File? {
        if (dir == null || !dir.isDirectory) return null
        val tokensTxt = File(dir, "tokens.txt").takeIf { it.isFile }
        if (tokensTxt != null) return tokensTxt
        return dir.listFiles { f -> f.isFile && f.name.contains("tokens", ignoreCase = true) }
            .orEmpty()
            .sortedBy { it.name }
            .firstOrNull()
    }

    private fun kokoroLexiconPresent(dir: File): Boolean {
        return dir.listFiles { f -> f.isFile && f.name.startsWith("lexicon", ignoreCase = true) && f.name.endsWith(".txt") }
            .orEmpty()
            .isNotEmpty()
    }

    private fun hasPiperOnnxJson(dir: File): Boolean {
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }
            .orEmpty()
            .any { File(it.absolutePath + ".json").isFile }
    }

    private fun choicePrefs() = context.getSharedPreferences("model_choices", Context.MODE_PRIVATE)

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null).use { cursor ->
                if (cursor != null && cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.trim().ifEmpty { "picked_model" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace("..", "_")
        return cleaned.take(180)
    }

    companion object {
        const val SHARED_DOWNLOAD_FOLDER = "spanish_ai_models"
        private const val MAX_SCAN_DEPTH = 8
        private const val KEY_PREFERRED_LLM_MODEL = "preferred_llm_model_file"
        private const val KEY_PREFER_PIPER = "prefer_piper"
        private const val KEY_BYPASS_NATIVE_SHERPA_TTS = "bypassNativeSherpaTts"
        private const val KEY_SELECTED_LLM_PRESET_ID = "selectedLlmPresetId"
    }
}
