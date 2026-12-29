package app.unfeed.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.unfeed.Account
import app.unfeed.messaging.MediaItem
import app.unfeed.messaging.Post
import app.unfeed.web.WebPurpose
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Plays exactly one video, starts only what was tapped, and stops at the end.
 * There is deliberately no "next": the way out is back to the conversation.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(source: String, modifier: Modifier = Modifier, failed: () -> Unit = {}) {
    val app = app
    val onFailed by rememberUpdatedState(failed)
    var position by rememberSaveable(source) { mutableLongStateOf(0L) }
    val player = remember(source) {
        ExoPlayer.Builder(app).setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true).build().apply {
                setMediaItem(androidx.media3.common.MediaItem.fromUri(source))
                repeatMode = Player.REPEAT_MODE_OFF
                seekTo(position)
                addListener(object : Player.Listener { override fun onPlayerError(error: PlaybackException) = onFailed() })
                prepare()
                playWhenReady = true
            }
    }
    DisposableEffect(player) { onDispose { position = player.currentPosition; player.release() } }
    LifecycleResumeEffect(player) { onPauseOrDispose { player.pause() } }
    AndroidView(
        { context ->
            PlayerView(context).apply {
                setShowNextButton(false); setShowPreviousButton(false); setShowShuffleButton(false); setShowSubtitleButton(false)
                controllerShowTimeoutMs = 2500
                setKeepContentOnPlayerReset(true)
            }
        }, modifier.background(Color.Black), update = { it.player = player }, onRelease = { it.player = null },
    )
}

@Composable
fun ZoomableImage(model: Any, description: String, modifier: Modifier = Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        offset = if (scale == 1f) Offset.Zero else offset + pan * scale
    }
    AsyncImage(
        model, description,
        modifier.fillMaxSize().clipToBounds().pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f }) }
            .transformable(state, { scale > 1f }).graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        contentScale = ContentScale.Fit,
    )
}

@Composable
private fun ViewerFrame(title: String, subtitle: String, go: Navigator, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    MaterialTheme(MaterialTheme.colorScheme.copy(onSurface = Color.White, onSurfaceVariant = Color(0xFFB9B9C2), primary = Color(0xFFB4A1FF))) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(go::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the conversation") }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    actions()
                }
                content()
            }
        }
    }

private sealed interface Loaded { data object Loading : Loaded; data class Ready(val post: Post) : Loaded; data class Failed(val why: String) : Loaded }

@Composable
private fun rememberPost(key: Any, load: suspend () -> Post): Pair<Loaded, () -> Unit> {
    var attempt by remember { mutableIntStateOf(0) }
    var state by remember(key) { mutableStateOf<Loaded>(Loaded.Loading) }
    LaunchedEffect(key, attempt) {
        state = Loaded.Loading
        state = try { Loaded.Ready(load()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Loaded.Failed(explain(e)) }
    }
    return state to { attempt++ }
}

@Composable
private fun ColumnScope.Item(item: MediaItem, retry: () -> Unit) = Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
    if (item.video) VideoPlayer(item.url, Modifier.fillMaxSize(), retry) else key(item.url) { ZoomableImage(item.url, "Photo") }
}

/** Moves only when tapped, and only inside this one post or Story. */
@Composable
private fun Steps(index: Int, count: Int, change: (Int) -> Unit) {
    if (count > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton({ change(index - 1) }, enabled = index > 0) { Icon(Icons.Rounded.ChevronLeft, "Previous") }
        Text("${index + 1} of $count", style = MaterialTheme.typography.bodyMedium)
        IconButton({ change(index + 1) }, enabled = index < count - 1) { Icon(Icons.Rounded.ChevronRight, "Next") }
    }
}

@Composable
fun PostScreen(account: Account, route: PostRoute, go: Navigator) {
    val posts = account.provider.posts
    val (state, retry) = rememberPost(route) { posts?.post(route.mediaId, route.link) ?: throw IllegalStateException("The demo has no real Reels. With your account, the Reel plays here, and only that one.") }
    val post = (state as? Loaded.Ready)?.post
    var index by rememberSaveable { mutableIntStateOf(0) }
    val canOpenPage = route.link.startsWith("https://www.instagram.com/") && account.service == "instagram"
    var refreshed by remember { mutableStateOf(false) }
    ViewerFrame(post?.author?.ifEmpty { null } ?: "Shared with you", post?.authorName.orEmpty(), go, {
        if (canOpenPage) TextButton({ go.web(WebPurpose.SinglePost(route.link)) }) { Text("Like and comment") }
    }) {
        when (state) {
            Loaded.Loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is Loaded.Failed -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Rounded.ErrorOutline, "Can't open this", state.why) {
                    if (posts != null) Row { TextButton(retry) { Text("Try again") }; if (canOpenPage) TextButton({ go.web(WebPurpose.SinglePost(route.link)) }) { Text("Open the page") } }
                }
            }
            is Loaded.Ready -> {
                val items = state.post.items
                val item = items.getOrNull(index) ?: return@ViewerFrame
                Item(item) { if (!refreshed) { refreshed = true; retry() } }
                Steps(index, items.size) { index = it }
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 8.dp)) {
                    if (state.post.caption.isNotBlank()) Caption(state.post.caption)
                    if (item.video) VideoTranscript(account, "reel:${item.mediaId}", item.url, go)
                }
            }
        }
    }
}

@Composable
private fun Caption(text: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Text(text, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        if (text.length > 90 || '\n' in text) TextButton({ open = !open }, contentPadding = PaddingValues(0.dp)) { Text(if (open) "Less" else "More") }
    }
}

@Composable
private fun VideoTranscript(account: Account, id: String, url: String, go: Navigator) {
    val app = app
    val transcript by remember(account, id) { account.repository.dao.watchTranscript(id) }.collectAsStateWithLifecycle(null)
    TranscriptView(id, transcript, Color.White, go) { english -> app.transcriber.start(account.repository.dao, id, "", english) { app.file(account, id, url) } }
}

@Composable
fun StoryScreen(account: Account, route: StoryRoute, go: Navigator) {
    val stories = account.provider.stories
    val (state, retry) = rememberPost(route) { stories?.story(route.igid) ?: throw IllegalStateException("The demo has no Stories.") }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val post = (state as? Loaded.Ready)?.post
    val item = post?.items?.getOrNull(index)
    val left = item?.expiringAt?.takeIf { it > 0 }?.let { it - System.currentTimeMillis() / 1000 }
    val chats by remember(account) { account.repository.dao.inbox() }.collectAsStateWithLifecycle(emptyList())
    val chat = chats.firstOrNull { !it.isGroup && it.people.singleOrNull()?.igid == route.igid }
    ViewerFrame(
        route.name.ifEmpty { post?.author.orEmpty().ifEmpty { "Story" } },
        listOfNotNull(item?.takenAt?.takeIf { it > 0 }?.let { shortAgo(it * 1000) }, left?.takeIf { it > 0 }?.let { if (it >= 3600) "${it / 3600}h left" else "${it / 60 + 1}m left" }).joinToString(" · "), go,
    ) {
        when (state) {
            Loaded.Loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is Loaded.Failed -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Rounded.MoreHoriz, "No Story to show", "There may be none right now, or it's only for some people.") { TextButton(retry) { Text("Try again") } }
            }
            is Loaded.Ready -> if (item != null) {
                Item(item, retry)
                Steps(index, state.post.items.size) { index = it }
                if (chat != null) TextButton({ go.chat(account.service, chat.id) }, Modifier.align(Alignment.CenterHorizontally).padding(8.dp)) { Text("Reply in your conversation") }
            }
        }
    }
}

@Composable
fun MediaScreen(account: Account, route: MediaRoute, go: Navigator) {
    val message by remember(account, route) { account.repository.dao.watchMessage(route.messageId) }.collectAsStateWithLifecycle(null)
    val run = rememberAction()
    var refreshed by remember { mutableStateOf(false) }
    val a = message?.attachments?.getOrNull(route.index)
    val source = a?.localPath?.takeIf { it.isNotEmpty() && File(it).exists() }?.let { "file://$it" } ?: a?.url.orEmpty()
    ViewerFrame(if (a?.kind == "video") "Video" else "Photo", message?.let { shortAgo(it.timestamp) }.orEmpty(), go) {
        val m = message
        if (m == null || a == null) return@ViewerFrame
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Links to files expire after some time; the server gives a new one.
            if (a.kind == "video" && source.isNotEmpty() && !source.startsWith("https://") && !source.startsWith("file://")) {
                // Encrypted on WhatsApp's server, so it's downloaded before it plays.
                val app = app
                val ready by produceState<Result<File>?>(null, m.id, route.index) { value = runCatching { app.attachmentFile(account, m, route.index) } }
                when (val result = ready) {
                    null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else -> result.fold({ VideoPlayer("file://$it", Modifier.fillMaxSize()) }, { EmptyState(Icons.Rounded.ErrorOutline, "Can't open this", explain(it)) })
                }
            } else if (a.kind == "video") VideoPlayer(source, Modifier.fillMaxSize()) { if (!refreshed) { refreshed = true; run { account.repository.refresh(m.conversationId) } } }
            else ZoomableImage(source, "Photo")
        }
        if (a.kind == "video") VideoTranscript(account, "video:${m.id}:${route.index}", a.url, go)
    }
}
