package app.unfeed.transcribe

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A Whisper model. All of these understand about 100 languages. */
data class SpeechModel(val id: String, val title: String, val about: String, val file: String, val bytes: Long, val sha256: String) {
    val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/$REVISION/$file"

    companion object {
        // The files are pinned to one revision and checked, so a changed file is never loaded.
        const val REVISION = "5359861c739e955e79d9a303bcbc70fb988958b1"
        val all = listOf(
            SpeechModel("tiny", "Fastest", "Good for clear, short messages", "ggml-tiny-q5_1.bin", 32152673, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
            SpeechModel("base", "Balanced", "A good start for most phones", "ggml-base-q5_1.bin", 59707625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
            SpeechModel("small", "Accurate", "Better with accents and noise, slower", "ggml-small-q5_1.bin", 190085487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"),
            SpeechModel("turbo", "Most accurate", "For powerful phones with 8 GB of memory", "ggml-large-v3-turbo-q5_0.bin", 574041195, "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2"),
        )
        fun byId(id: String) = all.firstOrNull { it.id == id } ?: all[1]
    }
}

class ModelStore(private val dir: File, private val http: OkHttpClient) {
    /** Model ID to download progress from 0 to 1. */
    private val progressFlow = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = progressFlow
    private val installedFlow = MutableStateFlow(scan())
    val installed: StateFlow<Set<String>> = installedFlow

    private fun scan() = SpeechModel.all.filter { file(it).exists() }.map { it.id }.toSet()
    fun file(m: SpeechModel) = File(dir, m.file)
    fun delete(m: SpeechModel) { file(m).delete(); installedFlow.value = scan() }
    fun size() = dir.listFiles().orEmpty().sumOf { it.length() }

    /** Continues an interrupted download, then checks the whole file before it can be used. */
    suspend fun download(m: SpeechModel) = withContext(Dispatchers.IO) {
        if (file(m).exists() || m.id in progressFlow.value) return@withContext
        progressFlow.update { it + (m.id to 0f) }
        try {
            dir.mkdirs()
            val part = File(dir, m.file + ".part")
            if (part.length() < m.bytes) {
                val from = part.length()
                val request = Request.Builder().url(m.url).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
                http.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("The download server answered ${r.code}")
                    val append = r.code == 206
                    var done = if (append) from else 0L
                    java.io.FileOutputStream(part, append).use { out ->
                        val buffer = ByteArray(1 shl 16)
                        val input = r.body!!.byteStream()
                        var shown = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            currentCoroutineContext().ensureActive()
                            out.write(buffer, 0, n)
                            done += n
                            if (done - shown > 1 shl 19) { shown = done; progressFlow.update { it + (m.id to done.toFloat() / m.bytes) } }
                        }
                    }
                }
            }
            if (part.length() != m.bytes || sha256(part) != m.sha256) { part.delete(); throw IOException("The downloaded model is damaged. Try again.") }
            if (!part.renameTo(file(m))) throw IOException("The model can't be saved")
            installedFlow.value = scan()
        } finally { progressFlow.update { it - m.id } }
    }

    private fun sha256(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
