package com.example.kickstreams

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.core.content.edit

private const val KICK_CLIENT_ID = "KICK_CLIENT_ID"
private const val KICK_CLIENT_SECRET = "KICK_CLIENT_SECRET"
private const val TWITCH_CLIENT_ID = "TWITCH_CLIENT_ID"
private const val TWITCH_CLIENT_SECRET = "TWITCH_CLIENT_SECRET"

class MainActivity : ComponentActivity() {
    private val vm: StreamsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { KickTheme { AppNav(vm) } }
    }
}

@Composable
fun AppNav(vm: StreamsViewModel) {
    val nav = rememberNavController()
    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(vm, onFavorites = { nav.navigate("favorites") }) { platform, slug ->
                nav.navigate("detail/${platform.name}/${Uri.encode(slug)}")
            }
        }
        composable("favorites") {
            FavoritesScreen(vm, { nav.popBackStack() }) { platform, slug ->
                nav.navigate("detail/${platform.name}/${Uri.encode(slug)}")
            }
        }
        composable(
            "detail/{platform}/{slug}",
            listOf(
                navArgument("platform") { type = NavType.StringType },
                navArgument("slug") { type = NavType.StringType }
            )
        ) { entry ->
            val platform = Platform.valueOf(entry.arguments!!.getString("platform")!!)
            val slug = entry.arguments!!.getString("slug")!!
            DetailScreen(
                platform,
                slug,
                vm.isFavorite(platform, slug),
                { vm.toggleFavorite(platform, slug) }
            ) { nav.popBackStack() }
        }
    }
}

data class LiveStream(
    val platform: Platform,
    val slug: String,
    val title: String,
    val category: String?,
    val viewers: Int,
    val language: String?,
    val startedAt: String?,
    val thumbnail: String?,
    val mature: Boolean,
    val tags: List<String>
)

data class ChannelDetail(
    val broadcasterId: String,
    val title: String,
    val category: String,
    val categoryId: String,
    val languageCode: String?,
    val viewers: Int,
    val startTime: String?,
    val isLive: Boolean,
    val description: String?
)

enum class Platform(val label: String, val color: Color) {
    KICK("Kick", Color(0xFF00E700)),
    TWITCH("Twitch", Color(0xFF9146FF));

    suspend fun streams(): List<LiveStream> =
        if (this == KICK) KickApi.livestreams() else TwitchApi.livestreams()

    suspend fun channel(slug: String): ChannelDetail =
        if (this == KICK) KickApi.channel(slug) else TwitchApi.channel(slug)
}

private fun JSONObject.str(key: String): String? =
    if (isNull(key) || !has(key)) null else optString(key)

object KickApi {
    private const val API = "https://api.kick.com/public/v1"
    private val client = OkHttpClient()
    private var token: String? = null

    private suspend fun ensureToken(): String {
        token?.let { return it }
        return withContext(Dispatchers.IO) {
            if (KICK_CLIENT_ID.isBlank() || KICK_CLIENT_SECRET.isBlank()) {
                throw IOException("Missing KICK_CLIENT_ID / KICK_CLIENT_SECRET in local.properties")
            }
            val body = FormBody.Builder()
                .add("grant_type", "client_credentials")
                .add("client_id", KICK_CLIENT_ID)
                .add("client_secret", KICK_CLIENT_SECRET)
                .build()
            val req = Request.Builder().url("https://id.kick.com/oauth/token").post(body).build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IOException("Token request failed: HTTP ${res.code}")
                val t = JSONObject(res.body!!.string()).getString("access_token")
                token = t
                t
            }
        }
    }

    private suspend fun get(path: String): JSONObject {
        val t = ensureToken()
        return withContext(Dispatchers.IO) {
            val req = Request.Builder().url("$API$path").header("Authorization", "Bearer $t").build()
            client.newCall(req).execute().use { res ->
                if (res.code == 401) token = null
                if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
                JSONObject(res.body!!.string())
            }
        }
    }

    suspend fun livestreams(): List<LiveStream> {
        val arr = get("/livestreams").optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val tagsArr = o.optJSONArray("custom_tags")
            LiveStream(
                platform = Platform.KICK,
                slug = o.optString("slug"),
                title = o.str("stream_title") ?: "Untitled",
                category = o.optJSONObject("category")?.str("name"),
                viewers = o.optInt("viewer_count", 0),
                language = o.str("language"),
                startedAt = o.str("started_at"),
                thumbnail = o.str("thumbnail"),
                mature = o.optBoolean("has_mature_content", false),
                tags = if (tagsArr == null) emptyList() else (0 until tagsArr.length()).map { tagsArr.optString(it) }
            )
        }
    }

    suspend fun channel(slug: String): ChannelDetail {
        val json = get("/channels?slug=${Uri.encode(slug)}")
        val ch: JSONObject = when (val data = json.opt("data")) {
            is JSONArray -> data.optJSONObject(0)
            is JSONObject -> data
            else -> null
        } ?: JSONObject()
        val stream = ch.optJSONObject("stream")
        val cat = ch.optJSONObject("category")
        return ChannelDetail(
            broadcasterId = ch.opt("broadcaster_user_id")?.toString() ?: "—",
            title = ch.str("stream_title") ?: "Untitled",
            category = cat?.str("name") ?: "—",
            categoryId = cat?.opt("id")?.toString() ?: "—",
            languageCode = stream?.str("language"),
            viewers = stream?.optInt("viewer_count", 0) ?: 0,
            startTime = stream?.str("start_time"),
            isLive = stream?.optBoolean("is_live", false) ?: false,
            description = ch.str("channel_description")?.takeIf { it.isNotBlank() }
        )
    }
}

object TwitchApi {
    private const val API = "https://api.twitch.tv/helix"
    private val client = OkHttpClient()
    private var token: String? = null

    private suspend fun ensureToken(): String {
        token?.let { return it }
        return withContext(Dispatchers.IO) {
            if (TWITCH_CLIENT_ID.isBlank() || TWITCH_CLIENT_SECRET.isBlank()) {
                throw IOException("Missing TWITCH_CLIENT_ID / TWITCH_CLIENT_SECRET in local.properties")
            }
            val body = FormBody.Builder()
                .add("client_id", TWITCH_CLIENT_ID)
                .add("client_secret", TWITCH_CLIENT_SECRET)
                .add("grant_type", "client_credentials")
                .build()
            val req = Request.Builder().url("https://id.twitch.tv/oauth2/token").post(body).build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IOException("Token request failed: HTTP ${res.code}")
                val t = JSONObject(res.body!!.string()).getString("access_token")
                token = t
                t
            }
        }
    }

    private suspend fun get(path: String): JSONObject {
        val t = ensureToken()
        return withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$API$path")
                .header("Authorization", "Bearer $t")
                .header("Client-Id", TWITCH_CLIENT_ID)
                .build()
            client.newCall(req).execute().use { res ->
                if (res.code == 401) token = null
                if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
                JSONObject(res.body!!.string())
            }
        }
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }

    suspend fun livestreams(): List<LiveStream> {
        val arr = get("/streams?first=100").optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LiveStream(
                platform = Platform.TWITCH,
                slug = o.optString("user_login"),
                title = o.str("title")?.takeIf { it.isNotBlank() } ?: "Untitled",
                category = o.str("game_name")?.takeIf { it.isNotBlank() },
                viewers = o.optInt("viewer_count", 0),
                language = o.str("language"),
                startedAt = o.str("started_at"),
                thumbnail = o.str("thumbnail_url")
                    ?.replace("{width}", "440")?.replace("{height}", "248"),
                mature = o.optBoolean("is_mature", false),
                tags = o.optJSONArray("tags").strings()
            )
        }
    }

    suspend fun channel(slug: String): ChannelDetail {
        val login = Uri.encode(slug)
        val user = get("/users?login=$login").optJSONArray("data")?.optJSONObject(0)
            ?: throw IOException("Channel not found")
        val id = user.optString("id")
        val info = get("/channels?broadcaster_id=$id").optJSONArray("data")?.optJSONObject(0) ?: JSONObject()
        val stream = get("/streams?user_login=$login").optJSONArray("data")?.optJSONObject(0)
        return ChannelDetail(
            broadcasterId = id.ifBlank { "—" },
            title = info.str("title")?.takeIf { it.isNotBlank() } ?: "Untitled",
            category = info.str("game_name")?.takeIf { it.isNotBlank() } ?: "—",
            categoryId = info.str("game_id")?.takeIf { it.isNotBlank() } ?: "—",
            languageCode = stream?.str("language") ?: info.str("broadcaster_language"),
            viewers = stream?.optInt("viewer_count", 0) ?: 0,
            startTime = stream?.str("started_at"),
            isLive = stream != null,
            description = user.str("description")?.takeIf { it.isNotBlank() }
        )
    }
}

val languageNames = mapOf(
    "en" to "English", "es" to "Spanish", "pt" to "Portuguese", "fr" to "French",
    "de" to "German", "ko" to "Korean", "ja" to "Japanese", "ru" to "Russian",
    "it" to "Italian", "ar" to "Arabic", "zh" to "Chinese", "tr" to "Turkish",
    "pl" to "Polish", "fi" to "Finnish", "sv" to "Swedish", "no" to "Norwegian"
)

private fun parseInstant(iso: String?): Instant? =
    try { if (iso.isNullOrBlank()) null else OffsetDateTime.parse(iso).toInstant() } catch (_: Exception) { null }

fun timeAgo(iso: String?): String {
    val t = parseInstant(iso) ?: return "—"
    val minutes = Duration.between(t, Instant.now()).toMinutes().coerceAtLeast(0)
    if (minutes < 60) return "$minutes minutes ago"
    val h = minutes / 60
    val m = minutes % 60
    return "$h hour${if (h > 1) "s" else ""} $m min${if (m != 1L) "s" else ""} ago"
}

fun streamDuration(iso: String?): String {
    val t = parseInstant(iso) ?: return "—"
    val minutes = Duration.between(t, Instant.now()).toMinutes().coerceAtLeast(0)
    return "${minutes / 60}h ${minutes % 60}m"
}

fun formatDateTime(iso: String?): String {
    val t = parseInstant(iso) ?: return "—"
    return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault()).format(t)
}

class StreamsViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("favorites", Context.MODE_PRIVATE)
    val favorites = mutableStateListOf<String>().apply {
        addAll(prefs.getStringSet("keys", emptySet()) ?: emptySet())
    }

    private fun key(p: Platform, slug: String) = "${p.name}:$slug"

    fun isFavorite(p: Platform, slug: String) = key(p, slug) in favorites

    fun toggleFavorite(p: Platform, slug: String) {
        val k = key(p, slug)
        if (!favorites.remove(k)) favorites.add(k)
        prefs.edit { putStringSet("keys", favorites.toSet()) }
    }

    var all by mutableStateOf<List<LiveStream>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var warning by mutableStateOf<String?>(null)
        private set

    var selected by mutableStateOf(Platform.entries.toSet())
        private set

    var langFilter by mutableStateOf("")
    var mostViewersFirst by mutableStateOf(true)

    val visible: List<LiveStream>
        get() {
            val shown = all.filter { it.platform in selected }
            val filtered = if (langFilter.isEmpty()) shown
            else shown.filter { (it.language ?: "").equals(langFilter, ignoreCase = true) }
            return if (mostViewersFirst) filtered.sortedByDescending { it.viewers }
            else filtered.sortedBy { it.viewers }
        }

    init { load() }

    fun togglePlatform(p: Platform) {
        selected = if (p in selected) {
            if (selected.size > 1) selected - p else selected
        } else selected + p
    }

    fun load() {
        viewModelScope.launch {
            loading = true
            error = null
            warning = null
            all = emptyList()
            val failures = mutableListOf<String>()
            val results = Platform.entries.map { p ->
                async {
                    try {
                        p.streams()
                    } catch (e: Exception) {
                        failures.add("${p.label}: ${e.message}")
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
            all = results
            if (failures.isNotEmpty()) {
                if (results.isEmpty()) error = "Failed to load streams. " + failures.joinToString("; ")
                else warning = "Some streams did not load. " + failures.joinToString("; ")
            }
            loading = false
        }
    }
}

val KickGreen = Color(0xFF00E700)
val Panel = Color(0xFF0A0A2A)
val LineColor = Color(0xFF2A2A2A)
val Muted = Color(0xFF9A9A9A)

@Composable
fun KickTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = KickGreen,
            background = Color.Black,
            surface = Color.Black,
            onBackground = Color.White,
            onSurface = Color.White
        ),
        content = content
    )
}

private val languages = listOf(
    "" to "All Languages", "EN" to "English", "ES" to "Spanish", "PT" to "Portuguese",
    "FR" to "French", "DE" to "German", "KO" to "Korean", "JA" to "Japanese"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: StreamsViewModel, onFavorites: () -> Unit, onOpen: (Platform, String) -> Unit) {
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("Stream Tracker", color = Color.White, fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                actions = {
                    IconButton(onClick = { vm.load() }) {
                        Icon(Icons.Default.Refresh, "Refresh", tint = Color.White)
                    }
                }
            )
        },
        bottomBar = {
            Surface(color = Panel, tonalElevation = 3.dp) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Platform.entries.forEach { p ->
                            FilterChip(
                                selected = p in vm.selected,
                                onClick = { vm.togglePlatform(p) },
                                label = { Text(p.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = p.color,
                                    selectedLabelColor = Color.Black
                                )
                            )
                        }
                        AssistChip(
                            onClick = onFavorites,
                            label = { Text("★ Favorites (${vm.favorites.size})") },
                            colors = AssistChipDefaults.assistChipColors(labelColor = Color(0xFFFFC107))
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DropdownFilter(
                            label = languages.first { it.first == vm.langFilter }.second,
                            options = languages.map { it.second },
                            onSelect = { vm.langFilter = languages[it].first }
                        )
                        DropdownFilter(
                            label = if (vm.mostViewersFirst) "Most Viewers" else "Least Viewers",
                            options = listOf("Most Viewers", "Least Viewers"),
                            onSelect = { vm.mostViewersFirst = (it == 0) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 12.dp)) {
            vm.warning?.let {
                Text(it, color = Muted, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
            when {
                vm.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator(color = KickGreen)
                }
                vm.error != null -> Text(vm.error!!, color = MaterialTheme.colorScheme.error)
                vm.all.isEmpty() -> Text("No streams live right now.", color = Muted)
                vm.visible.isEmpty() -> Text("No streams match the filter.", color = Muted)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(vm.visible, key = { "${it.platform.name}:${it.slug}" }) { s ->
                        StreamRow(
                            s,
                            vm.isFavorite(s.platform, s.slug),
                            { vm.toggleFavorite(s.platform, s.slug) }
                        ) { onOpen(s.platform, s.slug) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DropdownFilter(label: String, options: List<String>, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { open = true },
            border = BorderStroke(1.dp, Color(0xFF575353)),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Panel, contentColor = Color.White)
        ) { Text(label) }
        DropdownMenu(open, { open = false }) {
            options.forEachIndexed { i, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(i); open = false })
            }
        }
    }
}

@Composable
private fun StreamRow(s: LiveStream, favorite: Boolean, onFavorite: () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, LineColor, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AsyncImage(
            model = s.thumbnail,
            contentDescription = s.slug,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(120.dp).height(68.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF222222))
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s.platform.label, color = s.platform.color, style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold)
                Text(s.slug, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (s.mature) {
                    Text("18+", color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .background(Color(0xFFDC3545), RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp))
                }
            }
            Text(s.title, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.category ?: "—", color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(
                "${s.viewers} viewers · ${(s.language ?: "—").uppercase()} · ${timeAgo(s.startedAt)}",
                color = Muted, style = MaterialTheme.typography.labelSmall
            )
            if (s.tags.isNotEmpty()) {
                Text(s.tags.joinToString(", "), color = Muted, style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onFavorite, modifier = Modifier.size(40.dp)) {
            Icon(
                Icons.Default.Star,
                contentDescription = "Favorite",
                tint = if (favorite) Color(0xFFFFC107) else Color(0xFF555555)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(vm: StreamsViewModel, onBack: () -> Unit, onOpen: (Platform, String) -> Unit) {
    val items = vm.favorites.mapNotNull { k ->
        val i = k.indexOf(':')
        if (i < 0) return@mapNotNull null
        val platform = try { Platform.valueOf(k.substring(0, i)) } catch (_: Exception) { return@mapNotNull null }
        val slug = k.substring(i + 1)
        Triple(platform, slug, vm.all.firstOrNull { it.platform == platform && it.slug == slug })
    }.sortedWith(
        compareByDescending<Triple<Platform, String, LiveStream?>> { it.third != null }
            .thenByDescending { it.third?.viewers ?: 0 }
            .thenBy { it.second.lowercase() }
    )

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("Favorite channels", color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black)
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 12.dp)) {
            if (items.isEmpty()) {
                Text("No favorites yet. Tap the star on a stream to add one.", color = Muted)
            } else {
                if (vm.loading) {
                    Text("Checking who is live…", color = Muted, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items, key = { "${it.first.name}:${it.second}" }) { (platform, slug, live) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, LineColor, RoundedCornerShape(8.dp))
                                .clickable { onOpen(platform, slug) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(platform.label, color = platform.color,
                                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Text(slug, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                if (live != null) {
                                    Text(
                                        "● Live · ${live.viewers} viewers" + (live.category?.let { " · $it" } ?: ""),
                                        color = KickGreen, style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(live.title, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else {
                                    Text("Not in the live list right now", color = Muted,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            IconButton(onClick = { vm.toggleFavorite(platform, slug) }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Default.Star, "Remove favorite", tint = Color(0xFFFFC107))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    platform: Platform,
    slug: String,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onBack: () -> Unit
) {
    var channel by remember { mutableStateOf<ChannelDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(platform, slug) {
        try { channel = platform.channel(slug) }
        catch (e: Exception) { error = "Failed to load channel: ${e.message}" }
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("← Back to streams", color = Muted, style = MaterialTheme.typography.bodyMedium) },
                navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                },
                actions = {
                    IconButton(onFavorite) {
                        Icon(
                            Icons.Default.Star,
                            "Favorite",
                            tint = if (favorite) Color(0xFFFFC107) else Color(0xFF777777)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black)
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val ch = channel
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                ch == null -> Text("Loading…", color = platform.color)
                else -> {
                    Text(ch.title, color = Color(0xFFAAAAAA))

                    SectionCard("Stream/channel Details") {
                        val lang = languageNames[ch.languageCode] ?: ch.languageCode ?: "—"
                        InfoRow("Channel", slug)
                        InfoRow("Broadcaster ID", ch.broadcasterId)
                        InfoRow("Stream Title", ch.title)
                        InfoRow("Category", ch.category)
                        InfoRow("Category ID", ch.categoryId)
                        InfoRow("Language", lang)
                        InfoRow("Viewer Count", "%,d".format(ch.viewers))
                        InfoRow("Stream Duration", streamDuration(ch.startTime))
                        InfoRow("Started At", formatDateTime(ch.startTime))
                        InfoRow("Status", if (ch.isLive) "● Live" else "Offline")
                    }

                    ch.description?.let {
                        SectionCard("About") {
                            Text(it, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(14.dp))
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SectionCard(header: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Panel)
            .border(1.dp, LineColor, RoundedCornerShape(8.dp))
    ) {
        Text(header.uppercase(), color = KickGreen, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        HorizontalDivider(color = LineColor)
        content()
    }
}

@Composable
private fun InfoRow(field: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top) {
        Text(field, color = KickGreen, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.4f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.6f))
    }
}