package app.phase.stem.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat
import app.phase.stem.data.ExportEntity
import app.phase.stem.data.PhaseDatabase
import app.phase.stem.data.PresetEntity
import app.phase.stem.data.ProjectEntity
import app.phase.stem.data.SettingsStore
import app.phase.stem.data.Storage
import app.phase.stem.data.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class RepeatMode {
    OFF, ALL, ONE;

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/** The list being played. [order] maps play order to [ids] (shuffled or not); [pos] is the place in [order]. */
data class PlayQueue(
    val ids: List<String> = emptyList(),
    val order: List<Int> = emptyList(),
    val pos: Int = -1,
    val name: String = "",
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
) {
    val currentIndex: Int? get() = order.getOrNull(pos)

    /** Rebuilds the play order so [start] (an index into ids) plays now. */
    fun reordered(start: Int): PlayQueue {
        if (ids.isEmpty()) return copy(order = emptyList(), pos = -1)
        val s = start.coerceIn(ids.indices)
        return if (shuffle) copy(order = listOf(s) + ids.indices.filter { it != s }.shuffled(), pos = 0)
        else copy(order = ids.indices.toList(), pos = s)
    }
}

data class PlayerState(
    val track: TrackEntity? = null,
    val stemMode: Boolean = false,
    val loading: Boolean = false,
    val playing: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val projectId: String? = null,
    val projectName: String? = null,
    val recording: Boolean = false,
    val recordSeconds: Double = 0.0,
    val exportProgress: Float? = null,
    val error: String? = null,
    val message: String? = null,
    /** Non-null while a mashup (several songs) is loaded instead of one track. */
    val mashup: MashupState? = null,
    val rollBeats: Float = 0f,
    val vocoderRoot: Int = 48,
    val vocoderMinor: Boolean = true,
) {
    val title: String? get() = mashup?.name ?: track?.title
}

/**
 * Owns the single native engine session. UI talks only to this class.
 * Mix changes are applied to the engine immediately (lock-free atomics on
 * the native side) and mirrored in [mix] for the UI, then autosaved.
 */
class PlayerController(
    private val context: Context,
    private val db: PhaseDatabase,
    private val storage: Storage,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    private val _mix = MutableStateFlow(MixState())
    val mix: StateFlow<MixState> = _mix.asStateFlow()
    private val _peaks = MutableStateFlow(FloatArray(0))
    /** Waveform peaks of the loaded track (0..1), ~20 ms resolution. */
    val peaks: StateFlow<FloatArray> = _peaks.asStateFlow()

    private val loadMutex = Mutex()
    private var ticker: Job? = null
    private var saveJob: Job? = null
    private var outputStarted = false
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var pausedByFocus = false
    var onPlayStateChanged: ((Boolean) -> Unit)? = null

    // ------------------------------------------------------------ output ---

    fun ensureOutput(): Boolean {
        if (outputStarted && NativeEngine.nIsOutputRunning()) return true
        outputStarted = NativeEngine.nStartOutput(settings.current.lowLatency)
        if (!outputStarted) _state.update { it.copy(error = "Could not open the audio output") }
        return outputStarted
    }

    /** Called when the app goes to background: release the device if idle. */
    fun onBackground() {
        if (!NativeEngine.nIsPlaying() && !NativeEngine.nIsRecording()) {
            NativeEngine.nStopOutput()
            outputStarted = false
        }
    }

    fun restartOutput() {
        NativeEngine.nStopOutput()
        outputStarted = false
        if (_state.value.track != null) ensureOutput()
    }

    // ------------------------------------------------------------ loading ---

    /** Opens a track (and optionally a saved project's mix). */
    fun open(trackId: String, project: ProjectEntity? = null, autoPlay: Boolean = false) {
        scope.launch {
            loadMutex.withLock {
                val t = withContext(Dispatchers.IO) { db.tracks().get(trackId) } ?: return@withLock
                if (!t.isPlayable) {
                    _state.update { it.copy(error = "Track is still importing") }
                    return@withLock
                }
                syncQueue(trackId)
                val current = _state.value
                if (current.track?.id == trackId && project == null && current.mashup == null &&
                    current.stemMode == (t.isSeparated && storage.hasAllStems(t.id))
                ) {
                    _state.update { it.copy(track = t) }
                    if (autoPlay && !NativeEngine.nIsPlaying()) setPlaying(true)
                    return@withLock
                }
                saveNow()
                if (NativeEngine.nIsRecording()) stopRecording()
                loadInternal(t, resumeAt = 0.0, play = false)
                val mixState = project?.let { MixState.fromJson(it.mixJson) } ?: MixState.fromJson(t.lastMixJson) ?: MixState()
                applyMix(mixState)
                _state.update { it.copy(projectId = project?.id, projectName = project?.name, mashup = null) }
                applyTempo(t.bpm, t.beatOffset)
                if (autoPlay) setPlaying(true)
                withContext(Dispatchers.IO) { db.tracks().touchPlayed(t.id, System.currentTimeMillis()) }
            }
        }
    }

    // -------------------------------------------------------------- queue ---

    private val _queue = MutableStateFlow(
        PlayQueue(shuffle = settings.current.shuffle, repeat = RepeatMode.of(settings.current.repeat)),
    )
    /** What plays next: the list a song was started from (library, search, playlist). */
    val queue: StateFlow<PlayQueue> = _queue.asStateFlow()

    /** Plays [startId] (or the first song) from [ids], continuing through the list. */
    fun playFrom(ids: List<String>, startId: String?, name: String, shuffle: Boolean? = null) {
        if (ids.isEmpty()) return
        val q = _queue.value.copy(ids = ids, name = name, shuffle = shuffle ?: _queue.value.shuffle)
        val start = startId?.let { ids.indexOf(it) }?.takeIf { it >= 0 } ?: if (q.shuffle) ids.indices.random() else 0
        _queue.value = q.reordered(start)
        if (shuffle != null) persistQueueMode()
        open(ids[start], autoPlay = true)
    }

    /** A song opened from outside a list joins the library queue. */
    private suspend fun syncQueue(trackId: String) {
        val q = _queue.value
        if (trackId in q.ids) {
            _queue.value = q.copy(pos = q.order.indexOf(q.ids.indexOf(trackId)).coerceAtLeast(0))
            return
        }
        val lib = withContext(Dispatchers.IO) { db.tracks().allOnce() }.sortedByDescending { it.importedAt }.map { it.id }
        _queue.value = q.copy(ids = lib, name = "Library").reordered(lib.indexOf(trackId).coerceAtLeast(0))
    }

    fun next() = skipTrack(+1, auto = false)

    /** Restarts the song if it has played a few seconds, otherwise goes back one. */
    fun previous() {
        if (NativeEngine.nPosition() > 3.0 || _state.value.mashup != null) {
            seek(0.0)
            return
        }
        skipTrack(-1, auto = false)
    }

    private fun skipTrack(dir: Int, auto: Boolean) {
        if (_state.value.mashup != null) return
        val q = _queue.value
        if (q.ids.isEmpty()) return
        val wasPlaying = NativeEngine.nIsPlaying() || auto
        scope.launch {
            var pos = q.pos
            repeat(q.ids.size) {
                pos += dir
                if (pos !in q.order.indices) {
                    if (auto && q.repeat == RepeatMode.OFF && dir > 0) {
                        // End of the list: stop at the start of the last song, like Spotify.
                        setPlaying(false)
                        seek(0.0)
                        return@launch
                    }
                    pos = if (pos < 0) q.order.lastIndex else 0
                }
                val id = q.ids[q.order[pos]]
                val t = withContext(Dispatchers.IO) { db.tracks().get(id) }
                if (t != null && t.isPlayable) {
                    _queue.value = _queue.value.copy(pos = pos)
                    open(id, autoPlay = wasPlaying)
                    return@launch
                }
            }
        }
    }

    fun toggleShuffle() {
        val q = _queue.value
        val cur = q.currentIndex
        _queue.value = q.copy(shuffle = !q.shuffle).reordered(cur ?: 0)
        persistQueueMode()
    }

    fun cycleRepeat() {
        _queue.update { it.copy(repeat = RepeatMode.entries[(it.repeat.ordinal + 1) % RepeatMode.entries.size]) }
        persistQueueMode()
    }

    private fun persistQueueMode() {
        val q = _queue.value
        settings.update { it.copy(shuffle = q.shuffle, repeat = q.repeat.name) }
    }

    /** Song finished: repeat it, play the next one, or stop. */
    private fun onTrackEnded() {
        if (_state.value.mashup != null) return
        if (_queue.value.repeat == RepeatMode.ONE) {
            seek(0.0)
            setPlaying(true)
        } else skipTrack(+1, auto = true)
    }

    /** Hot-swaps from full mix to stems (after separation) without losing place. */
    fun refreshIfSeparated(t: TrackEntity) {
        val s = _state.value
        if (s.track?.id != t.id || s.mashup != null) return
        _state.update { it.copy(track = t) }
        if (!s.stemMode && t.isSeparated && storage.hasAllStems(t.id)) {
            scope.launch {
                loadMutex.withLock {
                    val pos = NativeEngine.nPosition()
                    val wasPlaying = NativeEngine.nIsPlaying()
                    loadInternal(t, pos, wasPlaying)
                    applyMix(_mix.value)
                    _state.update { it.copy(message = "Stems ready — swipe to remix") }
                }
            }
        }
    }

    private suspend fun loadInternal(t: TrackEntity, resumeAt: Double, play: Boolean) {
        _state.update { it.copy(loading = true, error = null) }
        val stems = t.isSeparated && storage.hasAllStems(t.id)
        val paths = if (stems) Bus.stems.map { storage.stemPcm(t.id, it).absolutePath }
        else listOf(storage.mixPcm(t.id).absolutePath)
        val rate = if (stems) t.stemSampleRate else t.sampleRate
        ensureOutput()
        val ok = withContext(Dispatchers.IO) { NativeEngine.nLoad(paths.toTypedArray(), rate) }
        if (!ok) {
            _state.update { it.copy(loading = false, error = "Could not load audio: ${NativeEngine.nLastError()}") }
            return
        }
        if (resumeAt > 0) NativeEngine.nSeek(resumeAt)
        if (play) setPlaying(true)
        _peaks.value = withContext(Dispatchers.IO) { AudioDecoder.loadPeaks(storage.mixPeaks(t.id), 2000) }
        _state.update {
            it.copy(
                track = t, stemMode = stems, loading = false, duration = NativeEngine.nDuration(),
                position = NativeEngine.nPosition(), playing = NativeEngine.nIsPlaying(),
            )
        }
        startTicker()
    }

    // ------------------------------------------------------------ mashups ---

    /** Loads several separated songs onto one beat-synced timeline. */
    fun openMashup(m: MashupState, mixJson: String?) {
        scope.launch {
            loadMutex.withLock {
                val tracks = withContext(Dispatchers.IO) { m.decks.map { db.tracks().get(it.trackId) } }
                val missing = m.decks.indices.filter { tracks[it]?.let { t -> !(t.isSeparated && storage.hasAllStems(t.id)) } ?: true }
                if (m.decks.isEmpty() || missing.isNotEmpty()) {
                    _state.update { it.copy(error = "Every song in a mashup must be separated into stems first") }
                    return@withLock
                }
                saveNow()
                if (NativeEngine.nIsRecording()) stopRecording()
                _state.update { it.copy(loading = true, error = null) }
                ensureOutput()
                val paths = ArrayList<String>()
                tracks.forEach { t -> Bus.stems.forEach { b -> paths += storage.stemPcm(t!!.id, b).absolutePath } }
                val ok = withContext(Dispatchers.IO) {
                    NativeEngine.nLoadDecks(paths.toTypedArray(), IntArray(tracks.size) { 4 }, IntArray(tracks.size) { tracks[it]!!.stemSampleRate })
                }
                if (!ok) {
                    _state.update { it.copy(loading = false, error = "Could not load mashup: ${NativeEngine.nLastError()}") }
                    return@withLock
                }
                applyDecks(m)
                applyMix(MixState.fromJson(mixJson) ?: MixState())
                _peaks.value = withContext(Dispatchers.IO) { AudioDecoder.loadPeaks(storage.mixPeaks(tracks[0]!!.id), 2000) }
                _state.update {
                    it.copy(
                        track = tracks[0], mashup = m, stemMode = true, loading = false, projectId = null, projectName = null,
                        duration = NativeEngine.nDuration(), position = 0.0, playing = false,
                    )
                }
                startTicker()
            }
        }
    }

    /** Edits the loaded mashup; engine follows immediately, saved shortly after. */
    fun updateMashup(transform: (MashupState) -> MashupState) {
        val cur = _state.value.mashup ?: return
        val m = transform(cur).let { it.copy(decks = it.decks.take(MashupState.MAX_DECKS)) }
        applyDecks(m)
        _state.update { it.copy(mashup = m, duration = NativeEngine.nDuration()) }
        saveSoon()
    }

    /**
     * Lane play/pause. Lanes never disturb each other: while the timeline runs,
     * a lane button only mutes/unmutes that lane (in place, re-entering on the
     * next beat). From a stop, it starts the timeline with just that lane.
     */
    fun toggleDeck(index: Int) {
        val m = _state.value.mashup ?: return
        val d = m.decks.getOrNull(index) ?: return
        val running = NativeEngine.nIsPlaying()
        if (running && d.playing) {
            val next = m.decks.mapIndexed { i, x -> if (i == index) x.copy(playing = false) else x }
            updateMashup { it.copy(decks = next) }
            if (next.none { it.playing }) setPlaying(false)
        } else if (running) {
            updateMashup { s -> s.copy(decks = s.decks.mapIndexed { i, x -> if (i == index) x.copy(playing = true) else x }) }
        } else {
            updateMashup { s -> s.copy(decks = s.decks.mapIndexed { i, x -> x.copy(playing = i == index) }) }
            setPlaying(true)
        }
    }

    /**
     * ALL: every lane together on the shared beat grid. If only some lanes are
     * playing, the rest join in on the next beat; if all are playing, pause.
     */
    fun toggleMashupAll() {
        val m = _state.value.mashup ?: return
        val running = NativeEngine.nIsPlaying()
        if (running && m.decks.all { it.playing }) { setPlaying(false); return }
        updateMashup { s -> s.copy(decks = s.decks.map { it.copy(playing = true) }) }
        if (!running) setPlaying(true)
    }

    private fun applyDecks(m: MashupState) {
        m.decks.forEachIndexed { i, d ->
            Bus.stems.forEach { b -> NativeEngine.nSetDeckParam(i, DeckParam.gain(b), d.level(b.index)) }
            NativeEngine.nSetDeckParam(i, DeckParam.TRIM_IN, d.trimIn)
            NativeEngine.nSetDeckParam(i, DeckParam.TRIM_OUT, d.trimOut)
            NativeEngine.nSetDeckParam(i, DeckParam.PLAYING, if (d.playing) 1f else 0f)
            NativeEngine.nSetDeckParam(i, DeckParam.VOLUME, d.volume)
            NativeEngine.nSetDeckParam(i, DeckParam.RATIO, m.ratio(d))
            NativeEngine.nSetDeckParam(i, DeckParam.OFFSET, m.offsetSeconds(i))
            NativeEngine.nSetDeckParam(i, DeckParam.PITCH, d.pitch)
            NativeEngine.nSetDeckParam(i, DeckParam.KEYLOCK, if (d.keyLock) 1f else 0f)
        }
        applyTempo(m.bpm, m.gridOffset)
    }

    private fun applyTempo(bpm: Float?, beatOffset: Float) {
        NativeEngine.nSetGlobal(GlobalParam.BPM, bpm ?: 0f)
        NativeEngine.nSetGlobal(GlobalParam.BEAT_OFFSET, beatOffset)
    }

    // -------------------------------------------------------- performance ---

    /** Beat repeat: loops the last [beats] while held (0 releases, slip mode). */
    fun setRoll(beats: Float) {
        NativeEngine.nSetGlobal(GlobalParam.ROLL, beats)
        _state.update { it.copy(rollBeats = beats) }
    }

    fun tapeStop() = NativeEngine.nBrake()

    fun triggerPad(pad: SoundPad) {
        ensureOutput()
        NativeEngine.nTriggerSfx(pad.ordinal)
    }

    fun stopPads() = NativeEngine.nStopSfx()

    /** Resets a performance-panel tab to neutral. */
    fun resetPerformance(tab: Int) {
        var m = _mix.value
        val buses = if (_state.value.stemMode) Bus.entries else listOf(Bus.MASTER)
        fun clear(vararg ps: Param) = buses.forEach { b -> ps.forEach { p -> m = m.with(b, p, p.default) } }
        when (tab) {
            0 -> { m = SoundMode.ORIGINAL.apply(m).with(Bus.MASTER, Param.PITCH, 0f) }
            1 -> { setRoll(0f); clear(Param.DJ_FILTER, Param.PUMP, Param.GATE); m = m.with(Bus.MASTER, Param.ECHO_MIX, 0f) }
            2 -> clear(Param.VOCODER, Param.CRUSH, Param.PHASER, Param.FLANGER, Param.PUMP, Param.DJ_FILTER)
            else -> { stopPads(); return }
        }
        applyMix(m)
        saveSoon()
    }

    fun setVocoderKey(root: Int, minor: Boolean) {
        NativeEngine.nSetGlobal(GlobalParam.VOCODER_ROOT, root.toFloat())
        NativeEngine.nSetGlobal(GlobalParam.VOCODER_MINOR, if (minor) 1f else 0f)
        _state.update { it.copy(vocoderRoot = root, vocoderMinor = minor) }
    }

    fun soundMode(mode: SoundMode) {
        applyMix(mode.apply(_mix.value))
        saveSoon()
    }

    fun close() {
        saveNow()
        setPlaying(false)
        NativeEngine.nUnload()
        _state.value = PlayerState()
        _peaks.value = FloatArray(0)
        setRoll(0f)
    }

    // ---------------------------------------------------------- transport ---

    fun togglePlay() = setPlaying(!NativeEngine.nIsPlaying())

    fun setPlaying(play: Boolean) {
        if (_state.value.track == null) return
        if (play) {
            if (!ensureOutput()) return
            if (!requestFocus()) {
                _state.update { it.copy(message = "Another app is holding audio focus") }
                return
            }
            registerNoisy()
        }
        NativeEngine.nSetPlaying(play)
        _state.update { it.copy(playing = play) }
        onPlayStateChanged?.invoke(play)
        if (!play) saveSoon()
    }

    fun seek(seconds: Double) {
        NativeEngine.nSeek(seconds)
        _state.update { it.copy(position = seconds.coerceIn(0.0, it.duration)) }
    }

    fun skip(deltaSeconds: Double) = seek(NativeEngine.nPosition() + deltaSeconds)

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val playing = NativeEngine.nIsPlaying()
                if (NativeEngine.nConsumeEnded()) {
                    onPlayStateChanged?.invoke(false)
                    onTrackEnded()
                }
                _state.update {
                    it.copy(
                        position = NativeEngine.nPosition(), playing = playing,
                        recording = NativeEngine.nIsRecording(),
                        recordSeconds = if (it.recording) NativeEngine.nRecordingSeconds() else 0.0,
                    )
                }
                delay(if (playing) 33 else 150)
            }
        }
    }

    // --------------------------------------------------------------- mix ---

    private fun applyMix(m: MixState) {
        Bus.entries.forEach { b -> Param.entries.forEach { p -> NativeEngine.setParam(b, p, m[b, p]) } }
        NativeEngine.nSetSpeed(m.speed)
        NativeEngine.nSetKeepPitch(m.keepPitch)
        NativeEngine.nSetReverse(m.reverse)
        NativeEngine.nSetLoop(m.loopOn, m.loopA, m.loopB)
        _mix.value = m
    }

    fun setParam(bus: Bus, p: Param, v: Float) {
        NativeEngine.setParam(bus, p, v)
        _mix.update { it.with(bus, p, v) }
        saveSoon()
    }

    fun toggleMute(bus: Bus) {
        val muting = !_mix.value.isMuted(bus)
        setParam(bus, Param.MUTE, if (muting) 1f else 0f)
        // Muting a soloed stem also releases its solo.
        if (muting && _mix.value.isSoloed(bus)) setParam(bus, Param.SOLO, 0f)
    }

    fun toggleSolo(bus: Bus) {
        val soloed = _mix.value.isSoloed(bus)
        setParam(bus, Param.SOLO, if (soloed) 0f else 1f)
        if (!soloed && _mix.value.isMuted(bus)) setParam(bus, Param.MUTE, 0f)
    }

    fun resetBus(bus: Bus) {
        val m = _mix.value.resetBus(bus)
        Param.entries.forEach { p -> NativeEngine.setParam(bus, p, m[bus, p]) }
        _mix.value = m
        saveSoon()
    }

    fun resetEffects(bus: Bus, params: List<Param>) = params.forEach { setParam(bus, it, it.default) }

    fun quickMode(mode: QuickMode) {
        val m = mode.apply(_mix.value)
        Bus.stems.forEach { b ->
            NativeEngine.setParam(b, Param.MUTE, m[b, Param.MUTE])
            NativeEngine.setParam(b, Param.SOLO, m[b, Param.SOLO])
        }
        _mix.value = m
        saveSoon()
    }

    fun setSpeed(s: Float) {
        NativeEngine.nSetSpeed(s)
        _mix.update { it.copy(speed = s) }
        saveSoon()
    }

    fun setKeepPitch(k: Boolean) {
        NativeEngine.nSetKeepPitch(k)
        _mix.update { it.copy(keepPitch = k) }
        saveSoon()
    }

    fun setReverse(r: Boolean) {
        NativeEngine.nSetReverse(r)
        _mix.update { it.copy(reverse = r) }
        saveSoon()
    }

    fun setLoop(on: Boolean, a: Double = _mix.value.loopA, b: Double = _mix.value.loopB) {
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        NativeEngine.nSetLoop(on, lo, hi)
        _mix.update { it.copy(loopOn = on, loopA = lo, loopB = hi) }
        saveSoon()
    }

    /** A/B loop capture: first call sets A, second sets B and enables the loop, third clears. */
    fun abLoopTap() {
        val m = _mix.value
        val pos = NativeEngine.nPosition()
        when {
            m.loopOn -> setLoop(false, 0.0, 0.0)
            m.loopB == -1.0 -> {
                if (pos - m.loopA > 0.1) setLoop(true, m.loopA, pos) else setLoop(false, 0.0, 0.0)
            }
            else -> _mix.update { it.copy(loopA = pos, loopB = -1.0, loopOn = false) }
        }
    }

    // -------------------------------------------------- projects/presets ---

    private fun saveSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(800)
            saveNow()
        }
    }

    private fun saveNow() {
        val json = _mix.value.toJson()
        _state.value.mashup?.let { m ->
            scope.launch(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val created = db.mashups().get(m.id)?.createdAt ?: now
                db.mashups().upsert(app.phase.stem.data.MashupEntity(m.id, m.name, m.toJson(), json, created, now))
            }
            return
        }
        val id = _state.value.track?.id ?: return
        scope.launch(Dispatchers.IO) {
            db.tracks().saveMix(id, json)
            _state.value.projectId?.let { pid ->
                db.projects().get(pid)?.let { db.projects().upsert(it.copy(mixJson = json, updatedAt = System.currentTimeMillis())) }
            }
        }
    }

    fun saveProject(name: String) {
        val t = _state.value.track ?: return
        val now = System.currentTimeMillis()
        val p = ProjectEntity(UUID.randomUUID().toString(), t.id, name.ifBlank { "${t.title} remix" }, _mix.value.toJson(), now, now)
        scope.launch(Dispatchers.IO) { db.projects().upsert(p) }
        _state.update { it.copy(projectId = p.id, projectName = p.name, message = "Project saved") }
    }

    fun savePreset(name: String) {
        val p = PresetEntity(UUID.randomUUID().toString(), name.ifBlank { "Preset" }, _mix.value.toJson(includeTransport = false), System.currentTimeMillis())
        scope.launch(Dispatchers.IO) { db.presets().upsert(p) }
        _state.update { it.copy(message = "Preset “${p.name}” saved") }
    }

    fun applyPreset(p: PresetEntity) {
        val preset = MixState.fromJson(p.mixJson) ?: return
        applyMix(_mix.value.withBusesFrom(preset))
        _state.update { it.copy(message = "Applied “${p.name}”") }
        saveSoon()
    }

    // --------------------------------------------------- record & export ---

    private fun outName(t: TrackEntity, suffix: String, ext: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        fun clean(x: String) = x.replace(Regex("[^\\p{L}\\p{N} _.()+-]"), " ").replace(Regex("\\s+"), " ").trim()
        val safe = clean(_state.value.mashup?.name ?: t.title).take(40).ifBlank { "track" }
        return File(storage.exportsDir, "$safe - ${clean(suffix).take(60)} $stamp.$ext")
    }

    fun startRecording() {
        val t = _state.value.track ?: return
        if (!ensureOutput()) return
        val fmt = settings.current.recordFormat
        val f = outName(t, "live", "wav") // engine records WAV; M4A is encoded on stop
        if (NativeEngine.nStartRecording(f.absolutePath, "wav", 0)) {
            pendingFormat = fmt
            _state.update { it.copy(recording = true, message = "Recording live mix") }
            pendingRecording = f
            if (!NativeEngine.nIsPlaying()) setPlaying(true)
        } else {
            _state.update { it.copy(error = "Recording failed: ${NativeEngine.nLastError()}") }
        }
    }

    private var pendingRecording: File? = null
    private var pendingFormat = "wav"

    /**
     * Live recordings are captured as WAV; encode to MP3 or M4A when asked
     * (level untouched, only a safety limiter against overs). Falls back to
     * the WAV on failure.
     */
    private fun finishFormat(wav: File, format: String, title: String): File {
        val out = File(wav.parentFile, wav.nameWithoutExtension + "." + format)
        return runCatching {
            when (format) {
                "mp3" -> check(NativeEngine.nMaster(wav.path, out.path, "mp3", settings.current.mp3Bitrate, Double.NaN, -0.3f, title, ARTIST, true)) {
                    NativeEngine.nLastError()
                }
                "m4a" -> app.phase.stem.export.AacEncoder.wavToM4a(wav, out, settings.current.aacBitrate)
                else -> return wav
            }
            wav.delete()
            out
        }.getOrElse { out.delete(); wav }
    }

    fun stopRecording() {
        val secs = NativeEngine.nStopRecording()
        val f = pendingRecording ?: return
        pendingRecording = null
        val t = _state.value.track
        _state.update { it.copy(recording = false) }
        if (secs <= 0.05 || !f.exists()) {
            f.delete()
            return
        }
        val title = "${_state.value.title ?: "Recording"} · live take"
        val fmt = pendingFormat
        scope.launch(Dispatchers.IO) {
            val out = finishFormat(f, fmt, title)
            db.exports().insert(
                ExportEntity(
                    UUID.randomUUID().toString(), t?.id, title, out.absolutePath,
                    out.extension, "recording", (secs * 1000).toLong(), out.length(), System.currentTimeMillis(),
                ),
            )
        }
        _state.update { it.copy(message = "Recording saved (%.1f s)".format(secs)) }
    }

    /** How a saved song is finished. */
    enum class SaveSound(val key: String, val label: String, val targetLufs: Double, val ceilingDb: Float) {
        ORIGINAL("original", "ORIGINAL", Double.NaN, -0.3f),
        ENHANCED("enhanced", "ENHANCED", -14.0, -1f), // streaming loudness, -1 dB true peak
        LOUD("loud", "LOUD", -9.0, -1f);               // club / car loudness

        companion object {
            fun of(key: String) = entries.firstOrNull { it.key == key } ?: ENHANCED
        }
    }

    /**
     * Saves the whole song as you hear it (stems, modes, effects, speed):
     * renders offline in 32-bit float through the playback engine, masters it
     * (loudness + true-peak limiter) and encodes [format]: "mp3", "m4a",
     * "wav" (16-bit) or "wav24".
     */
    fun export(
        format: String = settings.current.exportFormat,
        loopOnly: Boolean = false,
        sound: SaveSound = SaveSound.of(settings.current.exportSound),
        name: String? = null,
        onDone: (ExportEntity?) -> Unit = {},
    ) {
        val t = _state.value.track ?: return
        if (_state.value.exportProgress != null) return
        val m = _mix.value
        val title = name?.takeIf { it.isNotBlank() }
            ?: _state.value.mashup?.let { "${it.name} · mashup" }
            ?: "${t.title} · ${_state.value.projectName ?: "remix"}"
        val ext = when (format) { "m4a" -> "m4a"; "mp3" -> "mp3"; else -> "wav" }
        val out = name?.takeIf { it.isNotBlank() }?.let { n ->
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            File(storage.exportsDir, n.replace(Regex("[^\\p{L}\\p{N} _.()+-]"), " ").replace(Regex("\\s+"), " ").trim().take(80) + " $stamp.$ext")
        } ?: outName(t, "mix", ext)
        val render = File(context.cacheDir, "render-${System.nanoTime()}.wav")
        val pcm16 = File(context.cacheDir, "master-${System.nanoTime()}.wav")
        val (a, b) = if (loopOnly && m.loopOn) m.loopA to m.loopB else 0.0 to -1.0
        _state.update { it.copy(exportProgress = 0f) }
        scope.launch {
            var stage = 0
            var aac = 0f
            val poll = launch {
                while (isActive) {
                    val p = when (stage) {
                        0 -> 0.7f * NativeEngine.nExportProgress()
                        1 -> 0.7f + (if (format == "m4a") 0.15f else 0.3f) * NativeEngine.nMasterProgress()
                        else -> 0.85f + 0.15f * aac
                    }
                    _state.update { it.copy(exportProgress = p.coerceIn(0f, 1f)) }
                    delay(100)
                }
            }
            val ok = withContext(Dispatchers.Default) {
                runCatching {
                    check(NativeEngine.nExport(render.absolutePath, "wavf", 0, a, b, true))
                    stage = 1
                    if (format == "m4a") {
                        check(NativeEngine.nMaster(render.path, pcm16.path, "wav", 0, sound.targetLufs, sound.ceilingDb, title, ARTIST, false))
                        stage = 2
                        app.phase.stem.export.AacEncoder.wavToM4a(pcm16, out, settings.current.aacBitrate) { aac = it }
                    } else {
                        val kbps = if (format == "mp3") settings.current.mp3Bitrate else 0
                        check(NativeEngine.nMaster(render.path, out.path, format, kbps, sound.targetLufs, sound.ceilingDb, title, ARTIST, false))
                    }
                    true
                }.getOrElse { false }
            }
            poll.cancel()
            render.delete()
            pcm16.delete()
            var entity: ExportEntity? = null
            if (ok && out.exists()) {
                val durMs = (((if (b > a) b - a else _state.value.duration)) / m.speed * 1000).toLong()
                entity = ExportEntity(
                    UUID.randomUUID().toString(), t.id, title,
                    out.absolutePath, out.extension, "export", durMs, out.length(), System.currentTimeMillis(),
                )
                withContext(Dispatchers.IO) { db.exports().insert(entity) }
                _state.update { it.copy(exportProgress = null, message = "Saved ${out.name}") }
            } else {
                out.delete()
                val err = NativeEngine.nLastError()
                _state.update { it.copy(exportProgress = null, error = if (err == "cancelled") null else "Save failed: $err") }
            }
            onDone(entity)
        }
    }

    fun cancelExport() = NativeEngine.nCancelExport()

    fun consumeMessage() = _state.update { it.copy(message = null, error = null) }

    // ------------------------------------------------- focus & noisy ------

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { pausedByFocus = false; setPlaying(false) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (NativeEngine.nIsPlaying()) { pausedByFocus = true; setPlaying(false) }
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedByFocus) { pausedByFocus = false; setPlaying(true) }
        }
    }

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener(focusListener)
            .setWillPauseWhenDucked(true)
            .build().also { focusRequest = it }
        return audioManager.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }

    private var noisyRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) setPlaying(false) // headphones unplugged
        }
    }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            context, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyRegistered = true
    }
}

private const val ARTIST = "PHASE"
