package com.prism.music.data.riff

import android.content.Context
import android.content.SharedPreferences
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** A playlist on the PC (SOPlayer/Riff), as its Subsonic listener describes it. */
data class RiffPlaylist(
    val id: String,
    val name: String,
    val songCount: Int,
    val durationSec: Int = 0,
    val cover: String?,
)

/** One song of the PC's, with the star it carries there and the id the PC knows it by. */
data class RiffTrack(
    val song: Song,
    val starred: Boolean = false,
) {
    val pcId: String get() = song.id.removePrefix(Song.RIFF_PREFIX)
}

/** What the PC's own player is doing, as its remote API tells it. */
data class RiffRemote(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val thumbnail: String? = null,
    val playing: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val volume: Float = 0f,
    val muted: Boolean = false,
    val canControl: Boolean = false,
    val remoteEnabled: Boolean = true,
) {
    val hasTrack: Boolean get() = title.isNotBlank() || artist.isNotBlank()
}

/**
 * The login Riff shows in Settings → Phone & Navic, and copies as one text:
 * `User: riff`, `Password: …`, `Port: 6767`, sometimes the address above them.
 * Any part may be missing.
 */
data class RiffLogin(
    val url: String? = null,
    val user: String? = null,
    val pass: String? = null,
    val port: String? = null,
)

private val ADDRESS_IN_TEXT = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)

/**
 * Reads that block back into its parts. Null when the text is not one: a password or an address
 * typed on its own has no `User:`/`Password:` label and is never mistaken for a login block.
 */
fun parseRiffLogin(text: String): RiffLogin? {
    var url: String? = null
    var user: String? = null
    var bare: String? = null
    var pass: String? = null
    var port: String? = null
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val lower = line.lowercase()
        when {
            lower.startsWith("http://") || lower.startsWith("https://") -> url = line.trimEnd('.', ',')
            lower.startsWith("user:") || lower.startsWith("username:") ->
                user = line.substringAfter(':').trim()
            lower.startsWith("password:") -> pass = line.substringAfter(':').trim()
            lower.startsWith("port:") -> port = line.substringAfter(':').trim()
            // The name may come alone on the first line, with no "User:" in front of it.
            !line.contains(':') && line.length <= 64 && line.none { it.isWhitespace() } && bare == null -> bare = line
        }
    }
    val name = user ?: bare
    if (name == null) return null
    return RiffLogin(
        url = url,
        user = name,
        pass = pass?.takeIf { it.isNotBlank() },
        port = port?.takeIf { it.isNotBlank() && it.all { ch -> ch.isDigit() } },
    )
}

/**
 * The listener's PC, over Riff's phone listener (Settings → Phone & Navic, the Subsonic
 * API on port 6767). Read-only for now: the playlists it holds, their songs, and the
 * stream link for each song, which [com.prism.music.AppContainer] hands to the player.
 *
 * Songs from the PC carry [Song.RIFF_PREFIX] before their Subsonic id, so nothing of
 * YouTube Music's is touched: no account, no video ids, no cache keys in common.
 */
class RiffClient(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("riff_server", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    init {
        // A login block pasted whole into the username ("User: … / Password: … / Port: …") sends a
        // name no server knows, so its parts go where they belong. Filled once, and a field that
        // already holds something is never overwritten.
        val stored = username
        if (stored.contains('\n')) {
            parseRiffLogin(stored)?.let { login ->
                login.user?.let { username = it }
                if (password.isBlank()) login.pass?.let { password = it }
                if (serverUrl.isBlank()) login.url?.let { serverUrl = it }
            }
        }
    }

    var serverUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_URL, value.trim()).apply()

    var username: String
        get() = prefs.getString(KEY_USER, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_USER, value.trim()).apply()

    var password: String
        get() = prefs.getString(KEY_PASS, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_PASS, value.trim()).apply()

    /** A server address and a login are both there: the page shows playlists instead of the form. */
    val isConfigured: Boolean get() = serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank()

    fun forget() {
        prefs.edit().clear().apply()
    }

    /** `http://192.168.1.42:6767` as typed, or `host:port` with http:// put in front. */
    private fun base(): String {
        var u = serverUrl.trim().trimEnd('/')
        if (u.isEmpty()) return ""
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        return u
    }

    private fun encoded(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** The query every call carries: the login, the API version and JSON answers. */
    private fun authQuery(): String =
        "u=${encoded(username)}&p=${encoded(password)}&v=1.16.1&c=Prism&f=json"

    /** The playlists in the PC's library, or an error message for the page. */
    suspend fun playlists(): Result<List<RiffPlaylist>> = withContext(Dispatchers.IO) {
        runCatching {
            val body = call("getPlaylists")
            val list = body["playlists"]?.jsonObject?.get("playlist")?.asArrayOrEmpty().orEmpty()
            list.mapNotNull { item ->
                val o = item.jsonObjectOrNull() ?: return@mapNotNull null
                val id = o.string("id") ?: return@mapNotNull null
                RiffPlaylist(
                    id = id,
                    name = o.string("name") ?: "Playlist",
                    songCount = o.int("songCount") ?: 0,
                    durationSec = o.int("duration") ?: 0,
                    cover = o.string("coverArt")?.let { coverUrl(it) },
                )
            }
        }
    }

    /** One playlist's songs, as songs the player can play, each with its star. */
    suspend fun songs(playlistId: String): Result<List<RiffTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val body = call("getPlaylist", "id" to playlistId)
            val playlist = body["playlist"]?.jsonObject
            val entries = playlist?.get("entry")?.asArrayOrEmpty().orEmpty()
            entries.mapNotNull { entry -> entry.jsonObjectOrNull()?.let { trackOf(it) } }
        }
    }

    /**
     * What the PC knows, searched by name. Riff's own search mixes its library with YouTube Music (when
     * it can reach it) and keeps the matches, so a song the PC has never played can be found here and
     * then played there.
     */
    suspend fun search(query: String): Result<List<RiffTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val body = call(
                "search3",
                "query" to query,
                "songCount" to "20",
                "artistCount" to "0",
                "albumCount" to "0",
            )
            val songs = body["searchResult3"]?.jsonObjectOrNull()?.get("song")?.asArrayOrEmpty().orEmpty()
            songs.mapNotNull { item -> item.jsonObjectOrNull()?.let { trackOf(it) } }
        }
    }

    /**
     * The PC's closest match for [song], or null when nothing is close enough: the name first, then the
     * artist, then the length, so a cover, a remix or a 30-second clip doesn't stand in for it.
     */
    suspend fun findOnPc(song: Song): Result<RiffTrack?> = withContext(Dispatchers.IO) {
        runCatching {
            val found = search((song.title + " " + song.artistText).trim()).getOrThrow()
            found.mapNotNull { candidate -> matchScore(song, candidate)?.let { score -> candidate to score } }
                .maxByOrNull { it.second }
                ?.takeIf { it.second >= 4 }
                ?.first
        }
    }

    private fun trackOf(o: JsonObject): RiffTrack? {
        val id = o.string("id") ?: return null
        val artist = o.string("artist") ?: ""
        return RiffTrack(
            song = Song(
                id = Song.RIFF_PREFIX + id,
                title = o.string("title") ?: "Untitled",
                artists = if (artist.isBlank()) emptyList() else listOf(ArtistRef(artist)),
                album = o.string("album")?.let { AlbumRef(it) },
                durationSec = o.int("duration") ?: 0,
                thumbnail = o.string("coverArt")?.let { coverUrl(it) },
            ),
            // Subsonic sends the moment it was starred, not a flag.
            starred = o.string("starred") != null,
        )
    }

    /** How alike a phone song and a PC song are, or null when the names don't meet at all. */
    private fun matchScore(want: Song, got: RiffTrack): Int? {
        val mine = plainTitle(want.title)
        val theirs = plainTitle(got.song.title)
        if (mine.isBlank() || theirs.isBlank()) return null
        var score = when {
            mine == theirs -> 4
            theirs.contains(mine) || mine.contains(theirs) -> 2
            else -> return null
        }
        val artist = plainTitle(want.artistText)
        val theirArtist = plainTitle(got.song.artistText)
        if (artist.isNotBlank() && theirArtist.isNotBlank() &&
            (theirArtist.contains(artist) || artist.contains(theirArtist))
        ) score += 2
        if (want.durationSec > 0 && got.song.durationSec > 0) {
            val gap = kotlin.math.abs(want.durationSec - got.song.durationSec)
            score += when {
                gap <= 5 -> 2
                gap <= 15 -> 1
                gap > 60 -> -2
                else -> 0
            }
        }
        return score
    }

    /** A title without its brackets or its "- Remastered" tail, in one case and without punctuation. */
    private fun plainTitle(text: String): String = text.lowercase()
        .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        .replace(Regex("\\s+-\\s+.*$"), " ")
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Stars or unstars a song in the PC's own collection, so both sides agree. */
    suspend fun setStar(track: RiffTrack, starred: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            call(if (starred) "star" else "unstar", "id" to track.pcId)
            Unit
        }
    }

    /**
     * Plays these songs on the PC itself: Riff logs the phone in at /remote/api (Settings → Phone &
     * Navic, Remote control on) and hands it the queue, so the PC's own player takes over.
     */
    suspend fun playOnPc(tracks: List<RiffTrack>, index: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val queue = JsonArray(
                tracks.take(500).map { track ->
                    buildJsonObject {
                        put("id", track.pcId)
                        put("title", track.song.title)
                        put("artist", track.song.artistText)
                        put("album", track.song.album?.title.orEmpty())
                        put("duration", track.song.durationSec)
                    }
                }
            )
            val command = buildJsonObject {
                put("action", "playtracks")
                put("index", index.coerceIn(0, (queue.size - 1).coerceAtLeast(0)))
                put("tracks", queue)
            }.toString()
            remoteRequest("/remote/api/command", command)
            Unit
        }
    }

    /** What the PC's player is on now — the player's remote panel reads it every couple of seconds. */
    suspend fun remote(): Result<RiffRemote> = withContext(Dispatchers.IO) {
        runCatching {
            val answer = remoteRequest("/remote/api/state", null)
            val state = answer["state"]?.jsonObjectOrNull()
            val track = state?.get("track")?.jsonObjectOrNull()
            RiffRemote(
                title = track?.string("title").orEmpty(),
                artist = track?.string("artist").orEmpty(),
                album = track?.string("album").orEmpty(),
                thumbnail = track?.string("thumbnail")?.takeIf { it.isNotBlank() },
                playing = state?.string("playing") == "true",
                positionMs = ((state?.num("position") ?: 0.0) * 1000).toInt(),
                durationMs = ((state?.num("duration") ?: 0.0) * 1000).toInt(),
                volume = (state?.num("volume") ?: 0.0).toFloat().coerceIn(0f, 1f),
                muted = state?.string("muted") == "true",
                canControl = answer.string("canControl") == "true",
                remoteEnabled = answer.string("remoteEnabled") != "false",
            )
        }
    }

    /** play, pause, next, prev, seek (seconds) and volume (0…1), applied by Riff's own window. */
    suspend fun remoteCommand(action: String, value: Double? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("action", action)
                if (value != null) put("value", value)
            }.toString()
            remoteRequest("/remote/api/command", body)
            Unit
        }
    }

    /** A version answer, so "Test" can say the PC is really there. */
    suspend fun ping(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val body = call("ping")
            body.string("version") ?: body.string("type") ?: "ok"
        }
    }

    /** Where the player reads a song from the PC. Null when the server is not set up. */
    fun streamUrl(prismSongId: String): String? {
        if (!isConfigured) return null
        val id = prismSongId.removePrefix(Song.RIFF_PREFIX)
        if (id.isBlank()) return null
        return "${base()}/rest/stream?id=${encoded(id)}&${authQuery()}"
    }

    /** A playlist's or a song's artwork on the PC. */
    fun coverUrl(coverArtId: String?): String? {
        if (!isConfigured) return null
        val id = coverArtId?.takeIf { it.isNotBlank() } ?: return null
        return "${base()}/rest/getCoverArt?id=${encoded(id)}&${authQuery()}"
    }

    /** Calls one endpoint and returns the `subsonic-response` object. */
    private fun call(method: String, vararg params: Pair<String, String>): JsonObject {
        val query = params.joinToString("&") { (k, v) -> "$k=${encoded(v)}" }
        val url = "${base()}/rest/$method?${authQuery()}" + if (query.isEmpty()) "" else "&$query"
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (text.isBlank()) {
                throw IllegalStateException(
                    if (response.code == 401) "Wrong username or password" else "The PC answered ${response.code}"
                )
            }
            val root = json.parseToJsonElement(text).jsonObject
            val body = root["subsonic-response"]?.jsonObject
                ?: throw IllegalStateException("That address did not answer as Riff")
            val status = body.string("status") ?: "ok"
            if (status != "ok") {
                val error = body["error"]?.jsonObject
                throw IllegalStateException(error?.string("message") ?: "The PC refused the request")
            }
            return body
        }
    }

    /** Riff's session cookie, kept between calls; dropped when it stops being accepted. */
    private var remoteCookie: String? = null

    /** Logs in at /remote/api once and keeps the cookie (Riff speaks no bearer token). */
    private fun remoteLogin(): String {
        remoteCookie?.let { return it }
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString()
        val (_, setCookie) = post("/remote/api/login", body, null)
        val cookie = setCookie ?: throw IllegalStateException("The PC did not keep the session")
        remoteCookie = cookie
        return cookie
    }

    /** One call on the remote API, logging in again once when the saved session has gone. */
    private fun remoteRequest(path: String, body: String?): JsonObject {
        return try {
            if (body == null) getJson(path, remoteLogin()) else post(path, body, remoteLogin()).first
        } catch (_: Exception) {
            remoteCookie = null
            if (body == null) getJson(path, remoteLogin()) else post(path, body, remoteLogin()).first
        }
    }

    private fun getJson(path: String, cookie: String): JsonObject {
        val request = Request.Builder()
            .url(base() + path)
            .header("Accept", "application/json")
            .header("Cookie", cookie)
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val answer = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw IllegalStateException(
                    if (text.isBlank()) "The PC answered ${response.code}" else "That address did not answer as Riff"
                )
            if (answer.string("ok") == "false") {
                throw IllegalStateException(answer.string("error") ?: "The PC refused that")
            }
            return answer
        }
    }

    /**
     * A JSON POST to the listener's remote API, which answers `{ok: false, error}` when it refuses.
     * The cookie its login sets is handed back (Riff speaks no bearer token).
     */
    private fun post(path: String, body: String, cookie: String?): Pair<JsonObject, String?> {
        val request = Request.Builder()
            .url(base() + path)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .apply { if (cookie != null) header("Cookie", cookie) }
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val answer = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (answer == null || answer.string("ok") == "false") {
                throw IllegalStateException(
                    answer?.string("error")
                        ?: if (text.isBlank()) "The PC answered ${response.code}" else "The PC refused that"
                )
            }
            return answer to response.header("Set-Cookie")?.substringBefore(';')
        }
    }

    private fun kotlinx.serialization.json.JsonElement.jsonObjectOrNull(): JsonObject? =
        runCatching { jsonObject }.getOrNull()

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun JsonObject.int(key: String): Int? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull?.toIntOrNull() }.getOrNull()

    private fun JsonObject.num(key: String): Double? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() }.getOrNull()

    private fun kotlinx.serialization.json.JsonElement?.asArrayOrEmpty(): JsonArray? =
        runCatching { this?.jsonArray }.getOrNull()

    companion object {
        private const val KEY_URL = "url"
        private const val KEY_USER = "user"
        private const val KEY_PASS = "pass"
    }
}
