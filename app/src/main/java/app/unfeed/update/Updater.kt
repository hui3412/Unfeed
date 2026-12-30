package app.unfeed.update

import app.unfeed.messaging.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.zip.Inflater

/** manifest.json of the update page. tools/updater/make_update.py explains the fields. */
@Serializable
data class Update(
    val format: Int, val `package`: String, val versionCode: Int, val versionName: String, val size: Long, val sha256: String,
    val packs: List<JsonArray>, val chunks: List<JsonArray>, val entries: List<JsonArray>, val segments: List<JsonArray>,
)

private class Chunk(a: JsonArray) {
    val sha = a[0].jsonPrimitive.content
    val length = a[1].jsonPrimitive.int
    val pack = a[2].jsonPrimitive.int
    val offset = a[3].jsonPrimitive.long
    val stored = a[4].jsonPrimitive.int
    val deflated = a[5].jsonPrimitive.int == 1
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Newest : UpdateState
    /** [bytes] is what has to be downloaded. */
    data class Available(val version: Int, val bytes: Long, val size: Long) : UpdateState
    data class Downloading(val version: Int, val done: Long, val total: Long) : UpdateState
    data class Ready(val version: Int, val apk: File) : UpdateState
    data class Failed(val reason: String) : UpdateState
}

/**
 * Builds the newest app file from the [installed] one and the pieces that changed, which come from the update page at [page].
 * Every piece and the finished file are checked by SHA-256. Android itself only installs it if the signing key is the same.
 */
class Updater(private val page: String, private val http: OkHttpClient, private val dir: File, private val installed: () -> File, private val app: String, private val version: Int, private val scope: CoroutineScope) {
    private val stateFlow = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = stateFlow
    private var job: Job? = null
    private var plan: Plan? = null

    /** What is known of an update: where each chunk is in the installed file, or null if it has to be downloaded. */
    private class Plan(val update: Update, val chunks: List<Chunk>, val old: ByteBuffer, val found: Array<Int?>)

    private fun file(u: Update) = File(dir, "Unfeed-${u.versionCode}.apk")
    private fun piece(c: Chunk) = File(dir, c.sha)

    /** Runs one piece of work at a time. Its result only shows once it's over, so that the next tap is never ignored. */
    @Synchronized private fun start(work: suspend CoroutineScope.() -> UpdateState) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            val me = coroutineContext[Job]
            val result = try { work() } catch (e: CancellationException) { UpdateState.Idle } catch (e: Exception) {
                UpdateState.Failed(when (e) {
                    is Problem -> e.message!!
                    is IOException -> "Check your internet connection and free space, then try again."
                    else -> "The update page sent something Unfeed doesn't understand."
                })
            }
            synchronized(this@Updater) { if (job === me) { job = null; stateFlow.value = result } }
        }
    }

    fun check() = start {
        stateFlow.value = UpdateState.Checking
        val text = http.newCall(Request.Builder().url(page + "manifest.json").header("Cache-Control", "no-cache").build()).execute().use { r ->
            if (r.code == 404) throw Problem("The update page isn't online.")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.string()
        }
        val u = json.decodeFromString<Update>(text)
        if (u.format != 1 || u.`package` != app || u.size !in 1..MAX_SIZE || u.packs.any { !PACK.matches(it[0].jsonPrimitive.content) }) throw Problem("This update can't be used by this version. Use the update page in your browser.")
        if (u.versionCode <= version) { dir.deleteRecursively(); return@start UpdateState.Newest }
        val ready = file(u)
        if (ready.length() == u.size && sha(ready) == u.sha256) return@start UpdateState.Ready(u.versionCode, ready)
        val p = compare(u)
        plan = p
        UpdateState.Available(u.versionCode, missing(p).sumOf { it.stored.toLong() }, u.size)
    }

    fun download() = start {
        val p = plan ?: throw Problem("Check for updates again.")
        val u = p.update
        dir.mkdirs()
        val total = missing(p).sumOf { it.stored.toLong() }
        var done = 0L
        stateFlow.value = UpdateState.Downloading(u.versionCode, 0, total)
        for (group in ranges(missing(p))) {
            val at = done
            var tries = 0
            while (true) try {
                fetch(u, group) { ensureActive(); done += it; stateFlow.value = UpdateState.Downloading(u.versionCode, minOf(done, total), total) }
                done = at + group.sumOf { it.stored.toLong() }
                break
            } catch (e: IOException) {
                if (e is Problem || ++tries == 4) throw e
                done = at
                delay(1000L shl tries)
            }
        }
        val apk = file(u)
        val part = File(dir, apk.name + ".part")
        part.outputStream().buffered().use { out ->
            for (s in u.segments) {
                ensureActive()
                val i = s[0].jsonPrimitive.int
                val c = p.chunks[i]
                val from = p.found[i]
                if (from == null) piece(c).inputStream().use { it.copyTo(out) }
                else out.write(p.old.bytes(from, c.length))
            }
        }
        if (part.length() != u.size || sha(part) != u.sha256) { dir.deleteRecursively(); throw Problem("The finished file didn't pass its check, so it was deleted. Try again.") }
        if (!part.renameTo(apk)) throw IOException()
        dir.listFiles().orEmpty().forEach { if (it != apk) it.delete() }
        plan = null
        UpdateState.Ready(u.versionCode, apk)
    }

    /** Android refused to install the file. */
    fun failed(reason: String) { stateFlow.value = UpdateState.Failed(reason) }

    @Synchronized fun cancel() { job?.cancel() }

    /** Finished updates aren't needed any more once they are installed. */
    fun cleanUp() = dir.listFiles().orEmpty().forEach { f -> Regex("Unfeed-(\\d+)\\.apk").matchEntire(f.name)?.let { if (it.groupValues[1].toInt() <= version) f.delete() } }

    private fun missing(p: Plan) = p.chunks.filterIndexed { i, c -> p.found[i] == null && piece(c).length() != c.length.toLong() }

    /** Pieces next to each other are fetched together. */
    private fun ranges(chunks: List<Chunk>): List<List<Chunk>> {
        val out = mutableListOf<MutableList<Chunk>>()
        for (c in chunks.sortedWith(compareBy({ it.pack }, { it.offset }))) {
            val last = out.lastOrNull()?.last()
            if (last != null && last.pack == c.pack && c.offset - (last.offset + last.stored) <= 32_768) out.last() += c else out += mutableListOf(c)
        }
        return out
    }

    private fun fetch(u: Update, group: List<Chunk>, got: (Int) -> Unit) {
        val start = group.first().offset
        val end = group.last().let { it.offset + it.stored }
        val request = Request.Builder().url(page + u.packs[group.first().pack][0].jsonPrimitive.content)
            .header("Range", "bytes=$start-${end - 1}").header("Accept-Encoding", "identity").build()
        http.newCall(request).execute().use { r ->
            if (r.code == 404) throw Problem("A newer update was just posted. Check again.")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body!!.byteStream()
            var at = if (r.code == 206) start else 0L // the server may ignore the range
            for (c in group) {
                skip(body, c.offset - at)
                val data = ByteArray(c.stored)
                var n = 0
                while (n < data.size) { val k = body.read(data, n, data.size - n); if (k < 0) throw EOFException(); n += k; got(k) }
                at = c.offset + c.stored
                val raw = if (c.deflated) inflate(data, c.length) else data
                if (raw.size != c.length || sha(ByteBuffer.wrap(raw)) != c.sha) throw IOException("damaged piece")
                val tmp = File(dir, c.sha + ".part")
                tmp.writeBytes(raw)
                if (!tmp.renameTo(piece(c))) throw IOException()
            }
        }
    }

    private fun skip(s: InputStream, count: Long) {
        var left = count
        val bin = ByteArray(8192)
        while (left > 0) { val k = s.read(bin, 0, minOf(left, bin.size.toLong()).toInt()); if (k < 0) throw EOFException(); left -= k }
    }

    private fun inflate(data: ByteArray, length: Int): ByteArray {
        val z = Inflater(true)
        try {
            z.setInput(data)
            val out = ByteArray(length)
            var n = 0
            while (n < length) { val k = z.inflate(out, n, length - n); if (k == 0) break; n += k }
            return out.copyOf(n)
        } catch (e: java.util.zip.DataFormatException) { throw IOException(e) } finally { z.end() }
    }

    // ---------- the installed file ----------

    private class Entry(val method: Int, val crc: Long, val stored: Long, val size: Long, val header: Int)

    /** Looks for the chunks where the installed file has the same or an equally named entry. SHA-256 decides. */
    private suspend fun compare(u: Update): Plan {
        val chunks = u.chunks.map(::Chunk)
        val old = RandomAccessFile(installed(), "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }.order(ByteOrder.LITTLE_ENDIAN)
        val found = arrayOfNulls<Int>(chunks.size)
        val entries = readZip(old)
        val same = entries.values.groupBy { it.crc to it.size }
        for (s in u.segments) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val i = s[0].jsonPrimitive.int
            if (found[i] != null) continue
            val c = chunks[i]
            val glue = s[1].jsonPrimitive.int < 0
            val e = u.entries[s[if (glue) 2 else 1].jsonPrimitive.int]
            val offset = s[if (glue) 3 else 2].jsonPrimitive.long
            val named = entries[e[0].jsonPrimitive.content]
            val at = if (glue) named?.let { it.header + offset } else {
                val method = e[1].jsonPrimitive.int
                val twin = same[e[2].jsonPrimitive.long to e[3].jsonPrimitive.long]?.firstOrNull { it.method == method && it.stored == e[4].jsonPrimitive.long }
                (twin ?: named?.takeIf { it.method == method })?.let { dataStart(old, it) + offset }
            }
            if (at == null || at < 0 || at + c.length > old.capacity()) continue
            val part = old.duplicate().apply { position(at.toInt()); limit(at.toInt() + c.length) }
            if (sha(part) == c.sha) found[i] = at.toInt()
        }
        return Plan(u, chunks, old, found)
    }

    private fun dataStart(b: ByteBuffer, e: Entry) = e.header + 30L + u16(b, e.header + 26) + u16(b, e.header + 28)
    private fun ByteBuffer.bytes(at: Int, length: Int) = ByteArray(length).also { val b = duplicate(); b.position(at); b.get(it) }
    private fun u16(b: ByteBuffer, at: Int) = b.getShort(at).toInt() and 0xffff
    private fun u32(b: ByteBuffer, at: Int) = b.getInt(at).toLong() and 0xffffffffL

    private fun readZip(b: ByteBuffer): Map<String, Entry> {
        var end = b.capacity() - 22
        while (end >= 0 && !(b.getInt(end) == 0x06054b50 && end + 22 + u16(b, end + 20) == b.capacity())) end--
        if (end < 0) return emptyMap()
        val out = mutableMapOf<String, Entry>()
        var p = b.getInt(end + 16)
        repeat(u16(b, end + 10)) {
            val n = u16(b, p + 28)
            val name = b.bytes(p + 46, n).decodeToString()
            out[name] = Entry(u16(b, p + 10), u32(b, p + 16), u32(b, p + 20), u32(b, p + 24), b.getInt(p + 42))
            p += 46 + n + u16(b, p + 30) + u16(b, p + 32)
        }
        return out
    }

    private fun sha(b: ByteBuffer) = MessageDigest.getInstance("SHA-256").apply { update(b) }.digest().toHexString()
    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().toHexString()
    }

    private class Problem(text: String) : IOException(text)
    private companion object {
        const val MAX_SIZE = 300_000_000L
        val PACK = Regex("data/[0-9a-f]+\\.bin")
    }
}
