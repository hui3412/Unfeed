package app.unfeed.ui

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.Account
import app.unfeed.App
import app.unfeed.data.*
import app.unfeed.messaging.Attachment
import app.unfeed.messaging.Share
import app.unfeed.web.WebPurpose
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val PAGE = 60

@Composable
fun ChatScreen(account: Account, id: String, go: Navigator) {
    val app = app
    val repository = account.repository
    val chat by remember(account, id) { repository.dao.watchConversation(id) }.collectAsStateWithLifecycle(null)
    var limit by rememberSaveable(id) { mutableIntStateOf(PAGE) }
    val messages by remember(account, id, limit) { repository.dao.messages(id, limit) }.collectAsStateWithLifecycle(emptyList())
    val transcripts by remember(account, id) { repository.dao.transcripts(id) }.collectAsStateWithLifecycle(emptyList())
    val byMessage = remember(transcripts) { transcripts.associateBy { it.id } }
    val me by repository.me.collectAsStateWithLifecycle()
    val status by repository.status.collectAsStateWithLifecycle()
    val typing by repository.typing.collectAsStateWithLifecycle()
    val run = rememberAction()
    val player = rememberVoicePlayer()
    val list = rememberLazyListState()
    var replyTo by remember { mutableStateOf<Message?>(null) }
    var editing by remember { mutableStateOf<Message?>(null) }
    var selected by remember { mutableStateOf<Message?>(null) }
    var loadingOlder by remember { mutableStateOf(false) }
    val currentMessages by rememberUpdatedState(messages)
    val currentChat by rememberUpdatedState(chat)

    LifecycleResumeEffect(account, id) {
        repository.openConversation = id
        onPauseOrDispose { if (repository.openConversation == id) repository.openConversation = null }
    }
    val newest = messages.firstOrNull { it.state == SendState.SENT }?.id
    LaunchedEffect(account, id) { runCatching { repository.refresh(id) } }
    LaunchedEffect(account, id, newest, chat?.request) {
        if (newest != null && chat?.request == false) { repository.markRead(id) }
    }
    val last = messages.firstOrNull()
    LaunchedEffect(last?.id) {
        // Follow new messages, unless the person is reading further up. Their own message always comes into view.
        if (last != null && (last.senderId == me?.id || list.firstVisibleItemIndex <= 2)) list.scrollToItem(0)
    }
    LaunchedEffect(list, account, id) {
        // The spinner isn't counted, or showing it would start the next load.
        snapshotFlow { minOf(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0, currentMessages.size - 1) to currentMessages.size }
            .filter { (last, size) -> size > 0 && last >= size - 10 }.distinctUntilChanged().collect { (_, size) ->
                if (size >= limit) limit += PAGE
                else if (!loadingOlder && currentChat?.hasOlder == true) run { loadingOlder = true; try { repository.loadOlder(id); limit += PAGE } finally { loadingOlder = false } }
            }
    }

    val c = chat ?: return Scaffold(topBar = { BackBar("", go::back) }) { p -> Box(Modifier.padding(p).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
    val myId = me?.id.orEmpty()

    Scaffold(
        topBar = { ChatBar(account, c, go) },
        bottomBar = {
            if (c.request) RequestBar(account, c, go) else Composer(account, c, replyTo, editing, { replyTo = null; editing = null })
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding)) {
            ConnectionBanner(account, status, go)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(horizontal = 12.dp, vertical = 8.dp), reverseLayout = true) {
                typing[id]?.takeIf { it.isNotEmpty() }?.let { names ->
                    item("typing") { Text((if (c.isGroup) names.joinToString() + if (names.size > 1) " are" else " is" else names.first() + " is") + " typing…", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
                itemsIndexed(messages, key = { _, m -> m.otid.ifEmpty { m.id } }) { i, m ->
                    val above = messages.getOrNull(i + 1)
                    val below = messages.getOrNull(i - 1)
                    Column(Modifier.animateItem().fillMaxWidth()) {
                        if (above == null || !sameDay(above.timestamp, m.timestamp)) Text(
                            dayName(m.timestamp), Modifier.fillMaxWidth().padding(vertical = 16.dp), textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MessageItem(
                            m, c, myId, joinsAbove = above?.senderId == m.senderId && above.kind != "system" && m.timestamp - above.timestamp < 5 * 60_000,
                            joinsBelow = below?.senderId == m.senderId && below.kind != "system" && below.timestamp - m.timestamp < 5 * 60_000,
                            byMessage[m.id], player, account, go, { selected = m }, { run { repository.retry(m) } },
                        )
                        if (i == 0 || (messages.take(i).none { it.senderId == myId })) SeenBy(m, c, myId)
                    }
                }
                if (loadingOlder) item("older") { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) } }
            }
        }
    }

    selected?.let { m ->
        MessageMenu(m, m.senderId == myId, c.request, { selected = null }, { replyTo = m; editing = null }, { editing = m; replyTo = null }, account)
    }
}

/** Shown once, under the newest message this person sent. */
@Composable
private fun SeenBy(m: Message, c: Conversation, myId: String) {
    if (m.senderId != myId || m.state != SendState.SENT) return
    val seen = c.people.filter { (c.readUpTo[it.id] ?: 0) >= m.timestamp }
    if (seen.isEmpty()) return
    Text(
        if (!c.isGroup) "Seen" else if (seen.size == c.people.size) "Seen by everyone" else "Seen by " + seen.joinToString { it.displayName.substringBefore(' ') },
        Modifier.fillMaxWidth().padding(end = 6.dp, top = 2.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatBar(account: Account, c: Conversation, go: Navigator) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var members by remember { mutableStateOf(false) }
    val run = rememberAction()
    TopAppBar(
        title = {
            Row(
                Modifier.clip(MaterialTheme.shapes.small).clickable { if (c.isGroup) members = true else c.people.firstOrNull()?.let { go.person(c.service, it) } }.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConversationAvatar(c, 38.dp)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(c.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = if (c.isGroup) "${c.people.size + 1} people" else c.people.firstOrNull()?.username.orEmpty()
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        },
        navigationIcon = { IconButton(go::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
        actions = {
            val person = c.people.singleOrNull()
            if (!c.isGroup && !c.request && person != null && c.service != "demo") {
                val context = LocalContext.current
                IconButton({ run { openForCall(context, c.service, account.provider.name, person) } }) { Icon(Icons.Rounded.Call, "Call in ${account.provider.name}") }
            }
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(if (c.muted) "Unmute" else "Mute") }, { menu = false; run { account.repository.mute(c.id, !c.muted) } })
                DropdownMenuItem({ Text("Delete transcripts") }, { menu = false; run { account.repository.dao.deleteTranscripts(c.id) } })
                DropdownMenuItem({ Text("Delete conversation") }, { menu = false; confirm = true })
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
    if (confirm) AlertDialog(
        { confirm = false }, title = { Text("Delete this conversation?") },
        text = { Text("It disappears from ${account.provider.name} on all your devices. The other people keep their copy.") },
        confirmButton = { TextButton({ confirm = false; run { account.repository.deleteConversation(c.id); go.back() } }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
    if (members) ModalBottomSheet({ members = false }) {
        Text("In this group", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            items(c.people.size) { i -> PersonRow(c.people[i]) { members = false; go.person(c.service, c.people[i]) } }
        }
    }
}

@Composable
private fun RequestBar(account: Account, c: Conversation, go: Navigator) {
    val run = rememberAction()
    Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(20.dp)) {
        Text("${c.displayTitle} wants to message you. They'll only know you've seen it if you accept.", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ run { account.repository.deleteConversation(c.id); go.back() } }, Modifier.weight(1f)) { Text("Delete") }
            Button({ run { account.repository.acceptRequest(c.id) } }, Modifier.weight(1f)) { Text("Accept") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageItem(
    m: Message, c: Conversation, myId: String, joinsAbove: Boolean, joinsBelow: Boolean, transcript: Transcript?,
    player: VoicePlayer, account: Account, go: Navigator, select: () -> Unit, retry: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (m.kind == "system") return Text(m.text, Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    val mine = m.senderId == myId
    val back = if (mine) colors.primaryContainer else colors.surfaceContainerHigh
    val front = if (mine) colors.onPrimaryContainer else colors.onSurface
    val big = 20.dp
    val small = 6.dp
    val shape = if (mine) RoundedCornerShape(big, if (joinsAbove) small else big, if (joinsBelow) small else big, big) else RoundedCornerShape(if (joinsAbove) small else big, big, big, if (joinsBelow) small else big)
    Row(Modifier.fillMaxWidth().padding(top = if (joinsAbove) 2.dp else 10.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
        val person = c.person(m.senderId)
        if (!mine && c.isGroup) {
            if (!joinsBelow && person != null) PersonAvatar(person, 28.dp, Modifier.clickable { go.person(c.service, person) }) else Spacer(Modifier.width(28.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.widthIn(max = 300.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            if (!mine && c.isGroup && !joinsAbove) Text(person?.displayName ?: "Someone", Modifier.padding(start = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            Column(Modifier.clip(shape).background(back).combinedClickable(onLongClickLabel = "Message options", onLongClick = select, onClick = { if (m.state == SendState.FAILED) retry() })) {
                m.reply?.let { ReplyPreview(it.text.ifBlank { "Earlier message" }, if (it.senderId == myId) "You" else c.person(it.senderId)?.displayName.orEmpty(), front) }
                val visuals = m.attachments.withIndex().filter { it.value.kind in setOf("image", "video", "gif", "sticker") }
                if (visuals.isNotEmpty()) Visuals(m, visuals, c.service, go, select)
                if (m.voice != null) {
                    VoiceBubble(account, m, player, front)
                    if (m.state == SendState.SENT) { val app = app; TranscriptView(m.id, transcript, front, go) { app.transcribe(account, m, it) } }
                }
                m.attachments.forEachIndexed { i, a -> if (a.kind == "file") FileRow(account, m, i, front) }
                m.share?.let { ShareCard(it, m, front, account, go, select) }
                when {
                    m.kind == "viewonce" || m.kind == "unsupported" -> Text(
                        if (m.kind == "viewonce") "View-once photo or video. Open ${account.provider.name} to see it." else "Unfeed can't show this message. Open ${account.provider.name} to see it.",
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = front.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium,
                    )
                    m.text.isNotEmpty() -> MessageText(m.text, front, go)
                }
            }
            if (m.reactions.isNotEmpty()) Row(
                Modifier.padding(horizontal = 8.dp).offset(y = (-6).dp).clip(CircleShape).background(colors.background).padding(2.dp).clip(CircleShape).background(colors.surfaceContainerHighest)
                    .clickable(onClickLabel = "React", onClick = select).padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(m.reactions.map { it.emoji }.distinct().take(4).joinToString("") + if (m.reactions.size > 1) " ${m.reactions.size}" else "", style = MaterialTheme.typography.labelMedium)
            }
            val note = when {
                m.state == SendState.SENDING -> "Sending…"
                m.state == SendState.FAILED -> "Not sent. Tap to try again."
                m.edited && !joinsBelow -> timeOfDay(m.timestamp) + " · Edited"
                !joinsBelow -> timeOfDay(m.timestamp)
                else -> null
            }
            if (note != null) Text(note, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = if (m.state == SendState.FAILED) colors.error else colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReplyPreview(text: String, who: String, front: Color) = Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp).height(IntrinsicSize.Min)) {
    Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(front.copy(alpha = 0.5f)))
    Column(Modifier.padding(start = 8.dp)) {
        if (who.isNotEmpty()) Text(who, style = MaterialTheme.typography.labelMedium, color = front)
        Text(text, style = MaterialTheme.typography.bodySmall, color = front.copy(alpha = 0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private val links = Regex("https?://[^\\s<>\"]+[^\\s<>\".,;:!?)\\]]")

@Composable
private fun MessageText(text: String, color: Color, go: Navigator) {
    val app = app
    val open = LocalUriHandler.current
    val styled = remember(text) {
        buildAnnotatedString {
            var at = 0
            for (match in links.findAll(text)) {
                append(text.substring(at, match.range.first))
                withLink(LinkAnnotation.Clickable(match.value, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))) { openLink(match.value, app, go) { runCatching { open.openUri(it) } } }) { append(match.value) }
                at = match.range.last + 1
            }
            append(text.substring(at))
        }
    }
    val emojiOnly = text.length <= 12 && text.none { it.isLetterOrDigit() } && text.any { it.isSurrogate() }
    Text(styled, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), color = color, style = if (emojiOnly) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.bodyLarge)
}

/** Reels, posts and Stories open one at a time in the app. Other links go to the browser. */
private fun openLink(url: String, app: App, go: Navigator, browser: (String) -> Unit) {
    // An Instagram link in another chat also opens here when Instagram is connected.
    val s = app.account("instagram")?.provider?.posts?.inspect(url) ?: Share("link", url)
    if (s.kind == "reel" || s.kind == "post") go.post("instagram", s.mediaId, s.url) else if (s.url.isNotEmpty()) browser(s.url)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Visuals(m: Message, items: List<IndexedValue<Attachment>>, service: String, go: Navigator, select: () -> Unit) {
    val single = items.size == 1
    FlowRow(maxItemsInEachRow = 2, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((i, a) in items) {
            val ratio = if (a.width > 0 && a.height > 0) (a.width.toFloat() / a.height).coerceIn(0.6f, 1.8f) else 1f
            val size = if (a.kind == "sticker") Modifier.size(140.dp) else if (single) Modifier.width(260.dp).aspectRatio(ratio) else Modifier.size(140.dp)
            Box(size.combinedClickable(onLongClick = select, onClick = { if (a.kind == "image" || a.kind == "video") go.media(service, m.id, i) }).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                val source: Any = a.localPath.takeIf { it.isNotEmpty() }?.let(::File) ?: if (a.kind == "gif" || a.kind == "sticker") a.url else if (a.kind == "image" && a.preview.startsWith("data:")) a.url else a.preview.ifEmpty { a.url }
                AsyncImage(source, when (a.kind) { "video" -> "Video"; "gif", "sticker" -> a.name.ifEmpty { a.kind }; else -> "Photo" }, Modifier.matchParentSize(), contentScale = if (a.kind == "sticker") ContentScale.Fit else ContentScale.Crop)
                if (a.kind == "video") PlayBadge()
            }
        }
    }
}

@Composable
fun PlayBadge() = Box(Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(32.dp), tint = Color.White) }

@Composable
private fun FileRow(account: Account, m: Message, index: Int, front: Color) {
    val app = app
    val a = m.attachments[index]
    val open = LocalUriHandler.current
    val context = LocalContext.current
    val run = rememberAction()
    var loading by remember { mutableStateOf(false) }
    Row(Modifier.clickable(enabled = !loading) {
        if (a.url.startsWith("https://")) runCatching { open.openUri(a.url) }
        else run { loading = true; try { openFile(context, app.attachmentFile(account, m, index), a.name) } finally { loading = false } }
    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = front) else Icon(Icons.Rounded.AttachFile, null, tint = front)
        Text(a.name.ifEmpty { "File" }, Modifier.padding(start = 10.dp), color = front, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Hands a copy of one file to another app. The name comes from the sender, so only harmless characters are kept. */
private suspend fun openFile(context: Context, file: File, name: String) {
    val folder = File(context.cacheDir, "open")
    val copy = withContext(Dispatchers.IO) {
        folder.deleteRecursively()
        folder.mkdirs()
        file.copyTo(File(folder, name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trimStart('.').takeLast(80).ifBlank { "file" }))
    }
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(copy.extension.lowercase()) ?: "application/octet-stream"
    if (copy.extension.lowercase() in setOf("apk", "apks", "xapk")) throw IOException("Unfeed doesn't open app files from chats.")
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", copy)
    try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    catch (_: android.content.ActivityNotFoundException) { throw IOException("No app on this phone opens this kind of file.") }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShareCard(s: Share, m: Message, front: Color, account: Account, go: Navigator, select: () -> Unit) {
    val open = LocalUriHandler.current
    val click = {
        when (s.kind) {
            "reel", "post" -> go.post(account.service, s.mediaId, s.url, s.title)
            "story" -> { val owner = Regex("[?&]reel_id=(\\d+)").find(s.url)?.groupValues?.get(1); if (owner != null) go.story(account.service, owner, s.author) else Unit }
            "profile" -> go.web(WebPurpose.Profile(s.url.substringAfter("instagram.com/").substringBefore('/').substringBefore('?')))
            else -> if (s.url.isNotEmpty()) { runCatching { open.openUri(s.url) }; Unit } else Unit
        }
    }
    Column(Modifier.width(240.dp).combinedClickable(onLongClick = select, onClick = click)) {
        if (s.preview.isNotEmpty() || s.kind == "reel") Box(
            Modifier.fillMaxWidth().aspectRatio(if (s.kind == "reel" || s.kind == "story") 0.8f else 1.2f).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center,
        ) {
            if (s.preview.isNotEmpty()) AsyncImage(s.preview, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (s.kind == "reel") PlayBadge()
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            val label = when (s.kind) { "reel" -> "Reel"; "post" -> "Post"; "story" -> "Story"; "profile" -> "Profile"; else -> runCatching { java.net.URI(s.url).host?.removePrefix("www.") }.getOrNull() ?: "Link" }
            Text(listOf(label, s.author).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = front.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s.title.isNotEmpty() && s.title != s.author) Text(s.title, style = MaterialTheme.typography.bodyMedium, color = front, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageMenu(m: Message, mine: Boolean, request: Boolean, close: () -> Unit, reply: () -> Unit, edit: () -> Unit, account: Account) {
    val run = rememberAction()
    val clipboard = LocalClipboard.current
    val sent = m.state == SendState.SENT && !request
    @Composable fun Item(icon: ImageVector, text: String, click: () -> Unit) = ListItem(
        { Text(text) }, Modifier.clickable { close(); click() }, leadingContent = { Icon(icon, null) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
    ModalBottomSheet(close) {
        if (sent) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("❤️", "😂", "😮", "😢", "😡", "👍", "🔥").forEach { emoji ->
                Text(emoji, Modifier.clip(CircleShape).clickable(onClickLabel = "React") { close(); run { account.repository.react(m, emoji) } }.padding(9.dp), style = MaterialTheme.typography.headlineSmall)
            }
        }
        if (sent) Item(Icons.AutoMirrored.Rounded.Reply, "Reply", reply)
        if (m.text.isNotEmpty()) Item(Icons.Rounded.ContentCopy, "Copy") { run { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Message", m.text))) } }
        if (sent && mine && m.kind == "text") Item(Icons.Rounded.Edit, "Edit", edit)
        if (sent && mine) Item(Icons.Rounded.Undo, "Unsend for everyone") { run { account.repository.unsend(m) } }
        if (m.state == SendState.FAILED) {
            Item(Icons.Rounded.Refresh, "Try again") { run { account.repository.retry(m) } }
            Item(Icons.Rounded.Delete, "Delete") { run { account.repository.deleteLocal(m) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Copies a picked file, because the permission to read it ends with this screen. */
private suspend fun copyIn(context: Context, folder: File, uri: Uri, onlyJpeg: Boolean): Pair<File, String> = withContext(Dispatchers.IO) {
    val type = context.contentResolver.getType(uri) ?: "application/octet-stream"
    folder.mkdirs()
    val file = File(folder, "${System.currentTimeMillis()}.${MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "bin"}")
    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("This file can't be opened")
    // Instagram takes JPEG, PNG and GIF. Other photo formats, like HEIC and WebP, are converted.
    // WhatsApp only takes JPEG. Converting also turns the photo upright and drops the place it was taken.
    if (type.startsWith("image/") && (onlyJpeg || type !in setOf("image/jpeg", "image/png", "image/gif"))) {
        input.close()
        val bitmap = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (long > 2560) d.setTargetSize(info.size.width * 2560 / long, info.size.height * 2560 / long)
        }
        val jpeg = File(folder, file.nameWithoutExtension + ".jpg")
        jpeg.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        jpeg to "image/jpeg"
    } else {
        input.use { i -> file.outputStream().use { i.copyTo(it) } }
        file to type
    }
}

@Composable
private fun Composer(account: Account, c: Conversation, replyTo: Message?, editing: Message?, clear: () -> Unit) {
    val app = app
    val context = LocalContext.current
    val repository = account.repository
    val run = rememberAction()
    val colors = MaterialTheme.colorScheme
    var text by rememberSaveable(c.id) { mutableStateOf(c.draft) }
    val recorder = remember { VoiceRecorder(context, app.sentFiles, account.provider.capabilities.opusVoice) }
    var recording by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }

    LaunchedEffect(editing?.id) { if (editing != null) text = editing.text }
    LaunchedEffect(text, editing) { if (editing == null) { delay(400); repository.dao.draft(c.id, text) } }
    // Says "typing" at most every few seconds, and "stopped" a little after the last letter.
    var typingSince by remember { mutableLongStateOf(0L) }
    LaunchedEffect(text) {
        if (text.isBlank() || text == c.draft && typingSince == 0L) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - typingSince > 4000) { typingSince = now; app.scope.launch { repository.setTyping(c, true) } }
        delay(5000)
        typingSince = 0
        repository.setTyping(c, false)
    }
    LaunchedEffect(recording) { while (recording) { recorder.sample(); seconds = recorder.seconds; delay(100) } }
    DisposableEffect(recorder) { onDispose { recorder.discard() } }

    // Sending goes on when the screen is left. Failed messages stay visible with a way to try again.
    fun send(block: suspend () -> Unit) = app.scope.launch { app.keepConnected("send", 60_000); runCatching { block() } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        val reply = replyTo
        clear()
        uris.forEach { uri -> run { val (file, type) = copyIn(context, app.sentFiles, uri, account.provider.capabilities.onlyJpeg); send { repository.sendFile(c, file, type, null, reply) } } }
    }
    val start = { run { recorder.start(); recording = true } }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) start() else run { throw IOException("Allow the microphone in Android's settings to record voice messages.") } }

    Column(Modifier.background(colors.background).navigationBarsPadding().imePadding()) {
        AnimatedVisibility(replyTo != null || editing != null) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (editing != null) "Edit message" else "Reply to " + (replyTo?.let { c.person(it.senderId)?.displayName } ?: "yourself"), style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    Text((editing ?: replyTo)?.let(Repository::describe).orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                }
                IconButton({ if (editing != null) text = ""; clear() }) { Icon(Icons.Rounded.Close, "Cancel") }
            }
        }
        Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (recording) {
                IconButton({ recorder.discard(); recording = false }) { Icon(Icons.Rounded.Delete, "Discard recording") }
                Row(Modifier.weight(1f).height(48.dp).clip(CircleShape).background(colors.surfaceContainerHigh).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(colors.error))
                    Text(Repository.clock(seconds * 1000), Modifier.padding(horizontal = 12.dp))
                    Waveform(recorder.levels.takeLast(40), 1f, colors.primary, Modifier.weight(1f).height(28.dp))
                }
            } else {
                IconButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }, enabled = editing == null) { Icon(Icons.Rounded.Image, "Send photos or videos") }
                TextField(
                    text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 6, shape = RoundedCornerShape(24.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.surfaceContainerHigh, unfocusedContainerColor = colors.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
            }
            Spacer(Modifier.width(4.dp))
            val hasText = text.isNotBlank()
            FilledIconButton({
                when {
                    recording -> { recording = false; val reply = replyTo; clear(); recorder.stop()?.let { (file, info) -> send { repository.sendFile(c, file, recorder.mime, info, reply) } } }
                    editing != null -> { val m = editing; val new = text.trim(); text = ""; clear(); if (new != m.text) run { repository.edit(m, new) } }
                    hasText -> { val t = text; val reply = replyTo; text = ""; typingSince = 0; clear(); send { repository.send(c, t, reply) } }
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> start()
                    else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
                }
            }, Modifier.size(48.dp), enabled = editing == null || hasText) {
                Icon(if (recording || hasText || editing != null) Icons.AutoMirrored.Rounded.Send else Icons.Rounded.Mic, if (recording || hasText || editing != null) "Send" else "Record voice message")
            }
        }
    }
}
