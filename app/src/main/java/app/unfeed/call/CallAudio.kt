package app.unfeed.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.PowerManager
import kotlin.concurrent.thread

/** Microphone and earpiece during a call: 16-bit mono sound at 16 kHz in both directions. */
class CallAudio(context: Context, private val heard: (ByteArray) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).setAudioAttributes(attributes).setOnAudioFocusChangeListener {}.build()
    /** Turns the screen off at the ear. */
    private val ear = context.getSystemService(PowerManager::class.java)
        .takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
        ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "unfeed:call")?.apply { setReferenceCounted(false) }
    @Volatile private var running = false
    private var track: AudioTrack? = null

    /** The microphone permission has to be there already. */
    @SuppressLint("MissingPermission", "WakelockTimeout")
    @Synchronized fun start() {
        if (running) return
        running = true
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        headset()
        val size = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(RATE / 2)
        track = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(size).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build().apply { play() }
        ear?.acquire()
        thread(name = "call microphone") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // This source also removes the echo of the other person's voice.
            val mic = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min.coerceAtLeast(FRAME * 4)) }.getOrNull()
            try {
                if (mic?.state != AudioRecord.STATE_INITIALIZED) return@thread
                mic.startRecording()
                val frame = ByteArray(FRAME)
                while (running) {
                    val n = mic.read(frame, 0, frame.size)
                    if (n < 0) break
                    if (n > 0) heard(frame.copyOf(n))
                }
            } finally { runCatching { mic?.stop() }; mic?.release() }
        }
    }

    /** Never waits: sound that doesn't fit is dropped, or the call would lag behind. */
    @Synchronized fun play(pcm: ByteArray) { track?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING) }

    @SuppressLint("WakelockTimeout")
    @Synchronized fun speaker(on: Boolean) {
        if (!running) return
        if (Build.VERSION.SDK_INT >= 31) {
            if (on) audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let(audio::setCommunicationDevice)
            else { audio.clearCommunicationDevice(); headset() }
        } else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = on }
        if (on) ear?.release() else ear?.acquire()
    }

    /** Wired headsets are used by themselves, wireless ones have to be chosen. */
    private fun headset() {
        if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let(audio::setCommunicationDevice)
    }

    @Synchronized fun stop() {
        if (!running) return
        running = false
        runCatching { track?.stop() }
        track?.release()
        track = null
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = false }
        audio.mode = AudioManager.MODE_NORMAL
        audio.abandonAudioFocusRequest(focus)
        ear?.release()
    }

    private companion object {
        const val RATE = 16_000
        const val FRAME = 640 // 20 ms
    }
}
