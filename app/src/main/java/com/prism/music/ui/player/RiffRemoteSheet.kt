package com.prism.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.prism.music.data.model.Song
import com.prism.music.data.riff.RiffPlaylist
import com.prism.music.data.riff.RiffRemote
import com.prism.music.data.riff.RiffTrack
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The PC's own player, in the player's ⋯ row (1.8.8 Riff): what Riff is on, play / pause, previous,
 * next, seek and volume — all sent to its /remote/api — and the song playing here pushed over to it.
 *
 * Riff has no way to look up a YouTube song, so only the songs it already holds (Library → Riff (PC))
 * can be handed across; the sheet says so rather than failing silently.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RiffRemoteSheet(song: Song, onDismiss: () -> Unit) {
    val c = LocalContainer.current
    val riff = c.riff
    val scope = rememberCoroutineScope()

    var remote by remember { mutableStateOf<RiffRemote?>(null) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var seekTo by remember { mutableStateOf<Float?>(null) }
    var volumeTo by remember { mutableStateOf<Float?>(null) }
    // A song of the PC's own is sent as it is; one of YouTube's can't be (Riff has no way to look it up),
    // so the sheet offers the PC's playlists instead and the PC starts one of those.
    var pcLists by remember { mutableStateOf<List<RiffPlaylist>?>(null) }
    var sendingList by remember { mutableStateOf<String?>(null) }
    var finding by remember { mutableStateOf(false) }

    // Every two seconds, so the panel follows whatever the PC does on its own too.
    LaunchedEffect(Unit) {
        while (true) {
            riff.remote()
                .onSuccess {
                    remote = it
                    error = ""
                }
                .onFailure { error = it.message ?: "Could not reach the PC" }
            delay(2000)
        }
    }

    fun command(action: String, value: Double? = null) {
        scope.launch {
            riff.remoteCommand(action, value).onFailure { error = it.message ?: "The PC refused that" }
        }
    }

    fun sendPlaylist(pl: RiffPlaylist) {
        scope.launch {
            sendingList = pl.id
            error = ""
            notice = ""
            riff.songs(pl.id)
                .onSuccess { tracks ->
                    if (tracks.isEmpty()) error = "No songs in " + pl.name
                    else riff.playOnPc(tracks, 0)
                        .onSuccess { notice = "Playing " + pl.name + " on the PC" }
                        .onFailure { error = it.message ?: "The PC did not take the queue" }
                }
                .onFailure { error = it.message ?: "Could not read the playlist" }
            sendingList = null
        }
    }

    // A song of YouTube's isn't on the PC, but the PC can look it up by name: Riff's search reaches
    // YouTube Music and keeps what it finds, so the match it sends back plays there.
    fun findOnPc() {
        scope.launch {
            finding = true
            error = ""
            notice = ""
            riff.findOnPc(song)
                .onSuccess { found ->
                    if (found == null) {
                        error = "The PC could not find this song."
                    } else {
                        riff.playOnPc(listOf(found), 0)
                            .onSuccess { notice = "Playing " + found.song.title + " on the PC" }
                            .onFailure { error = it.message ?: "The PC did not take it" }
                    }
                }
                .onFailure { error = it.message ?: "Could not search the PC" }
            finding = false
        }
    }

    if (!song.id.startsWith(Song.RIFF_PREFIX)) {
        LaunchedEffect(song.id) { riff.playlists().onSuccess { pcLists = it } }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Riff (PC)", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                riff.serverUrl.removePrefix("http://").removePrefix("https://").ifBlank { "Remote control" },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))

            val state = remote
            if (state == null) {
                if (error.isBlank()) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Text(error, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
            } else {
                // What the PC is playing.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Art(state.thumbnail, 56.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.hasTrack) state.title else "Nothing playing on the PC",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (state.hasTrack) state.artist else "Riff is ready",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { command("prev") }, enabled = state.canControl) {
                        Icon(PrismIcons.Previous, "Previous on the PC", Modifier.size(30.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    BigTransport(state.playing, state.canControl) {
                        command(if (state.playing) "pause" else "play")
                    }
                    Spacer(Modifier.width(18.dp))
                    IconButton(onClick = { command("next") }, enabled = state.canControl) {
                        Icon(PrismIcons.Next, "Next on the PC", Modifier.size(30.dp))
                    }
                }

                val total = state.durationMs.coerceAtLeast(0)
                val position = seekTo?.let { it.toInt() } ?: state.positionMs
                Slider(
                    value = if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else 0f,
                    onValueChange = { if (total > 0) seekTo = it * total },
                    onValueChangeFinished = {
                        seekTo?.let { command("seek", it.toDouble() / 1000.0) }
                        seekTo = null
                    },
                    enabled = total > 0 && state.canControl,
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(clock(position), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(clock(total), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        PrismIcons.VolumeDown,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = (volumeTo ?: state.volume).coerceIn(0f, 1f),
                        onValueChange = { volumeTo = it },
                        onValueChangeFinished = {
                            volumeTo?.let { command("volume", it.toDouble()) }
                            volumeTo = null
                        },
                        enabled = state.canControl,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Icon(
                        PrismIcons.VolumeUp,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!state.canControl) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (!state.remoteEnabled) "Remote control is off: turn it on in Riff, Settings → Phone & Navic."
                        else "Riff's window is not answering, so nothing can be controlled yet.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
                if (notice.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(notice, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }

                HorizontalDivider(Modifier.padding(vertical = 14.dp))

                if (song.id.startsWith(Song.RIFF_PREFIX)) {
                    Button(
                        onClick = {
                            scope.launch {
                                sending = true
                                notice = ""
                                error = ""
                                riff.playOnPc(listOf(RiffTrack(song)), 0)
                                    .onSuccess { notice = "Playing on the PC" }
                                    .onFailure { error = it.message ?: "The PC did not take it" }
                                sending = false
                            }
                        },
                        enabled = !sending && state.canControl,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(PrismIcons.Handoff, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Play this song on the PC")
                    }
                } else {
                    Text(
                        "This song is not in the PC's library, so it only plays here as it is.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { findOnPc() },
                        enabled = !finding && state.canControl,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (finding) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Icon(PrismIcons.Search, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (finding) "Searching the PC…" else "Send it: the PC finds and plays it")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Riff searches the PC's library and YouTube Music, then plays the closest match.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Or start one of the PC's playlists",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(8.dp))
                    val lists = pcLists
                    when {
                        lists == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "Reading the PC…",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        lists.isEmpty() -> Text(
                            "No playlists on the PC yet.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(lists, key = { it.id }) { pl ->
                                RiffPlaylistChip(pl, sending = sendingList == pl.id) { sendPlaylist(pl) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One of the PC's playlists, to start it on the PC from here. */
@Composable
private fun RiffPlaylistChip(pl: RiffPlaylist, sending: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !sending, onClick = onClick)
            .padding(bottom = 4.dp),
    ) {
        Box {
            Art(pl.cover, 96.dp)
            Box(
                Modifier.align(Alignment.Center)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)),
                contentAlignment = Alignment.Center,
            ) {
                if (sending) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else Icon(PrismIcons.Play, "Play on the PC", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            pl.name,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (pl.songCount == 1) "1 song" else pl.songCount.toString() + " songs",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BigTransport(playing: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (playing) PrismIcons.Pause else PrismIcons.Play,
            if (playing) "Pause the PC" else "Play on the PC",
            Modifier.size(30.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Art(url: String?, size: Dp) {
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (url != null) {
            AsyncImage(url, null, Modifier.size(size), contentScale = ContentScale.Crop)
        } else {
            Icon(
                PrismIcons.Handoff,
                null,
                Modifier.size(size * 0.4f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun clock(ms: Int): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return (total / 60).toString() + ":" + (total % 60).toString().padStart(2, '0')
}
