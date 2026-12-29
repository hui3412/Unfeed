package app.unfeed.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.Account
import app.unfeed.data.Conversation
import app.unfeed.messaging.ConnectionState
import app.unfeed.messaging.ConnectionStatus
import app.unfeed.messaging.Person
import app.unfeed.web.WebPurpose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf

/** The conversations of all accounts together, or null while they load. */
@Composable
fun rememberChats(accounts: List<Account>): List<Conversation>? = remember(accounts) {
    combine(accounts.map { it.repository.dao.inbox() }) { all -> all.flatMap { it }.sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.lastActivity }) }
}.collectAsStateWithLifecycle(null).value

@Composable
fun InboxScreen(accounts: List<Account>, go: Navigator) {
    val chats = rememberChats(accounts)
    val currentChats by rememberUpdatedState(chats)
    val withRequests = accounts.firstOrNull { it.provider.capabilities.requests }
    val withStories = accounts.firstOrNull { it.provider.stories != null }
    val requests by remember(withRequests) { withRequests?.repository?.dao?.requests() ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val states = accounts.map { a -> a to a.repository.status.collectAsStateWithLifecycle().value }
    val typing = accounts.associate { a -> a.service to a.repository.typing.collectAsStateWithLifecycle().value }
    val demo = accounts.any { it.service == "demo" }
    val list = rememberLazyListState()
    val run = rememberAction()
    var loadingMore by remember { mutableStateOf(false) }

    LaunchedEffect(list, accounts) {
        snapshotFlow { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4 && !currentChats.isNullOrEmpty() }
            .distinctUntilChanged().filter { it }.collect {
                val more = accounts.filter { it.repository.hasMoreConversations }
                if (!loadingMore && more.isNotEmpty()) run { loadingMore = true; try { more.forEach { it.repository.loadMoreConversations() } } finally { loadingMore = false } }
            }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Inbox", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
            IconButton(go::search) { Icon(Icons.Rounded.Search, "Search") }
            IconButton({ go.settings() }) { Icon(Icons.Rounded.Settings, "Settings") }
        }
        states.forEach { (a, status) -> key(a.service) { ConnectionBanner(a, status, go) } }
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
            if (demo) item("demo") {
                Text("Demo with made-up people and chats", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (withStories != null) {
                item("stories") { StoriesRow(chats.orEmpty().filter { it.service == withStories.service }.flatMap { it.people }.distinctBy { it.id }) { go.story(withStories.service, it.igid, it.displayName) } }
                item("notes") { LinkRow(Icons.Outlined.ChatBubbleOutline, "Notes", "On Instagram's own page") { go.web(WebPurpose.Notes) } }
            }
            item("messages") {
                Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Messages", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (withRequests != null) TextButton(go::requests) { Text(if (requests.isEmpty()) "Requests" else "Requests (${requests.size})") }
                }
            }
            val waiting = states.any { it.second.state in setOf(ConnectionState.CONNECTING, ConnectionState.OFFLINE) }
            if (chats == null || (chats.isEmpty() && waiting)) item("loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (chats.isEmpty()) item("empty") {
                EmptyState(
                    Icons.AutoMirrored.Rounded.Chat, "No conversations yet",
                    if (accounts.any { !it.provider.capabilities.serverHistory }) "After linking WhatsApp, your phone sends the recent chats. That can take a few minutes." else "Find someone in Friends to say hello.",
                )
            } else items(chats, key = { it.service + "/" + it.id }) { c ->
                ConversationRow(c, typing[c.service]?.get(c.id).orEmpty(), Modifier.animateItem(), accounts.size > 1) { go.chat(c.service, c.id) }
            }
            if (loadingMore) item("more") { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) } }
        }
    }
}

@Composable
private fun StoriesRow(people: List<Person>, open: (Person) -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val withStory = people.filter { it.igid.isNotEmpty() && it.hasStory(now) }.sortedWith(compareBy<Person> { it.storySeenAt >= it.storyAt }.thenByDescending { it.storyAt })
    if (withStory.isEmpty()) return
    Column {
        Text("Stories", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) {
            items(withStory, key = { it.id }) { p ->
                Column(
                    Modifier.width(80.dp).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "Open Story") { open(p) }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    StoryAvatar(p, 66.dp, p.storySeenAt < p.storyAt)
                    Text(p.displayName.substringBefore(' '), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp))
                }
            }
        }
    }
}

@Composable
fun LinkRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, click: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = click).padding(14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ConnectionBanner(account: Account, status: ConnectionStatus, go: Navigator) {
    // Short interruptions are normal and not worth a banner.
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(status.state) {
        if (status.state == ConnectionState.CONNECTED || status.state == ConnectionState.OFFLINE) visible = false
        else { if (status.state != ConnectionState.NEEDS_ATTENTION) delay(1500); visible = true }
    }
    AnimatedVisibility(visible) {
        val problem = status.state == ConnectionState.NEEDS_ATTENTION
        val colors = MaterialTheme.colorScheme
        val name = account.provider.name
        val whatsApp = account.service == "whatsapp"
        val uri = LocalUriHandler.current
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(MaterialTheme.shapes.medium)
                .background(if (problem) colors.errorContainer else colors.surfaceContainer).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!problem) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(
                when {
                    !problem && status.state == ConnectionState.CONNECTING -> "Connecting to $name…"
                    !problem -> "Reconnecting to $name…"
                    status.error == "logged_out" -> if (whatsApp) "WhatsApp is no longer linked." else "$name signed you out."
                    status.error == "outdated" -> "Unfeed is too old for $name."
                    status.error == "suspended" -> if (whatsApp) "WhatsApp has blocked this account for now." else "$name has suspended this account."
                    status.error in setOf("challenge", "consent", "restricted") -> "$name needs you to check something."
                    status.error == "rate_limited" -> "$name asks to slow down. Try again later."
                    else -> "Can't connect to $name."
                },
                Modifier.weight(1f).padding(horizontal = if (problem) 0.dp else 12.dp, vertical = 6.dp),
                color = if (problem) colors.onErrorContainer else colors.onSurface, style = MaterialTheme.typography.bodyMedium,
            )
            if (problem) TextButton({
                when {
                    status.error == "logged_out" -> if (whatsApp) go.whatsApp() else go.web(WebPurpose.Login)
                    status.error == "outdated" -> runCatching { uri.openUri(UPDATE_PAGE) }
                    status.url.isNotEmpty() -> go.web(WebPurpose.Attention(status.url))
                    else -> account.provider.poke()
                }
            }) { Text(if (status.error == "logged_out") (if (whatsApp) "Link again" else "Sign in") else if (status.error == "outdated") "Update" else if (status.url.isNotEmpty()) "Open" else "Try again") }
        }
    }
}

@Composable
fun ConversationRow(c: Conversation, typing: List<String>, modifier: Modifier = Modifier, showService: Boolean = false, click: () -> Unit) {
    val unread = c.unread > 0
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clickable(onClick = click).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            ConversationAvatar(c, 54.dp)
            if (showService) ServiceBadge(c.service, modifier = Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(c.displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when { typing.isNotEmpty() -> if (c.isGroup) "${typing.first()} is typing…" else "Typing…"; c.draft.isNotEmpty() -> "Draft: ${c.draft}"; else -> c.preview },
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (typing.isNotEmpty()) colors.primary else if (unread) colors.onSurface else colors.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(shortAgo(c.lastActivity), style = MaterialTheme.typography.bodySmall, color = if (unread) colors.primary else colors.onSurfaceVariant)
            Row(Modifier.padding(top = 6.dp).height(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c.muted) Icon(Icons.Rounded.NotificationsOff, "Muted", Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                if (c.pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                if (unread) Box(
                    Modifier.defaultMinSize(18.dp, 18.dp).clip(CircleShape).background(if (c.muted) colors.outline else colors.primary).padding(horizontal = 5.dp).semantics { contentDescription = "${c.unread} unread" },
                    contentAlignment = Alignment.Center,
                ) { Text(if (c.unread > 99) "99+" else "${c.unread}", style = MaterialTheme.typography.labelSmall, color = colors.onPrimary) }
            }
        }
    }
}

@Composable
fun RequestsScreen(account: Account, go: Navigator) {
    val requests by remember(account) { account.repository.dao.requests() }.collectAsStateWithLifecycle(emptyList())
    var loading by remember { mutableStateOf(true) }
    val run = rememberAction()
    LaunchedEffect(account) { run { try { account.repository.loadRequests() } finally { loading = false } } }
    Scaffold(topBar = { BackBar("Message requests", go::back) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Text("People can't see that you opened a request until you accept it.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            items(requests, key = { it.id }) { c -> ConversationRow(c, emptyList()) { go.chat(c.service, c.id) } }
            if (!loading && requests.isEmpty()) item { EmptyState(Icons.Outlined.MarkEmailUnread, "No requests", "Messages from people you don't follow appear here.") }
        }
    }
}
