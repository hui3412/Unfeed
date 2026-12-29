package app.unfeed.ui

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.unfeed.Account
import app.unfeed.data.Message
import app.unfeed.data.Repository
import app.unfeed.messaging.VoiceInfo
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.max
import kotlin.math.pow

/** Plays one voice message at a time. */
class VoicePlayer(context: Context) {
    private val player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true).build()
    var current by mutableStateOf<String?>(null); private set
    var playing by mutableStateOf(false); private set
    var position by mutableLongStateOf(0L); private set
    var speed by mutableFloatStateOf(1f); private set

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { player.pause(); player.seekTo(0); position = 0 } }
        })
    }

    fun toggle(id: String, file: File) {
        if (current == id) return if (player.isPlaying) player.pause() else player.play()
        current = id
        position = 0
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
        player.prepare()
        player.play()
    }

    fun seek(ms: Long) { player.seekTo(ms); position = ms }
    fun nextSpeed() { speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }; player.setPlaybackSpeed(speed) }
    fun update() { position = player.currentPosition }
    fun release() = player.release()
}

@Composable
fun rememberVoicePlayer(): VoicePlayer {
    val app = app
    val player = remember { VoicePlayer(app) }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player.playing) { while (player.playing) { player.update(); delay(60) } }
    return player
}

@Composable
fun VoiceBubble(account: Account, message: Message, player: VoicePlayer, tint: Color) {
    val voice = message.voice ?: return
    val app = app
    val run = rememberAction()
    var loading by remember { mutableStateOf(false) }
    val active = player.current == message.id
    val duration = max(voice.durationMs, 1)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 220.dp)) {
        IconButton({ run { loading = true; try { player.toggle(message.id, app.voiceFile(account, message)) } finally { loading = false } } }) {
            if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = tint)
            else Icon(if (active && player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (active && player.playing) "Pause" else "Play voice message", Modifier.size(30.dp), tint = tint)
        }
        Waveform(voice.waveform, if (active) player.position.toFloat() / duration else 0f, tint, Modifier.weight(1f, false).width(150.dp).height(32.dp)) { if (active) player.seek((it * duration).toLong()) }
        if (active && (player.playing || player.position > 0)) TextButton(player::nextSpeed, contentPadding = PaddingValues(4.dp), modifier = Modifier.defaultMinSize(44.dp)) {
            Text("${if (player.speed % 1f == 0f) player.speed.toInt() else player.speed}×", color = tint, style = MaterialTheme.typography.labelMedium)
        } else Text(Repository.clock(voice.durationMs), Modifier.padding(horizontal = 10.dp), color = tint, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun Waveform(values: List<Float>, progress: Float, color: Color, modifier: Modifier, seek: (Float) -> Unit = {}) {
    val currentSeek by rememberUpdatedState(seek)
    Canvas(modifier.pointerInput(Unit) { detectTapGestures { currentSeek((it.x / size.width).coerceIn(0f, 1f)) } }) {
        val step = 5.dp.toPx()
        val bars = (size.width / step).toInt().coerceAtLeast(1)
        val top = values.maxOrNull()?.takeIf { it > 0f } ?: 1f
        for (i in 0 until bars) {
            val v = if (values.isEmpty()) 0.2f else {
                val from = i * values.size / bars
                (from..max(from, (i + 1) * values.size / bars - 1)).maxOf { values[it] } / top
            }
            val h = max(3.dp.toPx(), size.height * v)
            drawRoundRect(color.copy(alpha = if (i.toFloat() / bars < progress) 1f else 0.4f), Offset(i * step, (size.height - h) / 2), Size(3.dp.toPx(), h), CornerRadius(2.dp.toPx()))
        }
    }
}

/** Records in the format the service uses for voice messages: AAC in MP4 for Instagram, Opus in Ogg for WhatsApp. */
class VoiceRecorder(private val context: Context, private val folder: File, private val opus: Boolean) {
    val mime = if (opus) "audio/ogg" else "audio/mp4"
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var started = 0L
    val levels = mutableStateListOf<Float>()
    val seconds get() = ((System.currentTimeMillis() - started) / 1000).toInt()

    fun start() {
        folder.mkdirs()
        val target = File(folder, "voice-${System.currentTimeMillis()}.${if (opus) "ogg" else "m4a"}")
        @Suppress("DEPRECATION") val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(if (opus) MediaRecorder.OutputFormat.OGG else MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(if (opus) MediaRecorder.AudioEncoder.OPUS else MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(if (opus) 48_000 else 44_100)
            r.setAudioEncodingBitRate(if (opus) 32_000 else 64_000)
            r.setOutputFile(target)
            r.prepare()
            r.start()
        } catch (e: Exception) { r.release(); target.delete(); throw java.io.IOException("The microphone can't be used right now") }
        recorder = r
        file = target
        levels.clear()
        started = System.currentTimeMillis()
    }

    /** Call about ten times a second. */
    fun sample() { recorder?.let { levels += (it.maxAmplitude / 32767f).coerceIn(0f, 1f).pow(0.6f) } }

    /** Null when nothing useful was recorded. */
    fun stop(): Pair<File, VoiceInfo>? {
        val r = recorder ?: return null
        val length = (System.currentTimeMillis() - started).toInt()
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        val f = file!!
        if (!ok || length < 700) { f.delete(); return null }
        return f to VoiceInfo(length, thin(levels.toList(), 100))
    }

    fun discard() { stop()?.first?.delete() }

    private fun thin(v: List<Float>, count: Int) = if (v.size <= count) v else List(count) { i -> v.subList(i * v.size / count, (i + 1) * v.size / count).max() }
}
