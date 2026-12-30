package app.unfeed

import app.unfeed.update.UpdateState
import app.unfeed.update.Updater
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var downloaded = 0
    private var damage = 0
    private val site by lazy { tmp.newFolder("site") }
    private val dir by lazy { File(tmp.root, "update") }

    @After fun close() = scope.cancel()

    /** Answers like GitHub Pages, from a folder. */
    private fun http(site: File) = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val f = File(site, r.url.encodedPath.removePrefix("/"))
        val all = if (f.exists()) f.readBytes() else null
        val range = r.header("Range")?.let { Regex("bytes=(\\d+)-(\\d+)").matchEntire(it)!!.destructured.let { (a, b) -> a.toInt()..b.toInt() } }
        val body = when { all == null -> ByteArray(0); range != null -> all.copyOfRange(range.first, range.last + 1); else -> all }
        if (range != null) downloaded += body.size
        if (range != null && damage > 0) { damage--; body[0] = (body[0] + 1).toByte() }
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).message("").code(if (all == null) 404 else if (range != null) 206 else 200).body(body.toResponseBody()).build()
    }.build()

    private fun updater(site: File, old: File, version: Int = 1) = Updater("https://updates.test/", http(site), dir, { old }, "app.unfeed", version, scope)
    private suspend fun Updater.settled() = withTimeout(60_000) { state.first { it !is UpdateState.Checking && it !is UpdateState.Downloading && it != UpdateState.Idle } }
    private suspend fun Updater.look(): UpdateState { check(); return settled() }
    private suspend fun Updater.get(): UpdateState { download(); return withTimeout(60_000) { state.first { it is UpdateState.Ready || it is UpdateState.Failed } } }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHexString()
    private fun zip(name: String, vararg entries: Pair<String, ByteArray>): File = tmp.newFile(name).also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, data) in entries) {
                z.putNextEntry(ZipEntry(n).apply { method = ZipEntry.STORED; size = data.size.toLong(); compressedSize = size; crc = CRC32().apply { update(data) }.value })
                z.write(data)
            }
        }
    }

    /** A site for a zip with one entry, "big": what's before it, itself, and the rest. */
    private fun publish(new: File, big: ByteArray, version: Int) {
        val all = new.readBytes()
        val start = 30 + 3
        val parts = listOf(all.copyOfRange(0, start), big, all.copyOfRange(start + big.size, all.size))
        val pack = parts.reduce { a, b -> a + b }
        File(site, "data").mkdirs(); File(site, "data/ab.bin").writeBytes(pack)
        var at = 0
        val chunks = parts.joinToString(",") { """["${sha(it)}",${it.size},0,$at,${it.size},0]""".also { _ -> at += it.size } }
        val crc = CRC32().apply { update(big) }.value
        File(site, "manifest.json").writeText("""{"format":1,"package":"app.unfeed","versionCode":$version,"versionName":"x","size":${all.size},"sha256":"${sha(all)}","certs":[],
            "packs":[["data/ab.bin",${pack.size}]],"chunks":[$chunks],"entries":[["big",0,$crc,${big.size},${big.size}]],"segments":[[0,-1,0,0],[1,0,0],[2,-1,0,${start + big.size}]]}""")
    }

    private val big = ByteArray(100_000) { (it * 31 % 251).toByte() }

    @Test fun `unchanged parts come from the installed app`() = runBlocking {
        val old = zip("old.apk", "first" to ByteArray(500), "big" to big)
        val new = zip("new.apk", "big" to big)
        publish(new, big, 2)
        val u = updater(site, old)
        assertTrue((u.look() as UpdateState.Available).bytes < 1000)
        damage = 1 // one bad answer is simply asked for again
        val ready = u.get() as UpdateState.Ready
        assertArrayEquals(new.readBytes(), ready.apk.readBytes()); assertTrue(downloaded < 2000)
        assertEquals(1, dir.list()!!.size)
        assertTrue("found again after a restart", updater(site, old).look() is UpdateState.Ready)
        updater(site, old, 2).cleanUp(); assertEquals(0, dir.list()!!.size)
    }

    @Test fun `a quick tap on download counts`() = runBlocking {
        val old = zip("old.apk", "first" to ByteArray(500), "big" to big)
        publish(zip("new.apk", "big" to big), big, 2)
        repeat(200) { dir.deleteRecursively(); val u = updater(site, old); u.look(); assertTrue(u.get() is UpdateState.Ready) }
    }

    @Test fun `nothing newer, nothing there`() = runBlocking {
        val old = zip("old.apk", "big" to big)
        assertTrue(updater(site, old).look() is UpdateState.Failed)
        publish(old, big, 1); assertEquals(UpdateState.Newest, updater(site, old).look())
    }

    @Test fun `a wrong file is never offered`() = runBlocking {
        val old = zip("old.apk", "big" to big)
        publish(old, big, 2)
        File(site, "manifest.json").run { writeText(readText().replace(Regex("\"sha256\":\"..")) { "\"sha256\":\"zz" }) }
        val u = updater(site, old); u.look()
        assertTrue(u.get() is UpdateState.Failed); assertFalse(File(dir, "Unfeed-2.apk").exists())
    }

    /** With real files: UNFEED_UPDATE_TEST=/folder holding old.apk, new.apk and site/. */
    @Test fun `real versions`() = runBlocking {
        val real = System.getenv("UNFEED_UPDATE_TEST")?.let(::File)
        assumeTrue(real != null)
        val u = updater(File(real, "site"), File(real, "old.apk"))
        println("REAL " + u.look())
        assertArrayEquals(File(real, "new.apk").readBytes(), (u.get() as UpdateState.Ready).apk.readBytes())
        println("REAL downloaded $downloaded")
    }
}
