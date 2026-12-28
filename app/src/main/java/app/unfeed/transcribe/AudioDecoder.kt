package app.unfeed.transcribe

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/** Turns the sound of any audio or video file Android can play into 16 kHz mono samples. */
object AudioDecoder {
    const val MAX_MINUTES = 30

    fun decode(file: File): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("There is no sound in this file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                return drain(extractor, codec, format)
            } finally { codec.release() }
        } finally { extractor.release() }
    }

    private fun drain(extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat): FloatArray {
        var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var float = false
        val out = Resampler(rate)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var idle = 0
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            when (val o = codec.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let {
                    rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = it.containsKey(MediaFormat.KEY_PCM_ENCODING) && it.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    out.sourceRate = rate
                }
                in 0..Int.MAX_VALUE -> {
                    idle = 0
                    val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    b.position(info.offset).limit(info.offset + info.size)
                    if (float) b.asFloatBuffer().let { f -> repeat(f.remaining() / channels) { var s = 0f; repeat(channels) { s += f.get() }; out.add(s / channels) } }
                    else b.asShortBuffer().let { f -> repeat(f.remaining() / channels) { var s = 0f; repeat(channels) { s += f.get() / 32768f }; out.add(s / channels) } }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return out.finish()
                    if (out.size > MAX_MINUTES * 60 * SAMPLE_RATE) throw IOException("This recording is longer than $MAX_MINUTES minutes")
                }
                else -> if (inputDone && ++idle > 500) throw IOException("This recording can't be decoded")
            }
        }
    }
}

/** Averages while going down, which is a good enough low-pass filter for speech, and interpolates while going up. */
class Resampler(var sourceRate: Int) {
    private var data = FloatArray(SAMPLE_RATE * 30)
    var size = 0
        private set
    private var phase = 0.0
    private var sum = 0f
    private var count = 0
    private var last = 0f

    fun add(sample: Float) {
        sum += sample; count++
        phase += SAMPLE_RATE.toDouble() / sourceRate
        while (phase >= 1.0) {
            phase -= 1.0
            if (count > 0) { last = sum / count; sum = 0f; count = 0 }
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = last
        }
    }

    fun finish() = data.copyOf(size)
}
