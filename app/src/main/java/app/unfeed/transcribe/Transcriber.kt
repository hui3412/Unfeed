package app.unfeed.transcribe

import app.unfeed.data.Settings
import app.unfeed.data.Transcript
import app.unfeed.data.UnfeedDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class RawTranscript(val language: String, val text: String)

/** Swap this to use another speech engine. Nothing here knows about Instagram. */
interface SpeechEngine {
    val ready: Boolean
    val name: String
    /** [languages] are codes to choose from, empty for any. [onProgress] gets 0 to 1. */
    suspend fun transcribe(audio: File, languages: String, toEnglish: Boolean, onProgress: (Float) -> Unit): RawTranscript
}

class WhisperEngine(private val models: ModelStore, private val settings: Settings, private val scope: CoroutineScope) : SpeechEngine {
    private val model get() = SpeechModel.byId(settings.now.model)
    override val name get() = model.id
    override val ready get() = Whisper.supported && models.file(model).exists()

    private val lock = Mutex()
    private var context = 0L
    private var loaded = ""
    private var unload: Job? = null

    override suspend fun transcribe(audio: File, languages: String, toEnglish: Boolean, onProgress: (Float) -> Unit) = lock.withLock {
        withContext(Dispatchers.Default) {
            unload?.cancel()
            val pcm = AudioDecoder.decode(audio)
            val path = models.file(model).path
            if (loaded != path) {
                close()
                context = Whisper.open(path)
                if (context == 0L) throw java.io.IOException("The speech model can't be opened")
                loaded = path
            }
            // Four threads keep to the fast cores on nearly every phone; more is usually slower.
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            Whisper.cancel(false)
            // The native code can't see coroutine cancellation, so this passes it on.
            var finished = false
            val watcher = launch(Dispatchers.IO) { try { awaitCancellation() } finally { if (!finished) Whisper.cancel(true) } }
            try {
                val pieces = splitAtSilence(pcm)
                val results = pieces.mapIndexedNotNull { i, range ->
                    ensureActive()
                    onProgress(i.toFloat() / pieces.size)
                    if (isSilent(pcm, range)) return@mapIndexedNotNull null
                    // Whisper refuses pieces shorter than a second
                    val part = pcm.copyOfRange(range.first, range.last + 1).let { if (it.size < SAMPLE_RATE * 11 / 10) it.copyOf(SAMPLE_RATE * 11 / 10) else it }
                    val raw = Whisper.run(context, part, threads, languages, toEnglish)
                    ensureActive()
                    raw?.decodeToString() ?: throw java.io.IOException("The transcription didn't work")
                }
                RawTranscript(
                    results.map { it.substringBefore('\n') }.distinct().joinToString(","),
                    results.joinToString(" ") { it.substringAfter('\n').trim() }.trim(),
                )
            } finally {
                finished = coroutineContext.isActive
                watcher.cancel()
                // The model takes a lot of memory, so it doesn't stay loaded for long.
                unload = scope.launch { delay(60_000); lock.withLock { close() } }
            }
        }
    }

    private fun close() { if (context != 0L) Whisper.close(context); context = 0; loaded = "" }
}

sealed interface TranscriptionState {
    data object Waiting : TranscriptionState
    data class Working(val progress: Float) : TranscriptionState
    data class Failed(val reason: String) : TranscriptionState
}

/** Runs transcriptions one after another and stores the results. */
class Transcriber(private val dao: () -> UnfeedDao, private val engine: SpeechEngine, private val settings: Settings, private val scope: CoroutineScope) {
    private val stateFlow = MutableStateFlow<Map<String, TranscriptionState>>(emptyMap())
    val state: StateFlow<Map<String, TranscriptionState>> = stateFlow
    private val jobs = mutableMapOf<String, Job>()
    val ready get() = engine.ready

    /** [audio] is only called when it's this one's turn, so it can download the file first. */
    @Synchronized fun start(id: String, conversationId: String, toEnglish: Boolean = false, audio: suspend () -> File) {
        if (jobs[id]?.isActive == true) return
        stateFlow.update { it + (id to TranscriptionState.Waiting) }
        val store = dao()
        jobs[id] = scope.launch {
            try {
                val r = engine.transcribe(audio(), settings.now.languages, toEnglish) { p -> stateFlow.update { it + (id to TranscriptionState.Working(p)) } }
                val old = store.transcript(id)
                store.save(
                    if (toEnglish && old != null) old.copy(english = r.text)
                    else Transcript(id, conversationId, r.language, r.text, if (toEnglish) r.text else "", engine.name, System.currentTimeMillis())
                )
                stateFlow.update { it - id }
            } catch (e: CancellationException) {
                stateFlow.update { it - id }
                throw e
            } catch (e: Throwable) {
                val reason = if (e is OutOfMemoryError) "Not enough memory. Choose a faster model in Settings." else e.message ?: "The transcription didn't work"
                stateFlow.update { it + (id to TranscriptionState.Failed(reason)) }
            }
        }
    }

    @Synchronized fun cancel(id: String) { jobs.remove(id)?.cancel() }
    @Synchronized fun cancelAll() { jobs.values.forEach { it.cancel() }; jobs.clear() }
}
