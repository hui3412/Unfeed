package app.unfeed.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

class LinkExpired : IOException("The link to this file has expired")

/** Downloaded voice messages and videos. Oldest files go first when the limit is reached. */
class MediaFiles(private val dir: File, private val http: OkHttpClient, private val limitMb: () -> Int) {
    private val lock = Mutex()

    /** [fetch] is for links that only the service's own library can open. */
    suspend fun get(key: String, url: String, fetch: suspend (String, File) -> Unit): File = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = File(dir, key.replace(Regex("[^A-Za-z0-9]"), "_").takeLast(100))
            if (file.exists()) { file.setLastModified(System.currentTimeMillis()); return@withContext file }
            dir.mkdirs()
            val part = File(dir, file.name + ".part")
            if (url.startsWith("https://")) http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (r.code == 403 || r.code == 404 || r.code == 410) throw LinkExpired()
                if (!r.isSuccessful) throw IOException("The download didn't work (${r.code})")
                part.outputStream().use { r.body!!.byteStream().copyTo(it) }
            } else if (url.isNotEmpty()) fetch(url, part) else throw IOException("There is no file to download")
            if (!part.renameTo(file)) throw IOException("The file can't be saved")
            trim()
            file
        }
    }

    fun trim() {
        var total = size()
        dir.listFiles().orEmpty().sortedBy { it.lastModified() }.dropLast(1).forEach {
            if (total <= limitMb() * 1_000_000L) return
            total -= it.length()
            it.delete()
        }
    }

    fun size() = dir.listFiles().orEmpty().sumOf { it.length() }
    fun clear() { dir.listFiles().orEmpty().forEach { it.delete() } }
}
