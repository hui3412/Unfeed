package app.unfeed.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.outlined.AmpStories
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.Account
import app.unfeed.data.FoundMessage
import app.unfeed.data.Repository
import app.unfeed.data.likePattern
import app.unfeed.messaging.Person
import app.unfeed.web.WebPurpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

@Composable
fun PersonRow(p: Person, service: String? = null, click: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(horizontal = 20.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
    Box {
        PersonAvatar(p, 48.dp)
        ServiceBadge(service, 18.dp, Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp))
    }
    Column(Modifier.padding(start = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.verified) Icon(Icons.Rounded.Verified, "Verified", Modifier.padding(start = 4.dp).size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
        if (p.username.isNotEmpty()) Text(p.username, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SearchField(text: String, hint: String, modifier: Modifier = Modifier, change: (String) -> Unit) = TextField(
    text, change, modifier.fillMaxWidth(), placeholder = { Text(hint) }, singleLine = true, shape = CircleShape,
    leadingIcon = { Icon(Icons.Rounded.Search, null) },
    trailingIcon = { if (text.isNotEmpty()) IconButton({ change("") }) { Icon(Icons.Rounded.Close, "Clear") } },
    colors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)

/** A person and the service they were found on. */
private data class Friend(val service: String, val person: Person) { val key get() = service + "/" + person.id }

@Composable
fun FriendsScreen(accounts: List<Account>, go: Navigator) {
    val chats = rememberChats(accounts).orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Friend>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    // Direct chats first: those are the people you talk to, not just share a group with.
    val recent = remember(chats) { chats.sortedBy { it.isGroup }.flatMap { c -> c.people.map { Friend(c.service, it) } }.distinctBy { it.key } }

    LaunchedEffect(query, accounts) {
        found = null
        problem = null
        val q = query.trim().removePrefix("@")
        if (q.length < 2) return@LaunchedEffect
        delay(450)
        coroutineScope {
            val answers = accounts.map { a -> async { try { a.provider.searchPeople(q).map { Friend(a.service, it) } } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e); null } } }.awaitAll()
            if (answers.any { it != null }) found = answers.filterNotNull().flatten()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text("Friends", Modifier.padding(start = 20.dp, top = 12.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineLarge)
        SearchField(query, if (accounts.any { it.service == "whatsapp" }) "Name, username or phone number" else "Find someone by name or username", Modifier.padding(horizontal = 16.dp)) { query = it }
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            val q = query.trim().removePrefix("@")
            fun row(f: Friend) = @Composable { PersonRow(f.person, f.service.takeIf { accounts.size > 1 }) { go.person(f.service, f.person) } }
            if (q.length < 2) {
                item { Text("Recent", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium) }
                items(recent, key = { it.key }) { row(it)() }
            } else {
                val known = recent.filter { (_, p) -> q.lowercase() in p.displayName.lowercase() || q.lowercase() in p.username.lowercase() }
                items(known, key = { it.key }) { row(it)() }
                val more = found.orEmpty().filter { f -> known.none { it.key == f.key } }.distinctBy { it.key }
                items(more, key = { it.key }) { row(it)() }
                if (found == null && problem == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) } }
                if (problem != null) item { Text(problem!!, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (found != null && problem == null && known.isEmpty() && more.isEmpty()) item { EmptyState(Icons.Rounded.SearchOff, "Nobody found", "Check the spelling. Phone numbers need the country code.") }
            }
        }
    }
}

@Composable
fun PersonScreen(account: Account, p: Person, go: Navigator) {
    val run = rememberAction()
    var first by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val service = account.service
    Scaffold(topBar = { BackBar("", go::back) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            PersonAvatar(p, 112.dp)
            Text(p.displayName, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineSmall)
            if (p.username.isNotEmpty() && p.username != p.displayName) Text(handle(p), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Button({ run { busy = true; try { account.repository.conversationWith(p)?.let { go.chat(service, it.id) } ?: run { first = true } } finally { busy = false } } }, enabled = !busy) {
                Icon(Icons.AutoMirrored.Rounded.Chat, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Message")
            }
            Spacer(Modifier.height(20.dp))
            if (service != "demo") {
                val context = LocalContext.current
                LinkRow(Icons.Outlined.Call, "Call", "Opens your chat in ${account.provider.name}, where calls happen") { run { openForCall(context, service, account.provider.name, p) } }
            }
            if (service == "instagram") {
                if (p.igid.isNotEmpty()) LinkRow(Icons.Outlined.AmpStories, "Story", "If they shared one in the last 24 hours") { go.story(service, p.igid, p.displayName) }
                if (p.username.isNotEmpty()) LinkRow(Icons.Outlined.GridView, "Profile and posts", "On Instagram's own page, without the feed") { go.web(WebPurpose.Profile(p.username)) }
            }
        }
    }
    if (first) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            { if (!busy) first = false }, title = { Text("Message ${p.displayName}") },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Your first message") }, maxLines = 5) },
            confirmButton = {
                TextButton({ run { busy = true; try { val c = account.repository.startConversation(p, text); first = false; go.chat(service, c.id) } finally { busy = false } } }, enabled = text.isNotBlank() && !busy) { Text(if (busy) "Sending…" else "Send") }
            },
            dismissButton = { TextButton({ first = false }, enabled = !busy) { Text("Cancel") } },
        )
    }
}

@Composable
fun SearchScreen(accounts: List<Account>, go: Navigator) {
    val chats = rememberChats(accounts).orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Pair<String, FoundMessage>>>(emptyList()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    LaunchedEffect(query, accounts) {
        delay(150)
        found = if (query.trim().length < 2) emptyList()
        else accounts.flatMap { a -> a.repository.dao.search(likePattern(query.trim())).map { a.service to it } }.sortedByDescending { it.second.message.timestamp }
    }
    val q = query.trim().lowercase()
    val matches = if (q.isEmpty()) emptyList() else chats.filter { c -> q in c.displayTitle.lowercase() || c.people.any { q in it.username.lowercase() } }
    Scaffold(topBar = { BackBar("Search", go::back) }) { padding ->
        Column(Modifier.padding(padding)) {
            SearchField(query, "Conversations, messages, transcripts", Modifier.padding(horizontal = 16.dp).focusRequester(focus)) { query = it }
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(matches, key = { "c" + it.service + it.id }) { c -> ConversationRow(c, emptyList(), showService = accounts.size > 1) { go.chat(c.service, c.id) } }
                items(found, key = { it.first + it.second.message.id }) { (service, f) ->
                    val c = chats.firstOrNull { it.service == service && it.id == f.message.conversationId }
                    Column(Modifier.fillMaxWidth().clickable { go.chat(service, f.message.conversationId) }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Row {
                            Text(c?.displayTitle ?: "Message request", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(shortAgo(f.message.timestamp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(f.transcript?.let { "Voice message: $it" } ?: Repository.describe(f.message), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (q.length >= 2 && matches.isEmpty() && found.isEmpty()) item { EmptyState(Icons.Rounded.SearchOff, "Nothing found", "Unfeed searches the messages stored on this phone. Scroll up in a conversation to load older ones.") }
            }
        }
    }
}

/** Instagram has usernames, WhatsApp phone numbers. */
fun handle(p: Person) = if (p.username.startsWith("+")) p.username else "@" + p.username

@Composable
fun ProfileScreen(accounts: List<Account>, go: Navigator) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
    Text("Profile", Modifier.align(Alignment.Start).padding(start = 20.dp, top = 12.dp, bottom = 20.dp), style = MaterialTheme.typography.headlineLarge)
    accounts.forEach { a ->
        val me by a.repository.me.collectAsStateWithLifecycle()
        me?.let { p ->
            Box {
                PersonAvatar(p, 96.dp)
                if (accounts.size > 1) ServiceBadge(a.service, 28.dp, Modifier.align(Alignment.BottomEnd))
            }
            Text(p.displayName, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineSmall)
            if (p.username.isNotEmpty() && p.username != p.displayName) Text(handle(p), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            if (a.service == "instagram") {
                LinkRow(Icons.Outlined.AmpStories, "My Story", "") { go.story(a.service, p.igid, "My Story") }
                if (p.username.isNotEmpty()) LinkRow(Icons.Outlined.GridView, "My posts", "On Instagram's own page, without the feed") { go.web(WebPurpose.Profile(p.username)) }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    AddAccounts(accounts, go)
    LinkRow(Icons.Outlined.Settings, "Settings", "Transcription, notifications, privacy, storage") { go.settings() }
    Spacer(Modifier.height(24.dp))
}

/** Services that aren't connected yet. */
@Composable
fun AddAccounts(accounts: List<Account>, go: Navigator) {
    if (accounts.any { it.service == "demo" }) return
    if (accounts.none { it.service == "whatsapp" }) LinkRow(Icons.Outlined.PersonAdd, "Add WhatsApp", "Linked like WhatsApp on a computer") { go.whatsApp() }
    if (accounts.none { it.service == "instagram" }) LinkRow(Icons.Outlined.PersonAdd, "Add Instagram", "") { go.web(WebPurpose.Login) }
}
