package com.localspanish.accelerator.ui.podcasts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localspanish.accelerator.data.db.AppDatabase
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.domain.ai.AiResult
import com.localspanish.accelerator.domain.ai.LocalAiRuntime
import com.localspanish.accelerator.podcasts.PodcastRepository
import com.localspanish.accelerator.podcasts.WordLookupRepository
import com.localspanish.accelerator.ui.safeCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PodcastViewModel(
    private val repository: PodcastRepository,
    private val wordLookupRepository: WordLookupRepository,
    private val onWordAddedToDrills: () -> Unit = {},
    private val appContext: Context? = null
) : ViewModel() {

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _generationProgress = MutableStateFlow<String?>(null)
    val generationProgress: StateFlow<String?> = _generationProgress

    val episodes: StateFlow<List<PodcastEpisodeEntity>> = repository.observeEpisodes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val coroutineExceptionHandler: CoroutineExceptionHandler = safeCoroutineExceptionHandler(
        context = appContext,
        tag = "PodcastViewModel"
    ) { message -> _errorMessage.value = message }

    fun launch(block: suspend () -> Unit): Job = viewModelScope.launch(coroutineExceptionHandler) { block() }

    fun reportGenerationError(throwable: Throwable) {
        _errorMessage.value = throwable.message?.ifBlank { null } ?: throwable::class.java.simpleName
        appContext?.let { context ->
            runCatching { com.localspanish.accelerator.domain.ai.CrashLog.init(context).record(throwable, "PodcastViewModel.generateEpisode") }
        }
    }

    fun reportGenerationError(message: String) { _errorMessage.value = message }

    suspend fun generateEpisode(topicHint: String?): PodcastEpisodeEntity? = try {
        when (val r = repository.generateEpisode(topicHint) { progress ->
            _generationProgress.value = progress
        }) {
            is AiResult.Success -> { _errorMessage.value = null; r.value }
            is AiResult.Failure -> { _errorMessage.value = r.message; null }
        }
    } finally {
        _generationProgress.value = null
    }

    suspend fun checkAutoGenerate(): AiResult<PodcastEpisodeEntity?> {
        val result = repository.maybeAutoGenerate()
        when (result) {
            is AiResult.Success -> _errorMessage.value = null
            is AiResult.Failure -> _errorMessage.value = result.message
        }
        return result
    }

    suspend fun deleteEpisode(id: Long): Boolean = try {
        val deleted = repository.deleteEpisode(id)
        _errorMessage.value = if (deleted) null else "Episode not found."
        deleted
    } catch (t: kotlinx.coroutines.CancellationException) {
        throw t
    } catch (t: Throwable) {
        _errorMessage.value = t.message?.ifBlank { null } ?: "Could not delete episode."
        appContext?.let { context ->
            runCatching { com.localspanish.accelerator.domain.ai.CrashLog.init(context).record(t, "PodcastViewModel.deleteEpisode") }
        }
        false
    }

    suspend fun lookupWord(word: String) = wordLookupRepository.lookup(word)
    suspend fun addWordToDrills(word: String): com.localspanish.accelerator.data.db.WordEntity? {
        val added = repository.addWordToDrills(word)
        if (added != null) onWordAddedToDrills()
        return added
    }
}

class PodcastViewModelFactory(
    private val appContext: Context,
    private val runtime: LocalAiRuntime,
    private val onWordAddedToDrills: () -> Unit
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(PodcastViewModel::class.java)) {
            val context = appContext.applicationContext
            val database = AppDatabase.get(context)
            @Suppress("UNCHECKED_CAST")
            return PodcastViewModel(
                repository = PodcastRepository(context, database, runtime),
                wordLookupRepository = WordLookupRepository(context, database, runtime),
                onWordAddedToDrills = onWordAddedToDrills,
                appContext = context
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class ${modelClass.name}")
    }
}
