package app.phase.stem.ui.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.phase.stem.data.PlaylistSummary
import app.phase.stem.data.TrackEntity
import app.phase.stem.data.TrackStatus
import app.phase.stem.ui.components.EmptyState
import app.phase.stem.ui.components.HardwareKey
import app.phase.stem.ui.components.LocalGraph
import app.phase.stem.ui.components.TrackArt
import app.phase.stem.ui.components.TrackRow
import app.phase.stem.ui.theme.PhaseColors
import app.phase.stem.ui.theme.PhaseType
import kotlinx.coroutines.flow.flowOf

/** Songs matching a search: title, artist or album, case-insensitive, every word. */
fun List<TrackEntity>.matching(query: String): List<TrackEntity> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { t ->
        val hay = listOfNotNull(t.title, t.artist, t.album).joinToString(" ").lowercase()
        words.all { it in hay }
    }
}

/** Rounded search box. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "Search songs or artists") {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth().height(46.dp).clip(shape).background(Color(0xFF16161C)).border(1.dp, Color(0x22FFFFFF), shape).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = PhaseColors.Steel, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(hint, style = PhaseType.body, color = PhaseColors.Steel, maxLines = 1)
            BasicTextField(
                query, { onQuery(it.take(80)) }, singleLine = true,
                textStyle = PhaseType.body.copy(color = PhaseColors.Chrome), cursorBrush = SolidColor(PhaseColors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.Close, "Clear search", tint = PhaseColors.Steel, modifier = Modifier.size(18.dp))
        }
    }
}

/** ⋮ on a song: add to playlist (plus any extra items). */
@Composable
fun TrackMenu(t: TrackEntity, extra: List<Pair<String, () -> Unit>> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, "More for ${t.title}", tint = PhaseColors.Steel) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { open = false; adding = true })
            extra.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() }) }
        }
    }
    if (adding) AddToPlaylistDialog(listOf(t.id)) { adding = false }
}

/** Pick a playlist for [trackIds], or make a new one. */
@Composable
fun AddToPlaylistDialog(trackIds: List<String>, onDismiss: () -> Unit) {
    val graph = LocalGraph.current
    val lists by graph.db.playlists().all().collectAsState(initial = emptyList())
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            Column {
                if (creating) {
                    OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Playlist name") }, modifier = Modifier.fillMaxWidth())
                } else {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { creating = true }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Add, null, tint = PhaseColors.accent)
                        Spacer(Modifier.width(12.dp))
                        Text("New playlist", style = PhaseType.body, color = PhaseColors.Chrome)
                    }
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(lists, key = { it.id }) { p ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { graph.addToPlaylist(p.id, trackIds); onDismiss() }.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.QueueMusic, null, tint = PhaseColors.Mist)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, style = PhaseType.body, color = PhaseColors.Chrome, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${p.count} songs", style = PhaseType.labelSmall, color = PhaseColors.Steel)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (creating) TextButton(onClick = { graph.createPlaylist(name, trackIds); onDismiss() }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Square card for the playlists row on Home. */
@Composable
fun PlaylistCard(p: PlaylistSummary, onClick: () -> Unit) {
    val graph = LocalGraph.current
    val first by (p.firstTrackId?.let { graph.db.tracks().observe(it) } ?: flowOf(null)).collectAsState(initial = null)
    Column(Modifier.width(132.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)) {
        Box(Modifier.size(132.dp)) {
            if (first != null) TrackArt(first, Modifier.size(132.dp), corner = 16.dp)
            else Box(Modifier.size(132.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C24)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.QueueMusic, null, tint = PhaseColors.Steel, modifier = Modifier.size(40.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(p.name, style = PhaseType.body, color = PhaseColors.Chrome, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${p.count} SONGS", style = PhaseType.labelSmall, color = PhaseColors.Steel)
    }
}

@Composable
fun NewPlaylistCard(onClick: () -> Unit) {
    Column(Modifier.width(132.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)) {
        Box(
            Modifier.size(132.dp).clip(RoundedCornerShape(16.dp)).border(1.5.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null, tint = PhaseColors.Mist, modifier = Modifier.size(40.dp)) }
        Spacer(Modifier.height(6.dp))
        Text("New playlist", style = PhaseType.body, color = PhaseColors.Chrome)
        Text("CREATE", style = PhaseType.labelSmall, color = PhaseColors.Steel)
    }
}

/** Name a new playlist, then pick its songs. */
@Composable
fun NewPlaylistDialog(onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val graph = LocalGraph.current
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist") },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { graph.createPlaylist(name) { onCreated(it) }; onDismiss() }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Multi-select song picker with search. */
@Composable
fun PickSongsDialog(exclude: Set<String>, onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    val graph = LocalGraph.current
    val tracks by graph.db.tracks().all().collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(listOf<String>()) }
    val shown = tracks.filter { it.status != TrackStatus.IMPORTING && it.id !in exclude }.matching(query)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add songs") },
        text = {
            Column {
                SearchField(query, { query = it })
                Spacer(Modifier.height(8.dp))
                if (shown.isEmpty()) Text(if (query.isBlank()) "Every song is already in this playlist." else "No songs match.", style = PhaseType.body, color = PhaseColors.Steel)
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(shown, key = { it.id }) { t ->
                        val sel = t.id in picked
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .clickable { picked = if (sel) picked - t.id else picked + t.id }.padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TrackArt(t, Modifier.size(40.dp), corner = 8.dp)
                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text(t.title, style = PhaseType.body, color = PhaseColors.Chrome, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(t.artist ?: "Unknown artist", style = PhaseType.labelSmall, color = PhaseColors.Steel, maxLines = 1)
                            }
                            Icon(
                                if (sel) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                                tint = if (sel) PhaseColors.accent else PhaseColors.Steel,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(picked); onDismiss() }, enabled = picked.isNotEmpty()) { Text(if (picked.isEmpty()) "Add" else "Add ${picked.size}") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One playlist: play, shuffle, add, reorder and remove songs. */
@Composable
fun PlaylistScreen(id: String, contentPadding: PaddingValues, onBack: () -> Unit, onOpenPlayer: () -> Unit) {
    val graph = LocalGraph.current
    val playlist by graph.db.playlists().observe(id).collectAsState(initial = null)
    val songs by graph.db.playlists().tracks(id).collectAsState(initial = emptyList())
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val name = playlist?.name ?: ""
    fun play(start: String?, shuffle: Boolean) {
        val ids = songs.filter { it.isPlayable }.map { it.id }
        if (ids.isEmpty()) return
        graph.player.playFrom(ids, start, name, shuffle = if (start == null) shuffle else null)
        onOpenPlayer()
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = PhaseColors.Mist) }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Playlist options", tint = PhaseColors.Mist) }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text("Delete playlist", color = PhaseColors.Danger) }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(180.dp)) {
                    if (songs.isNotEmpty()) TrackArt(songs.first(), Modifier.size(180.dp), corner = 20.dp)
                    else Box(Modifier.size(180.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF1C1C24)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.QueueMusic, null, tint = PhaseColors.Steel, modifier = Modifier.size(56.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(name, style = PhaseType.title, color = PhaseColors.Chrome, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${songs.size} SONGS", style = PhaseType.labelSmall, color = PhaseColors.Steel)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HardwareKey("PLAY", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, active = true, enabled = songs.isNotEmpty()) { play(null, false) }
                    HardwareKey("SHUFFLE", Modifier.weight(1f), icon = Icons.Rounded.Shuffle, enabled = songs.isNotEmpty()) { play(null, true) }
                    HardwareKey("ADD", Modifier.weight(1f), icon = Icons.Rounded.Add) { adding = true }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (songs.isEmpty()) item {
            EmptyState(Icons.Rounded.QueueMusic, "No songs yet", "Tap ADD to put songs in this playlist.")
        }
        itemsIndexed(songs, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, Modifier.padding(horizontal = 14.dp), onClick = { if (t.isPlayable) play(t.id, false) }, trailing = {
                TrackMenu(
                    t,
                    extra = buildList {
                        if (i > 0) add("Move up" to { graph.reorderPlaylist(id, songs.map { it.id }.toMutableList().also { java.util.Collections.swap(it, i, i - 1) }) })
                        if (i < songs.lastIndex) add("Move down" to { graph.reorderPlaylist(id, songs.map { it.id }.toMutableList().also { java.util.Collections.swap(it, i, i + 1) }) })
                        add("Remove from playlist" to { graph.removeFromPlaylist(id, t.id) })
                    },
                )
            })
        }
    }

    if (adding) PickSongsDialog(exclude = songs.map { it.id }.toSet(), onDismiss = { adding = false }) { graph.addToPlaylist(id, it) }
    if (renaming) {
        var n by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename playlist") },
            text = { OutlinedTextField(n, { n = it.take(60) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { graph.renamePlaylist(id, n); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete “$name”?") },
        text = { Text("The songs stay in your library.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; graph.deletePlaylist(id); onBack() }) { Text("Delete", color = PhaseColors.Danger) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}
