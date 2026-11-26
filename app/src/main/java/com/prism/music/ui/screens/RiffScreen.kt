package com.prism.music.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.data.riff.RiffPlaylist
import com.prism.music.data.riff.RiffTrack
import com.prism.music.data.riff.parseRiffLogin
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.SectionHeader
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Library → Riff (PC): the playlists on the listener's computer, over SOPlayer/Riff's
 * phone listener (Settings → Phone & Navic), played here like any other song.
 *
 * Two things go back to the PC: the star of a song (its own collection keeps it) and, with
 * Riff's window open, the queue itself — "Play on the PC" hands the songs to that window
 * instead of starting the phone's player.
 *
 * Nothing of YouTube Music's is involved: the songs come from the PC's own library, and
 * the page works without an account. With no server set up it shows the form instead.
 */
@Composable
fun RiffScreen(bottomPadding: Dp) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val riff = c.riff
    val scope = rememberCoroutineScope()

    var configured by remember { mutableStateOf(riff.isConfigured) }
    // The form stays reachable after the login is saved: without it a wrong address or password
    // could never be retyped. "Change login" opens it again.
    var editing by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(riff.serverUrl) }
    var user by remember { mutableStateOf(riff.username) }
    var pass by remember { mutableStateOf(riff.password) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    var playlists by remember { mutableStateOf<List<RiffPlaylist>?>(null) }
    var open by remember { mutableStateOf<RiffPlaylist?>(null) }
    var tracks by remember { mutableStateOf<List<RiffTrack>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }

    // Riff copies "User: … / Password: … / Port: 6767" as one block (the address sits above it on
    // its page). Pasted whole into one field it can never log in, so the block fills all three.
    fun takePastedBlock(text: String): Boolean {
        if (!text.contains('\n')) return false
        val login = parseRiffLogin(text) ?: return false
        login.url?.let { url = it }
        login.user?.let { user = it }
        login.pass?.let { pass = it }
        message = ""
        return true
    }

    fun loadPlaylists() {
        scope.launch {
            busy = true
            error = ""
            riff.playlists()
                .onSuccess { playlists = it }
                .onFailure {
                    playlists = emptyList()
                    error = it.message ?: "Could not reach the PC"
                }
            busy = false
        }
    }

    fun loadSongs(pl: RiffPlaylist) {
        open = pl
        tracks = emptyList()
        error = ""
        scope.launch {
            busy = true
            riff.songs(pl.id)
                .onSuccess { tracks = it }
                .onFailure { error = it.message ?: "Could not read the playlist" }
            busy = false
        }
    }

    // The star is Riff's own: the tap shows at once and rolls back if the PC refuses it.
    fun toggleStar(track: RiffTrack) {
        val next = !track.starred
        tracks = tracks.map { if (it.song.id == track.song.id) it.copy(starred = next) else it }
        scope.launch {
            riff.setStar(track, next).onFailure {
                tracks = tracks.map { t -> if (t.song.id == track.song.id) t.copy(starred = !next) else t }
                error = it.message ?: "Could not change the star on the PC"
            }
        }
    }

    fun playOnPc(index: Int) {
        if (tracks.isEmpty()) return
        scope.launch {
            busy = true
            error = ""
            riff.playOnPc(tracks, index)
                .onSuccess { notice = "Playing on the PC" }
                .onFailure { error = it.message ?: "The PC did not take the queue" }
            busy = false
        }
    }

    // Back closes the playlist before it leaves the page.
    BackHandler(enabled = open != null) { open = null }

    LaunchedEffect(configured, reload) { if (configured && playlists == null) loadPlaylists() }

    LaunchedEffect(notice) {
        if (notice.isBlank()) return@LaunchedEffect
        delay(3000)
        notice = ""
    }

    val showForm = !configured || editing
    val scheme = MaterialTheme.colorScheme
    val typo = MaterialTheme.typography

    Column(Modifier.fillMaxSize().padding(bottom = bottomPadding)) {
        // The page draws its own top row, so it keeps clear of the status bar itself: drawn under it, the
        // back arrow sat in the system's inset area and never got a tap.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (open != null) open = null else nav.back() }) {
                Icon(PrismIcons.ArrowBack, "Back", Modifier.size(22.dp))
            }
            val current = open
            val subtitle = when {
                showForm -> "The music on your PC"
                current != null -> riffPlaylistSubtitle(current)
                else -> riff.serverUrl.removePrefix("http://").removePrefix("https://")
                    .ifBlank { "The music on your PC" }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = current?.name ?: "Riff (PC)",
                    style = typo.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = typo.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            if (current == null) {
                if (showForm && configured) {
                    TextButton(onClick = {
                        editing = false
                        message = ""
                    }) { Text("Cancel") }
                } else if (configured) {
                    IconButton(onClick = { editing = true }) {
                        Icon(PrismIcons.Login, "Change login", Modifier.size(20.dp))
                    }
                    IconButton(onClick = { loadPlaylists() }) {
                        Icon(PrismIcons.Refresh, "Refresh", Modifier.size(20.dp))
                    }
                }
            }
        }

        if (showForm) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
            ) {
                Text(
                    "Play the music library of the PC that runs SOPlayer (Riff). On the PC open Settings → Phone & Navic, " +
                        "turn Phone access on and paste the address and login it shows.",
                    style = typo.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { if (!takePastedBlock(it)) url = it.trim() },
                    label = { Text("Server address") },
                    placeholder = { Text("http://192.168.1.42:6767") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = user,
                    onValueChange = { if (!takePastedBlock(it)) user = it.trim() },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pass,
                    onValueChange = { if (!takePastedBlock(it)) pass = it.trim() },
                    label = { Text("Password") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !busy && url.isNotBlank() && user.isNotBlank() && pass.isNotBlank(),
                        shape = LocalUi.current.button,
                        onClick = {
                            riff.serverUrl = url
                            riff.username = user
                            riff.password = pass
                            message = ""
                            scope.launch {
                                busy = true
                                riff.ping()
                                    .onSuccess {
                                        configured = true
                                        editing = false
                                        playlists = null
                                        message = ""
                                    }
                                    .onFailure { message = it.message ?: "Could not reach the PC" }
                                busy = false
                            }
                        },
                    ) { Text("Connect") }
                }
                if (message.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(message, style = typo.bodySmall, color = scheme.error)
                }
                Spacer(Modifier.height(20.dp))
            }
            return@Column
        }

        if (notice.isNotBlank()) {
            Text(
                notice,
                style = typo.bodySmall,
                color = scheme.primary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
            )
        }
        if (error.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error,
                    style = typo.bodySmall,
                    color = scheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { editing = true }) { Text("Change login") }
            }
        }

        val playlist = open
        if (playlist == null) {
            val list = playlists
            if (list == null) {
                if (busy) CircularProgressIndicator(Modifier.padding(24.dp))
            } else if (list.isEmpty()) {
                Hint("No playlists on the PC yet.")
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    item(key = "heading") {
                        SectionHeader("Playlists", strapline = "On your computer")
                    }
                    items(list, key = { it.id }) { pl ->
                        PlaylistRow(pl) { loadSongs(pl) }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "hero") { PlaylistHero(playlist) }
                item(key = "actions") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    c.player.playQueue(
                                        tracks.map { it.song },
                                        0,
                                        QueueSource(QueueKind.PLAYLIST, playlist.name),
                                    )
                                }
                            },
                            shape = LocalUi.current.button,
                            enabled = tracks.isNotEmpty(),
                        ) {
                            Icon(PrismIcons.Play, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play")
                        }
                        FilledTonalButton(
                            onClick = { playOnPc(0) },
                            shape = LocalUi.current.button,
                            enabled = tracks.isNotEmpty(),
                        ) {
                            Icon(PrismIcons.Handoff, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play on the PC")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                itemsIndexed(tracks, key = { _, track -> track.song.id }) { index, track ->
                    TrackRow(
                        track = track,
                        onPlay = {
                            c.player.playQueue(
                                tracks.map { it.song },
                                index,
                                QueueSource(QueueKind.PLAYLIST, playlist.name),
                            )
                        },
                        onStar = { toggleStar(track) },
                        onPlayOnPc = { playOnPc(index) },
                    )
                }
                if (tracks.isEmpty() && !busy) {
                    item(key = "empty") { Hint("No songs in this playlist.") }
                }
            }
        }
    }
}

/** The open playlist's cover, name and counts, above its actions. */
@Composable
private fun PlaylistHero(pl: RiffPlaylist) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(pl.cover, Modifier.size(92.dp), LocalUi.current.albumArt, placeholderIcon = PrismIcons.QueueMusic)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                pl.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                riffPlaylistSubtitle(pl),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlaylistRow(pl: RiffPlaylist, onClick: () -> Unit) {
    val ui = LocalUi.current
    Row(
        Modifier.fillMaxWidth()
            .clip(ui.tile)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 10.dp, top = ui.gap(6.dp), bottom = ui.gap(6.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(pl.cover, Modifier.size(56.dp), ui.albumArt, placeholderIcon = PrismIcons.QueueMusic)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                pl.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                riffPlaylistSubtitle(pl),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            PrismIcons.ChevronRight,
            null,
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrackRow(
    track: RiffTrack,
    onPlay: () -> Unit,
    onStar: () -> Unit,
    onPlayOnPc: () -> Unit,
) {
    val ui = LocalUi.current
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .clip(ui.tile)
            .clickable(onClick = onPlay)
            .padding(start = 16.dp, end = 4.dp, top = ui.gap(6.dp), bottom = ui.gap(6.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(
            track.song.thumbnail,
            Modifier.size(48.dp),
            ui.songArt,
            placeholderIcon = PrismIcons.Song,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.song.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    track.song.artistText.takeIf { it.isNotBlank() },
                    if (track.song.durationSec > 0) clock(track.song.durationSec) else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onStar, modifier = Modifier.size(40.dp)) {
            Icon(
                if (track.starred) PrismIcons.StarFilled else PrismIcons.Star,
                if (track.starred) "Starred" else "Star",
                Modifier.size(20.dp),
                tint = if (track.starred) scheme.primary else scheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onPlayOnPc, modifier = Modifier.size(40.dp)) {
            Icon(
                PrismIcons.Handoff,
                "Play on the PC",
                Modifier.size(20.dp),
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    )
}

/** "12 songs · 46:12", the PC's own counts. */
internal fun riffPlaylistSubtitle(pl: RiffPlaylist): String {
    val songs = if (pl.songCount == 1) "1 song" else pl.songCount.toString() + " songs"
    return if (pl.durationSec > 0) songs + " · " + clock(pl.durationSec) else songs
}

private fun clock(seconds: Int): String {
    val total = seconds.coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
}
