package app.unfeed.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.unfeed.Account
import app.unfeed.messaging.Person
import app.unfeed.messaging.json
import app.unfeed.web.WebPurpose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable

@Serializable object HomeRoute
@Serializable object WelcomeRoute
@Serializable object SearchRoute
@Serializable object RequestsRoute
@Serializable data class ChatRoute(val id: String)
@Serializable data class PersonRoute(val person: String)
/** One shared Reel or post. */
@Serializable data class PostRoute(val mediaId: String, val link: String, val title: String = "")
@Serializable data class StoryRoute(val igid: String, val name: String)
/** A photo or video sent in a conversation. */
@Serializable data class MediaRoute(val messageId: String, val index: Int)
@Serializable data class WebRoute(val kind: String, val value: String = "")
@Serializable data class SettingsRoute(val page: String = "")

/** The places a screen can go, so screens don't need to know about routes. */
class Navigator(private val nav: NavHostController) {
    fun back() { nav.popBackStack() }
    fun chat(id: String) = nav.navigate(ChatRoute(id)) { launchSingleTop = true }
    fun person(p: Person) = nav.navigate(PersonRoute(json.encodeToString(p)))
    fun post(mediaId: String, link: String, title: String = "") = nav.navigate(PostRoute(mediaId, link, title))
    fun story(igid: String, name: String) = nav.navigate(StoryRoute(igid, name))
    fun media(messageId: String, index: Int) = nav.navigate(MediaRoute(messageId, index))
    fun search() = nav.navigate(SearchRoute)
    fun requests() = nav.navigate(RequestsRoute)
    fun settings(page: String = "") = nav.navigate(SettingsRoute(page))
    fun web(p: WebPurpose) = nav.navigate(
        when (p) {
            WebPurpose.Login -> WebRoute("login")
            WebPurpose.Notes -> WebRoute("notes")
            is WebPurpose.Attention -> WebRoute("attention", p.start)
            is WebPurpose.Profile -> WebRoute("profile", p.username)
            is WebPurpose.SinglePost -> WebRoute("post", p.start)
        }
    )
    fun home() = nav.navigate(HomeRoute) { popUpTo(nav.graph.id) { inclusive = true } }
    fun welcome() = nav.navigate(WelcomeRoute) { popUpTo(nav.graph.id) { inclusive = true } }
}

@Composable
fun Root(requested: MutableStateFlow<String?>) {
    val app = app
    val nav = rememberNavController()
    val go = remember(nav) { Navigator(nav) }
    val snackbar = remember { SnackbarHostState() }
    val account by app.accounts.collectAsStateWithLifecycle()
    val open by requested.collectAsStateWithLifecycle()
    val start: Any = remember { if (app.account != null) HomeRoute else WelcomeRoute }

    LaunchedEffect(open, account) {
        val id = open ?: return@LaunchedEffect
        if (account != null) { requested.value = null; go.chat(id) }
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box {
                NavHost(
                    nav, start,
                    enterTransition = { slideInHorizontally { it / 6 } + fadeIn() }, exitTransition = { fadeOut() },
                    popEnterTransition = { fadeIn() }, popExitTransition = { slideOutHorizontally { it / 6 } + fadeOut() },
                ) {
                    composable<WelcomeRoute> { WelcomeScreen(go) }
                    composable<HomeRoute> { WithAccount(account) { HomeScreen(it, go) } }
                    composable<SearchRoute> { WithAccount(account) { SearchScreen(it, go) } }
                    composable<RequestsRoute> { WithAccount(account) { RequestsScreen(it, go) } }
                    composable<ChatRoute> { e -> WithAccount(account) { ChatScreen(it, e.toRoute<ChatRoute>().id, go) } }
                    composable<PersonRoute> { e -> WithAccount(account) { PersonScreen(it, json.decodeFromString(e.toRoute<PersonRoute>().person), go) } }
                    composable<PostRoute> { e -> WithAccount(account) { PostScreen(it, e.toRoute(), go) } }
                    composable<StoryRoute> { e -> WithAccount(account) { StoryScreen(it, e.toRoute(), go) } }
                    composable<MediaRoute> { e -> WithAccount(account) { MediaScreen(it, e.toRoute(), go) } }
                    composable<SettingsRoute> { e -> SettingsScreen(e.toRoute<SettingsRoute>().page, go) }
                    composable<WebRoute> { e ->
                        val r = e.toRoute<WebRoute>()
                        WebScreen(
                            when (r.kind) {
                                "login" -> WebPurpose.Login
                                "notes" -> WebPurpose.Notes
                                "attention" -> WebPurpose.Attention(r.value)
                                "profile" -> WebPurpose.Profile(r.value)
                                else -> WebPurpose.SinglePost(r.value)
                            }, go,
                        )
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 72.dp))
            }
        }
    }
}

/** While the connection is replaced there is no account for a moment. */
@Composable
private fun WithAccount(account: Account?, content: @Composable (Account) -> Unit) {
    if (account != null) content(account)
}

@Composable
private fun HomeScreen(account: Account, go: Navigator) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val app = app
    if (Build.VERSION.SDK_INT >= 33) {
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) { if (!app.settings.now.demo) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                val items = listOf(
                    Triple("Inbox", Icons.AutoMirrored.Rounded.Chat, Icons.AutoMirrored.Outlined.Chat),
                    Triple("Friends", Icons.Rounded.Group, Icons.Outlined.Group),
                    Triple("Profile", Icons.Rounded.Person, Icons.Outlined.Person),
                )
                items.forEachIndexed { i, (label, on, off) ->
                    NavigationBarItem(tab == i, { tab = i }, { Icon(if (tab == i) on else off, null) }, label = { Text(label) })
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> InboxScreen(account, go)
                1 -> FriendsScreen(account, go)
                else -> ProfileScreen(account, go)
            }
        }
    }
}
