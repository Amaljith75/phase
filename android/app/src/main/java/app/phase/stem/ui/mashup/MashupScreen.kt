package app.phase.stem.ui.mashup

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.phase.stem.audio.AudioDecoder
import app.phase.stem.audio.Bus
import app.phase.stem.audio.DeckState
import app.phase.stem.audio.MashupState
import app.phase.stem.audio.NativeEngine
import app.phase.stem.data.GestureAction
import app.phase.stem.data.TrackEntity
import app.phase.stem.ui.components.HardwareKey
import app.phase.stem.ui.components.LocalGraph
import app.phase.stem.ui.components.MetalTitle
import app.phase.stem.ui.components.PadCorner
import app.phase.stem.ui.components.StemPad
import app.phase.stem.ui.components.TrackArt
import app.phase.stem.ui.components.rememberHaptics
import app.phase.stem.ui.components.stemColor
import app.phase.stem.ui.theme.PhaseColors
import app.phase.stem.ui.theme.PhaseType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

fun deckFrom(t: TrackEntity) = DeckState(t.id, t.title, t.bpm, t.beatOffset)

private val LANE_COLORS = listOf(Color(0xFF3EE6E0), Color(0xFFFF4D9A), Color(0xFFFFB547), Color(0xFF8B6CFF))
private const val HEADER_W = 76
private const val LANE_H = 58
private const val RULER_H = 26

internal enum class Snap(val label: String) { BAR("BAR"), BEAT("BEAT"), FREE("FREE") }

/**
 * Mashup studio, laid out like a DAW playlist: every song is a lane holding
 * one clip on a shared, beat-synced timeline (bar ruler, zoom, scroll,
 * snap). Drag a clip to move it, drag its edges to trim, tap the timeline
 * to jump. Each lane has its own play/pause that never disturbs the others.
 * Below the playlist, the selected lane's four stem pads.
 *
 * [mashupId]: an existing mashup, or null to start one from [seedTrackId].
 */
@Composable
fun MashupScreen(mashupId: String?, seedTrackId: String?, onBack: () -> Unit, onOpenPlayer: () -> Unit, onEffects: (Bus) -> Unit) {
    val graph = LocalGraph.current
    val player = graph.player
    val state by player.state.collectAsState()
    val haptics = rememberHaptics()
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableIntStateOf(0) }

    // Runs once per screen instance (survives navigating to the player and back).
    var initialised by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(mashupId, seedTrackId) {
        if (initialised) return@LaunchedEffect
        initialised = true
        val loaded = player.state.value.mashup
        if (mashupId != null) {
            if (loaded?.id == mashupId) return@LaunchedEffect
            val e = graph.db.mashups().get(mashupId) ?: return@LaunchedEffect
            MashupState.fromJson(e.id, e.decksJson)?.let { player.openMashup(it.copy(name = e.name), e.mixJson) }
            return@LaunchedEffect
        }
        val seed = seedTrackId?.let { graph.db.tracks().get(it) }?.takeIf { it.isSeparated }
        if (loaded != null) {
            if (seed != null && loaded.decks.size < MashupState.MAX_DECKS) {
                player.openMashup(loaded.copy(decks = loaded.decks + deckFrom(seed)), player.mix.value.toJson())
            }
            return@LaunchedEffect
        }
        val decks = buildList {
            player.state.value.track?.takeIf { it.isSeparated && it.id != seed?.id }?.let { add(deckFrom(it)) }
            seed?.let { add(deckFrom(it)) }
        }
        if (decks.isNotEmpty()) {
            val name = decks.joinToString(" × ") { it.title.take(14) }
            player.openMashup(MashupState(UUID.randomUUID().toString(), name, decks), player.mix.value.toJson())
        }
    }

    // Per-frame engine readouts: stem activity for the pads, exact playhead for the playlist.
    val levels = remember { List(5) { mutableFloatStateOf(0f) } }
    val playhead = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val buf = FloatArray(10)
        while (true) {
            withFrameNanos { }
            NativeEngine.nMeters(buf)
            for (i in 0 until 5) levels[i].floatValue = buf[i * 2]
            playhead.floatValue = NativeEngine.nPosition().toFloat()
        }
    }
    val allTracks by graph.db.tracks().all().collectAsState(initial = emptyList())
    val lengths = allTracks.associate { it.id to (it.durationMs / 1000f).coerceAtLeast(1f) }

    val m = state.mashup
    if (m != null && selected >= m.decks.size) selected = (m.decks.size - 1).coerceAtLeast(0)

    Column(Modifier.fillMaxSize().background(PhaseColors.background).statusBarsPadding().navigationBarsPadding()) {
        // ---- top bar ---------------------------------------------------------
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = PhaseColors.Mist) }
            if (m != null) {
                BasicTextField(
                    m.name, { v -> player.updateMashup { it.copy(name = v.take(40)) } }, singleLine = true,
                    textStyle = PhaseType.title.copy(color = PhaseColors.Chrome, fontSize = 18.sp),
                    cursorBrush = SolidColor(PhaseColors.accent), modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Rounded.Delete, "Delete mashup", tint = PhaseColors.Steel) }
            } else {
                MetalTitle("MASHUP", modifier = Modifier.weight(1f), style = PhaseType.title.copy(letterSpacing = PhaseType.label.letterSpacing))
            }
        }
        if (m == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text(if (state.loading) "LOADING…" else "Pick songs to mix", style = PhaseType.label, color = PhaseColors.Steel)
                    Spacer(Modifier.height(16.dp))
                    HardwareKey("ADD SONG", icon = Icons.Rounded.Add, active = true) { adding = true }
                }
            }
        } else {
            Playlist(
                m = m, playing = state.playing, playhead = playhead, lengths = lengths, selected = selected,
                onSelect = { selected = it }, onAdd = { adding = true },
            )
            // ---- selected lane: stem pads + lane controls ----------------------
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                // Keyed per lane: the pads' touch handlers must belong to the lane shown.
                m.decks.getOrNull(selected)?.let { d -> key(selected, d.trackId) { LaneEditor(m, selected, d, levels, onEffects) { selected = it } } }
            }
            HardwareKey(
                "PERFORM · FX · RECORD", Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                icon = Icons.Rounded.GraphicEq, active = true,
            ) { onOpenPlayer() }
        }
    }

    if (adding) AddSongDialog(onDismiss = { adding = false }) { t ->
        adding = false
        val cur = player.state.value.mashup
        val next = if (cur == null) MashupState(UUID.randomUUID().toString(), t.title.take(20) + " mashup", listOf(deckFrom(t)))
        else cur.copy(decks = cur.decks + deckFrom(t))
        selected = next.decks.size - 1
        player.openMashup(next, player.mix.value.toJson())
    }
    if (confirmDelete && m != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete “${m.name}”?") },
        text = { Text("The songs stay in your library.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                graph.deleteMashup(m.id)
                onBack()
            }) { Text("Delete", color = PhaseColors.Danger) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

// ============================================================== playlist ==

@Composable
private fun Playlist(
    m: MashupState,
    playing: Boolean,
    playhead: MutableFloatState,
    lengths: Map<String, Float>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onAdd: () -> Unit,
) {
    val player = LocalGraph.current.player
    val haptics = rememberHaptics()
    var pxPerSec by rememberSaveable { mutableFloatStateOf(18f) }   // zoom (dp per second)
    var scrollSec by rememberSaveable { mutableFloatStateOf(0f) }   // left edge of the view
    var snap by rememberSaveable { mutableStateOf(Snap.BEAT) }
    val density = LocalDensity.current

    // ---- transport row --------------------------------------------------------
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // ALL: every song together, locked to the shared beat grid.
        val allOn = playing && m.decks.all { it.playing }
        Row(
            Modifier.height(42.dp).clip(RoundedCornerShape(21.dp)).background(PhaseColors.accent)
                .clickable { haptics.confirm(); player.toggleMashupAll() }.padding(start = 10.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (allOn) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (allOn) "Pause all songs" else "Play all songs in sync", tint = PhaseColors.Void)
            Text("ALL", style = PhaseType.label, color = PhaseColors.Void)
        }
        IconButton(onClick = { haptics.tick(); player.seek(0.0) }, modifier = Modifier.size(34.dp)) {
            Icon(Icons.Rounded.SkipPrevious, "Back to start", tint = PhaseColors.Mist)
        }
        Column {
            Clock(playhead)
            Text(m.bpm?.let { "%.0f BPM".format(it) } ?: "— BPM", style = PhaseType.labelSmall, color = PhaseColors.Steel)
        }
        Spacer(Modifier.weight(1f))
        HardwareKey("−", compact = true, enabled = m.bpm != null) { player.updateMashup { it.copy(masterBpm = (m.bpm!! - 1f).coerceAtLeast(60f)) } }
        HardwareKey("+", compact = true, enabled = m.bpm != null) { player.updateMashup { it.copy(masterBpm = (m.bpm!! + 1f).coerceAtMost(200f)) } }
        HardwareKey(snap.label, compact = true, active = snap != Snap.FREE) {
            snap = Snap.entries[(snap.ordinal + 1) % Snap.entries.size]
        }
        IconButton(onClick = { pxPerSec = (pxPerSec / 1.5f).coerceAtLeast(3f) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.ZoomOut, "Zoom out", tint = PhaseColors.Mist)
        }
        IconButton(onClick = { pxPerSec = (pxPerSec * 1.5f).coerceAtMost(240f) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.ZoomIn, "Zoom in", tint = PhaseColors.Mist)
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xFF0A0A0E))) {
        val viewW = maxWidth.value - HEADER_W
        val visibleSec = viewW / pxPerSec
        // Follow the playhead while playing (page when it reaches the right edge).
        // Read via snapshotFlow so the playlist does not recompose every frame.
        LaunchedEffect(playing, visibleSec) {
            if (!playing) return@LaunchedEffect
            snapshotFlow { playhead.floatValue }.collect { pos ->
                if (pos > scrollSec + visibleSec * 0.92f || pos < scrollSec) scrollSec = (pos - visibleSec * 0.08f).coerceAtLeast(0f)
            }
        }
        val view = TimelineView(scrollSec, pxPerSec, with(density) { 1.dp.toPx() })
        Column {
            Ruler(m, view, playhead) { scrollSec = (scrollSec + it).coerceAtLeast(0f) }
            m.decks.forEachIndexed { i, d ->
                Lane(
                    m, i, d, view, playhead, lengths[d.trackId] ?: 1f, snap, selected == i, playing,
                    onSelect = { onSelect(i) },
                    onScroll = { scrollSec = (scrollSec + it).coerceAtLeast(0f) },
                )
            }
            if (m.decks.size < MashupState.MAX_DECKS) {
                Row(
                    Modifier.fillMaxWidth().height(34.dp).clickable(onClick = onAdd).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Add, null, tint = PhaseColors.Steel, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ADD SONG", style = PhaseType.labelSmall, color = PhaseColors.Steel)
                }
            }
        }
    }
}

/** Maps timeline seconds to pixels for the current zoom/scroll. */
private class TimelineView(val scrollSec: Float, val dpPerSec: Float, val px1dp: Float) {
    val pxPerSec get() = dpPerSec * px1dp
    fun x(t: Float) = (t - scrollSec) * pxPerSec
    fun t(x: Float) = x / pxPerSec + scrollSec
}

/** Isolated so only this text recomposes as the playhead moves. */
@Composable
private fun Clock(playhead: MutableFloatState) {
    Text(clock(playhead.floatValue), style = PhaseType.title.copy(fontFamily = FontFamily.Monospace, fontSize = 17.sp), color = PhaseColors.Chrome)
}

private fun clock(sec: Float): String {
    val s = sec.coerceAtLeast(0f)
    val m = (s / 60).toInt()
    return "%d:%02d.%d".format(m, (s % 60).toInt(), ((s * 10) % 10).toInt())
}

@Composable
private fun Ruler(m: MashupState, view: TimelineView, playhead: MutableFloatState, onScroll: (Float) -> Unit) {
    val player = LocalGraph.current.player
    val measurer = rememberTextMeasurer()
    val period = m.beatPeriod
    val viewRef by rememberUpdatedState(view)
    Row(Modifier.fillMaxWidth().height(RULER_H.dp)) {
        Box(Modifier.width(HEADER_W.dp).fillMaxSize().background(Color(0xFF15151B)), contentAlignment = Alignment.CenterStart) {
            Text("  BARS", style = PhaseType.labelSmall, color = PhaseColors.Steel)
        }
        Canvas(
            Modifier.weight(1f).fillMaxSize().background(Color(0xFF15151B))
                .pointerInput(Unit) { detectTapGestures { o -> player.seek(viewRef.t(o.x).toDouble().coerceAtLeast(0.0)) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        player.seek(viewRef.t(change.position.x).toDouble().coerceAtLeast(0.0))
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val barSec = period * 4
            val barPx = barSec * view.pxPerSec
            val every = when {
                barPx > 60 -> 1
                barPx > 25 -> 2
                barPx > 10 -> 4
                else -> 8
            }
            var k = floor((view.scrollSec - m.gridOffset) / barSec).toInt().coerceAtLeast(0)
            while (true) {
                val t = m.gridOffset + k * barSec
                val x = view.x(t)
                if (x > w) break
                if (k % every == 0) {
                    drawLine(Color(0x66FFFFFF), Offset(x, h * 0.45f), Offset(x, h), 1.5f)
                    drawText(measurer, "${k + 1}", Offset(x + 3, 1f), TextStyle(color = Color(0xAAFFFFFF), fontSize = 9.sp, fontFamily = FontFamily.Monospace))
                } else drawLine(Color(0x26FFFFFF), Offset(x, h * 0.7f), Offset(x, h), 1f)
                k++
            }
            // Playhead marker
            val px = view.x(playhead.floatValue)
            val tri = Path().apply { moveTo(px - 7, 0f); lineTo(px + 7, 0f); lineTo(px, 10f); close() }
            drawPath(tri, PhaseColors.accent)
            drawLine(PhaseColors.accent, Offset(px, 0f), Offset(px, h), 2f)
        }
    }
}

@Composable
private fun Lane(
    m: MashupState,
    index: Int,
    d: DeckState,
    view: TimelineView,
    playhead: MutableFloatState,
    songLen: Float,
    snap: Snap,
    isSelected: Boolean,
    timelinePlaying: Boolean,
    onSelect: () -> Unit,
    onScroll: (Float) -> Unit,
) {
    val graph = LocalGraph.current
    val player = graph.player
    val haptics = rememberHaptics()
    val measurer = rememberTextMeasurer()
    val color = LANE_COLORS[index % LANE_COLORS.size]
    val laneOn = d.playing && timelinePlaying
    val peaks by produceState(FloatArray(0), d.trackId) {
        value = withContext(Dispatchers.IO) { AudioDecoder.loadPeaks(graph.storage.mixPeaks(d.trackId), 1500) }
    }
    val ratio = m.ratio(d)
    val period = m.beatPeriod
    fun edit(f: (DeckState) -> DeckState) = player.updateMashup { s -> s.copy(decks = s.decks.mapIndexed { i, x -> if (i == index) f(x) else x }) }
    val latestDeck by rememberUpdatedState(d)
    val latestView by rememberUpdatedState(view)
    val latestM by rememberUpdatedState(m)
    // While dragging, the clip follows the finger (preview) and a ghost shows
    // where it will snap. The engine is updated once, on release.
    var preview by remember { mutableStateOf<DeckState?>(null) }
    var ghost by remember { mutableStateOf<DeckState?>(null) }

    Row(Modifier.fillMaxWidth().height(LANE_H.dp).border(0.5.dp, Color(0x14FFFFFF))) {
        // ---- lane header: play/pause + name -------------------------------------
        Row(
            Modifier.width(HEADER_W.dp).fillMaxSize()
                .background(if (isSelected) color.copy(alpha = 0.16f) else Color(0xFF121217))
                .clickable(onClick = onSelect).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(if (laneOn) color else Color(0xFF1E1E25)).border(1.5.dp, color, CircleShape)
                    .clickable { haptics.confirm(); onSelect(); player.toggleDeck(index) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (laneOn) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (laneOn) "Pause ${'A' + index}" else "Play ${'A' + index}",
                    tint = if (laneOn) PhaseColors.Void else color, modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Column {
                Text(('A' + index).toString(), style = PhaseType.label, color = color)
                Text(if (d.playing) "ON" else "OFF", style = PhaseType.labelSmall, color = if (d.playing) PhaseColors.Mist else PhaseColors.Steel)
            }
        }
        // ---- clip area ------------------------------------------------------------
        Canvas(
            Modifier.weight(1f).fillMaxSize().background(if (isSelected) Color(0xFF16141C) else Color(0xFF0F0F14))
                .pointerInput(index) {
                    detectTapGestures { o ->
                        onSelect()
                        haptics.tick()
                        player.seek(latestView.t(o.x).toDouble().coerceAtLeast(0.0))
                    }
                }
                .pointerInput(index, snap, songLen) {
                    var mode = 0 // 0 scroll, 1 move, 2 trim in, 3 trim out
                    var d0 = d
                    var m0 = m
                    var sx = 0f
                    fun finish(commit: Boolean) {
                        val g = ghost
                        preview = null
                        ghost = null
                        if (commit && g != null && mode != 0) {
                            haptics.confirm()
                            edit { g }
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { o ->
                            d0 = latestDeck
                            m0 = latestM
                            sx = o.x
                            val v = latestView
                            val (st, len) = m0.clipOf(index, d0, songLen)
                            val x0 = v.x(st)
                            val x1 = v.x(st + len)
                            // Edge grab zones shrink on short clips so the middle stays movable.
                            val edge = minOf(26.dp.toPx(), (x1 - x0) / 3f)
                            mode = when {
                                abs(o.x - x0) < edge -> 2
                                abs(o.x - x1) < edge -> 3
                                o.x in x0..x1 -> 1
                                else -> 0
                            }
                            if (mode != 0) { onSelect(); haptics.tick() }
                        },
                        onDragEnd = { finish(true) },
                        onDragCancel = { finish(false) },
                    ) { change, dx ->
                        change.consume()
                        val v = latestView
                        if (mode == 0) { onScroll(-dx / v.pxPerSec); return@detectHorizontalDragGestures }
                        val dt = (change.position.x - sx) / v.pxPerSec // timeline seconds dragged
                        preview = m0.dragResult(index, d0, songLen, mode, dt, Snap.FREE)
                        val g = m0.dragResult(index, d0, songLen, mode, dt, snap)
                        if (g != ghost) {
                            if (ghost != null && snap != Snap.FREE) haptics.tick()
                            ghost = g
                        }
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            // Grid: beats (when zoomed in) and bars.
            val beatPx = period * view.pxPerSec
            var k = floor((view.scrollSec - m.gridOffset) / period).toInt().coerceAtLeast(0)
            while (true) {
                val x = view.x(m.gridOffset + k * period)
                if (x > w) break
                if (k % 4 == 0) drawLine(Color(0x22FFFFFF), Offset(x, 0f), Offset(x, h), 1f)
                else if (beatPx > 14) drawLine(Color(0x0FFFFFFF), Offset(x, 0f), Offset(x, h), 1f)
                k++
            }
            val shown = preview ?: d
            val (start, regionLen) = m.clipOf(index, shown, songLen)
            val inS = shown.trimIn.coerceIn(0f, songLen)
            // Snap target while dragging
            val g = ghost
            if (preview != null && g != null && snap != Snap.FREE) {
                val (gs, gl) = m.clipOf(index, g, songLen)
                drawRoundRect(Color.White.copy(alpha = 0.55f), Offset(view.x(gs), 1f), Size(gl * view.pxPerSec, h - 2f), CornerRadius(8f, 8f), style = Stroke(1.5f))
            }
            // Clip
            val x0 = view.x(start)
            val x1 = view.x(start + regionLen)
            if (x1 > 0 && x0 < w) {
                val active = d.playing
                val lifted = preview != null
                val body = if (active) color.copy(alpha = if (lifted) 0.32f else 0.22f) else Color(0x14FFFFFF)
                drawRoundRect(body, Offset(x0, 2f), Size(x1 - x0, h - 4f), CornerRadius(8f, 8f))
                // Waveform of the trimmed region
                if (peaks.isNotEmpty()) clipRect(x0.coerceAtLeast(0f), 0f, x1.coerceAtMost(w), h) {
                    val n = peaks.size
                    val step = 3f
                    var x = x0.coerceAtLeast(0f)
                    val wave = if (active) color.copy(alpha = 0.85f) else Color(0x40FFFFFF)
                    while (x < x1.coerceAtMost(w)) {
                        val songT = inS + (view.t(x) - start) * ratio
                        val idx = (songT / songLen * n).toInt().coerceIn(0, n - 1)
                        val bh = (h - 18f) * 0.92f * peaks[idx].coerceAtLeast(0.03f)
                        drawLine(wave, Offset(x, 14f + (h - 14f - bh) / 2), Offset(x, 14f + (h - 14f + bh) / 2), 2f)
                        x += step
                    }
                }
                drawRoundRect(if (active) color else Color(0x55FFFFFF), Offset(x0, 2f), Size(x1 - x0, h - 4f), CornerRadius(8f, 8f), style = Stroke(if (lifted) 3f else 2f))
                // Title tab (like a DAW clip label) + stem mode
                val modeTag = StemMode.detect(d)?.takeIf { it != StemMode.ALL }?.let { " · ${it.label}" } ?: ""
                drawText(
                    measurer, "▸ ${d.title}$modeTag", Offset(x0.coerceAtLeast(0f) + 6f, 3f),
                    TextStyle(color = if (active) color else Color(0x88FFFFFF), fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                    overflow = TextOverflow.Ellipsis, maxLines = 1,
                    size = Size(((x1.coerceAtMost(w) - x0.coerceAtLeast(0f)) - 10f).coerceAtLeast(1f), 30f),
                )
                // Trim handles
                listOf(x0, x1).forEach { hx ->
                    drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(hx - 4f, h * 0.3f), Size(8f, h * 0.45f), CornerRadius(4f, 4f))
                }
            }
            // Playhead
            val px = view.x(playhead.floatValue)
            drawLine(PhaseColors.accent, Offset(px, 0f), Offset(px, h), 2f)
        }
    }
}

/** Where a clip sits on the timeline (start, length) for a given version of lane [index]. */
internal fun MashupState.clipOf(index: Int, deck: DeckState, songLen: Float): Pair<Float, Float> {
    val probe = copy(decks = decks.mapIndexed { i, x -> if (i == index) deck else x })
    return probe.offsetSeconds(index) to probe.regionSeconds(index, songLen)
}

/**
 * Puts lane [index] so its clip starts at [desired] seconds. Snapped: whole
 * beats, keeping the lane's fine nudge. Free: exact (beats + nudge).
 */
internal fun MashupState.placed(index: Int, deck: DeckState, desired: Float, free: Boolean): DeckState {
    val p = beatPeriod
    val zero = copy(decks = decks.mapIndexed { i, x -> if (i == index) deck.copy(startBeats = 0, nudgeMs = 0f) else x }).offsetSeconds(index)
    return if (free) {
        val total = desired - zero
        val k = floor(total / p).toInt()
        deck.copy(startBeats = k, nudgeMs = (total - k * p) * 1000f)
    } else {
        deck.copy(startBeats = ((desired - zero - deck.nudgeMs / 1000f) / p).roundToInt())
    }
}

/** The lane after dragging [dt] timeline seconds in [mode] (1 move, 2 trim start, 3 trim end). */
internal fun MashupState.dragResult(index: Int, d0: DeckState, songLen: Float, mode: Int, dt: Float, snap: Snap): DeckState {
    val p = beatPeriod
    val ratio = ratio(d0)
    val step = when (snap) { Snap.BAR -> p * 4; Snap.BEAT -> p; Snap.FREE -> 0f }
    fun q(x: Float) = if (step > 0f) (x / step).roundToInt() * step else x
    val in0 = d0.trimIn.coerceIn(0f, songLen)
    val out0 = if (d0.trimOut > in0) d0.trimOut.coerceAtMost(songLen) else songLen
    val start0 = clipOf(index, d0, songLen).first
    return when (mode) {
        1 -> placed(index, d0, start0 + q(dt), snap == Snap.FREE)
        2 -> { // trim start: the audio stays where it is on the timeline
            var shift = q(dt)
            if (step > 0f) {
                while (in0 + shift * ratio < -1e-3f) shift += step
                while (in0 + shift * ratio > out0 - 1f && shift > 0f) shift -= step
            }
            val newIn = (in0 + shift * ratio).coerceIn(0f, out0 - 1f)
            placed(index, d0.copy(trimIn = newIn), start0 + (newIn - in0) / ratio, snap == Snap.FREE)
        }
        else -> {
            val newOut = (out0 + q(dt) * ratio).coerceIn(in0 + 1f, songLen)
            d0.copy(trimOut = if (newOut >= songLen - 0.05f) 0f else newOut)
        }
    }
}

/** One-tap stem modes for a lane, like the main player's. */
private enum class StemMode(val label: String, val muted: List<Boolean>) {
    ALL("ALL", listOf(false, false, false, false)),
    NO_VOX("NO VOX", listOf(true, false, false, false)),
    ACAPELLA("ACAPELLA", listOf(false, true, true, true)),
    RHYTHM("RHYTHM", listOf(true, false, false, true));

    companion object {
        fun detect(d: DeckState) = entries.firstOrNull { it.muted == d.stemMuted }
    }
}

// ============================================================ lane editor ==

/** The selected lane: its four stem pads and its key/tempo controls. */
@Composable
private fun LaneEditor(
    m: MashupState,
    index: Int,
    d: DeckState,
    levels: List<MutableFloatState>,
    onEffects: (Bus) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val graph = LocalGraph.current
    val player = graph.player
    val track by graph.db.tracks().observe(d.trackId).collectAsState(initial = null)
    val color = LANE_COLORS[index % LANE_COLORS.size]
    fun edit(f: (DeckState) -> DeckState) = player.updateMashup { s -> s.copy(decks = s.decks.mapIndexed { i, x -> if (i == index) f(x) else x }) }
    val ratio = m.ratio(d)

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        // Lane selector chips
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            m.decks.forEachIndexed { i, x ->
                val c = LANE_COLORS[i % LANE_COLORS.size]
                val sel = i == index
                Text(
                    "${'A' + i}  ${x.title.take(12)}", style = PhaseType.labelSmall, maxLines = 1,
                    color = if (sel) PhaseColors.Void else c,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (sel) c else Color.Transparent)
                        .border(1.dp, c, RoundedCornerShape(8.dp)).clickable { onSelect(i) }.padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackArt(track, Modifier.size(34.dp), corner = 8.dp)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(d.title, style = PhaseType.body, color = PhaseColors.Chrome, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        d.sourceBpm?.let { b -> if (d.sync && ratio != 1f) "%.0f → %.0f BPM".format(b, b * ratio) else "%.0f BPM".format(b) },
                        if (d.pitch != 0f) "KEY %+.0f".format(d.pitch) else null,
                    ).joinToString(" · ").ifBlank { "—" },
                    style = PhaseType.labelSmall, color = PhaseColors.Steel,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        // Stem modes: take one song's acapella or rhythm into another song.
        val current = StemMode.detect(d)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StemMode.entries.forEach { mode ->
                HardwareKey(mode.label, Modifier.weight(1f), compact = true, active = current == mode, color = color) {
                    edit { it.copy(stemMuted = mode.muted) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // Four stem pads for this lane
        val corners = listOf(PadCorner.TopStart, PadCorner.TopEnd, PadCorner.BottomStart, PadCorner.BottomEnd)
        val soloIdx = d.stemMuted.indices.singleOrNull { !d.stemMuted[it] }?.takeIf { d.stemMuted.count { x -> x } == 3 }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(listOf(Bus.VOCALS, Bus.DRUMS), listOf(Bus.BASS, Bus.OTHER)).forEach { row ->
                Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { b ->
                        val i = b.index
                        StemPad(
                            bus = b, color = stemColor(b), corner = corners[i],
                            gain = d.stemGains[i], muted = d.stemMuted[i], soloed = soloIdx == i,
                            audible = !d.stemMuted[i] && d.stemGains[i] > 0f, enabled = true, effects = emptyList(),
                            level = levels[i],
                            onGain = { g -> edit { it.copy(stemGains = it.stemGains.toMutableList().also { l -> l[i] = g }) } },
                            onAction = { a ->
                                when (a) {
                                    GestureAction.TOGGLE_MUTE -> edit { it.copy(stemMuted = it.stemMuted.toMutableList().also { l -> l[i] = !l[i] }) }
                                    GestureAction.TOGGLE_SOLO -> edit {
                                        val soloNow = it.stemMuted.count { x -> x } == 3 && !it.stemMuted[i]
                                        if (soloNow) it.copy(stemMuted = listOf(false, false, false, false))
                                        else it.copy(stemMuted = List(4) { k -> k != i })
                                    }
                                    GestureAction.OPEN_EFFECTS -> onEffects(b)
                                    GestureAction.RESET_STEM -> edit {
                                        it.copy(
                                            stemGains = it.stemGains.toMutableList().also { l -> l[i] = 1f },
                                            stemMuted = it.stemMuted.toMutableList().also { l -> l[i] = false },
                                        )
                                    }
                                    GestureAction.NONE -> Unit
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxSize(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // Lane level + key + tempo
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("VOL", style = PhaseType.labelSmall, color = PhaseColors.Steel)
            HardwareKey("−", compact = true) { edit { it.copy(volume = (it.volume - 0.1f).coerceAtLeast(0f)) } }
            Text("%.0f".format(d.volume * 100), style = PhaseType.readout, color = PhaseColors.Chrome, textAlign = TextAlign.Center, modifier = Modifier.width(34.dp))
            HardwareKey("+", compact = true) { edit { it.copy(volume = (it.volume + 0.1f).coerceAtMost(1.5f)) } }
            Spacer(Modifier.weight(1f))
            Text("KEY", style = PhaseType.labelSmall, color = PhaseColors.Steel)
            HardwareKey("−", compact = true) { edit { it.copy(pitch = (it.pitch - 1f).coerceAtLeast(-12f)) } }
            Text("%+.0f".format(d.pitch), style = PhaseType.readout, color = PhaseColors.Chrome, textAlign = TextAlign.Center, modifier = Modifier.width(28.dp))
            HardwareKey("+", compact = true) { edit { it.copy(pitch = (it.pitch + 1f).coerceAtMost(12f)) } }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HardwareKey("SYNC", Modifier.weight(1f), active = d.sync, color = color) { edit { it.copy(sync = !it.sync) } }
            HardwareKey("KEY LOCK", Modifier.weight(1f), active = d.keyLock, color = color) { edit { it.copy(keyLock = !it.keyLock) } }
            HardwareKey("COPY", Modifier.weight(1f), enabled = m.decks.size < MashupState.MAX_DECKS) {
                // Another clip of the same song on a new lane, starting where this one ends.
                val bars = ((((if (d.trimOut > d.trimIn) d.trimOut else (track?.durationMs ?: 0L) / 1000f) - d.trimIn) / ratio) / (m.beatPeriod * 4)).roundToInt()
                val copy = d.copy(startBeats = d.startBeats + bars * 4)
                player.openMashup(m.copy(decks = m.decks + copy), player.mix.value.toJson())
                onSelect(m.decks.size)
            }
            HardwareKey("REMOVE", Modifier.weight(1f), color = PhaseColors.Danger, enabled = m.decks.size > 1) {
                player.openMashup(m.copy(decks = m.decks.filterIndexed { i, _ -> i != index }), player.mix.value.toJson())
                onSelect((index - 1).coerceAtLeast(0))
            }
        }
    }
}

@Composable
private fun AddSongDialog(onDismiss: () -> Unit, onPick: (TrackEntity) -> Unit) {
    val graph = LocalGraph.current
    val tracks by graph.db.tracks().all().collectAsState(initial = emptyList())
    val ready = tracks.filter { it.isSeparated }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a song") },
        text = {
            if (ready.isEmpty()) Text("Only songs separated into stems can be mashed up. Import a song and wait for separation to finish.", style = PhaseType.body)
            else LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(ready, key = { it.id }) { t ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onPick(t) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrackArt(t, Modifier.size(40.dp).clip(CircleShape), corner = 10.dp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(t.title, style = PhaseType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.bpm?.let { "%.0f BPM".format(it) } ?: "tempo unknown", style = PhaseType.labelSmall, color = PhaseColors.Steel)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
