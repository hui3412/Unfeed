package app.unfeed.transcribe

import android.os.Build
import java.io.File

/** Thin wrapper around src/main/cpp. Only one transcription runs at a time (see [Transcriber]). */
object Whisper {
    /** The library uses instructions that 64-bit phones from before about 2018 don't have. */
    val supported: Boolean by lazy {
        val cpu = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        val fast = Build.SUPPORTED_ABIS.first() != "arm64-v8a" || (Regex("\\basimddp\\b") in cpu && Regex("\\basimdhp\\b") in cpu)
        fast && runCatching { System.loadLibrary("unfeed_whisper") }.isSuccess
    }

    external fun open(path: String): Long
    external fun close(context: Long)
    external fun cancel(on: Boolean)
    external fun run(context: Long, pcm: FloatArray, threads: Int, languages: String, translate: Boolean): ByteArray?
}
