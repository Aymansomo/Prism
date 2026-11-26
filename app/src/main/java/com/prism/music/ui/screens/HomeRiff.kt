package com.prism.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.riff.RiffPlaylist
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.SectionHeader
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/**
 * Home → Riff (PC): the playlists on the listener's computer, so one can be started — or handed to
 * the PC's own window — straight from Home, without opening Library → Riff (PC) first.
 *
 * A tap plays the playlist here; the badge on the cover sends the whole playlist to the PC. Nothing
 * shows until a server is set up, and a PC that can't be reached leaves the last list on show.
 */
@Composable
fun RiffHomeSection() {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }

    val state by produceState<RiffHome>(
        initialValue = riffHomeCache?.let { RiffHome.Ready(it) } ?: RiffHome.Loading,
        c.riff.serverUrl, c.riff.username, reload,
    ) {
        if (!c.riff.isConfigured) {
            value = RiffHome.Ready(emptyList())
            return@produceState
        }
        if (riffHomeCache == null) value = RiffHome.Loading
        c.riff.playlists()
            .onSuccess {
                riffHomeCache = it
                value = RiffHome.Ready(it)
            }
            .onFailure {
                // The list kept from last time stays: a sleeping PC doesn't empty the row.
                if (riffHomeCache == null) value = RiffHome.Failed(it.message ?: "Could not reach the PC")
            }
    }

    fun toast(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()

    fun playHere(pl: RiffPlaylist) = scope.launch {
        c.riff.songs(pl.id)
            .onSuccess { tracks ->
                if (tracks.isEmpty()) toast("No songs in " + pl.name)
                else c.player.playQueue(tracks.map { it.song }, 0, QueueSource(QueueKind.PLAYLIST, pl.name))
            }
            .onFailure { toast(it.message ?: "Could not read the playlist") }
    }

    fun sendToPc(pl: RiffPlaylist) = scope.launch {
        c.riff.songs(pl.id)
            .onSuccess { tracks ->
                if (tracks.isEmpty()) return@onSuccess
                c.riff.playOnPc(tracks, 0)
                    .onSuccess { toast("Playing " + pl.name + " on the PC") }
                    .onFailure { toast(it.message ?: "The PC did not take the queue") }
            }
            .onFailure { toast(it.message ?: "Could not read the playlist") }
    }

    Column(Modifier.fillMaxWidth()) {
        SectionHeader(
            "Riff (PC)",
            strapline = "The music on your computer",
            onMore = { nav.go(Routes.RIFF) },
        )
        when (val s = state) {
            RiffHome.Loading -> Row(
                Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Reading the PC…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is RiffHome.Failed -> Row(
                Modifier.padding(start = 24.dp, end = 12.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    s.message,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { reload++ }) { Text("Retry") }
            }
            is RiffHome.Ready -> if (s.playlists.isEmpty()) Text(
                "No playlists on the PC yet.",
                Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            ) else LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(s.playlists, key = { it.id }) { pl ->
                    RiffPlaylistCard(pl, onPlay = { playHere(pl) }, onPlayOnPc = { sendToPc(pl) })
                }
            }
        }
    }
}

/** A playlist of the PC's, as a card: tap to play it here, the badge sends it to the PC. */
@Composable
private fun RiffPlaylistCard(pl: RiffPlaylist, onPlay: () -> Unit, onPlayOnPc: () -> Unit) {
    val ui = LocalUi.current
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.width(ui.cardWidth).clip(ui.tile).clickable(onClick = onPlay).padding(4.dp)) {
        Box {
            Artwork(
                pl.cover,
                Modifier.fillMaxWidth().aspectRatio(1f),
                ui.albumArt,
                placeholderIcon = PrismIcons.QueueMusic,
            )
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh)
                    .clickable(onClick = onPlayOnPc),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    PrismIcons.Handoff,
                    "Play on the PC",
                    Modifier.size(18.dp),
                    tint = scheme.primary,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            pl.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            riffPlaylistSubtitle(pl),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The PC's playlists as last read, kept so Home doesn't read them again on every return. */
private var riffHomeCache: List<RiffPlaylist>? = null

private sealed interface RiffHome {
    object Loading : RiffHome
    data class Ready(val playlists: List<RiffPlaylist>) : RiffHome
    data class Failed(val message: String) : RiffHome
}
