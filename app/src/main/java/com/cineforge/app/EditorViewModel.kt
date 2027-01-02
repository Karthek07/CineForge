@file:OptIn(UnstableApi::class)

package com.cineforge.app

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.cineforge.app.audio.AceStep
import com.cineforge.app.audio.AiMode
import com.cineforge.app.audio.AiSound
import com.cineforge.app.audio.GradioClient
import com.cineforge.app.audio.SoundLibrary
import com.cineforge.app.audio.StableAudio3
import com.cineforge.app.audio.SoundResult
import com.cineforge.app.audio.VoiceRecorder
import com.cineforge.app.audio.Waveform
import com.cineforge.app.engine.Channel
import com.cineforge.app.engine.ClipAnim
import com.cineforge.app.engine.ClipTiming
import com.cineforge.app.engine.ClipTransform
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.Ease
import com.cineforge.app.engine.KeyTrack
import com.cineforge.app.engine.Keyframe
import com.cineforge.app.engine.BoxTrack
import com.cineforge.app.engine.MaskTrackLink
import com.cineforge.app.engine.MaskType
import com.cineforge.app.engine.SubjectTracker
import com.cineforge.app.engine.StabAnalyzer
import com.cineforge.app.engine.StabData
import com.cineforge.app.engine.StabSettings
import com.cineforge.app.engine.StabSmoother
import com.cineforge.app.engine.StabTrack
import com.cineforge.app.engine.Geometry
import com.cineforge.app.engine.LutLibrary
import com.cineforge.app.engine.OverlayRuntime
import com.cineforge.app.engine.AutoStraighten
import com.cineforge.app.engine.CROP_BOX_TRACKS
import com.cineforge.app.engine.TRANSFORM_CHANNELS
import com.cineforge.app.engine.TransitionPlanner
import com.cineforge.app.engine.animate
import com.cineforge.app.engine.gradeChannel
import com.cineforge.app.engine.isMaskTrack
import com.cineforge.app.engine.isTransformTrack
import com.cineforge.app.engine.maskFieldLabel
import com.cineforge.app.engine.maskTrackId
import com.cineforge.app.engine.parseMaskTrack
import com.cineforge.app.engine.valueAt
import com.cineforge.app.engine.GRADE_CHANNELS
import com.cineforge.app.engine.keyIndexAt
import com.cineforge.app.engine.withKey
import com.cineforge.app.engine.CubeLut
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.MAX_MASKS
import com.cineforge.app.engine.Mask
import com.cineforge.app.engine.RASTER_SIZE
import com.cineforge.app.engine.ParamsHolder
import com.cineforge.app.engine.ScopeMode
import com.cineforge.app.engine.Scopes
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.MediaProbe
import com.cineforge.app.model.OverlayClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.TimelineOps
import com.cineforge.app.model.ProjectStore
import com.cineforge.app.model.Transition
import com.cineforge.app.model.VideoClip
import com.cineforge.app.engine.TransitionType
import com.cineforge.app.model.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A saved grade ("look preset") the user can apply to any clip or project. */
@Serializable
data class GradePreset(val name: String, val grade: GradeParams, val createdAt: Long = System.currentTimeMillis())

/** Below the timeline's minimum (60 dp) the toolbar slides down out of the way (to −92 = hidden). */
/** Highest export bitrate on offer. */
const val MAX_MBPS = 200f

const val TIMELINE_MIN_DP = 120f
const val TIMELINE_MAX_DP = 460f

sealed interface Selection {
    data object None : Selection
    data class Clip(val id: String) : Selection
    data class Audio(val id: String) : Selection
    /** The cut just before clip [clipId]. */
    data class Cut(val clipId: String) : Selection
}

const val FOCUS_NAME = "Cinematic focus"
const val FOCUS_NAME_2 = "Cinematic focus 2"

class EditorViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context get() = getApplication()
    private val store = ProjectStore(app)
    private val prefs = app.getSharedPreferences("cineforge", Context.MODE_PRIVATE)

    val holder = ParamsHolder()
    init {
        viewModelScope.launch(Dispatchers.IO) { delay(20_000); com.cineforge.app.engine.Bake.sweep(ctx); com.cineforge.app.engine.Bake.sweepFiles(ctx, store.list()) }
        com.cineforge.app.engine.Pictures.onDamaged = { m -> viewModelScope.launch(Dispatchers.Main) { message = m } }
        holder.appContext = app.applicationContext
        CompositionFactory.appContext = app.applicationContext
        // A live AI mask (videos) finished in the background: show it on the paused frame.
        holder.onLiveMask = { viewModelScope.launch(Dispatchers.Main) { redraw() } }
        LutLibrary.assets = app.assets
        com.cineforge.app.engine.MyLuts.init(app)
        LutLibrary.onLoadError = { name, why -> viewModelScope.launch(Dispatchers.Main) { message = "Couldn't load the LUT \"$name\": $why. Please share the report." } }
    }

    private fun newPlayer(): CompositionPlayer = CompositionPlayer.Builder(ctx)
        .experimentalSetEnableReplayableCache(true)
        // Four frames ready instead of two: small delays no longer show as stutter.
        .setVideoGraphFactory(androidx.media3.effect.SingleInputVideoGraph.Factory(androidx.media3.effect.SmoothPreview.factory()))
        .setAudioMixerFactory(com.cineforge.app.engine.SafeAudioMixer.Factory())
        // A call or another app's sound pauses it, like every player.
        .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA).setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .build()

    /**
     * The preview player. A CompositionPlayer keeps the output colour (HDR or SDR) it was first
     * prepared with, so when a project switches between HDR and SDR (e.g. an SDR clip is added to an
     * all-HDR project) a fresh player is made; feeding SDR into the old HDR pipeline crashes Media3
     * (DefaultVideoFrameProcessor.checkColors).
     */
    var player: CompositionPlayer by mutableStateOf(newPlayer())
        private set
    private var playerHdrMode: Int? = null

    // ---------------------------------------------------------------- state
    var projects by mutableStateOf<List<Project>>(emptyList())
        private set
    val projectThumbs = mutableStateMapOf<String, ImageBitmap>()
    var project by mutableStateOf<Project?>(null)
        private set
    /** The static grade being edited: the selected clip's own grade (or what it inherits), else the project grade. */
    val baseParams: GradeParams get() = gradeClip?.let { it.grade ?: inheritedGrade(it) } ?: project?.grade ?: GradeParams()

    /** The grade a clip shows before it has its own: the project grade, or neutral for overlays. */
    fun inheritedGrade(c: VideoClip): GradeParams =
        if (project?.isOverlay(c.id) == true) GradeParams() else project?.grade ?: GradeParams()

    /** What the colour tools show: [baseParams] with the clip's keyframes evaluated at the playhead. */
    val params: GradeParams
        get() {
            val base = baseParams
            val c = gradeClip ?: return base
            if (c.maskTracks.isEmpty() && c.keyframes.none { !isTransformTrack(it.id) && it.keys.isNotEmpty() }) return base
            return holder.evaluate(c.id, base, playheadCompUs(c))
        }

    /** Like [params] but without tracked masks (what edits are compared against). */
    private val paramsUntracked: GradeParams
        get() {
            val base = baseParams
            val c = gradeClip ?: return base
            return holder.evaluate(c.id, base, playheadCompUs(c), tracking = false)
        }

    /** Composition time (µs) of the playhead, clamped into clip [c]. */
    fun playheadCompUs(c: VideoClip): Long {
        val p = project ?: return 0L
        val start = (p.startMsOf(c.id) ?: return 0L) * 1000L
        return (positionMs * 1000L).safeIn(start, start + max(0L, c.lengthMs * 1000L - 1))
    }

    /** Clip whose grade the colour tools edit (the selected clip), or null = all clips (project grade). */
    val gradeClip: VideoClip? get() = selectedClip

    /** "Clip 2" / "All clips": what the colour tools are editing right now. */
    val gradeTargetLabel: String
        get() = gradeClip?.let { c ->
            val p = project
            val oi = p?.overlays?.indexOfFirst { it.id == c.id } ?: -1
            if (oi >= 0) "Overlay ${oi + 1}" else "Clip ${(p?.clips?.indexOfFirst { it.id == c.id } ?: 0) + 1}"
        } ?: "All clips"

    var selectedMaskId by mutableStateOf<String?>(null)
    /** "Show mask": keep the red overlay on. It also shows automatically while a handle is dragged. */
    var maskOverlay by mutableStateOf(false)
    var gradeClipboard by mutableStateOf<GradeParams?>(null)
        private set
    var presets by mutableStateOf<List<GradePreset>>(emptyList())
        private set
    var scopeMode by mutableStateOf(ScopeMode.OFF)
        private set
    /** The skin panel shows the vectorscope itself; the one over the picture steps aside. */
    var scopeInPanel by mutableStateOf(false)
    var scopeImage by mutableStateOf<ImageBitmap?>(null)
        private set
    private var previewSurface: WeakReference<SurfaceView>? = null
    private var scopeJob: Job? = null
    var selection by mutableStateOf<Selection>(Selection.None)
        private set

    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    val durationMs: Long get() = project?.totalMs() ?: 0L
    var comparing by mutableStateOf(false)
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    val thumbs = mutableStateMapOf<String, List<ImageBitmap>>()
    val waves = mutableStateMapOf<String, FloatArray>()

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var lastGradeUndoAt = 0L
    var appliedTemplate by mutableStateOf<AppliedTemplate?>(null)
        private set

    // export
    /** Auto = the footage's own size and frame rate with a bitrate that fits; else what is chosen below. */
    var exportAuto by mutableStateOf(prefs.getBoolean("ex_auto", true))
    var exportShortSide by mutableIntStateOf(prefs.getInt("ex_size", 2160))
    /** Mbit/s; 0 = the recommended one for the size and frame rate. */
    var exportMbps by androidx.compose.runtime.mutableFloatStateOf(0f)
    var exportAudioOnly by mutableStateOf(false)
    /** Another frame rate than filmed: make the missing frames (true) or repeat / skip (false). */
    var exportSmooth by mutableStateOf(prefs.getBoolean("ex_smooth", true))
    var keepHdr by mutableStateOf(true)
    /** HDR also when standard clips or photos are in the film. */
    var mixHdr by mutableStateOf(true)
    /** 0 = same as the footage; else 24 / 25 / 30 / 50 / 60. */
    var exportFpsChoice by mutableIntStateOf(prefs.getInt("ex_fps", 0))
    /** false = HEVC (best quality per MB, HDR), true = H.264 (plays everywhere, SDR). */
    var exportH264 by mutableStateOf(prefs.getBoolean("ex_h264", false))
    /** Exports waiting their turn (made from snapshots, so editing on doesn't change them). */
    var exportQueue by mutableStateOf<List<String>>(emptyList())
        private set
    private val pendingExports = ArrayDeque<() -> Unit>()
    var exporting by mutableStateOf(false)
        private set
    var exportProgress by mutableIntStateOf(0)
        private set
    var savedUri by mutableStateOf<Uri?>(null)
        private set
    var savedAudio by mutableStateOf(false)
        private set
    private var transformer: Transformer? = null

    // voice-over
    private val recorder = VoiceRecorder(app)
    var isRecording by mutableStateOf(false)
        private set
    var recordMs by mutableLongStateOf(0L)
        private set
    private var recordStartTimeline = 0L
    private var recordStartedAt = 0L

    // sound library
    var freesoundKey by mutableStateOf(prefs.getString("freesound_key", "") ?: "")
        private set
    var soundTerms by mutableStateOf<List<String>>(emptyList())
        private set
    var soundResults by mutableStateOf<List<SoundResult>>(emptyList())
        private set
    var soundLoading by mutableStateOf(false)
        private set
    var soundError by mutableStateOf<String?>(null)
        private set
    var previewingId by mutableLongStateOf(-1L)
        private set
    var downloadingId by mutableLongStateOf(-1L)
        private set
    private var previewPlayer: ExoPlayer? = null

    // AI Studio
    var hfToken by mutableStateOf(prefs.getString("hf_token", "") ?: "")
        private set
    var aiHistory by mutableStateOf<List<AiSound>>(emptyList())
        private set
    var aiBusy by mutableStateOf(false)
        private set
    var aiStatus by mutableStateOf<String?>(null)
        private set
    var aiError by mutableStateOf<String?>(null)
        private set
    var aiPreviewing by mutableStateOf<String?>(null)
        private set
    var lyricsBusy by mutableStateOf(false)
        private set
    private var aiJob: Job? = null
    private val aiDir: File get() = File(ctx.filesDir, "ai").apply { mkdirs() }
    private val aiJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var saveJob: Job? = null
    private var redrawJob: Job? = null
    private var redrawPending = false
    private var compositionSet = false
    private var lastAutoRecover = 0L
    private var lastGoodPos = 0L
    private var seekTarget = -1L
    private var lastRebuildAt = 0L
    private var seekAt = 0L

    // stabilization state (declared early: syncHolder reads it)
    /** Analysis progress (0..1) of clips being analysed, by clip id. */
    val stabProgress = mutableStateMapOf<String, Float>()
    private val stabJobs = HashMap<String, Job>()
    private val stabDataCache = HashMap<String, StabData>()
    private val stabTracks = HashMap<String, Pair<StabSettings, StabTrack>>()
    private val stabPending = HashSet<String>()
    private val trackCache = HashMap<String, BoxTrack>()
    private val trackLoading = HashSet<String>()
    private val trackDir: File get() = File(ctx.filesDir, "tracks").apply { mkdirs() }


    private fun going() = player.playWhenReady && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
    private var rebuildLater: Job? = null
    private var pictureJob: Job? = null
    private var bufferingSince = 0L
    /** When the player last had its picture, and whether a redraw was asked for before that. */
    private var readyAt = 0L
    private var redrawWanted = false
    private var bufferingFixes = 0

    private val playerListener: Player.Listener = object : Player.Listener {
            // The button and the timeline follow what the user asked for: while the picture catches up after an
            // edit it is still "playing" (before, the button flipped back and a tap started again instead of pausing).
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPlaying = going(); playSize()
                // Something that was under way when the app was left (a repair of the preview, an edit) wanted to play on.
                if (playWhenReady && away) viewModelScope.launch { if (away) quiet() }
            }
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = going(); playSize() }
            override fun onPlaybackStateChanged(state: Int) {
                isPlaying = going()
                if (state == Player.STATE_READY) { readyAt = System.currentTimeMillis(); if (redrawWanted) redraw() }
                // At the end it stops for real. Before, moving the playhead back started it by itself.
                if (state == Player.STATE_ENDED && !settingComposition && !releasing) viewModelScope.launch { if (player.playbackState == Player.STATE_ENDED) player.pause() }
            }

            override fun onPlayerError(error: PlaybackException) {
                CrashLog.log("player", error)
                // Errors the old internal players report while being shut down (a rebuild after an
                // edit, or leaving the app) are not playback failures: never show them.
                if (releasing) return
                if (settingComposition) { errorDuringRebuild = true; return }
                // A file vanished while the project was open (deleted in the gallery): re-check, skip it.
                if (generateSequence(error as Throwable) { it.cause }.any { it is java.io.FileNotFoundException }) {
                    val p = project
                    if (p != null) viewModelScope.launch { checkMissing(p); player.stop(); compositionSet = false; rebuild(lastGoodPos) }
                    return
                }
                // Recover by itself once (rebuild the preview at the same spot) before bothering the user.
                CrashLog.error("player", error)
                val now = System.currentTimeMillis()
                val resume = lastGoodPos
                if (now - lastAutoRecover > 15_000) {
                    lastAutoRecover = now
                    val wasPlaying = player.playWhenReady
                    viewModelScope.launch { delay(150); player.stop(); compositionSet = false; rebuild(resume); if (wasPlaying) player.play() }
                    return
                }
                positionMs = resume
                // Second failure: the clips are probably in a format the live preview can't keep up
                // with (other camera apps, 120 fps …). Make smooth-playback copies automatically.
                val p = project
                if (p != null && p.clips.any { !it.isImage && com.cineforge.app.engine.Proxies.ready(ctx, it) == null }) {
                    makeProxiesForAll()
                    message = "The preview couldn't play these clips live, so smooth-playback copies are being made. Your export still uses the originals."
                    return
                }
                var c: Throwable? = error.cause; var root: Throwable = error
                while (c != null) { root = c; c = c.cause }
                message = "Preview problem: ${error.errorCodeName}\n${root.javaClass.simpleName}: ${root.message ?: ""}\nTap OK, then press play to retry."
            }
        }

    init {
        // Declared after the listener object above: property initialisers run in order.
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.addListener(playerListener)
        viewModelScope.launch {
            var lastPos = -1L; var stillSince = 0L; var lastStallFix = 0L
            while (isActive) {
                if (project != null && compositionSet) {
                    val cur = player.currentPosition
                    val now = System.currentTimeMillis()
                    val st = player.playbackState
                    // After a seek the player can report its old position for a while (scrubbing
                    // mode especially); keep showing where the user put the playhead.
                    val seeking = seekTarget >= 0 && now - seekAt < 1500 && abs(cur - seekTarget) > 120
                    if (!seeking) { seekTarget = -1; if (st != Player.STATE_IDLE) positionMs = cur }
                    // Playback stall watchdog: playing but the clock hasn't moved for 2 s.
                    // Only a real stall counts: the player says READY and playing, yet the clock is still.
                    // Buffering after an edit / rebuild (4K HDR can take seconds) is not a stall.
                    if (player.isPlaying && st == Player.STATE_READY && now - lastRebuildAt > 5000 && now - seekAt > 3000) {
                        if (cur != lastPos) { lastPos = cur; stillSince = now }
                        else if (now - stillSince > 3000) {
                            CrashLog.stall("playback stalled at ${cur} ms (state $st)")
                            stillSince = now
                            if (now - lastStallFix > 8000) { lastStallFix = now; player.seekTo(cur) }
                            else { player.stop(); compositionSet = false; rebuild(cur); player.play() }
                        }
                    } else { lastPos = cur; stillSince = now }
                    // Waiting for a picture that never comes (after an edit while playing): start the preview again here.
                    if (player.playWhenReady && st == Player.STATE_BUFFERING) {
                        if (bufferingSince == 0L) bufferingSince = now
                        else if (now - bufferingSince > 15_000 && now - lastRebuildAt > 15_000 && bufferingFixes < 2) {
                            CrashLog.stall("still loading after 15 s at $positionMs ms"); bufferingSince = 0L; bufferingFixes++
                            val at = positionMs; player.stop(); compositionSet = false; rebuild(at); player.play()
                        }
                    } else { bufferingSince = 0L; if (st == Player.STATE_READY && player.isPlaying && cur != lastPos) bufferingFixes = 0 }
                    if (st != Player.STATE_IDLE && !seeking) lastGoodPos = positionMs
                    meter(now)
                }
                if (isRecording) recordMs = System.currentTimeMillis() - recordStartedAt
                delay(40)
            }
        }
        refreshProjects()
        // Half films an interrupted export left behind (they can be gigabytes).
        viewModelScope.launch(Dispatchers.IO) { ctx.cacheDir.listFiles { f -> f.name.startsWith("amarudu_") && System.currentTimeMillis() - f.lastModified() > 600_000 }?.forEach { it.delete() } }
        // The app always starts on Home; a project opens only when the user picks it. "open_project" only
        // tells whether a project was open when the last run crashed.
        val wasOpen = prefs.getString("open_project", null)
        prefs.edit().remove("open_project").apply()
        if (CrashLog.lastExitWasCrash && wasOpen != null) {
            val off = NativeGuard.disabledList()
            message = "Amarudu closed last time while a project was open. " +
                (if (off.isNotEmpty()) "The part that crashed (" + off.joinToString { n -> NativeGuard.names[n] ?: n } + ") is now replaced by a safe fallback. " else "") +
                "Open the project again from the list."
        }
        loadAiHistory()
        loadPresets()
        gradeClipboard = prefs.getString("grade_clipboard", null)?.let {
            runCatching { aiJson.decodeFromString(GradeParams.serializer(), it) }.getOrNull()
        }
    }

    // ---------------------------------------------------------------- projects

    fun refreshProjects() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { store.list() }
            projects = list
            list.forEach { p ->
                if (!projectThumbs.containsKey(p.id)) {
                    val bmp = withContext(Dispatchers.IO) {
                        runCatching { BitmapFactory.decodeFile(store.thumbFile(p.id).absolutePath) }.getOrNull()
                    }
                    if (bmp != null) projectThumbs[p.id] = bmp.asImageBitmap()
                }
            }
        }
    }

    fun createProject(uris: List<Uri>, aspect: String) {
        viewModelScope.launch {
            // "" = Original: the frame of the first clip.
            val names = projects.map { it.name }.toSet()   // (after deleting one, the number was used twice)
            val p = Project(name = generateSequence(projects.size + 1) { it + 1 }.map { "Project $it" }.first { it !in names }, aspect = aspect.ifEmpty { Project.ASPECT_16_9 }, frameSet = aspect.isNotEmpty())
            withContext(Dispatchers.IO) { store.save(p) }
            open(p)
            if (uris.isNotEmpty()) addClips(uris)
        }
    }

    // ---------------------------------------------------------------- photo editing

    /** Bumped whenever the photo's grade changes, so the photo preview re-renders. */
    var photoDirty by mutableStateOf(0)
        private set
    var photoSaving by mutableStateOf(false)
        private set

    /** Starts a photo edit: one still, graded with every colour tool and saved as a photo. */
    fun createPhotoProject(uri0: Uri) {
        viewModelScope.launch {
            val first = busy; busy = "Opening…"; val uri = opened(listOf(uri0)).firstOrNull(); busy = first; if (uri == null) return@launch
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    var w = 0; var h = 0
                    val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
                    android.graphics.ImageDecoder.decodeDrawable(src) { dec, i, _ -> w = i.size.width; h = i.size.height; dec.setTargetSize(1, 1); dec.setOnPartialImageListener { true } }
                    w to h
                }.getOrNull()
            }
            if (info == null) { message = "This photo format can't be opened on this phone."; return@launch }
            val name = withContext(Dispatchers.IO) { MediaProbe.displayName(ctx, uri0) }.ifBlank { "Photo" }
            val clip = VideoClip(uri = uri.toString(), name = name, sourceDurationMs = 4000L, isImage = true,
                width = info.first, height = info.second, hasAudio = false)
            val p = Project(name = name.substringBeforeLast('.'), isPhoto = true, clips = listOf(clip),
                aspect = if (info.first >= info.second) Project.ASPECT_4_3 else Project.ASPECT_3_4)
            withContext(Dispatchers.IO) { store.save(p) }
            open(p)
        }
    }

    fun showMessage(m: String) { message = m }

    /** A film look on the photo: the look's grade, keeping the photo's bars setting. */
    fun applyPhotoLook(g: GradeParams) {
        update(g.copy(bars = params.bars))
    }

    /** Grades the photo at full resolution (up to 50 MP) and saves it to Pictures/Amarudu. */
    /** Photo save progress text (null = not saving). */
    var photoProgress by mutableStateOf<String?>(null)
        private set

    /**
     * Saves the photo. [full] = the camera's full resolution (up to 200 MP, see PhotoExport); otherwise
     * at most 8192 px on the long side, graded entirely on the GPU. Crop / rotate / straighten apply.
     */
    fun savePhoto(format: com.cineforge.app.engine.PhotoRenderer.Format, full: Boolean = true, aiHdr: Boolean = true) {
        val p = project ?: return
        val c = p.clips.firstOrNull() ?: return
        if (photoSaving) return
        photoSaving = true
        val snap = holder.snapshot()
        val t = c.transform
        viewModelScope.launch {
            try {
                val name = "${p.name}_amarudu_${System.currentTimeMillis() / 1000}"
                val head = withContext(Dispatchers.IO) {
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    ctx.contentResolver.openInputStream(Uri.parse(c.uri))?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
                    maxOf(o.outWidth, o.outHeight)
                }
                val big = full && head > com.cineforge.app.engine.PhotoRenderer.MAX_SIDE
                if (big) {
                    val r = com.cineforge.app.engine.PhotoExport.render(ctx, snap, c.id, Uri.parse(c.uri), t) { photoProgress = it }
                    photoProgress = "Saving…"
                    var gm: Any? = if (android.os.Build.VERSION.SDK_INT >= 34 && com.cineforge.app.engine.PhotoGeometry.isIdentity(t)) r.bitmap.gainmap else null
                    if (gm == null && aiHdr && format == com.cineforge.app.engine.PhotoRenderer.Format.JPEG && android.os.Build.VERSION.SDK_INT >= 34) {
                        photoProgress = "AI HDR…"
                        gm = withContext(Dispatchers.Default) { runCatching { com.cineforge.app.engine.UltraHdr.make(ctx, r.bitmap) }.getOrNull() }
                    }
                    withContext(Dispatchers.IO) { com.cineforge.app.engine.PhotoRenderer.save(ctx, r.bitmap, name, format, gm) }
                    message = "Saved to Photos → Pictures/Amarudu (${r.bitmap.width} × ${r.bitmap.height}, ${(r.bitmap.width.toLong() * r.bitmap.height / 1_000_000)} MP" +
                        (if (r.reduced) ", reduced to fit the phone's free memory" else "") + ")."
                    r.bitmap.recycle()
                } else {
                    photoProgress = "Grading…"
                    val d = withContext(Dispatchers.IO) { com.cineforge.app.engine.PhotoRenderer.decode(ctx, Uri.parse(c.uri), com.cineforge.app.engine.PhotoRenderer.MAX_SIDE) }
                    val img = withContext(Dispatchers.Default) { com.cineforge.app.engine.PhotoGeometry.apply(d.bitmap, t) }
                    val out = com.cineforge.app.engine.PhotoRenderer.render(snap, c.id, img, com.cineforge.app.engine.PhotoRenderer.MAX_SIDE)
                    val cropped = img !== d.bitmap
                    if (cropped) img.recycle()
                    d.bitmap.recycle()
                    photoProgress = "Saving…"
                    var gm: Any? = if (cropped) null else d.gainmap
                    if (gm == null && aiHdr && format == com.cineforge.app.engine.PhotoRenderer.Format.JPEG && android.os.Build.VERSION.SDK_INT >= 34) {
                        photoProgress = "AI HDR…"
                        gm = withContext(Dispatchers.Default) { runCatching { com.cineforge.app.engine.UltraHdr.make(ctx, out) }.getOrNull() }
                    }
                    withContext(Dispatchers.IO) { com.cineforge.app.engine.PhotoRenderer.save(ctx, out, name, format, gm) }
                    message = "Saved to Photos → Pictures/Amarudu (${out.width} × ${out.height}${if (gm != null && format == com.cineforge.app.engine.PhotoRenderer.Format.JPEG) ", Ultra HDR" else ""})."
                    out.recycle()
                }
            } catch (e: Throwable) {
                CrashLog.error("photo", e)
                message = if (e is OutOfMemoryError) "Not enough free memory for full size. Close other apps, or save at Standard size."
                    else "Couldn't save the photo: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                photoSaving = false
                photoProgress = null
            }
        }
    }

    /** Photo crop / rotate / flip / straighten. */
    fun setPhotoTransform(t: com.cineforge.app.engine.ClipTransform) {
        val c = project?.clips?.firstOrNull() ?: return
        lastGradeUndoAt = 0L
        commitClip(c.copy(transform = t))
    }

    fun openProject(id: String) {
        viewModelScope.launch {
            val p = withContext(Dispatchers.IO) { store.load(id) }
            if (p == null) {
                prefs.edit().remove("open_project").apply()
                return@launch
            }
            open(p)
        }
    }

    /** Media of the open project that no longer exists on the phone (deleted / moved in the gallery). */
    var missingUris by mutableStateOf<Set<String>>(emptySet())
        private set

    private fun uriExists(u: String): Boolean = runCatching {
        ctx.contentResolver.openFileDescriptor(Uri.parse(u), "r")?.use { true } ?: false
    }.getOrDefault(false)

    /** The project as it can actually be played: clips, overlays and sounds whose files are gone are left out. */
    private fun playable(p: Project): Project = TimelineOps.effective(if (missingUris.isEmpty()) p else p.copy(
        clips = p.clips.filterNot { it.uri in missingUris },
        overlays = p.overlays.filterNot { it.clip.uri in missingUris },
        audio = p.audio.filterNot { it.uri in missingUris },
    ))

    /** Checks every file of the project; missing ones are skipped (not deleted) and named to the user. */
    private suspend fun checkMissing(p: Project) {
        val uris = (p.clips.map { it.uri to it.name } + p.overlays.map { it.clip.uri to it.clip.name } + p.audio.map { it.uri to it.name }).distinctBy { it.first }
        val gone = withContext(Dispatchers.IO) { uris.filterNot { uriExists(it.first) } }
        missingUris = gone.map { it.first }.toSet()
        val lost = gone; val made = (p.clips + p.overlays.map { it.clip }).filter { it.nest != null }.map { it.uri }.toSet()
        if (lost.any { it.first !in made }) {   // compound clips are simply rendered again
            val gone = lost.filter { it.first !in made }
            CrashLog.log("media", "missing: ${gone.joinToString { it.second.ifEmpty { it.first } }}")
            val names = gone.take(4).joinToString(", ") { it.second.ifEmpty { "a clip" } } + if (gone.size > 4) " and ${gone.size - 4} more" else ""
            message = "${gone.size} file${if (gone.size > 1) "s are" else " is"} no longer on your phone (deleted or moved): $names. " +
                "${if (gone.size > 1) "They're" else "It's"} skipped in the preview and export. Delete ${if (gone.size > 1) "them" else "it"} from the timeline or add the video again."
        }
    }

    private suspend fun open(p0: Project, inside: Boolean = false) {
        if (!inside && outer.isNotEmpty()) { saveBlocking(); outer = emptyList() }
        gapFile = withContext(Dispatchers.IO) { Uri.fromFile(com.cineforge.app.engine.Titles.black(ctx, frameAspect(p0))).toString() }
        draft = null; trimView = null; picked = emptySet(); picking = false; scriptOf = null; soundCues = null
        // Cinema quality is the standard now; projects made before get it once (Fast can still be picked).
        val p1 = if (p0.quality < 1) p0.copy(cinemaFx = true, quality = 1) else p0
        // Vertical videos in a 16:9 film nobody asked for (made by an older version): the film takes their shape.
        val shots = p1.clips.filter { !it.gap }
        val p = if (!p1.isPhoto && !p1.frameSet && p1.aspect == Project.ASPECT_16_9 && shots.isNotEmpty() && shots.all { it.width in 1 until it.height }) {
            note("Your videos are vertical, so the film is now ${Project.original(shots[0].width, shots[0].height)}. Tap the frame at the top to change it.")
            p1.copy(aspect = Project.original(shots[0].width, shots[0].height))
        } else p1
        CrashLog.log("open", "${p.clips.size} clips (" + p.clips.take(6).joinToString { "${it.width}x${it.height} ${it.fps.toInt()}fps ${if (it.isImage) "photo" else "${it.lengthMs / 1000}s"}${if (it.powers != null) " powers" else ""}" } + "), cinemaFx ${p.cinemaFx}")
        checkMissing(p)
        // Pictures and sound curves of other films go: after many projects they filled the memory.
        if (!inside) {
            val used = (p.clips.map { it.uri } + p.overlays.map { it.clip.uri } + p.audio.map { it.uri } + p.nested.flatMap { n -> n.clips.map { it.uri } + n.overlays.map { it.clip.uri } + n.audio.map { it.uri } }).toSet()
            thumbs.keys.toList().forEach { if (it !in used) thumbs.remove(it) }; waves.keys.toList().forEach { if (it !in used) waves.remove(it) }
        }
        undoStack.clear()
        redoStack.clear()
        updateUndoFlags()
        selection = Selection.None
        project = p
        rebuildScenes(p)
        syncHolder(p)
        holder.lut = null
        holder.lutVersion = holder.lutVersion + 1
        if (!inside) prefs.edit().putString("open_project", p.id).apply()
        val lutUri = p.lutUri
        if (lutUri != null) {
            val lut = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(Uri.parse(lutUri))?.use { CubeLut.parse(it) } }.getOrNull()
            }
            if (lut != null) {
                holder.lut = lut
                holder.lutVersion = holder.lutVersion + 1
            }
        }
        positionMs = 0L
        rebuild(seekTo = 0L)
        p.clips.forEach { loadThumbs(it) }
        p.overlays.forEach { loadThumbs(it.clip) }
        p.audio.forEach { loadWave(it) }
        refreshCompounds()
        queueProxies((p.clips + p.overlays.map { it.clip }).filter { com.cineforge.app.engine.Proxies.recommended(it) })
    }

    fun say(text: String) { message = text }

    /** Every sound off. */
    fun quiet() { runCatching { if (player.playWhenReady) player.pause() }; stopPreview() }

    private var away = false
    /** Another app or window is in front: silence at once (Android may take seconds until it says that the app was left). */
    fun covered() { away = true; quiet() }
    fun cameBack() { away = false }

    /** The app is no longer on the screen: nothing plays on behind another app, and a voice recording ends (and is kept). */
    fun leftApp() { away = true; if (isRecording) stopRecording(); quiet(); viewModelScope.launch(Dispatchers.IO) { com.cineforge.app.engine.Ort.free() } }

    fun closeProject() {
        if (isRecording) stopRecording()
        if (outer.isNotEmpty()) { leaveCompound(); return }
        frameReader.close()
        saveBlocking()  // on disk before Home reads the list
        player.pause()
        player.stop()
        compositionSet = false
        project = null
        selection = Selection.None
        prefs.edit().remove("open_project").apply()
        stopPreview()
        refreshProjects()
    }

    fun renameProject(id: String, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        if (project?.id == id) {
            project = project?.copy(name = clean)
            scheduleSave()
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                store.load(id)?.let { store.save(it.copy(name = clean)) }
            }
        }
        projects = projects.map { if (it.id == id) it.copy(name = clean) else it }
    }

    fun deleteProject(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.delete(id) }
            projectThumbs.remove(id)
            refreshProjects()
        }
    }

    fun duplicateProject(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.load(id)?.let { p ->
                    val copy = p.copy(id = newId(), name = p.name + " copy", updatedAt = System.currentTimeMillis())
                    store.save(copy)
                    val thumb = store.thumbFile(id)
                    if (thumb.exists()) thumb.copyTo(store.thumbFile(copy.id), overwrite = true)
                }
            }
            refreshProjects()
        }
    }

    // ---- backup
    /** "Backing up… 40%" while a backup is written or restored, else null. */
    var backupBusy by mutableStateOf<String?>(null)
        private set
    @Volatile private var backupCancel = false

    fun cancelBackup() { backupCancel = true }

    /** Writes the projects [ids] (null = all) to [to]; [withMedia] also copies the original videos, photos and music. */
    fun backup(to: Uri, ids: List<String>?, withMedia: Boolean) {
        if (backupBusy != null) return
        backupCancel = false; backupBusy = "Backing up…"
        saveBlocking()
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    val list = ids?.mapNotNull { store.load(it) } ?: store.list()
                    check(list.isNotEmpty()) { "there are no projects yet" }
                    val out = ctx.contentResolver.openOutputStream(to, "wt") ?: error("the file can't be written")
                    com.cineforge.app.engine.Backup.write(ctx, list, withMedia, out, { f -> backupBusy = "Backing up… ${(f * 100).toInt()}%" }) { backupCancel }
                }
                message = "Backed up ${r.projects} project${if (r.projects == 1) "" else "s"}." +
                    (if (r.missing > 0) " ${r.missing} original file${if (r.missing == 1) " is" else "s are"} no longer on the phone and couldn't be included." else "") +
                    (if (withMedia) "" else " It has your edits only: the original videos must stay on this phone.")
            } catch (e: Throwable) {
                withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, to) } }
                if (e !is com.cineforge.app.engine.Backup.Cancelled) { CrashLog.log("backup", e); message = "Couldn't finish the backup: ${e.message ?: e.javaClass.simpleName}" }
            } finally { backupBusy = null }
        }
    }

    /** Adds every project of a backup as a new project. */
    fun restoreBackup(from: Uri) {
        if (backupBusy != null) return
        backupCancel = false; backupBusy = "Restoring…"
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    val size = runCatching { ctx.contentResolver.openAssetFileDescriptor(from, "r")?.use { it.length } }.getOrNull() ?: 0L
                    val input = ctx.contentResolver.openInputStream(from) ?: error("the file can't be opened")
                    com.cineforge.app.engine.Backup.read(ctx, input, size, { f -> backupBusy = "Restoring… ${(f * 100).toInt()}%" }, { backupCancel }) { p, thumb ->
                        store.save(p)
                        thumb?.let { store.thumbFile(p.id).writeBytes(it) }
                    }
                }
                refreshProjects()
                message = "Restored ${r.projects} project${if (r.projects == 1) "" else "s"}. They're in your list, marked “restored”."
            } catch (e: Throwable) {
                if (e !is com.cineforge.app.engine.Backup.Cancelled) { CrashLog.log("backup", e); message = "Couldn't restore it: ${e.message ?: e.javaClass.simpleName}" }
            } finally { backupBusy = null }
        }
    }

    fun setAspect(aspect: String) {
        val p = project ?: return
        val first = p.clips.firstOrNull { !it.gap }
        if (aspect.isEmpty()) commit(p.copy(aspect = first?.let { Project.original(it.width, it.height) } ?: p.aspect, frameSet = false))
        else commit(p.copy(aspect = aspect, frameSet = true))
    }

    // ---------------------------------------------------------------- commits, undo, save

    private fun commit(newProject: Project, rebuild: Boolean = true, undoable: Boolean = true) {
        val old = project ?: return
        if (undoable) {
            // Any other edit ends template tuning, so tuning can never overwrite later work.
            appliedTemplate = null
            undoStack.addLast(old)
            if (undoStack.size > 60) undoStack.removeFirst()
            redoStack.clear()
            updateUndoFlags()
        }
        project = TimelineOps.synced(TimelineOps.linkedTrim(old, newProject)).copy(updatedAt = System.currentTimeMillis(), transitions = newProject.prunedTransitions())
        draft = null
        if (picked.isNotEmpty()) picked = picked.filter { id -> newProject.findClip(id) != null || newProject.audio.any { it.id == id } }.toSet()
        val sel = selection
        if (sel is Selection.Clip && newProject.findClip(sel.id) == null) selection = Selection.None
        if (sel is Selection.Audio && newProject.audio.none { it.id == sel.id }) selection = Selection.None
        if (sel is Selection.Cut && sel.clipId != Transition.INTRO && sel.clipId != Transition.OUTRO &&
            newProject.clips.drop(1).none { it.id == sel.clipId }) selection = Selection.None
        scheduleSave()
        if (rebuild || newProject.isPhoto) rebuild()
    }

    /** The open film if it is still the one with [id]: what a slow job brings must not land in another film. */
    private fun still(id: String?): Project? = project?.takeIf { it.id == id } ?: run { CrashLog.log("late", "the film was closed or another one opened meanwhile"); null }

    private fun updateUndoFlags() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun undo() {
        appliedTemplate = null
        val cur = project ?: return
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(cur)
        updateUndoFlags()
        project = prev
        settle(cur, prev)
        syncHolder(prev)
        scheduleSave()
        rebuild()
    }

    fun redo() {
        val cur = project ?: return
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(cur)
        updateUndoFlags()
        project = next
        settle(cur, next)
        syncHolder(next)
        scheduleSave()
        rebuild()
    }

    /** After undo / redo: nothing may point to pieces that are gone, and an own .cube look comes back or goes with it. */
    private fun settle(from: Project, to: Project) {
        draft = null; trimView = null
        fun there(id: String) = to.findClip(id) != null || to.audio.any { it.id == id }
        if (picked.isNotEmpty()) picked = picked.filter { there(it) }.toSet()
        when (val sel = selection) {
            is Selection.Clip -> if (!there(sel.id)) selection = Selection.None
            is Selection.Audio -> if (!there(sel.id)) selection = Selection.None
            is Selection.Cut -> if (sel.clipId != Transition.INTRO && sel.clipId != Transition.OUTRO && to.clips.drop(1).none { it.id == sel.clipId }) selection = Selection.None
            else -> Unit
        }
        if (from.lutUri != to.lutUri) loadCube(to.lutUri)
    }

    private fun loadCube(uri: String?) {
        holder.lut = null; holder.lutVersion = holder.lutVersion + 1
        if (uri != null) viewModelScope.launch {
            val lut = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { CubeLut.parse(it) } }.getOrNull() }
            if (lut != null && project?.lutUri == uri) { holder.lut = lut; holder.lutVersion = holder.lutVersion + 1; redraw() }
        }
    }

    /** Autosave: at most 400 ms after a change, also in the middle of a long slider drag (never postponed). */
    private fun scheduleSave() {
        if (saveJob?.isActive == true) return
        saveJob = viewModelScope.launch {
            delay(400)
            saveNow()
        }
    }

    fun saveNow() {
        val p = project?.let { rooted(it) } ?: return
        val seq = ++saveSeq
        viewModelScope.launch(saveDispatcher) { writeProject(p, seq) }
    }

    /**
     * Saves and returns only when the project is on disk. Used when leaving the app or the project: once the
     * app is in the background it can be swiped away and killed at any moment, so a background save may be lost.
     */
    fun saveBlocking() {
        val p = project?.let { rooted(it) } ?: return
        writeProject(p, ++saveSeq)
    }

    private var saveSeq = 0L             // main thread
    private val saveLock = Any()
    private var writtenSeq = 0L          // guarded by saveLock
    private var writtenProject: Project? = null
    private var saveFailed = false

    /** One save at a time; an older snapshot can never land after a newer one. */
    private fun writeProject(p: Project, seq: Long) = synchronized(saveLock) {
        if (seq <= writtenSeq || p === writtenProject) return@synchronized
        runCatching { store.save(p) }
            .onSuccess { writtenSeq = seq; writtenProject = p; saveFailed = false }
            .onFailure { e ->
                CrashLog.log("save", e)
                if (!saveFailed) {
                    saveFailed = true
                    viewModelScope.launch(Dispatchers.Main) { message = "Couldn't save the project. Check that your phone has free storage." }
                }
            }
        Unit
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)

    // ---------------------------------------------------------------- composition & playback

    /**
     * A fresh preview player. A CompositionPlayer that reported an error once never plays again: Media3 (1.11.1) keeps
     * the error and stays idle whatever it is given. Before v9.8 the app kept using it, so after one failed edit
     * nothing played until the project was opened again.
     */
    private fun renewPlayer(why: String) {
        val old = player
        val playing = old.playWhenReady
        runCatching { old.removeListener(playerListener) }; runCatching { old.stop() }; runCatching { old.release() }
        player = newPlayer().also { it.repeatMode = Player.REPEAT_MODE_OFF; it.addListener(playerListener); it.playWhenReady = playing }
        compositionSet = false
        CrashLog.log("player", "new player: $why")
    }

    private fun rebuild(seekTo: Long? = null) {
        val p0 = project ?: return
        if (p0.isPhoto) { syncHolder(p0); photoDirty++; return }  // photos render themselves (PhotoRenderer)
        if (p0.duckMusic) analyzeClipSound()
        refreshBeats(p0)
        val p = playable(p0)
        syncHolder(p)
        // Several edits in a row load the preview once, not once each (each time stops the picture for a moment).
        val since = System.currentTimeMillis() - lastRebuildAt
        if (seekTo == null && compositionSet && since in 0 until 300 && player.playbackState != Player.STATE_IDLE && p.clips.isNotEmpty()) {
            if (rebuildLater?.isActive != true) rebuildLater = viewModelScope.launch { delay(300 - since); rebuildLater = null; rebuild() }
            return
        }
        rebuildLater?.cancel(); rebuildLater = null
        holder.hdrWhite = com.cineforge.app.engine.HdrColor.white(p.clips.firstOrNull { it.isHdr }?.colorTransfer)
        val mode = CompositionFactory.hdrMode(p, keepHdr = true)
        // HDR ↔ SDR: the old player can't switch its output colour; start a fresh one.
        if (playerHdrMode != null && playerHdrMode != mode) renewPlayer("HDR mode $playerHdrMode → $mode")
        else if (player.playerError != null) renewPlayer("the old one had failed")
        playerHdrMode = mode
        previewShort = if (fineScreen && p.clips.any { it.memories != null }) 1440 else 1080
        val comp = CompositionFactory.build(p, holder, previewShort, mode, preview = true, previewCap = capNow) { c ->
            com.cineforge.app.engine.Proxies.ready(ctx, c)?.let { android.net.Uri.fromFile(it).toString() }
        }
        if (comp == null) {
            player.stop()
            compositionSet = false
            positionMs = 0
            return
        }
        val total = p.totalMs()
        val pos = (seekTo ?: positionMs).safeIn(0L, max(0L, total - 1))
        lastRebuildAt = System.currentTimeMillis()
        val shownBefore = androidx.media3.effect.SmoothPreview.shown()
        try {
            settingComposition = true
            errorDuringRebuild = false
            try {
                player.setComposition(comp, pos)
                // The old sound and picture didn't let go in time (the GPU was busy): that player is dead for good.
                if (player.playerError != null) { renewPlayer("it failed while loading an edit"); player.setComposition(comp, pos) }
            } finally {
                settingComposition = false
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            compositionSet = true
        } catch (e: Exception) {
            message = "Couldn't build the preview: ${e.message}"
        }
        positionMs = pos
        // The edit's picture has to appear. When it doesn't (lost while loading), it is fetched again.
        pictureJob?.cancel()
        pictureJob = viewModelScope.launch {
            for (n in 1..3) {
                val t0 = System.currentTimeMillis()
                while (player.playbackState != Player.STATE_READY && System.currentTimeMillis() - t0 < 12_000) delay(100)
                delay(900)
                if (going() || !compositionSet || exporting) return@launch
                if (androidx.media3.effect.SmoothPreview.shown() > shownBefore && player.playbackState == Player.STATE_READY) return@launch
                CrashLog.log("player", "no picture after an edit (state ${player.playbackState}), fetching it again ($n)")
                player.seekTo(positionMs)
            }
        }
    }

    fun togglePlay() {
        if (!compositionSet) return
        if (going()) {
            player.pause()
            applyPendingCuts()
        } else {
            if (positionMs >= durationMs - 80) seek(0)
            else if (abs(player.currentPosition - positionMs) > 100 || player.playbackState == Player.STATE_IDLE) seek(positionMs)
            player.play()
        }
    }

    fun pause() {
        if (player.playWhenReady) player.pause()
        applyPendingCuts()
    }

    fun seek(ms: Long) {
        if (!compositionSet) return
        val t = ms.safeIn(0L, max(0L, durationMs - 1))
        seekTarget = t; seekAt = System.currentTimeMillis()
        positionMs = t; lastGoodPos = t
        if (player.playbackState == Player.STATE_IDLE) { rebuild(t); return }
        player.seekTo(t)
    }

    fun setScrubbing(on: Boolean) {
        if (!compositionSet) return
        runCatching { player.setScrubbingModeEnabled(on) }
        // Finger up: land exactly where the playhead was left (scrub mode may skip seeks).
        if (!on) seek(positionMs)
    }

    // ---- smooth playback
    /** 0 = by itself, 1 = always the best picture, 2 = always the smoothest. */
    var playMode by mutableIntStateOf(prefs.getInt("play_mode", 0))
        private set
    /** How far the preview has stepped down to keep up (0 = not at all). */
    private var playStep = prefs.getInt("play_step2", 0).coerceIn(0, com.cineforge.app.engine.PlayQuality.LAST)
    /** Short side of the picture on the screen, in pixels (set by the preview). */
    @Volatile var shownShort = 1080
    /** Short side the preview is made in: on a large sharp screen Memories get more than Full HD, so a paused picture is as sharp as the screen. */
    private var previewShort = 1080
    private val fineScreen: Boolean by lazy { val d = ctx.resources.displayMetrics; val m = android.app.ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m); minOf(d.widthPixels, d.heightPixels) >= 1400 && m.totalMem > 9_000_000_000L }
    private val stepNow: Int get() = when (playMode) { 1 -> 0; 2 -> com.cineforge.app.engine.PlayQuality.LAST; else -> playStep }
    private val capNow: Boolean get() = stepNow >= 2

    fun nextPlayMode() {
        playMode = (playMode + 1) % 3
        if (playMode == 0) { playStep = 0; prefs.edit().putInt("play_step2", 0).apply() }
        prefs.edit().putInt("play_mode", playMode).apply()
        note(when (playMode) { 0 -> "Playback: Auto. The preview lowers its picture a little when the phone can't keep up. Exports are never affected."
            1 -> "Playback: Best picture. Always full quality, may stutter with heavy effects."; else -> "Playback: Smoothest. A lighter picture and 30 fps while playing; sharp again when paused." })
        playSize(); if (project?.clips?.any { it.fps > 32f } == true) rebuild()
    }

    /** While playing the effects work on as many pixels as are on the screen (or fewer); a paused picture is always full size. */
    private fun playSize() {
        val on = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        // (Memories: rather a frame less than a person who gets blurred.)
        val step = com.cineforge.app.engine.PlayQuality.SCALE[stepNow].let { if (project?.clips?.any { c -> c.memories != null } == true) max(it, 0.85f) else it }
        val k = if (!on || viewZoom > 1.05f) 1f else ((shownShort.toFloat() / previewShort).coerceIn(0.4f, 1f) * step).coerceIn(0.34f, 1f)
        val was = holder.playScale
        holder.playScale = k
        if (!on && was != 1f) viewModelScope.launch { delay(60); redraw() }
    }

    private var meterFrames = 0L; private var meterAt = 0L; private var meterBad = 0
    private var ranFrames = 0L; private var ranWant = 0.0; private var loadsWhilePlaying = 0

    /** Counts the frames that reach the screen while playing; too few twice in a row and the preview gets lighter. */
    private fun meter(now: Long) {
        val n = androidx.media3.effect.SmoothPreview.shown()
        val steady = player.playWhenReady && now - lastRebuildAt > 2500 && now - seekAt > 2000 && !exporting
        if (!steady) {
            if (ranWant > 30) CrashLog.log("play", "${ranFrames} of ${ranWant.toInt()} frames shown, $loadsWhilePlaying stops to load, step $stepNow, size ${"%.2f".format(holder.playScale)}, cap $capNow")
            ranFrames = 0; ranWant = 0.0; loadsWhilePlaying = 0; meterAt = 0; meterBad = 0
            return
        }
        if (meterAt == 0L) { meterAt = now; meterFrames = n; return }
        val dt = now - meterAt
        if (dt < 1000) return
        val p = project ?: return
        val c = p.clips.firstOrNull { playheadInside(it) }
        val fps = if (c == null || c.isImage) 30f else minOf(60f, if (capNow) 30f else 60f, c.fps * c.speed.coerceIn(0.1f, 4f))
        val want = fps * dt / 1000.0; val got = n - meterFrames
        ranFrames += got; ranWant += want; meterAt = now; meterFrames = n
        val loading = player.playbackState == Player.STATE_BUFFERING
        if (loading) loadsWhilePlaying++
        if (durationMs - positionMs < 1200) return
        if (got < want * 0.86 || loading) meterBad += if (got < want * 0.6) 2 else 1 else meterBad = 0
        if (meterBad >= 2 && playMode == 0 && playStep < com.cineforge.app.engine.PlayQuality.LAST) {
            meterBad = 0
            val cap = capNow
            playStep++
            CrashLog.log("play", "only $got of ${want.toInt()} frames in a second: step $playStep")
            prefs.edit().putInt("play_step2", playStep).apply()
            playSize()
            if (capNow && !cap && p.clips.any { it.fps > 32f }) rebuild(positionMs)
        }
    }

    private fun redraw() {
        if (project?.isPhoto == true) { photoDirty++; return }
        if (going() || !compositionSet) return
        if (redrawJob?.isActive == true) {
            redrawPending = true
            return
        }
        // A redraw empties the player's picture pipeline. While an edit or a seek is still loading that throws away the
        // new first picture, and the old one stays on the screen: so it waits until the player has its picture.
        if (player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_IDLE) { redrawWanted = true; return }
        redrawWanted = false
        redrawJob = viewModelScope.launch {
            val young = 150 - (System.currentTimeMillis() - readyAt)
            if (young > 0) delay(young)
            do {
                redrawPending = false
                if (player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_ENDED) { redrawWanted = true; break }
                runCatching { player.experimentalRedrawLastFrame() }
                delay(40)
            } while (redrawPending)
        }
    }

    // ---------------------------------------------------------------- grading

    private fun syncHolder(p0: Project) {
        val p = TimelineOps.effective(p0)
        holder.params = p.grade
        holder.cinemaFx = p.cinemaFx
        holder.clipParams = p.clips.mapNotNull { c -> c.grade?.let { c.id to it } }.toMap() +
            p.overlays.mapNotNull { o -> o.gradeLike?.let { id -> o.id to (p.clips.firstOrNull { it.id == id }?.grade ?: p.grade) } }.toMap()
        val plan = TransitionPlanner.plan(p)
        val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
        holder.anim = p.clips.mapIndexed { i, c ->
            val ct = plan[i]
            val speed = if (c.isImage) 1f else c.speed
            val ramp = if (c.isImage) null else TransitionPlanner.rampSegments(c, ct)
            val timing = if (ramp != null) {
                ClipTiming.withRamp(ct.clipStartUs, ct.clipLengthUs, c.startMs * 1000L, speed, ramp.first, ramp.second)
            } else {
                ClipTiming(ct.clipStartUs, ct.clipLengthUs, c.startMs * 1000L, speed)
            }
            val live = c.keyframes.filter { it.keys.isNotEmpty() }
            c.id to ClipAnim(
                timing = timing,
                gradeTracks = live.filterNot { isTransformTrack(it.id) },
                transform = c.transform,
                transformTracks = live.filter { isTransformTrack(it.id) },
                stab = if (c.stab?.active == true) stabTracks[c.id]?.second else null,
                srcW = (if (c.width > 0) c.width else cw).toFloat(),
                srcH = (if (c.height > 0) c.height else ch).toFloat(),
                canvasW = cw.toFloat(),
                canvasH = ch.toFloat(),
                maskTracks = c.maskTracks.mapNotNull { l -> synchronized(trackCache) { trackCache[l.data] }?.let { l to it } },
                powers = if (c.isImage) null else powerRuntime(c.powers),
                memories = memoryRuntime(p, c, timing),
            )
        }.toMap() + p.overlays.associate { o ->
            val c = o.clip
            val live = c.keyframes.filter { it.keys.isNotEmpty() }
            c.id to ClipAnim(
                timing = ClipTiming(o.offsetMs * 1000L, c.lengthMs * 1000L, c.startMs * 1000L, if (c.isImage) 1f else c.speed),
                gradeTracks = live.filterNot { isTransformTrack(it.id) },
                transform = c.transform,
                transformTracks = live.filter { isTransformTrack(it.id) },
                stab = if (c.stab?.active == true) stabTracks[c.id]?.second else null,
                srcW = (if (c.width > 0) c.width else cw).toFloat(),
                srcH = (if (c.height > 0) c.height else ch).toFloat(),
                canvasW = cw.toFloat(),
                canvasH = ch.toFloat(),
                maskTracks = c.maskTracks.mapNotNull { l -> synchronized(trackCache) { trackCache[l.data] }?.let { l to it } },
            )
        }
        holder.clipParams = holder.clipParams + p.overlays.mapNotNull { o -> o.clip.grade?.let { o.id to it } }
        holder.objTracks = (p.clips + p.overlays.map { it.clip }).flatMap { it.grade?.masks.orEmpty() }.mapNotNull { m ->
            m.track?.let { f -> synchronized(trackCache) { trackCache[f] }?.let { f to it } } }.toMap()
        holder.clipTransfer = (p.clips + p.overlays.map { it.clip }).associate { it.id to it.colorTransfer }
        holder.clipMatch = p.clips.mapNotNull { c -> c.match?.takeIf { it.size == 6 }?.let { m -> c.id to FloatArray(7) { i -> if (i < 6) m[i] else c.matchAmount } } }.toMap().let { mm ->
            mm + p.overlays.mapNotNull { o -> o.gradeLike?.let { id -> mm[id]?.let { o.id to it } } }.toMap()
        }
        // Bake the project's LUTs in the background so the preview never waits on them.
        LutLibrary.onReady = { viewModelScope.launch(Dispatchers.Main) { redraw() } }
        LutLibrary.prewarm((listOf(p.grade) + (p.clips + p.overlays.map { it.clip }).mapNotNull { it.grade }).flatMap { listOf(it.lutId, it.inputLut) })
        holder.overlays = p.overlays.sortedBy { it.layer }.map { o ->
            OverlayRuntime(o, o.follow?.let { f -> synchronized(trackCache) { trackCache[f.data] } })
        }
        ensureStab(p)
        ensureTracks(p)
        ensureMemories(p)
    }

    // ---------------------------------------------------------------- stabilization

    private val stabDir: File get() = File(ctx.filesDir, "stab").apply { mkdirs() }

    /** (Re)computes the correction of every stabilized clip whose settings changed, in the background. */
    private fun ensureStab(p: Project) {
        for (c in p.clips + p.overlays.map { it.clip }) {
            val s = c.stab ?: continue
            val file = s.data ?: continue
            if (!s.active || stabTracks[c.id]?.first == s) continue
            val key = c.id + "|" + s.hashCode()
            if (!stabPending.add(key)) continue
            viewModelScope.launch {
                val track = withContext(Dispatchers.Default) {
                    val data = synchronized(stabDataCache) { stabDataCache[file] } ?: StabData.load(File(stabDir, file))?.also {
                        synchronized(stabDataCache) { stabDataCache[file] = it }
                    }
                    data?.let { StabSmoother.build(it, s) }
                }
                stabPending.remove(key)
                if (track == null) {
                    message = "Stabilization data for this clip is missing. Analyze it again."
                    return@launch
                }
                // Only keep it if the clip still wants these settings (a newer job may be running).
                val cur = project?.clips?.firstOrNull { it.id == c.id }?.stab
                if (cur == s) {
                    stabTracks[c.id] = s to track
                    project?.let { syncHolder(it) }
                    redraw()
                }
            }
        }
    }

    /** Decodes the clip, tracks the camera motion and stores it; then the clip is stabilized (Smooth). */
    fun analyzeStab(clipId: String) {
        val c = project?.clips?.firstOrNull { it.id == clipId } ?: return
        if (c.isImage || stabJobs[clipId]?.isActive == true) return
        pause()
        val file = "stab_" + (c.uri + "|" + c.startMs + "|" + c.endMs).hashCode().toUInt().toString(16) + ".bin"
        stabProgress[clipId] = 0f
        stabJobs[clipId] = viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]
                    var last = -1f
                    StabAnalyzer.analyze(
                        ctx, Uri.parse(c.uri), c.startMs * 1000L, c.endMs * 1000L,
                        onProgress = { f ->
                            if (f - last >= 0.01f) {
                                last = f
                                viewModelScope.launch { stabProgress[clipId] = f }
                            }
                        },
                        isCancelled = { job?.isActive == false },
                    )
                }
                if (data.size < 3) {
                    message = "Couldn't read enough frames from this clip to stabilize it."
                    return@launch
                }
                withContext(Dispatchers.IO) { data.save(File(stabDir, file)) }
                synchronized(stabDataCache) { stabDataCache[file] = data }
                val now = project?.clips?.firstOrNull { it.id == clipId } ?: return@launch
                val base = now.stab ?: StabSettings()
                val s = base.copy(
                    mode = if (base.mode == StabSettings.MODE_OFF) StabSettings.MODE_SMOOTH else base.mode,
                    data = file, rangeStartMs = c.startMs, rangeEndMs = c.endMs,
                )
                lastGradeUndoAt = 0L
                commitClip(now.copy(stab = s))
                message = "Clip stabilized (${data.size} frames analysed)"
            } catch (e: StabAnalyzer.Cancelled) {
                // user cancelled
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                message = "Couldn't analyse this clip: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                stabProgress.remove(clipId)
                stabJobs.remove(clipId)
            }
        }
    }

    fun cancelStab(clipId: String) {
        stabJobs[clipId]?.cancel()
    }

    /** True when the clip was trimmed beyond the part that was analysed. */
    fun stabNeedsReanalysis(c: VideoClip): Boolean {
        val s = c.stab ?: return false
        if (s.data == null) return false
        return c.startMs < s.rangeStartMs - 40 || c.endMs > s.rangeEndMs + 40
    }

    /** Changes a clip's stabilization settings (slider drags are grouped into one undo step). */
    fun setStab(clipId: String, s: StabSettings) {
        val p = project ?: return
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val next = p.mapClip(clipId) { it.copy(stab = s) }
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(next)
        redraw()
    }

    /** Applies [g] to the current grade target (selected clip, or all clips). */
    fun update(g: GradeParams) {
        val p = project ?: return
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val clip = gradeClip
        val next = if (clip != null) {
            // Values that are keyframed on this clip get a key at the playhead; the rest stay static.
            val shown = paramsUntracked
            val (newBase, written) = writeAnimated(stripTracking(g, clip, shown), shown, baseParams, clip, ::gradeChannel)
            // Keys and tracking of masks that no longer exist go with them.
            val tracks = written.filter { tr -> parseMaskTrack(tr.id)?.let { (mid, _) -> newBase.masks.any { it.id == mid } } ?: true }
            val links = clip.maskTracks.filter { l -> newBase.masks.any { it.id == l.maskId } }
            p.mapClip(clip.id) { it.copy(grade = newBase, keyframes = tracks, maskTracks = links) }
        } else p.copy(grade = g, clips = carryToOwn(p, g))
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(project ?: next)
        if (holder.overlayMaskId != null && !maskDragging) {
            flashJob?.cancel(); maskOverlay = false; holder.overlayMaskId = null
        }
        redraw()
    }

    /**
     * "All clips" means all: what changes in the film's grade also changes in clips that have a grade of their own
     * (every template gives them one). Only the values that changed; their own masks stay.
     */
    private fun carryToOwn(p: Project, g: GradeParams): List<VideoClip> {
        if (p.clips.none { it.grade != null }) return p.clips
        fun map(x: GradeParams) = aiJson.encodeToJsonElement(GradeParams.serializer(), x) as kotlinx.serialization.json.JsonObject
        val was = map(p.grade); val changed = map(g).filter { (k, v) -> k != "masks" && was[k] != v }
        if (changed.isEmpty()) return p.clips
        return p.clips.map { c -> c.grade?.let { o -> c.copy(grade = aiJson.decodeFromJsonElement(GradeParams.serializer(), kotlinx.serialization.json.JsonObject(map(o) + changed))) } ?: c }
    }

    /** Changes the grade of the selected clip, or of the film and every clip with its own. With [reset], keyframes of the values [f] sets go too. */
    fun eachGrade(reset: Boolean = false, dropCube: Boolean = false, f: (GradeParams) -> GradeParams) {
        val p = project ?: return
        val clip = gradeClip
        val keys = if (!reset) emptySet() else com.cineforge.app.engine.GRADE_CHANNELS.values.filter { ch ->
            abs(ch.get(f(ch.set(GradeParams(), 0.3137f))) - 0.3137f) > 1e-3f }.map { it.id }.toSet()
        fun done(c: VideoClip, own: Boolean): VideoClip {
            val base = c.grade ?: if (own) inheritedGrade(c) else null
            val g = base?.let(f)
            // Same as the film again: the clip simply follows the film.
            return c.copy(grade = if (own && g == inheritedGrade(c)) null else g, keyframes = if (keys.isEmpty()) c.keyframes else c.keyframes.filterNot { it.id in keys },
                maskTracks = if (g == null) c.maskTracks else c.maskTracks.filter { l -> g.masks.any { it.id == l.maskId } })
        }
        var next = if (clip != null) p.mapClip(clip.id) { done(it, true) } else p.copy(grade = f(p.grade), clips = p.clips.map { done(it, false) })
        if (dropCube && p.lutUri != null) { holder.lut = null; holder.lutVersion = holder.lutVersion + 1; next = next.copy(lutUri = null, lutName = null) }
        if (next == p) return
        lastGradeUndoAt = 0L
        commit(next, rebuild = false)
        syncHolder(project ?: next)
        redraw()
    }

    /** Back to how the film was at [p] (a tool's Reset: what was done since it was opened). One undo step. */
    fun revertTo(p: Project) {
        val cur = project ?: return
        if (cur.id != p.id) return
        lastGradeUndoAt = 0L
        commit(p)
    }

    /** Takes templates and shots off again: from the selected clip, or from all clips. */
    fun resetTemplates() {
        val p = project ?: return
        appliedTemplate = null
        val sel = selectedClip?.takeIf { s -> p.clips.any { it.id == s.id } }
        val all = com.cineforge.app.ui.TEMPLATES
        fun looks(g: GradeParams?) = g != null && all.any { t -> (g.lutId != null && t.grade.lutId == g.lutId) || (g.look != 0 && t.grade.look == g.look) }
        fun clean(g: GradeParams) = GradeParams(masks = g.masks, inputLut = g.inputLut, curves = g.curves)
        val clips = p.clips.map { c ->
            val b = c.before
            if (sel != null && c.id != sel.id) c
            else if (b != null) c.copy(grade = b.grade, transform = b.transform, keyframes = b.keyframes, speed = b.speed, before = null)
            // Put on by a version that didn't keep the old state yet.
            else if (looks(c.grade)) c.copy(grade = clean(c.grade!!).takeIf { it != GradeParams() }, keyframes = c.keyframes.filterNot { it.id in setOf("tx.scale", "tx.x", "tx.y", "tx.rot") },
                speed = if (c.speed != 1f && all.any { it.speed == c.speed }) 1f else c.speed)
            else c
        }
        val grade = if (sel != null) p.grade else p.gradeBefore ?: if (looks(p.grade)) clean(p.grade) else p.grade
        val next = p.copy(clips = clips, grade = grade, gradeBefore = if (sel != null) p.gradeBefore else null)
        if (next == p) return
        lastGradeUndoAt = 0L
        commit(next)
    }

    /** Is a template (or a shot) on: the whole film, or the clip a template would go on? */
    fun hasTemplate(whole: Boolean): Boolean {
        val p = project ?: return false
        return p.gradeBefore != null && p.autoGenre == null || if (whole) p.clips.any { it.before != null && !onlyGrade(it) } else templateTarget()?.let { it.before != null && !onlyGrade(it) } == true
    }
    /** Marked by Auto Grade only: its framing and speed are still as they were, and so is not a template's. */
    private fun onlyGrade(c: VideoClip) = project?.autoGenre != null && c.before?.let { it.transform == c.transform && it.keyframes == c.keyframes && it.speed == c.speed } == true

    /** "None" under Templates: this clip (or the whole film) as it was before any template. */
    fun noTemplate(whole: Boolean, id: String? = null) {
        val p = project ?: return
        appliedTemplate = null
        val c = if (whole || p.clips.size == 1) null else p.clips.firstOrNull { it.id == id } ?: templateTarget()
        if (c == null) { val keep = selection; if (keep is Selection.Clip) selection = Selection.None; resetTemplates(); if (project?.clips?.any { it.id == (keep as? Selection.Clip)?.id } == true) selection = keep; return }
        val b = c.before
        // After "Whole video" the film's own colours are the template's: this clip gets the ones from before.
        val own = b?.grade ?: p.gradeBefore ?: (if (b != null) null else return)
        lastGradeUndoAt = 0L
        commit(p.copy(clips = p.clips.map { x -> if (x.id != c.id) x else if (b != null) x.copy(grade = own, transform = b.transform, keyframes = b.keyframes, speed = b.speed, before = null) else x.copy(grade = own) }))
    }

    /** "None" under Auto Grade: every clip's colours as they were. */
    fun clearAutoGrade() {
        val p = project ?: return
        lastGradeUndoAt = 0L
        commit(p.copy(clips = p.clips.map { c ->
            val b = c.before
            if (b == null) c.copy(grade = null) else c.copy(grade = b.grade, before = if (b.transform == c.transform && b.keyframes == c.keyframes && b.speed == c.speed) null else b)
        }, grade = p.gradeBefore ?: GradeParams(inputLut = p.grade.inputLut, masks = p.grade.masks), gradeBefore = null, autoGenre = null), rebuild = false)
        syncHolder(project ?: return)
        redraw()
    }

    /** Remembers how the clips are now, before a template goes on them. */
    private fun marked(p: Project, targetId: String?): Project = p.copy(
        clips = p.clips.map { c -> if ((targetId == null || c.id == targetId) && c.before == null) c.copy(before = beforeOf(c)) else c },
        gradeBefore = if (targetId == null) p.gradeBefore ?: p.grade else p.gradeBefore)
    private fun beforeOf(c: VideoClip) = com.cineforge.app.model.ClipBefore(c.grade, c.transform, c.keyframes, c.speed)

    fun resetAll() = eachGrade(reset = true, dropCube = true) { GradeParams(inputLut = it.inputLut) }

    // ---------------------------------------------------------------- keyframes

    /** Half a frame of the clip, in source µs: two keys closer than this are the same key. */
    private fun keyTolerance(c: VideoClip): Long = (500_000f / c.fps.coerceIn(1f, 240f)).toLong().coerceAtLeast(2_000L)

    /** Source time under the playhead for clip [c] (clamped to the clip). */
    fun playheadSourceUs(c: VideoClip): Long {
        val p = project ?: return 0L
        val start = p.startMsOf(c.id) ?: return c.startMs * 1000L
        return c.sourceUsAt(positionMs - start)
    }

    /** True when the playhead is over clip [c]. */
    fun playheadInside(c: VideoClip): Boolean {
        val p = project ?: return false
        val start = p.startMsOf(c.id) ?: return false
        val local = positionMs - start
        return local >= 0 && local <= c.lengthMs
    }

    /**
     * Applies an edit to a parameter set that may be keyframed: every animated channel whose value
     * changed gets a key at the playhead, and the static values keep their old value for those
     * channels. Returns the new static set and the clip's new tracks.
     */
    private fun <T> writeAnimated(
        edited: T, shown: T, base: T, clip: VideoClip, lookup: (String) -> Channel<T>?,
    ): Pair<T, List<KeyTrack>> {
        val t = playheadSourceUs(clip)
        val tol = keyTolerance(clip)
        var newBase = edited
        val tracks = clip.keyframes.map { tr ->
            val ch = lookup(tr.id)
            if (ch == null || tr.keys.isEmpty()) return@map tr
            newBase = ch.set(newBase, ch.get(base))
            val nv = ch.get(edited)
            if (nv != ch.get(shown)) tr.withKey(t, nv, tol) else tr
        }
        return newBase to tracks
    }

    /** UI state of one keyframe button. */
    data class KeyUi(val animated: Boolean, val onKey: Boolean, val hasPrev: Boolean, val hasNext: Boolean, val ease: Int)

    private fun keyClip(trackId: String): VideoClip? = if (isTransformTrack(trackId)) selectedClip else gradeClip

    fun keyUi(trackId: String): KeyUi {
        val c = keyClip(trackId) ?: return KeyUi(false, false, false, false, Ease.SMOOTH)
        val tr = c.track(trackId) ?: return KeyUi(false, false, false, false, Ease.SMOOTH)
        val t = playheadSourceUs(c)
        val tol = keyTolerance(c)
        val i = tr.keyIndexAt(t, tol)
        val lo = c.startMs * 1000L - tol
        val hi = c.sourceUsAt(c.lengthMs) + tol
        return KeyUi(
            animated = true,
            onKey = i >= 0 && playheadInside(c),
            hasPrev = tr.keys.any { it.tUs < t - tol && it.tUs >= lo },
            hasNext = tr.keys.any { it.tUs > t + tol && it.tUs <= hi },
            ease = if (i >= 0) tr.keys[i].ease else Ease.SMOOTH,
        )
    }

    /** Current (evaluated) value of a channel on its clip. */
    private fun currentValue(c: VideoClip, trackId: String): Float? =
        if (isTransformTrack(trackId)) TRANSFORM_CHANNELS[trackId]?.get(transformOf(c))
        else gradeChannel(trackId)?.get(params)

    /** ◆: adds a key at the playhead, or removes the key that is there. */
    fun toggleKey(vararg trackIds: String) {
        val p = project ?: return
        val c: VideoClip = keyClip(trackIds.first()) ?: run {
            // Nothing selected: key the clip under the playhead.
            val i = p.clipIndexAt(positionMs)
            if (i < 0) return
            selection = Selection.Clip(p.clips[i].id)
            p.clips[i]
        }
        if (!playheadInside(c)) {
            message = "Move the playhead over the clip to set a keyframe"
            return
        }
        val t = playheadSourceUs(c)
        val tol = keyTolerance(c)
        val on = trackIds.any { id -> c.track(id)?.keyIndexAt(t, tol)?.let { it >= 0 } == true }
        // Grade keys need the clip to have its own grade (it starts as a copy of the project grade).
        var grade: GradeParams? = c.grade ?: if (trackIds.any { !isTransformTrack(it) }) inheritedGrade(c) else null
        var transform = c.transform
        var tracks = c.keyframes
        for (id in trackIds) {
            val v = currentValue(c, id) ?: continue
            val tr = tracks.firstOrNull { it.id == id } ?: KeyTrack(id)
            val at = tr.keyIndexAt(t, tol)
            val nt = if (on) tr.copy(keys = tr.keys.filterIndexed { i, _ -> i != at }) else tr.withKey(t, v, tol)
            if (nt.keys.isEmpty()) {
                // Last key removed: the value stays where it is now, as a static value.
                if (isTransformTrack(id)) TRANSFORM_CHANNELS[id]?.let { transform = it.set(transform, v) }
                else gradeChannel(id)?.let { ch -> grade = ch.set(grade ?: inheritedGrade(c), v) }
                tracks = tracks.filterNot { it.id == id }
            } else {
                tracks = if (tracks.any { it.id == id }) tracks.map { if (it.id == id) nt else it } else tracks + nt
            }
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(grade = grade, transform = transform, keyframes = tracks))
    }

    /** Removes the keyframe tracks [ids] from the edited clip without changing static values (for Reset). */
    fun dropKeys(ids: List<String>) {
        val c = gradeClip ?: return
        if (c.keyframes.none { it.id in ids }) return
        val p = project ?: return
        val next = p.mapClip(c.id) { it.copy(keyframes = it.keyframes.filterNot { tr -> tr.id in ids }) }
        commit(next, rebuild = false)
        lastGradeUndoAt = System.currentTimeMillis()
        syncHolder(next)
    }

    /** Changes the easing of the key(s) at the playhead on [trackIds]. */
    fun setKeyEase(ease: Int, vararg trackIds: String) {
        val c = keyClip(trackIds.first()) ?: return
        val t = playheadSourceUs(c)
        val tol = keyTolerance(c)
        val tracks = c.keyframes.map { tr ->
            if (tr.id !in trackIds) tr
            else tr.copy(keys = tr.keys.map { k -> if (kotlin.math.abs(k.tUs - t) <= tol) k.copy(ease = ease) else k })
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks))
    }

    /** Removes every keyframe of [trackIds] on the clip, keeping the values shown now. */
    fun clearKeys(vararg trackIds: String) {
        val p = project ?: return
        val c = keyClip(trackIds.first()) ?: return
        var grade: GradeParams? = c.grade
        var transform = c.transform
        for (id in trackIds) {
            val v = currentValue(c, id) ?: continue
            if (isTransformTrack(id)) TRANSFORM_CHANNELS[id]?.let { transform = it.set(transform, v) }
            else gradeChannel(id)?.let { ch -> grade = ch.set(grade ?: inheritedGrade(c), v) }
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(grade = grade, transform = transform, keyframes = c.keyframes.filterNot { it.id in trackIds }))
    }

    /**
     * Moves the playhead to the previous ([dir] < 0) or next key on the clip. [trackIds] empty =
     * any keyframe of the clip.
     */
    fun jumpKey(dir: Int, vararg trackIds: String) {
        val p = project ?: return
        val c = (if (trackIds.isNotEmpty()) keyClip(trackIds.first()) else selectedClip) ?: return
        val st = p.startMsOf(c.id) ?: return
        val t = playheadSourceUs(c)
        val tol = keyTolerance(c)
        val lo = c.startMs * 1000L
        val hi = c.sourceUsAt(c.lengthMs)
        val times = c.keyframes.filter { trackIds.isEmpty() || it.id in trackIds }
            .flatMap { tr -> tr.keys.map { it.tUs } }
            .filter { it in (lo - tol)..(hi + tol) }
        val target = if (dir < 0) times.filter { it < t - tol }.maxOrNull() else times.filter { it > t + tol }.minOrNull()
        if (target == null) return
        pause()
        seek(st + c.localMsOf(target).safeIn(0L, c.lengthMs))
    }

    /** Every keyframe time of the selected clip as timeline ms (for the timeline markers). */
    fun keyTimesOnTimeline(c: VideoClip, startMs: Long): List<Long> =
        c.keyframes.flatMap { tr -> tr.keys.map { it.tUs } }.distinct()
            .map { startMs + c.localMsOf(it) }
            .filter { it >= startMs && it <= startMs + c.lengthMs }

    private fun commitClip(c: VideoClip) {
        val p = project ?: return
        val next = p.mapClip(c.id) { c }
        commit(next, rebuild = false)
        syncHolder(next)
        redraw()
    }

    // ---- keyframe lanes

    /** Display name of a track: "Exposure", "Scale", "Mask 2 · Feather". */
    fun trackLabel(c: VideoClip, id: String): String {
        if (isTransformTrack(id)) return TRANSFORM_CHANNELS[id]?.label ?: id
        parseMaskTrack(id)?.let { (mid, f) ->
            val masks = (c.grade ?: project?.grade)?.masks.orEmpty()
            val n = masks.indexOfFirst { it.id == mid }
            return "Mask ${if (n >= 0) n + 1 else "?"} · ${maskFieldLabel(f)}"
        }
        return GRADE_CHANNELS[id]?.label ?: id
    }

    /** The clip's animated tracks in lane order: transform, grade, masks. */
    fun lanes(c: VideoClip): List<KeyTrack> {
        val live = c.keyframes.filter { it.keys.isNotEmpty() }
        val gradeOrder = GRADE_CHANNELS.keys.toList()
        return live.filter { isTransformTrack(it.id) }.sortedBy { TRANSFORM_CHANNELS.keys.indexOf(it.id) } +
            live.filter { !isTransformTrack(it.id) && !isMaskTrack(it.id) }.sortedBy { gradeOrder.indexOf(it.id) } +
            live.filter { isMaskTrack(it.id) }.sortedBy { it.id }
    }

    /** Moves the key at [fromUs] on [trackId] to [toUs] (kept between its neighbours). Returns where it landed. */
    fun moveKey(c: VideoClip, trackId: String, fromUs: Long, toUs: Long): Long {
        val tr = c.keyframes.firstOrNull { it.id == trackId } ?: return fromUs
        val i = tr.keys.indexOfFirst { it.tUs == fromUs }
        if (i < 0) return fromUs
        val tol = keyTolerance(c)
        val lo = (tr.keys.getOrNull(i - 1)?.tUs?.plus(2 * tol)) ?: c.startMs * 1000L
        val hi = (tr.keys.getOrNull(i + 1)?.tUs?.minus(2 * tol)) ?: c.sourceUsAt(c.lengthMs)
        if (lo > hi) return fromUs
        val t = toUs.safeIn(lo, hi)
        if (t == fromUs) return fromUs
        val nt = tr.copy(keys = tr.keys.mapIndexed { j, k -> if (j == i) k.copy(tUs = t) else k })
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val p = project ?: return fromUs
        val next = p.mapClip(c.id) { it.copy(keyframes = it.keyframes.map { k -> if (k.id == trackId) nt else k }) }
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(next)
        redraw()
        return t
    }

    /**
     * Graph editor: moves one key in time and value together (kept between its neighbours).
     * Returns where it landed in time.
     */
    fun editKey(c: VideoClip, trackId: String, fromUs: Long, toUs: Long, v: Float): Long {
        val tr = c.keyframes.firstOrNull { it.id == trackId } ?: return fromUs
        val i = tr.keys.indexOfFirst { it.tUs == fromUs }
        if (i < 0) return fromUs
        val tol = keyTolerance(c)
        val lo = (tr.keys.getOrNull(i - 1)?.tUs?.plus(2 * tol)) ?: c.startMs * 1000L
        val hi = (tr.keys.getOrNull(i + 1)?.tUs?.minus(2 * tol)) ?: c.sourceUsAt(c.lengthMs)
        val t = if (lo > hi) fromUs else toUs.safeIn(lo, hi)
        val nt = tr.copy(keys = tr.keys.mapIndexed { j, k -> if (j == i) k.copy(tUs = t, v = v) else k })
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val p = project ?: return fromUs
        val next = p.mapClip(c.id) { it.copy(keyframes = it.keyframes.map { k -> if (k.id == trackId) nt else k }) }
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(next)
        redraw()
        return t
    }

    /** Graph editor: live Bézier handles of one key (no undo spam while dragging). */
    fun setKeyHandlesLive(c: VideoClip, trackId: String, tUs: Long, h: FloatArray) {
        val p = project ?: return
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val next = p.mapClip(c.id) { cl -> cl.copy(keyframes = cl.keyframes.map { tr ->
            if (tr.id != trackId) tr else tr.copy(keys = tr.keys.map { k -> if (k.tUs != tUs) k else k.copy(ease = Ease.CUSTOM, x1 = h[0], y1 = h[1], x2 = h[2], y2 = h[3]) })
        }) }
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(next)
        redraw()
    }

    /** Sets the easing (and custom Bézier handles) of one key. */
    fun setKeyCurve(c: VideoClip, trackId: String, tUs: Long, ease: Int, handles: FloatArray? = null) {
        val tracks = c.keyframes.map { tr ->
            if (tr.id != trackId) tr
            else tr.copy(keys = tr.keys.map { k ->
                if (k.tUs != tUs) k
                else if (handles != null) k.copy(ease = ease, x1 = handles[0], y1 = handles[1], x2 = handles[2], y2 = handles[3])
                else k.copy(ease = ease)
            })
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks))
    }

    /** Applies one key's curve to every key of the track. */
    fun applyCurveToTrack(c: VideoClip, trackId: String, from: Keyframe) {
        val tracks = c.keyframes.map { tr ->
            if (tr.id != trackId) tr
            else tr.copy(keys = tr.keys.map { it.copy(ease = from.ease, x1 = from.x1, y1 = from.y1, x2 = from.x2, y2 = from.y2) })
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks))
    }

    /** Custom curve on the key(s) at the playhead. */
    fun setKeyCurveAtPlayhead(handles: FloatArray, vararg trackIds: String) {
        val c = keyClip(trackIds.first()) ?: return
        val t = playheadSourceUs(c)
        val tol = keyTolerance(c)
        val tracks = c.keyframes.map { tr ->
            if (tr.id !in trackIds) tr
            else tr.copy(keys = tr.keys.map { k ->
                if (kotlin.math.abs(k.tUs - t) > tol) k
                else k.copy(ease = Ease.CUSTOM, x1 = handles[0], y1 = handles[1], x2 = handles[2], y2 = handles[3])
            })
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks))
    }

    /** The key at the playhead on [trackId] (for the curve editor), or null. */
    fun keyAtPlayhead(trackId: String): Keyframe? {
        val c = keyClip(trackId) ?: return null
        val tr = c.track(trackId) ?: return null
        val i = tr.keyIndexAt(playheadSourceUs(c), keyTolerance(c))
        return tr.keys.getOrNull(i)
    }

    /** Deletes one key; when it was the last one, its value stays as the static value. */
    fun deleteKey(c: VideoClip, trackId: String, tUs: Long) {
        val p = project ?: return
        val tr = c.keyframes.firstOrNull { it.id == trackId } ?: return
        val left = tr.keys.filterNot { it.tUs == tUs }
        var grade = c.grade
        var transform = c.transform
        val tracks = if (left.isEmpty()) {
            val v = tr.keys.firstOrNull()?.v ?: 0f
            if (isTransformTrack(trackId)) TRANSFORM_CHANNELS[trackId]?.let { transform = it.set(transform, v) }
            else gradeChannel(trackId)?.let { ch -> grade = ch.set(grade ?: inheritedGrade(c), v) }
            c.keyframes.filterNot { it.id == trackId }
        } else c.keyframes.map { if (it.id == trackId) it.copy(keys = left) else it }
        lastGradeUndoAt = 0L
        commitClip(c.copy(grade = grade, transform = transform, keyframes = tracks))
    }

    /** Moves the playhead to source time [tUs] of clip [c]. */
    fun seekSource(c: VideoClip, tUs: Long) {
        val p = project ?: return
        val st = p.startMsOf(c.id) ?: return
        pause()
        seek(st + c.localMsOf(tUs).safeIn(0L, c.lengthMs))
    }

    /** A track's value at source time [tUs] (for lane value read-outs). */
    fun trackValue(trackId: String, tr: KeyTrack, tUs: Long): Float {
        val interp = if (isTransformTrack(trackId)) TRANSFORM_CHANNELS[trackId]?.interp else gradeChannel(trackId)?.interp
        return tr.valueAt(tUs, interp ?: com.cineforge.app.engine.Interp.LINEAR)
    }

    // ---------------------------------------------------------------- transform (Ken Burns)

    /** A clip's transform at the playhead, keyframes applied. */
    fun transformOf(c: VideoClip): ClipTransform {
        val live = c.keyframes.filter { isTransformTrack(it.id) && it.keys.isNotEmpty() }
        if (live.isEmpty()) return c.transform
        return animate(c.transform, live, playheadSourceUs(c)) { TRANSFORM_CHANNELS[it] }
    }

    /** Edits the selected clip's transform (keyframed channels get a key at the playhead). */
    fun updateTransform(t: ClipTransform) {
        val c = selectedClip ?: return
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val (base, tracks) = writeAnimated(t, transformOf(c), c.transform, c) { TRANSFORM_CHANNELS[it] }
        val p = project ?: return
        val next = p.mapClip(c.id) { it.copy(transform = base, keyframes = tracks) }
        commit(next, rebuild = false, undoable = pushUndo)
        syncHolder(next)
        redraw()
    }

    /** Scale at which clip [c] fills the movie frame (no bars). */
    fun fillScale(c: VideoClip): Float {
        val p = project ?: return 1f
        if (c.width <= 0 || c.height <= 0) return 1f
        val (w, h) = CompositionFactory.canvasSize(p.aspect, 1080)
        val (pw, ph) = com.cineforge.app.engine.Geometry.pictureSize(transformOf(c), c.width.toFloat(), c.height.toFloat())
        val sx = w.toFloat() / pw
        val sy = h.toFloat() / ph
        return kotlin.math.max(sx, sy) / kotlin.math.min(sx, sy)
    }

    /**
     * One-tap Ken Burns: a slow, smooth push-in with a gentle drift across the whole clip, starting
     * from "fill the frame". Replaces the clip's position / scale keys.
     */
    fun kenBurns(zoomIn: Boolean = true) {
        val c = selectedClip ?: return
        val fill = fillScale(c)
        val a = c.sourceUsAt(0)
        val b = c.sourceUsAt(c.lengthMs)
        val s0 = if (zoomIn) fill else fill * 1.18f
        val s1 = if (zoomIn) fill * 1.18f else fill
        val dx = if (c.id.hashCode() % 2 == 0) 0.025f else -0.025f
        fun track(id: String, v0: Float, v1: Float) =
            KeyTrack(id, listOf(Keyframe(a, v0, Ease.SMOOTH), Keyframe(b, v1, Ease.SMOOTH)))
        val tracks = c.keyframes.filterNot { it.id in setOf("tx.x", "tx.y", "tx.scale") } +
            track("tx.scale", s0, s1) + track("tx.x", -dx, dx) + track("tx.y", 0.012f, -0.012f)
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks))
        message = "Ken Burns added: keys at the start and end of the clip"
    }

    // ---------------------------------------------------------------- cinematic compositions

    /** Framing guides drawn over the preview (never exported). */
    var guide by mutableStateOf(com.cineforge.app.ui.Guide.NONE)
    var frameLine by mutableStateOf(0f)
    var spiralTurn by mutableStateOf(0)
    var safeAreas by mutableStateOf(false)
    var reframing by mutableStateOf(false)
        private set

    /**
     * Auto-reframe: finds the subject in the frame under the playhead (a face, else the most
     * salient region) and sets a cinematic framing / camera move on the clip's transform.
     */
    fun reframe(kind: com.cineforge.app.ui.Reframe) {
        val c = selectedClip ?: return
        val p = project ?: return
        if (kind == com.cineforge.app.ui.Reframe.RESET) { resetTransform(); return }
        if (reframing) return
        pause()
        val srcUs = if (playheadInside(c)) playheadSourceUs(c) else c.sourceUsAt(c.lengthMs / 2)
        reframing = true
        viewModelScope.launch {
            val subj = withContext(Dispatchers.Default) {
                runCatching { com.cineforge.app.engine.SubjectFinder.find(ctx, Uri.parse(c.uri), c.isImage, srcUs) }.getOrNull()
            }
            reframing = false
            val now = selectedClip?.takeIf { it.id == c.id } ?: return@launch
            val t0 = transformOf(now)
            val (sw, sh) = sourceSize(now)
            val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
            // Where the subject sits in the frame with no move applied (fit, geometry kept).
            val base = t0.geometryOnly()
            val sqw = sw * base.squeeze.coerceIn(1f, 2.5f)
            val m0 = com.cineforge.app.engine.TransformMapping.of(base, sqw, sh, cw.toFloat(), ch.toFloat())
            val su = subj?.x ?: 0.5f
            val sv = subj?.y ?: 0.45f
            val o = m0.toOutput((su * sqw).toDouble(), (sv * sh).toDouble())
            val fx = (o[0] / cw).toFloat().takeIf { it.isFinite() } ?: 0.5f
            val fy = (o[1] / ch).toFloat().takeIf { it.isFinite() } ?: 0.5f
            val (pw, ph) = Geometry.pictureSize(base, sw, sh)
            val fit = kotlin.math.min(cw / pw, ch / ph)
            val wf = pw * fit / cw
            val hf = ph * fit / ch
            val fill = kotlin.math.max(1f / wf, 1f / hf)
            fun place(zoom: Float, tx: Float, ty: Float, rot: Float = 0f): ClipTransform {
                val k = fill * zoom
                val x = tx - 0.5f - (fx - 0.5f) * k
                val y = ty - 0.5f - (fy - 0.5f) * k
                val lx = ((wf * k - 1f) / 2f).coerceAtLeast(0f)
                val ly = ((hf * k - 1f) / 2f).coerceAtLeast(0f)
                return base.copy(x = x.safeIn(-lx, lx), y = y.safeIn(-ly, ly), scale = k, rotation = rot, opacity = t0.opacity)
            }
            val a = now.sourceUsAt(0)
            val b = now.sourceUsAt(now.lengthMs)
            fun keyed(t1: ClipTransform, t2: ClipTransform) {
                fun track(id: String, v0: Float, v1: Float) = KeyTrack(id, listOf(Keyframe(a, v0, Ease.SMOOTH), Keyframe(b, v1, Ease.SMOOTH)))
                val tracks = now.keyframes.filterNot { it.id in setOf("tx.x", "tx.y", "tx.scale", "tx.rot") } +
                    track("tx.scale", t1.scale, t2.scale) + track("tx.x", t1.x, t2.x) + track("tx.y", t1.y, t2.y)
                lastGradeUndoAt = 0L
                commitClip(now.copy(transform = t1, keyframes = tracks))
            }
            fun still(t: ClipTransform) {
                lastGradeUndoAt = 0L
                commitClip(now.copy(transform = t, keyframes = now.keyframes.filterNot { it.id in setOf("tx.x", "tx.y", "tx.scale", "tx.rot") }))
            }
            val third = 1f / 3f
            // Camera angles: zoom so the head is a set share of the frame height (medium ≈ 1/4.5,
            // close-up ≈ 1/2.6, extreme ≈ 3/4), placed on the upper third like a real framing.
            val headFrac = (subj?.h ?: 0.12f) * hf * fill
            fun angle(target: Float, minZ: Float, maxZ: Float) = (target / headFrac.coerceAtLeast(0.01f)).safeIn(minZ, maxZ)
            when (kind) {
                com.cineforge.app.ui.Reframe.MEDIUM -> still(place(angle(0.22f, 1.15f, 3f), 0.5f, 0.3f))
                com.cineforge.app.ui.Reframe.CLOSE -> still(place(angle(0.4f, 1.5f, 4.5f), 0.5f, 0.38f))
                com.cineforge.app.ui.Reframe.EXTREME -> still(place(angle(0.75f, 2.4f, 6f), 0.5f, 0.46f))
                com.cineforge.app.ui.Reframe.BEHIND -> {
                    // Keep you on the side you're already on, with open space in front of you.
                    val side = if (fx >= 0.5f) 1f - third else third
                    still(place(angle(0.3f, 1.3f, 3.5f), side, 0.34f))
                }
                com.cineforge.app.ui.Reframe.PUNCH -> still(place(1.25f, 0.5f, 0.45f))
                com.cineforge.app.ui.Reframe.THIRDS_L -> still(place(1.2f, third, 0.42f))
                com.cineforge.app.ui.Reframe.THIRDS_R -> still(place(1.2f, 1f - third, 0.42f))
                com.cineforge.app.ui.Reframe.HEADROOM -> still(place(1.15f, 0.5f, third))
                com.cineforge.app.ui.Reframe.DUTCH -> {
                    val th = Math.toRadians(7.0)
                    val asp = cw.toFloat() / ch
                    val cover = (kotlin.math.cos(th) + kotlin.math.sin(th) * kotlin.math.max(asp, 1f / asp)).toFloat()
                    still(place(cover * 1.02f, 0.5f, 0.45f, 7f))
                }
                com.cineforge.app.ui.Reframe.PUSH_IN -> keyed(place(1.0f, fx.coerceIn(0.3f, 0.7f), fy.coerceIn(0.3f, 0.7f)), place(1.22f, 0.5f, 0.45f))
                com.cineforge.app.ui.Reframe.PULL_OUT -> keyed(place(1.25f, 0.5f, 0.45f), place(1.0f, fx.coerceIn(0.3f, 0.7f), fy.coerceIn(0.3f, 0.7f)))
                com.cineforge.app.ui.Reframe.PAN -> keyed(place(1.22f, 0.62f, 0.45f), place(1.22f, 0.38f, 0.45f))
                com.cineforge.app.ui.Reframe.RESET -> Unit
            }
            message = when {
                subj == null -> "Reframed around the centre (no clear subject found)"
                subj.kind == "face" -> "Reframed around the face"
                subj.kind == "person" -> "Framed on you (found by body shape — works from behind and the side)"
                else -> "Reframed around the subject"
            }
        }
    }

    /**
     * Cinematic template: grades the whole film (keeping clips' own Log conversions), sets the
     * frame lines, puts a transition on every cut, paces the clips and adds camera moves.
     */
    /** The main-track clip a template goes on: the selected one, else the one under the playhead. */
    fun templateTarget(): VideoClip? {
        val p = project ?: return null
        selectedClip?.let { c -> if (p.clips.any { it.id == c.id }) return c }
        return p.clips.firstOrNull { playheadInside(it) } ?: p.clips.lastOrNull()
    }

    /** The template just applied, kept so its effects can be fine-tuned afterwards. */
    class AppliedTemplate(
        val template: com.cineforge.app.ui.Template,
        val keepColours: Boolean,
        val targetId: String?,
        val base: Project,
        val tweak: TemplateTweak,
    )

    /** Everything the user can retune after applying a template. */
    data class TemplateTweak(
        val colour: Float,       // look strength 0..1
        val glow: Float,
        val halation: Float,
        val mist: Float,
        val vignette: Float,
        val grain: Float,
        val motion: Float,       // camera-move amount, 1 = template default, 0 = none
        val speed: Float,
        val transitionType: String?,  // null = template's own
        val transitionMs: Long,       // 0 = template's own
        val bars: Boolean,
    )

    /**
     * Applies a template to one clip (the selected / playhead clip) or the whole video.
     * Never trims footage, so the video stays exactly where it is.
     */
    fun applyTemplate(t: com.cineforge.app.ui.Template, keepColours: Boolean = false, cinemaBars: Boolean = false, wholeVideo: Boolean = false) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add clips first"; return }
        val target = if (wholeVideo) null else (templateTarget() ?: return)
        val g = t.grade
        val tweak = TemplateTweak(
            colour = if (keepColours) 0f else g.lutAmount, glow = g.bloom, halation = g.halation, mist = g.mist,
            vignette = g.vignette, grain = g.grain, motion = 1f, speed = t.speed,
            // No transitions unless the user picks one in Adjust.
            transitionType = "none", transitionMs = 0L, bars = cinemaBars || t.category == "Anamorphic" || (t.category == com.cineforge.app.ui.HOLLYWOOD && t.grade.bars > 0f),
        )
        lastGradeUndoAt = 0L
        val p1 = marked(p, target?.id)
        commit(buildTemplate(p1, t, keepColours, target?.id, tweak))
        appliedTemplate = AppliedTemplate(t, keepColours, target?.id, p1, tweak)
        if (t.grade.anamorphic > 0f) placeFlareOnBrightest(quiet = true)
        // Play it straight away from the start of the clip, so the moves are seen, not imagined.
        val startMs = if (target != null) project?.startMsOf(target.id) ?: 0L else 0L
        viewModelScope.launch { delay(350); seek(startMs); if (!player.isPlaying) player.play() }
        val fx = with(com.cineforge.app.ui.TemplateFx) { t.effects() }.ifEmpty { "colour" }
        message = (if (target != null) "${t.name} on this clip" else "${t.name} on the whole video") + "\n$fx\n" +
            "Fine-tune it under Adjust in the Templates panel."
    }

    /** Re-applies the last template with new settings (one undo still goes back to before it). */
    fun tuneTemplate(tweak: TemplateTweak) {
        val a = appliedTemplate ?: return
        val cur = project ?: return
        // Only while nothing else was edited since (otherwise we'd wipe those edits).
        if (cur.clips.map { it.id } != a.base.clips.map { it.id }) { appliedTemplate = null; return }
        appliedTemplate = AppliedTemplate(a.template, a.keepColours, a.targetId, a.base, tweak)
        commit(buildTemplate(a.base, a.template, a.keepColours, a.targetId, tweak), undoable = false)
    }

    fun closeTemplateTuning() { appliedTemplate = null }

    /**
     * Puts the anamorphic flare on the brightest light of the clip under the playhead (from its
     * filmstrip thumbnail at that moment) and turns the flare on if it was off.
     */
    fun placeFlareOnBrightest(quiet: Boolean = false) {
        val p = project ?: return
        val c = p.clips.firstOrNull { playheadInside(it) } ?: p.clips.firstOrNull() ?: return
        val strip = thumbs[c.uri]
        val bmp = strip?.let { list ->
            val start = p.startMsOf(c.id) ?: 0L
            val f = ((positionMs - start).toFloat() / c.lengthMs.coerceAtLeast(1)).coerceIn(0f, 1f)
            list[(f * (list.size - 1)).toInt().safeIn(0, list.lastIndex)]
        }?.asAndroidBitmap()
        var bx = 0.25f; var by = 0.35f
        if (bmp != null) {
            // Brightest 8x8 block of a 32x18 grid (a light, not one hot pixel).
            val gw = 32; val gh = 18
            val small = android.graphics.Bitmap.createScaledBitmap(bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false), gw, gh, true)
            var best = -1f
            for (y in 0 until gh) for (x in 0 until gw) {
                var sum = 0f
                for (yy in maxOf(0, y - 1)..minOf(gh - 1, y + 1)) for (xx in maxOf(0, x - 1)..minOf(gw - 1, x + 1)) {
                    val px = small.getPixel(xx, yy)
                    sum += 0.2126f * ((px shr 16) and 255) + 0.7152f * ((px shr 8) and 255) + 0.0722f * (px and 255)
                }
                // Prefer the upper part of the frame slightly (sun / lamps sit high more often than not).
                val score = sum * (1f - 0.15f * y / gh)
                if (score > best) { best = score; bx = (x + 0.5f) / gw; by = (y + 0.5f) / gh }
            }
        }
        val g = params
        update(g.copy(flareX = bx, flareY = by, anamorphic = if (g.anamorphic > 0.01f) g.anamorphic else 0.7f))
        if (!quiet) message = "Flare placed on the brightest light. Fine-tune with Flare left ↔ right / up ↕ down."
    }

    /**
     * Opening / interval shots animate the start of the clip under the playhead (or selected),
     * ending shots its end. Keys outside the shot's window are kept; inside it they're replaced,
     * and the shot lands exactly on the clip's own value so nothing jumps.
     */
    fun applyShot(s: com.cineforge.app.ui.Shot) {
        val p = project ?: return
        val c = templateTarget() ?: run { message = "Add clips first"; return }
        val len = c.lengthMs
        val win = kotlin.math.min((s.seconds * 1000).toLong(), (len * 0.9).toLong()).coerceAtLeast(300L)
        val ending = s.kind == com.cineforge.app.ui.ShotKind.ENDING
        val l0 = if (ending) len - win else 0L
        val us0 = c.sourceUsAt(l0); val us1 = c.sourceUsAt(l0 + win)
        val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
        val frameAspect = cw.toFloat() / ch
        val fill = fillScale(c)
        val grade = c.grade ?: p.grade
        var tracks = c.keyframes
        for ((id, keys) in s.keys.groupBy { it.id }) {
            val tx = isTransformTrack(id)
            val chan = if (tx) null else gradeChannel(id)
            val existing = tracks.firstOrNull { it.id == id && it.keys.isNotEmpty() }
            fun baseAt(us: Long): Float = existing?.valueAt(us, (if (tx) TRANSFORM_CHANNELS[id]?.interp else chan?.interp) ?: com.cineforge.app.engine.Interp.LINEAR)
                ?: if (tx) (TRANSFORM_CHANNELS[id]?.get?.invoke(c.transform) ?: 0f) else (chan?.get?.invoke(grade) ?: 0f)
            val kept = existing?.keys?.filter { it.tUs < us0 || it.tUs > us1 } ?: emptyList()
            val added = keys.map { k ->
                val us = us0 + ((us1 - us0) * k.at).toLong()
                Keyframe(us, k.value(baseAt(us), fill, frameAspect), Ease.SMOOTH)
            }
            // Hold the clip's own value right outside the window, so the rest of the clip is unchanged.
            val anchors = buildList {
                if (keys.none { it.at <= 0f } && us0 > c.sourceUsAt(0)) add(Keyframe(us0, baseAt(us0), Ease.SMOOTH))
                // Bars hold their last state (a reveal stays open to scope); other channels return to the clip.
                if (id != "bars" && keys.none { it.at >= 1f } && us1 < c.sourceUsAt(len)) add(Keyframe(us1, baseAt(us1), Ease.SMOOTH))
            }
            val all = (kept + added + anchors).sortedBy { it.tUs }.distinctBy { it.tUs }
            tracks = tracks.filterNot { it.id == id } + KeyTrack(id, all)
        }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = tracks, before = c.before ?: beforeOf(c)))
        selection = Selection.Clip(c.id)
        val from = ((p.startMsOf(c.id) ?: 0L) + l0 - if (ending) 1000L else 0L).coerceAtLeast(0L)
        viewModelScope.launch { delay(350); seek(from); if (!player.isPlaying) player.play() }
        message = "${s.name} on ${if (ending) "the end" else "the start"} of this clip. Undo to remove."
    }

    private fun buildTemplate(p: Project, t: com.cineforge.app.ui.Template, keepColours: Boolean, targetId: String?, k: TemplateTweak): Project {
        val look = t.grade
        fun lookOnto(g: GradeParams) = (if (keepColours && k.colour <= 0f) g else g.copy(
            lutId = look.lutId, lutAmount = k.colour, look = look.look, lookAmount = look.lookAmount * k.colour,
            grainSize = look.grainSize, fade = look.fade, contrast = look.contrast, sharpen = look.sharpen, clarity = look.clarity,
            // Hollywood scenes also shape exposure and colour (scaled by the look strength).
            exposure = look.exposure * k.colour, highlights = look.highlights * k.colour,
            temperature = look.temperature * k.colour, tint = look.tint * k.colour, saturation = look.saturation * k.colour,
            shadowHue = look.shadowHue, shadowAmt = look.shadowAmt * k.colour, highHue = look.highHue, highAmt = look.highAmt * k.colour,
            chromatic = look.chromatic, lightStreaks = look.lightStreaks, weave = look.weave, flicker = look.flicker,
        )).copy(bloom = k.glow, halation = k.halation, mist = k.mist, vignette = k.vignette, grain = k.grain,
            bars = if (k.bars) (if (look.bars > 0f) look.bars else 2.39f) else 0f,
            anamorphic = look.anamorphic, anaTint = look.anaTint)
        var i = 0
        val (cwT, chT) = CompositionFactory.canvasSize(p.aspect, 1080)
        val frameAspect = cwT.toFloat() / chT
        val m = k.motion
        val clips = p.clips.map { c ->
            if (targetId != null && c.id != targetId) return@map c
            var cc = c
            // Slow motion is an effect, not a cut: the clip keeps its in/out points.
            if (!c.isImage && k.speed != c.speed) cc = cc.copy(speed = k.speed)
            cc = if (targetId != null) cc.copy(grade = lookOnto(cc.grade ?: p.grade)) else cc.copy(grade = cc.grade?.let(::lookOnto))
            val fill = fillScale(cc)
            val len = cc.lengthMs
            // One continuous move across the whole clip (a steady push / pull / pan, like a dolly),
            // never a back-and-forth wobble.
            val beats = 1
            fun k2(id: String, v0: Float, v1: Float) = KeyTrack(id, (0..beats).map { j ->
                Keyframe(cc.sourceUsAt(len * j / beats), if (j % 2 == 0) v0 else v1, Ease.SMOOTH)
            })
            fun z(f: Float) = fill * (1f + f * m)
            val dir = if (i % 2 == 0) 1f else -1f
            val moveTracks: List<KeyTrack>? = if (m <= 0.001f) null else when (t.moves) {
                com.cineforge.app.ui.Moves.NONE -> null
                com.cineforge.app.ui.Moves.ALTERNATE -> listOf(if (i % 2 == 0) k2("tx.scale", fill, z(0.14f)) else k2("tx.scale", z(0.14f), fill))
                com.cineforge.app.ui.Moves.PUSH_IN -> listOf(k2("tx.scale", fill, z(0.15f)))
                com.cineforge.app.ui.Moves.PULL_OUT -> listOf(k2("tx.scale", z(0.15f), fill))
                com.cineforge.app.ui.Moves.PAN -> listOf(k2("tx.scale", z(0.16f), z(0.16f)), k2("tx.x", 0.065f * m * dir, -0.065f * m * dir))
                com.cineforge.app.ui.Moves.DRIFT -> listOf(k2("tx.scale", z(0.06f), z(0.13f)), k2("tx.x", -0.03f * m * dir, 0.03f * m * dir), k2("tx.y", 0.014f * m, -0.014f * m))
                com.cineforge.app.ui.Moves.HANDHELD -> {
                    // A camera operator's breathing: small, smooth, never-repeating drift in x / y / roll,
                    // slightly zoomed so the edges never show.
                    val steps = (len / 450L).toInt().coerceIn(2, 400)
                    val rnd = java.util.Random(cc.id.hashCode().toLong())
                    fun shake(id: String, amp: Float, base: Float = 0f) = KeyTrack(id, (0..steps).map { j ->
                        Keyframe(cc.sourceUsAt(len * j / steps), base + (rnd.nextFloat() * 2f - 1f) * amp, Ease.SMOOTH)
                    })
                    listOf(
                        KeyTrack("tx.scale", listOf(Keyframe(cc.sourceUsAt(0L), fill * (1f + 0.05f * m), Ease.SMOOTH), Keyframe(cc.sourceUsAt(len), fill * (1f + 0.07f * m), Ease.SMOOTH))),
                        shake("tx.x", 0.006f * m), shake("tx.y", 0.005f * m), shake("tx.rot", 0.35f * m),
                    )
                }
                com.cineforge.app.ui.Moves.DUTCH -> {
                    val deg = 4.0 * m
                    val th = Math.toRadians(deg)
                    val cover = (kotlin.math.cos(th) + kotlin.math.sin(th) * kotlin.math.max(frameAspect, 1f / frameAspect)).toFloat() * 1.02f
                    listOf(k2("tx.scale", fill * cover, fill * cover * (1f + 0.03f * m)), k2("tx.rot", deg.toFloat() * dir, deg.toFloat() * dir))
                }
            }
            val ids = setOf("tx.scale", "tx.x", "tx.y", "tx.rot")
            cc = cc.copy(keyframes = cc.keyframes.filterNot { it.id in ids } + (moveTracks ?: emptyList()))
            i++
            cc
        }
        val types = if (k.transitionType == "none") emptyList()
            else if (k.transitionType != null) listOf(Triple(k.transitionType, if (k.transitionMs > 0) k.transitionMs else 700L, 0))
            else t.transitions.map { Triple(it.first.id, if (k.transitionMs > 0) k.transitionMs else it.second, it.third) }
        fun trans(k0: Int, id: String) = types[k0 % types.size].let { Transition(clipId = id, type = it.first, durationMs = it.second, direction = it.third) }
        val transitions = if (targetId != null) {
            val idx = clips.indexOfFirst { it.id == targetId }
            val ids = listOfNotNull(clips.getOrNull(idx)?.id?.takeIf { idx > 0 }, clips.getOrNull(idx + 1)?.id)
            if (k.transitionType == "none") p.transitions
            else if (types.isEmpty()) p.transitions
            else p.transitions.filterNot { it.clipId in ids } + ids.mapIndexed { k0, id -> trans(k0, id) }
        } else if (types.isEmpty()) p.transitions else clips.drop(1).mapIndexed { k0, c -> trans(k0, c.id) }
        // Templates never touch the opening / ending transitions (those are the user's own choice).
        val intro = p.intro
        val outro = p.outro
        return p.copy(clips = clips, grade = if (targetId != null) p.grade else lookOnto(p.grade), transitions = transitions, intro = intro, outro = outro)
    }

    fun resetTransform() {
        val c = selectedClip ?: return
        lastGradeUndoAt = 0L
        // Position / scale / rotation / old crop back to defaults; the crop editor's work stays.
        commitClip(c.copy(transform = c.transform.geometryOnly(), keyframes = c.keyframes.filterNot { isTransformTrack(it.id) && it.id !in geomTracks }))
    }

    // ---------------------------------------------------------------- crop & perspective

    /** Crop editor open on this clip: the preview shows its whole warped picture. */
    var cropEditing by mutableStateOf(false)
        private set
    var autoStraightening by mutableStateOf(false)
        private set

    fun beginCropEdit() {
        val c = selectedClip ?: return
        pause()
        if (!playheadInside(c)) project?.startMsOf(c.id)?.let { seek(it + c.lengthMs / 2) }
        cropEditing = true
        holder.cropEditClipId = c.id
        redraw()
    }

    fun endCropEdit() {
        if (!cropEditing && holder.cropEditClipId == null) return
        cropEditing = false
        holder.cropEditClipId = null
        redraw()
    }

    /** Display-oriented source size of a clip (falls back to the movie frame). */
    fun sourceSize(c: VideoClip): Pair<Float, Float> {
        val (cw, ch) = CompositionFactory.canvasSize(project?.aspect ?: Project.ASPECT_16_9, 1080)
        return (if (c.width > 0) c.width else cw).toFloat() to (if (c.height > 0) c.height else ch).toFloat()
    }

    private val geomTracks = listOf("tx.str", "tx.ph", "tx.pv") + CROP_BOX_TRACKS

    /**
     * Applies an orientation change (rotate / mirror) to the clip, keyframes included: every key
     * time of the picture-geometry tracks is re-evaluated through [op], so an animated straighten
     * or crop box turns with the picture.
     */
    private fun applyGeometryOp(op: (ClipTransform) -> ClipTransform) {
        val c = selectedClip ?: return
        val live = c.keyframes.filter { it.id in geomTracks && it.keys.isNotEmpty() }
        lastGradeUndoAt = 0L
        if (live.isEmpty()) {
            commitClip(c.copy(transform = op(c.transform)))
            return
        }
        val tol = keyTolerance(c)
        val times = live.flatMap { tr -> tr.keys.map { it.tUs } }.sorted()
            .fold(mutableListOf<Long>()) { acc, t -> if (acc.isEmpty() || t - acc.last() > tol) acc.add(t); acc }
        val allTracks = c.keyframes.filter { isTransformTrack(it.id) && it.keys.isNotEmpty() }
        val values = times.map { t -> op(animate(c.transform, allTracks, t) { TRANSFORM_CHANNELS[it] }) }
        val newGeom = geomTracks.map { id ->
            val ch = TRANSFORM_CHANNELS.getValue(id)
            KeyTrack(id, times.mapIndexed { i, t ->
                val ease = live.firstNotNullOfOrNull { tr -> tr.keys.firstOrNull { kotlin.math.abs(it.tUs - t) <= tol } }
                (ease ?: Keyframe(t, 0f)).copy(tUs = t, v = ch.get(values[i]))
            })
        }
        commitClip(c.copy(transform = op(c.transform), keyframes = c.keyframes.filterNot { it.id in geomTracks } + newGeom))
    }

    fun cropRotate() = applyGeometryOp(Geometry::rotateCw)
    fun cropMirrorH() = applyGeometryOp(Geometry::mirrorX)
    fun cropMirrorV() = applyGeometryOp(Geometry::mirrorY)

    /** Locks the crop box to a shape (picture width / height; 0 = free, keeps the box). */
    fun setCropAspect(aspect: Float, free: Boolean = false) {
        val c = selectedClip ?: return
        val t = transformOf(c)
        val (w, h) = sourceSize(c)
        val (oW, oH) = Geometry.orientedSize(t, w, h)
        if (free) { updateTransform(t.copy(cropAspect = 0f)); return }
        val b = Geometry.boxForAspect(t, oW, oH, aspect)
        lastGradeUndoAt = 0L
        updateTransform(t.copy(cropAspect = aspect, cropX0 = b[0], cropY0 = b[1], cropX1 = b[2], cropY1 = b[3]))
    }

    /** Crop editor Reset: picture geometry back to the original (Ken Burns / position kept). */
    /** Nothing done in Crop yet? */
    fun cropPlain(c: VideoClip) = c.transform == c.transform.withoutGeometry() && c.keyframes.none { it.id in geomTracks }

    fun resetCrop() {
        val c = selectedClip ?: return
        lastGradeUndoAt = 0L
        commitClip(c.copy(transform = c.transform.withoutGeometry(), keyframes = c.keyframes.filterNot { it.id in geomTracks }))
    }

    /** Levels the picture (and makes verticals upright when they clearly converge) from the frame under the playhead. */
    fun autoStraighten() {
        val c = selectedClip ?: return
        if (autoStraightening) return
        if (!playheadInside(c)) { message = "Move the playhead over the clip first"; return }
        pause()
        val t = transformOf(c)
        val srcUs = playheadSourceUs(c)
        autoStraightening = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.Default) {
                runCatching { AutoStraighten.analyze(ctx, Uri.parse(c.uri), c.isImage, srcUs, t) }.getOrNull()
            }
            autoStraightening = false
            if (r == null) { message = "No clear straight lines found in this frame"; return@launch }
            val now = selectedClip?.takeIf { it.id == c.id } ?: return@launch
            lastGradeUndoAt = 0L
            updateTransform(transformOf(now).copy(straighten = r.straighten, perspV = r.perspV ?: transformOf(now).perspV))
            message = buildString {
                append("Levelled ").append("%+.1f°".format(r.straighten))
                if (r.perspV != null) append(" · verticals ").append("%+.1f°".format(r.perspV))
            }
        }
    }

    // ---- copy / paste / presets

    fun copyGrade() {
        val g = params.unbound()
        gradeClipboard = g
        prefs.edit().putString("grade_clipboard", aiJson.encodeToString(GradeParams.serializer(), g)).apply()
        message = "Grade copied from ${gradeTargetLabel.lowercase()}"
    }

    /** Pastes the copied grade onto the selected clip, or onto every clip when [toAll]. */
    fun pasteGrade(toAll: Boolean = false) {
        val g = gradeClipboard ?: return
        val p = project ?: return
        val clip = gradeClip
        val next = when {
            toAll -> p.copy(grade = g, clips = p.clips.map { it.copy(grade = null) })
            clip != null -> p.mapClip(clip.id) { it.copy(grade = g) }
            else -> p.copy(grade = g)
        }
        commit(next, rebuild = false)
        syncHolder(next)
        redraw()
    }

    /** The selected clip stops having its own grade and follows the project grade again. */
    fun clearClipGrade() {
        val p = project ?: return
        val clip = gradeClip ?: return
        if (clip.grade == null) return
        val next = p.mapClip(clip.id) { it.copy(grade = null) }
        commit(next, rebuild = false)
        syncHolder(next)
        redraw()
    }

    /** Makes the selected clip's grade the grade of every clip. */
    fun applyGradeToAll() {
        val p = project ?: return
        val g = params.unbound()
        val next = p.copy(grade = g, clips = p.clips.map { it.copy(grade = null) })
        commit(next, rebuild = false)
        syncHolder(next)
        redraw()
        message = "Grade applied to all clips"
    }

    private val presetFile: File get() = File(ctx.filesDir, "grade_presets.json")

    private fun loadPresets() {
        viewModelScope.launch {
            presets = withContext(Dispatchers.IO) {
                runCatching {
                    if (presetFile.exists()) aiJson.decodeFromString(ListSerializer(GradePreset.serializer()), presetFile.readText())
                    else emptyList()
                }.getOrDefault(emptyList())
            }
        }
    }

    private fun writePresets(list: List<GradePreset>) {
        presets = list
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { presetFile.writeText(aiJson.encodeToString(ListSerializer(GradePreset.serializer()), list)) }
        }
    }

    fun savePreset(name: String) {
        val clean = name.trim().ifEmpty { "Grade ${presets.size + 1}" }
        writePresets(presets.filterNot { it.name == clean } + GradePreset(clean, params.unbound()))
        message = "Saved preset “$clean”"
    }

    fun applyPreset(preset: GradePreset) = eachGrade { preset.grade }

    fun deletePreset(preset: GradePreset) = writePresets(presets.filterNot { it.name == preset.name && it.createdAt == preset.createdAt })

    // ---- masks

    val masks: List<Mask> get() = params.masks
    val selectedMask: Mask? get() = masks.firstOrNull { it.id == selectedMaskId }

    fun addMask(type: MaskType) {
        val g = params
        if (g.masks.size >= MAX_MASKS) {
            message = "Up to $MAX_MASKS masks per clip"
            return
        }
        val m = Mask.create(type)
        lastGradeUndoAt = 0L
        update(g.copy(masks = g.masks + m))
        selectMask(m.id)
    }

    // ---------------------------------------------------------------- AI masks & brush (photos)

    var maskAiBusy by mutableStateOf<String?>(null)
        private set
    /** Waiting for a tap on the photo to choose the object to mask. */
    var pickingObject by mutableStateOf(false)
        private set
    private var aiCache: Pair<String, com.cineforge.app.engine.AiMasks.Subjects>? = null
    private var maskGuide: Pair<String, Bitmap>? = null

    private fun maskFile(id: String, part: Boolean = false) = java.io.File(ctx.filesDir, "masks/${id}${if (part) "_p" else ""}.png")

    /** The photo at mask resolution (for AI and the brush's auto edge). */
    private fun guideBitmap(uri: String): Bitmap {
        maskGuide?.takeIf { it.first == uri }?.let { return it.second }
        val d = com.cineforge.app.engine.PhotoRenderer.decode(ctx, Uri.parse(uri), 1024)
        val b = if (d.bitmap.config == Bitmap.Config.ARGB_8888) d.bitmap else d.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        maskGuide = uri to b
        return b
    }

    private var peopleCache: Pair<String, com.cineforge.app.engine.AiMasks.Coverage>? = null

    /** People in the photo, cut out by the matting model (hair included). */
    private suspend fun peopleOf(uri: String): com.cineforge.app.engine.AiMasks.Coverage = withContext(Dispatchers.Default) {
        peopleCache?.takeIf { it.first == uri }?.second
            ?: com.cineforge.app.engine.Select.people(ctx, guideBitmap(uri)).also { peopleCache = uri to it }
    }

    /** The photo's main subject with a precise edge. */
    private suspend fun subjectOf(uri: String): com.cineforge.app.engine.AiMasks.Coverage {
        val person = peopleOf(uri)
        return withContext(Dispatchers.Default) {
            val coarse = runCatching { subjectsOf(uri).all }.onFailure { CrashLog.log("subject", it) }.getOrNull()
            com.cineforge.app.engine.Select.subject(ctx, guideBitmap(uri), coarse, person)
        }
    }

    private fun subjectsOf(uri: String): com.cineforge.app.engine.AiMasks.Subjects {
        aiCache?.takeIf { it.first == uri }?.let { return it.second }
        val r = com.cineforge.app.engine.AiMasks.subjects(ctx, guideBitmap(uri))
        aiCache = uri to r
        return r
    }

    /** AI mask on the photo: Subject, Background (inverted subject), People, Sky; Object waits for a tap. */
    fun addAiMask(type: MaskType, invert: Boolean = false, name: String? = null) {
        val p = project ?: return
        if (params.masks.size >= MAX_MASKS) { message = "Up to $MAX_MASKS masks (each can have a second part with Add / Subtract)"; return }
        if (type == MaskType.OBJECT) { pickingObject = true; return }
        if (!p.isPhoto) {
            // Videos: the mask is found again on every frame, so it follows the motion.
            val m = Mask.create(type).copy(invert = invert, name = name)
            lastGradeUndoAt = 0L
            update(params.copy(masks = params.masks + m))
            selectMask(m.id)
            flashMask(m.id)
            return
        }
        val uri = p.clips.firstOrNull()?.uri ?: return
        runAi(if (type == MaskType.AISKY) "Finding the sky…" else "Finding ${name ?: type.label.lowercase()}…") {
            val cov = when (type) {
                MaskType.PEOPLE -> peopleOf(uri)
                MaskType.AISKY -> com.cineforge.app.engine.Select.sky(ctx, guideBitmap(uri))
                else -> subjectOf(uri)
            }
            addRasterMask(Mask.create(type).copy(invert = invert, name = name), cov)
        }
    }

    /** The tap for "Object": [x], [y] in frame fractions (0..1, y down). */
    fun pickObjectAt(x: Float, y: Float) {
        pickingObject = false
        if (project?.isPhoto != true) {
            // Videos: the tapped object is outlined here and then followed through the whole clip.
            ownGradeAtPlayhead()
            pendingRackMs?.let { dur ->
                pendingRackMs = null
                val a = params.masks.firstOrNull { it.name == FOCUS_NAME }
                if (a != null) { 
                    val b = focusMask(MaskType.OBJECT, -a.sharpness).copy(name = FOCUS_NAME_2, cx = x, cy = y)
                    makeRack(a, b, dur); followObject(b.id, x, y); return
                }
            }
            val fb = pendingFocusBlur
            pendingFocusBlur = null
            val m = if (fb != null) focusMask(MaskType.OBJECT, fb).copy(cx = x, cy = y) else Mask.create(MaskType.OBJECT).copy(cx = x, cy = y)
            lastGradeUndoAt = 0L
            update(params.copy(masks = params.masks + m))
            selectMask(m.id)
            flashMask(m.id)
            followObject(m.id, x, y)
            return
        }
        val uri = project?.clips?.firstOrNull()?.uri ?: return
        runAi("Selecting the object…") {
            val cov = withContext(Dispatchers.Default) { com.cineforge.app.engine.Select.tap(ctx, guideBitmap(uri), x, y) }
                ?: run { message = "No object found there. Try tapping right on it."; return@runAi }
            val fb = pendingFocusBlur
            pendingFocusBlur = null
            addRasterMask(if (fb != null) focusMask(MaskType.OBJECT, fb) else Mask.create(MaskType.OBJECT), cov)
        }
    }

    fun cancelObjectPick() { pickingObject = false }

    /** An object belongs to one clip: select the clip at the playhead and give it its own grade. */
    private fun ownGradeAtPlayhead() {
        val p = project ?: return
        val c = gradeClip?.takeIf { playheadInside(it) } ?: p.clips.firstOrNull { playheadInside(it) } ?: return
        if (gradeClip?.id != c.id) selection = Selection.Clip(c.id)
        if (c.grade == null) commitClip(c.copy(grade = inheritedGrade(c)))
    }

    /**
     * Finds the exact object under the tap on the frame at the playhead, then tracks it forwards and backwards
     * through the clip. The mask is outlined inside that box on every frame, so the preview, a seek and the
     * export all select the same thing.
     */
    private fun followObject(maskId: String, x: Float, y: Float) {
        val c = gradeClip ?: return
        if (c.isImage) return
        val compUs = playheadCompUs(c)
        val a = holder.anim[c.id] ?: return
        val map = holder.mappingAt(c.id, compUs) ?: return
        val at = a.timing.sourceUs(compUs)
        val sq = holder.transformAt(c.id, compUs).squeeze.coerceIn(1f, 2.5f)
        val s = map.toSource((x * a.canvasW).toDouble(), (y * a.canvasH).toDouble())
        val u = (s[0].toFloat() / (a.srcW * sq)).coerceIn(0f, 1f); val v = (s[1].toFloat() / a.srcH).coerceIn(0f, 1f)
        pause()
        runAi("Selecting the object…") {
            val file = withContext(Dispatchers.Default) {
                val r = com.cineforge.app.engine.SafeRetriever()
                val bmp = try {
                    r.setDataSource(ctx, Uri.parse(c.uri))
                    val sw = if (c.width > 0) c.width else 1920; val sh = if (c.height > 0) c.height else 1080
                    val k = minOf(1f, 1024f / maxOf(sw, sh))
                    r.getScaledFrameAtTime(at, android.media.MediaMetadataRetriever.OPTION_CLOSEST, (sw * k).toInt().coerceAtLeast(16), (sh * k).toInt().coerceAtLeast(16)) ?: error("couldn't read the frame")
                } finally { runCatching { r.release() } }
                val b = com.cineforge.app.engine.Select.tap(ctx, bmp, u, v)?.let { com.cineforge.app.engine.Select.boxOf(it) } ?: return@withContext null
                val raw = SubjectTracker.track(ctx, Uri.parse(c.uri), c.startMs * 1000L, c.endMs * 1000L, at,
                    (b[0] + b[2]) / 2f, (b[1] + b[3]) / 2f, (b[2] - b[0]).coerceIn(0.02f, 1f), (b[3] - b[1]).coerceIn(0.02f, 1f),
                    onProgress = { f -> viewModelScope.launch { maskAiBusy?.let { maskAiBusy = "Following the object… ${(f * 100).toInt()}%" } } }, isCancelled = { false })
                if (raw.size < 2) return@withContext null
                val name = "obj_${maskId}_${System.currentTimeMillis()}.bin"
                raw.save(File(trackDir, name))
                val box = raw.refined()
                synchronized(trackCache) { trackCache[name] = box }
                name
            }
            if (file == null) { message = "No object found there. Try tapping right on it."; return@runAi }
            val p = project ?: return@runAi
            val now = p.findClip(c.id) ?: return@runAi
            val g = now.grade ?: return@runAi
            commitClip(now.copy(grade = g.copy(masks = g.masks.map { if (it.id == maskId) it.copy(track = file) else it })))
            syncHolder(project ?: return@runAi)
            redraw()
        }
    }

    /** The grade without links to one clip's footage (for pasting on other clips and saving as a preset). */
    private fun GradeParams.unbound() = if (masks.none { it.track != null }) this else copy(masks = masks.map { it.copy(track = null) })

    /** Decodes the photo at mask size in the background, so the first brush stroke doesn't wait. */
    fun preloadGuide() {
        val uri = project?.takeIf { it.isPhoto }?.clips?.firstOrNull()?.uri ?: return
        viewModelScope.launch(Dispatchers.IO) { runCatching { guideBitmap(uri) } }
    }

    private fun runAi(label: String, block: suspend () -> Unit) {
        if (maskAiBusy != null) return
        maskAiBusy = label
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { org.opencv.android.OpenCVLoader.initLocal() }
                block()
            } catch (e: Throwable) {
                CrashLog.error("ai-mask", e)
                message = "The AI mask didn't work: ${e.message ?: e.javaClass.simpleName}. The first time, Google Play services may need a minute to download the free model."
            } finally {
                maskAiBusy = null
            }
        }
    }

    private suspend fun addRasterMask(m0: Mask, cov: com.cineforge.app.engine.AiMasks.Coverage) {
        val f = maskFile(m0.id)
        withContext(Dispatchers.IO) { com.cineforge.app.engine.AiMasks.save(cov, f) }
        val m = m0.copy(raster = f.absolutePath, rasterVer = 1)
        lastGradeUndoAt = 0L
        update(params.copy(masks = params.masks + m))
        selectMask(m.id)
        flashMask(m.id)
    }

    /** A second part on a mask from AI (add / subtract the subject, people, sky …). */
    fun setAiPart(maskId: String, type: MaskType, mode: Int, invert: Boolean = false) {
        if (project?.isPhoto != true) {
            // Videos: the part is found again on every frame, so it follows the motion.
            updateMask(maskId) { it.copy(partMode = mode, partType = type.id, partInvert = invert, partRaster = null) }
            return
        }
        val uri = project?.clips?.firstOrNull()?.uri ?: return
        runAi("Finding ${type.label.lowercase()}…") {
            val cov = when (type) {
                MaskType.PEOPLE -> peopleOf(uri)
                MaskType.AISKY -> com.cineforge.app.engine.Select.sky(ctx, guideBitmap(uri))
                else -> subjectOf(uri)
            }
            val f = maskFile(maskId, part = true)
            withContext(Dispatchers.IO) { com.cineforge.app.engine.AiMasks.save(cov, f) }
            updateMask(maskId) { it.copy(partMode = mode, partType = type.id, partInvert = invert, partRaster = f.absolutePath, partRasterVer = it.partRasterVer + 1) }
        }
    }

    // ---- brush
    var brushErase by mutableStateOf(false)
    var brushAuto by mutableStateOf(true)
    var brushSize by mutableStateOf(0.05f)
    var brushFlow by mutableStateOf(1f)
    /** Paint the selected mask's second part instead of the mask. */
    var brushOnPart by mutableStateOf(false)
    /** Mask whose colour range is picked by tapping the photo. */
    var colorPickMask by mutableStateOf<String?>(null)
    private var brushMask: String? = null
    private var brushPart = false
    private var brushBuf: FloatArray? = null
    private var brushGuide: FloatArray? = null
    private var brushLastSave = 0L
    private var brushSaving = false

    /** Starts painting the selected brush mask (or its second part when [part]). */
    fun brushBegin(maskId: String, part: Boolean = false) {
        val n = RASTER_SIZE
        val m = masks.firstOrNull { it.id == maskId } ?: return
        if (brushMask == maskId && brushPart == part && brushBuf != null) return
        brushMask = maskId; brushPart = part
        val path = if (part) m.partRaster else m.raster
        val buf = FloatArray(n * n)
        path?.let { f ->
            runCatching {
                val b = android.graphics.BitmapFactory.decodeFile(f)
                val sc = Bitmap.createScaledBitmap(b, n, n, true)
                val px = IntArray(n * n); sc.getPixels(px, 0, n, 0, 0, n, n)
                for (i in px.indices) buf[i] = ((px[i] shr 16) and 255) / 255f
            }
        }
        brushBuf = buf
        brushGuide = null
        if (project?.isPhoto != true) {
            // Videos: auto edge follows the frame under the playhead.
            runCatching {
                val p = project!!
                val c = p.clips.firstOrNull { playheadInside(it) && !it.isImage }
                (if (c != null) {
                    val st = p.startMsOf(c.id) ?: 0L
                    val r = com.cineforge.app.engine.SafeRetriever()
                    try {
                        r.setDataSource(ctx, Uri.parse(c.uri))
                        r.getScaledFrameAtTime(c.sourceUsAt((positionMs - st).safeIn(0L, c.lengthMs)), android.media.MediaMetadataRetriever.OPTION_CLOSEST, 640, 360)
                    } finally { runCatching { r.release() } }
                } else null)?.let { f ->
                    val g = Bitmap.createScaledBitmap(f, n, n, true)
                    val px = IntArray(n * n); g.getPixels(px, 0, n, 0, 0, n, n)
                    brushGuide = FloatArray(n * n * 3).also { a ->
                        for (i in px.indices) { a[i * 3] = ((px[i] shr 16) and 255) / 255f; a[i * 3 + 1] = ((px[i] shr 8) and 255) / 255f; a[i * 3 + 2] = (px[i] and 255) / 255f }
                    }
                }
            }
        }
        project?.takeIf { it.isPhoto }?.clips?.firstOrNull()?.uri?.let { u ->
            runCatching {
                val g = Bitmap.createScaledBitmap(guideBitmap(u), n, n, true)
                val px = IntArray(n * n); g.getPixels(px, 0, n, 0, 0, n, n)
                brushGuide = FloatArray(n * n * 3).also { a ->
                    for (i in px.indices) { a[i * 3] = ((px[i] shr 16) and 255) / 255f; a[i * 3 + 1] = ((px[i] shr 8) and 255) / 255f; a[i * 3 + 2] = (px[i] and 255) / 255f }
                }
            }
        }
    }

    /**
     * One brush dab at ([x], [y]) frame fractions. [size] = radius in frame heights, [aspect] =
     * frame width / height. Auto edge keeps the stroke on colours like the one under the brush centre.
     */
    fun brushDab(x: Float, y: Float, size: Float, feather: Float, flow: Float, erase: Boolean, autoEdge: Boolean, aspect: Float) {
        val buf = brushBuf ?: return
        val n = RASTER_SIZE
        val ry = size * n
        val rx = ry / aspect
        val cx = x * n; val cy = y * n
        val g = brushGuide
        val ci = (cy.toInt().safeIn(0, n - 1) * n + cx.toInt().safeIn(0, n - 1)) * 3
        val c0r = g?.get(ci) ?: 0f; val c0g = g?.get(ci + 1) ?: 0f; val c0b = g?.get(ci + 2) ?: 0f
        val x0 = (cx - rx).toInt().coerceAtLeast(0); val x1 = (cx + rx).toInt().coerceAtMost(n - 1)
        val y0 = (cy - ry).toInt().coerceAtLeast(0); val y1 = (cy + ry).toInt().coerceAtMost(n - 1)
        val inner = (1f - feather).coerceIn(0f, 0.98f)
        for (py in y0..y1) for (px in x0..x1) {
            val dx = (px - cx) / rx; val dy = (py - cy) / ry
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            if (d > 1f) continue
            var a = if (d <= inner) 1f else 1f - (d - inner) / (1f - inner)
            a = a * a * (3f - 2f * a) * flow
            if (autoEdge && g != null) {
                val i = (py * n + px) * 3
                val dr = g[i] - c0r; val dg = g[i + 1] - c0g; val db = g[i + 2] - c0b
                a *= kotlin.math.exp(-(dr * dr + dg * dg + db * db) / 0.012f)
            }
            val k = py * n + px
            buf[k] = if (erase) buf[k] * (1f - a) else buf[k] + (1f - buf[k]) * a
        }
        val now = System.currentTimeMillis()
        if (now - brushLastSave > 140) brushCommit()
    }

    /** Writes the brush raster and shows it (called during a stroke and when it ends). */
    fun brushCommit() {
        val id = brushMask ?: return
        val buf = brushBuf?.copyOf() ?: return
        if (brushSaving) return
        brushSaving = true
        brushLastSave = System.currentTimeMillis()
        val part = brushPart
        val f = maskFile(id, part)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { com.cineforge.app.engine.AiMasks.save(com.cineforge.app.engine.AiMasks.Coverage(RASTER_SIZE, RASTER_SIZE, buf), f) }
                updateMask(id) {
                    if (part) it.copy(partRaster = f.absolutePath, partRasterVer = it.partRasterVer + 1, partMode = if (it.partMode == 0) 1 else it.partMode, partType = MaskType.BRUSH.id)
                    else it.copy(raster = f.absolutePath, rasterVer = it.rasterVer + 1)
                }
            } finally {
                brushSaving = false
            }
        }
    }

    fun brushEnd() { brushCommit(); brushMask = null; brushBuf = null }

    /** Colour range eyedropper: the colour of the photo at ([x], [y]). */
    fun pickColor(maskId: String, x: Float, y: Float) {
        val uri = project?.clips?.firstOrNull()?.uri ?: return
        viewModelScope.launch {
            val c = withContext(Dispatchers.IO) {
                runCatching {
                    val g = guideBitmap(uri)
                    // Average a small patch so noise doesn't decide the colour.
                    var r = 0; var gg = 0; var b = 0; var n = 0
                    val px = (x * g.width).toInt(); val py = (y * g.height).toInt()
                    for (yy in py - 3..py + 3) for (xx in px - 3..px + 3) {
                        if (xx !in 0 until g.width || yy !in 0 until g.height) continue
                        val v = g.getPixel(xx, yy); r += (v shr 16) and 255; gg += (v shr 8) and 255; b += v and 255; n++
                    }
                    val hsv = FloatArray(3)
                    android.graphics.Color.RGBToHSV(r / n, gg / n, b / n, hsv)
                    hsv
                }.getOrNull()
            } ?: return@launch
            updateMask(maskId) { it.copy(colorHue = c[0] / 360f, colorSat = c[1], colorTol = if (it.colorTol < 0.02f) 0.3f else it.colorTol) }
        }
    }

    fun updateMask(id: String, f: (Mask) -> Mask) {
        val g = params
        val old = g.masks.firstOrNull { it.id == id } ?: return
        var new = f(old)
        val c = gradeClip
        val link = c?.maskTracks?.firstOrNull { it.maskId == id }
        if (c != null && link != null && (new.cx != old.cx || new.cy != old.cy)) {
            // A tracked mask: moving it shifts it relative to the subject instead.
            val s = holder.trackScale(c.id, id, playheadCompUs(c))
            val nl = link.copy(offX = link.offX + (new.cx - old.cx) / s, offY = link.offY + (new.cy - old.cy) / s)
            val p = project ?: return
            val next = p.mapClip(c.id) { it.copy(maskTracks = it.maskTracks.map { l -> if (l.maskId == id) nl else l }) }
            commit(next, rebuild = false, undoable = System.currentTimeMillis() - lastGradeUndoAt > 1500)
            lastGradeUndoAt = System.currentTimeMillis()
            syncHolder(next)
            new = new.copy(cx = old.cx, cy = old.cy)
        }
        update(g.copy(masks = g.masks.map { if (it.id == id) new else it }))
    }

    /** Edited grade with tracking taken out: tracked positions → untracked values, sizes ÷ subject scale. */
    private fun stripTracking(g: GradeParams, c: VideoClip, untracked: GradeParams): GradeParams {
        if (c.maskTracks.isEmpty()) return g
        val t = playheadCompUs(c)
        return g.copy(masks = g.masks.map { m ->
            val link = c.maskTracks.firstOrNull { it.maskId == m.id } ?: return@map m
            val u = untracked.masks.firstOrNull { it.id == m.id } ?: return@map m
            val s = holder.trackScale(c.id, m.id, t)
            m.copy(cx = u.cx, cy = u.cy, rx = if (link.followSize) m.rx / s else m.rx, ry = if (link.followSize) m.ry / s else m.ry)
        })
    }

    // ---- subject tracking

    /** Tracking progress (0..1) by mask id. */
    val trackProgress = mutableStateMapOf<String, Float>()
    private val trackJobs = HashMap<String, Job>()

    fun trackLink(maskId: String): MaskTrackLink? = gradeClip?.maskTracks?.firstOrNull { it.maskId == maskId }

    /**
     * AI-tracks whatever the mask covers at the playhead through the whole clip (forwards and
     * backwards) and makes the mask follow it.
     */
    fun trackMask(maskId: String) {
        val p0 = project ?: return
        var c = gradeClip ?: run { message = "Select the clip first, then track the subject in it"; return }
        if (c.isImage) { message = "Subject tracking works on video clips"; return }
        if (!playheadInside(c)) { message = "Move the playhead over the clip, onto a frame where the subject is visible"; return }
        if (trackJobs[maskId]?.isActive == true) return
        if (c.grade == null) {
            // The mask must belong to this clip's own grade.
            commitClip(c.copy(grade = inheritedGrade(c)))
            c = project?.clips?.firstOrNull { it.id == c.id } ?: return
        }
        pause()
        val m = params.masks.firstOrNull { it.id == maskId } ?: return
        val compUs = playheadCompUs(c)
        val a = holder.anim[c.id] ?: return
        val anchorUs = a.timing.sourceUs(compUs)
        val map = holder.mappingAt(c.id, compUs) ?: return
        // Mask centre and size in the movie frame → source fractions (inverse mapping s = A·p + t).
        val px = m.cx * a.canvasW
        val py = m.cy * a.canvasH
        val src = map.toSource(px.toDouble(), py.toDouble())
        val sx = src[0].toFloat()
        val sy = src[1].toFloat()
        val k = map.scaleAt(px.toDouble(), py.toDouble()).toFloat()
        val shaped = m.kind == MaskType.RADIAL || m.kind == MaskType.RECT
        val bwPx = (if (shaped) 2f * m.rx else 0.3f) * a.canvasH * k
        val bhPx = (if (shaped) 2f * m.ry else 0.3f) * a.canvasH * k
        val bx = (sx / a.srcW).coerceIn(0f, 1f)
        val by = (sy / a.srcH).coerceIn(0f, 1f)
        val bw = (bwPx / a.srcW).coerceIn(0.02f, 1f)
        val bh = (bhPx / a.srcH).coerceIn(0.02f, 1f)
        val clipId = c.id
        val uri = c.uri
        val startUs = c.startMs * 1000L
        val endUs = c.endMs * 1000L
        trackProgress[maskId] = 0f
        trackJobs[maskId] = viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]
                    var last = -1f
                    SubjectTracker.track(
                        ctx, Uri.parse(uri), startUs, endUs, anchorUs, bx, by, bw, bh,
                        onProgress = { f -> if (f - last >= 0.01f) { last = f; viewModelScope.launch { trackProgress[maskId] = f } } },
                        isCancelled = { job?.isActive == false },
                    )
                }
                if (raw.size < 2) { message = "Couldn't follow the subject in this clip"; return@launch }
                val file = "trk_${maskId}_${System.currentTimeMillis()}.bin"
                withContext(Dispatchers.IO) { raw.save(File(trackDir, file)) }
                val box = withContext(Dispatchers.Default) { raw.refined() }
                synchronized(trackCache) { trackCache[file] = box }
                val now = project?.clips?.firstOrNull { it.id == clipId } ?: return@launch
                // Anchor the mask to the subject where it was placed.
                val tmp = MaskTrackLink(maskId, file)
                val b = holder.boxInFrame(clipId, box, compUs)
                val link = if (b != null) tmp.copy(offX = m.cx - b[0], offY = m.cy - b[1], refH = b[2]) else tmp
                lastGradeUndoAt = 0L
                commitClip(now.copy(maskTracks = now.maskTracks.filterNot { it.maskId == maskId } + link))
                val lost = raw.score.count { it < 0.2f }
                message = if (lost > raw.size / 5) "Subject tracked (it was hard to see in some frames — check those parts)"
                else "Subject tracked through the clip"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e !is com.cineforge.app.engine.VideoFrames.Cancelled) message = "Tracking failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                trackProgress.remove(maskId)
                trackJobs.remove(maskId)
            }
        }
    }

    fun cancelTrack(maskId: String) {
        trackJobs[maskId]?.cancel()
    }

    /** The mask stops following the subject (it stays where it is now). */
    fun untrackMask(maskId: String) {
        val c = gradeClip ?: return
        val shown = params.masks.firstOrNull { it.id == maskId }
        val clipNow = c.copy(maskTracks = c.maskTracks.filterNot { it.maskId == maskId })
        val g = (c.grade ?: project?.grade ?: return)
        val grade = if (shown != null) g.copy(masks = g.masks.map { if (it.id == maskId) it.copy(cx = shown.cx, cy = shown.cy, rx = shown.rx, ry = shown.ry) else it }) else g
        lastGradeUndoAt = 0L
        commitClip(clipNow.copy(grade = grade))
    }

    fun setTrackFollowSize(maskId: String, on: Boolean) {
        val c = gradeClip ?: return
        val link = c.maskTracks.firstOrNull { it.maskId == maskId } ?: return
        lastGradeUndoAt = 0L
        commitClip(c.copy(maskTracks = c.maskTracks.map { if (it.maskId == maskId) link.copy(followSize = on) else it }))
    }

    private fun ensureTracks(p: Project) {
        val files = (p.clips + p.overlays.map { it.clip }).flatMap { c -> c.maskTracks.map { it.data } } +
            p.overlays.mapNotNull { it.follow?.data } +
            (p.clips + p.overlays.map { it.clip }).flatMap { c -> c.grade?.masks.orEmpty().mapNotNull { it.track } }
        for (data in files.distinct()) {
            if (synchronized(trackCache) { trackCache.containsKey(data) }) continue
            if (!trackLoading.add(data)) continue
            viewModelScope.launch {
                val box = withContext(Dispatchers.IO) { BoxTrack.load(File(trackDir, data))?.refined() }
                trackLoading.remove(data)
                if (box != null) {
                    synchronized(trackCache) { trackCache[data] = box }
                    project?.let { syncHolder(it) }
                    redraw()
                }
            }
        }
    }

    fun deleteMask(id: String) {
        val g = params
        lastGradeUndoAt = 0L
        update(g.copy(masks = g.masks.filterNot { it.id == id }))
        selectMask(masks.lastOrNull()?.id)
    }

    fun duplicateMask(id: String) {
        val g = params
        val m = g.masks.firstOrNull { it.id == id } ?: return
        if (g.masks.size >= MAX_MASKS) {
            message = "Up to $MAX_MASKS masks per clip"
            return
        }
        val copy = m.copy(id = Mask().id, cx = (m.cx + 0.05f).coerceAtMost(1f), cy = (m.cy + 0.05f).coerceAtMost(1f))
        lastGradeUndoAt = 0L
        update(g.copy(masks = g.masks + copy))
        // The copy animates like the original.
        gradeClip?.let { c ->
            val copied = c.keyframes.mapNotNull { tr ->
                parseMaskTrack(tr.id)?.takeIf { it.first == id }?.let { (_, f) -> tr.copy(id = maskTrackId(copy.id, f)) }
            }
            if (copied.isNotEmpty()) {
                val p = project
                if (p != null) {
                    val next = p.mapClip(c.id) { it.copy(keyframes = it.keyframes + copied) }
                    commit(next, rebuild = false, undoable = false)
                    syncHolder(next)
                    redraw()
                }
            }
        }
        selectMask(copy.id)
    }

    fun selectMask(id: String?) {
        selectedMaskId = id
        holder.overlayMaskId = if (maskOverlay) id else null
        redraw()
    }

    private var flashJob: kotlinx.coroutines.Job? = null

    /** Shows what was detected in red for a moment, then the real image comes back so edits are visible. */
    fun flashMask(id: String) {
        maskOverlay = false
        holder.overlayMaskId = id
        redraw()
        flashJob?.cancel()
        flashJob = viewModelScope.launch {
            delay(1200)
            if (!maskOverlay && holder.overlayMaskId == id) { holder.overlayMaskId = null; redraw() }
        }
    }

    fun setMaskOverlayEnabled(on: Boolean) {
        flashJob?.cancel()
        maskOverlay = on
        holder.overlayMaskId = if (on) selectedMaskId else null
        redraw()
    }

    /** Called when the Masks tool closes: no overlay in the normal preview. */
    fun endMaskEditing() {
        holder.overlayMaskId = null
        redraw()
    }

    /** While a handle is dragged the overlay shows the coverage; on release you see the result. */
    private var maskDragging = false
    fun setMaskDragging(dragging: Boolean) {
        maskDragging = dragging
        holder.overlayMaskId = if (maskOverlay || dragging) selectedMaskId else null
        redraw()
    }

    // ---- scopes (histogram / waveform / parade / vectorscope)

    // ---------------------------------------------------------------- viewer zoom (preview only)

    /** Viewer zoom of the preview: 1 = fit. Pan in frame fractions. Never affects the edit or export. */
    var viewZoom by mutableStateOf(1f)
        private set
    var viewPanX by mutableStateOf(0f)
        private set
    var viewPanY by mutableStateOf(0f)
        private set
    /** Full-screen preview (timeline and tools hidden). */
    var fullPreview by mutableStateOf(false)

    /** Timeline height (dp) set by dragging the bar under the preview: smaller = bigger preview. */
    var timelineDp by mutableStateOf(prefs.getFloat("timeline_h", 0f))
        private set

    fun setTimelineHeight(dp: Float, save: Boolean = false) {
        // 0 = by itself: as high as its rows need, the picture gets the rest.
        timelineDp = if (dp <= 0f) 0f else dp.coerceIn(TIMELINE_MIN_DP, TIMELINE_MAX_DP)
        if (save) prefs.edit().putFloat("timeline_h", timelineDp).apply()
    }

    fun setView(z: Float, px: Float, py: Float) {
        val zz = z.coerceIn(1f, 8f)
        val lim = 0.5f - 0.5f / zz
        viewZoom = zz
        viewPanX = px.safeIn(-lim, lim)
        viewPanY = py.safeIn(-lim, lim)
        // While a paused-frame gesture shows the snapshot, the GPU waits until the fingers lift.
        if (viewGestureSnap == null || player.isPlaying) {
            holder.viewZoom = floatArrayOf(viewZoom, viewPanX, viewPanY)
            if (!player.isPlaying) redraw()
        }
    }

    /**
     * Snapshot of the paused preview frame shown (and transformed by Compose at display refresh
     * rate) while the viewer pinches / pans, so zooming is instant and smooth; the sharp GPU zoom
     * is rendered once when the fingers lift. [viewGestureFrom] = zoom / pan the snapshot shows.
     */
    var viewGestureSnap by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
        private set
    var viewGestureFrom: FloatArray = floatArrayOf(1f, 0f, 0f)
        private set
    private var viewGestureActive = false
    private var snapJob: Job? = null

    fun beginViewGesture() {
        viewGestureActive = true
        if (player.isPlaying || viewGestureSnap != null) return
        val sv = previewSurface?.get() ?: return
        if (sv.holder.surface?.isValid != true || sv.width <= 0 || sv.height <= 0) return
        val from = floatArrayOf(viewZoom, viewPanX, viewPanY)
        snapJob?.cancel()
        snapJob = viewModelScope.launch {
            val bmp = Bitmap.createBitmap(sv.width, sv.height, Bitmap.Config.ARGB_8888)
            val ok = suspendCancellableCoroutine { cont ->
                try {
                    PixelCopy.request(sv, bmp, { res -> if (cont.isActive) cont.resume(res == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            if (ok && viewGestureActive) {
                viewGestureFrom = from
                viewGestureSnap = bmp.asImageBitmap()
            }
        }
    }

    fun endViewGesture() {
        viewGestureActive = false
        snapJob?.cancel()
        val hadSnap = viewGestureSnap != null
        holder.viewZoom = floatArrayOf(viewZoom, viewPanX, viewPanY)
        if (!hadSnap) return
        redraw()
        // Keep the snapshot up until the sharp frame has been drawn.
        viewModelScope.launch {
            delay(140)
            if (!viewGestureActive) viewGestureSnap = null
        }
    }

    fun resetView() = setView(1f, 0f, 0f)

    private var surfaceJob: Job? = null

    fun attachPreview(surface: SurfaceView?) {
        previewSurface = surface?.let { WeakReference(it) }
        // Media3 doesn't draw a paused picture again when the screen gives it another size: after full screen (sideways)
        // it stayed drawn for the sideways screen, so the video sat half outside the upright one.
        var lastW = 0; var lastH = 0
        surface?.holder?.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(h: android.view.SurfaceHolder) {}
            override fun surfaceDestroyed(h: android.view.SurfaceHolder) { lastH = 0; CrashLog.log("surface", "gone") }
            override fun surfaceChanged(h: android.view.SurfaceHolder, format: Int, w: Int, hh: Int) {
                if (w == lastW && hh == lastH) return
                val turned = lastW != 0 && w != lastW
                lastW = w; lastH = hh
                CrashLog.log("surface", "${w}x$hh${if (turned) " turned" else ""}")
                surfaceJob?.cancel()
                surfaceJob = viewModelScope.launch {
                    if (turned) {
                        // The phone turned. Pictures made for the other way round can stay on the screen and new ones be
                        // refused, so once the turn has settled the preview gets a new, empty surface.
                        delay(350)
                        withContext(kotlinx.coroutines.NonCancellable) {
                            surface.visibility = android.view.View.INVISIBLE
                            delay(60)
                            surface.visibility = android.view.View.VISIBLE
                        }
                    }
                    // The first drawing after a change still goes into the old picture size, and drawings made while the
                    // screen is still changing can be lost (a black preview), so it is drawn again a few times.
                    for (d in longArrayOf(60, 120, 250, 400, 700, 1200, 2000)) { delay(d); redraw() }
                }
            }
        })
    }

    fun cycleScope() = pickScope(scopeMode.next())

    fun pickScope(m: ScopeMode) {
        if (m == scopeMode && m != ScopeMode.OFF) return
        scopeMode = m
        scopeJob?.cancel()
        scopeImage = null
        if (scopeMode == ScopeMode.OFF) return
        scopeJob = viewModelScope.launch {
            val main = Handler(Looper.getMainLooper())
            var lastPos = -1L
            var lastParams: GradeParams? = null
            var lastMode: ScopeMode? = null
            while (isActive) {
                val sv = previewSurface?.get()
                val changed = player.isPlaying || positionMs != lastPos || params != lastParams || scopeMode != lastMode || comparing
                if (sv != null && sv.holder.surface?.isValid == true && sv.width > 0 && changed) {
                    lastPos = positionMs; lastParams = params; lastMode = scopeMode
                    val bw = 320
                    val bh = (bw * sv.height / sv.width.toFloat()).toInt().coerceIn(90, 320)
                    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val ok = suspendCancellableCoroutine { cont ->
                        try {
                            PixelCopy.request(sv, bmp, { res -> if (cont.isActive) cont.resume(res == PixelCopy.SUCCESS) }, main)
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                    if (ok) {
                        val mode = scopeMode
                        val img = withContext(Dispatchers.Default) { Scopes.render(bmp, mode) }
                        if (mode == scopeMode) scopeImage = img?.asImageBitmap()
                    }
                }
                delay(if (player.isPlaying) 110 else 160)
            }
        }
    }

    fun setCompare(on: Boolean) {
        comparing = on
        holder.bypass = on
        redraw()
    }

    val lutName: String? get() = project?.lutName

    /** Adding the owner's own LUTs: what is happening now. */
    var lutAdding by mutableStateOf<String?>(null)
        private set
    /** The pack the Filters panel shows. */
    var lutPack by mutableStateOf<String?>(null)

    /** Adds .cube files or whole .zip packs to "My LUTs" (kept on this phone, ready in every project). */
    fun addLuts(uris: List<Uri>) {
        if (uris.isEmpty() || lutAdding != null) return
        lutAdding = "Opening…"
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { com.cineforge.app.engine.MyLuts.add(ctx, uris) { i, n -> lutAdding = "Adding $i of $n…" } }
                CrashLog.log("lut-import", "${uris.size} file(s): ${r.count} new in ${r.packs}, ${r.had} already here, ${r.bad} unreadable")
                (r.packs.firstOrNull() ?: r.last?.pack)?.let { lutPack = it }
                when {
                    r.count == 0 && r.had == 0 -> message = "No .cube LUTs could be read from that. Choose .cube files, or a .zip with .cube files inside."
                    r.count == 0 -> note("You already have these LUTs.")
                    // One file: put it on right away.
                    r.count == 1 && uris.size == 1 -> { r.last?.let { l -> eachGrade { it.copy(lutId = l.id, lutAmount = if (it.lutId == null) 1f else it.lutAmount) } }; note("LUT added.") }
                    else -> note("${r.count} LUTs added" + (if (r.packs.size > 1) " in ${r.packs.size} packs." else "."))
                }
            } catch (e: Throwable) {
                CrashLog.error("lut-import", e); message = "Couldn't add those LUTs: ${e.message ?: e.javaClass.simpleName}"
            } finally { lutAdding = null }
        }
    }

    fun removeLutPack(pack: String) {
        val now = project?.let { runCatching { templateJson.encodeToString(Project.serializer(), it) }.getOrNull() }.orEmpty()
        viewModelScope.launch { withContext(Dispatchers.IO) { com.cineforge.app.engine.MyLuts.remove(ctx, pack, now) }; if (lutPack == pack) lutPack = null }
    }

    fun removeLut() {
        holder.lut = null
        holder.lutVersion = holder.lutVersion + 1
        project?.let { commit(it.copy(lutUri = null, lutName = null), rebuild = false) }
        redraw()
    }

    // ---------------------------------------------------------------- media import

    private fun persist(uri: Uri) {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    // ---- files the phone can't play by itself
    private var importStop = false

    /** The files to really use: unchanged, or a converted copy of what the phone can't read. Files that can't be used are left out, with a message. */
    private suspend fun opened(uris: List<Uri>): List<Uri> {
        val out = ArrayList<Uri>(); val was = busy
        uris.forEachIndexed { i, u ->
            withContext(Dispatchers.IO) { persist(u) }
            try { out += withContext(Dispatchers.IO) { com.cineforge.app.engine.MediaImport.open(ctx, u, { importStop }) { p -> busy = "Opening${if (uris.size > 1) " ${i + 1} of ${uris.size}" else ""}… $p%" } } }
            catch (e: com.cineforge.app.engine.MediaImport.CantOpen) { message = e.message }
            catch (e: Throwable) { CrashLog.error("import", e); message = "A file couldn't be opened: ${e.message ?: e.javaClass.simpleName}" }
        }
        busy = was; return out
    }

    fun addClips(uris0: List<Uri>) {
        if (uris0.isEmpty()) return
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding ${uris0.size} clip${if (uris0.size > 1) "s" else ""}…"
            val uris = opened(uris0)
            if (uris.isEmpty()) { busy = null; return@launch }
            val clips = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    persist(uri)
                    val info = MediaProbe.probe(ctx, uri) ?: return@mapNotNull null
                    if (!info.isImage && !info.hasVideo) return@mapNotNull null
                    VideoClip(
                        uri = uri.toString(), name = info.name, sourceDurationMs = info.durationMs,
                        startMs = 0L, endMs = if (info.isImage) MediaProbe.IMAGE_DEFAULT_MS else info.durationMs,
                        width = info.width, height = info.height, colorTransfer = info.colorTransfer,
                        fps = info.fps, isImage = info.isImage,
                    )
                }
            }
            busy = null
            if (clips.isEmpty()) {
                message = "Those files couldn't be opened as video or photos."
                return@launch
            }
            var p = still(filmId) ?: return@launch
            // "Original": a new film takes the shape of its first clip.
            if (p.clips.isEmpty() && !p.frameSet) clips.firstOrNull()?.let { p = p.copy(aspect = Project.original(it.width, it.height)) }
            commit(p.copy(clips = p.clips + clips))
            clips.forEach { loadThumbs(it) }
            if (p.clips.isEmpty()) saveProjectThumb(clips.first())
            clips.forEach { c -> if (!c.isImage) viewModelScope.launch(Dispatchers.IO) { CrashLog.log("import", "${c.name} ${c.width}x${c.height} ${c.fps}fps tr=${c.colorTransfer}: ${com.cineforge.app.engine.Proxies.describe(ctx, Uri.parse(c.uri))}") } }
            queueProxies(clips.filter { com.cineforge.app.engine.Proxies.recommended(it) })
        }
    }

    fun addAudio(uri: Uri, kind: String) {
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding audio…"
            persist(uri)
            val info = withContext(Dispatchers.IO) { MediaProbe.probe(ctx, uri) }
            busy = null
            if (info == null || !info.hasAudio) {
                message = "That file has no audio track we can use."
                return@launch
            }
            if (still(filmId) != null) addAudioLayer(uri.toString(), info.name, kind, info.durationMs, positionMs)
        }
    }

    private fun addAudioLayer(uri: String, name: String, kind: String, durationMs: Long, at: Long) {
        val p = project ?: return
        val total = p.totalMs()
        if (total <= 0L) {
            message = "Add a video clip first, then layer audio on it."
            return
        }
        val offset = at.safeIn(0L, max(0L, total - 500))
        val a = AudioClip(
            uri = uri, name = name, kind = kind, sourceDurationMs = durationMs,
            startMs = 0L, endMs = min(durationMs, total - offset).coerceAtLeast(min(200L, durationMs)).coerceAtLeast(1L), offsetMs = offset,
            volume = if (kind == AudioClip.KIND_MUSIC) 0.8f else 1f,
        )
        commit(p.copy(audio = p.audio + a))
        selection = Selection.Audio(a.id)
        loadWave(a)
    }

    private fun loadThumbs(c: VideoClip) {
        loadClipWave(c)
        if (thumbs.containsKey(c.uri) || c.uri == gapFile) return
        viewModelScope.launch {
            val frames = withContext(Dispatchers.IO) {
                MediaProbe.frames(ctx, Uri.parse(c.uri), c.isImage, c.sourceDurationMs, if (c.isImage) 1 else (c.sourceDurationMs / 1500L).toInt().coerceIn(12, 40), 200)
            }
            if (frames.isNotEmpty()) thumbs[c.uri] = frames.map { it.asImageBitmap() }
        }
    }

    private fun loadWave(a: AudioClip) {
        if (waves.containsKey(a.uri)) return
        viewModelScope.launch {
            val w = withContext(Dispatchers.IO) { Waveform.load(ctx, Uri.parse(a.uri), a.uri) }
            if (w != null) waves[a.uri] = w
        }
    }

    private fun saveProjectThumb(c: VideoClip) {
        val id = project?.id ?: return
        viewModelScope.launch {
            val frame = withContext(Dispatchers.IO) {
                MediaProbe.frames(ctx, Uri.parse(c.uri), c.isImage, c.sourceDurationMs, 1, 480).firstOrNull()
                    ?.also { store.saveThumb(id, it) }
            }
            if (frame != null) projectThumbs[id] = frame.asImageBitmap()
        }
    }

    // ---------------------------------------------------------------- selection & edits

    // ---------------------------------------------------------------- editing proxies

    /** "Preparing smooth playback …" line shown over the preview while proxies are made. */
    var proxyStatus by mutableStateOf<String?>(null)
        private set
    private val proxyQueue = ArrayDeque<VideoClip>()
    private var proxyJob: Job? = null

    /** Makes light editing copies of these clips, one at a time, then rebuilds the preview. */
    fun queueProxies(clips: List<VideoClip>) {
        val todo = clips.filter { !it.isImage && com.cineforge.app.engine.Proxies.ready(ctx, it) == null && proxyQueue.none { q -> q.uri == it.uri } }
            .distinctBy { it.uri }
        if (todo.isEmpty()) return
        proxyQueue.addAll(todo)
        if (proxyJob?.isActive == true) return
        proxyJob = viewModelScope.launch {
            var failed = 0
            while (proxyQueue.isNotEmpty()) {
                val c = proxyQueue.removeFirst()
                val left = proxyQueue.size
                proxyStatus = "Preparing smooth playback · ${c.name}"
                val ok = runCatching {
                    com.cineforge.app.engine.Proxies.make(ctx, c) { pct ->
                        proxyStatus = "Preparing smooth playback · ${c.name} · $pct%" + (if (left > 0) " (+$left)" else "")
                    }
                }.getOrElse { CrashLog.error("proxy", it); false }
                if (!ok) failed++
                if (ok && !player.isPlaying) rebuild()
            }
            proxyStatus = null
            if (failed > 0) message = "$failed clip${if (failed > 1) "s" else ""} couldn't get a smooth-playback copy; they play from the original. Share the report so this can be fixed."
            else if (!player.isPlaying) rebuild()
        }
    }

    /** Makes editing copies of every video clip (the button in the clip toolbar, and after preview errors). */
    fun makeProxiesForAll() {
        val p = project ?: return
        queueProxies(p.clips + p.overlays.map { it.clip })
    }

    /** Selects the main-track clip under the playhead (for tools opened from the main toolbar). */
    /**
     * Before opening a colour tool from the main toolbar: if the clip under the playhead has its own
     * grade (a template was applied to it), edit that clip - editing "All clips" would not show on it.
     */
    fun selectGradeTargetAtPlayhead() {
        val p = project ?: return
        val c = p.clips.firstOrNull { playheadInside(it) } ?: return
        // A clip with its own grade is edited directly; otherwise the film's grade — never a clip
        // selected earlier somewhere else on the timeline (its changes wouldn't show on screen).
        selection = if (c.grade != null) Selection.Clip(c.id) else Selection.None
    }

    fun selectClipAtPlayhead(): Boolean {
        val p = project ?: return false
        val c = p.clips.firstOrNull { playheadInside(it) } ?: p.clips.lastOrNull() ?: return false
        selection = Selection.Clip(c.id)
        return true
    }

    fun select(s: Selection) {
        selection = if (selection == s) Selection.None else s
    }

    fun clearSelection() {
        selection = Selection.None
    }

    val selectedClip: VideoClip?
        get() = (selection as? Selection.Clip)?.let { s -> project?.findClip(s.id) }

    /** The selected overlay (its clip is also [selectedClip], so every clip tool works on it). */
    val selectedOverlay: com.cineforge.app.model.OverlayClip?
        get() = (selection as? Selection.Clip)?.let { s -> project?.overlay(s.id) }
    val selectedAudio: AudioClip?
        get() = (selection as? Selection.Audio)?.let { s -> project?.audio?.firstOrNull { it.id == s.id } }

    // ---------------------------------------------------------------- overlays (picture-in-picture)

    /** Overlay matte view (white = kept) for keying, preview only. */
    var matteView by mutableStateOf(false)
        private set
    /** Eyedropper armed: the next tap on the preview picks the key colour. */
    var eyedropper by mutableStateOf(false)

    fun showMatte(on: Boolean) {
        matteView = on
        holder.matteOverlayId = if (on) selectedOverlay?.id else null
        redraw()
    }

    /** Adds photos / videos as overlays at the playhead, on the lowest free layer. */
    fun addOverlays(uris0: List<Uri>) {
        if (uris0.isEmpty()) return
        val p0 = project ?: return
        if (p0.clips.isEmpty()) { message = "Add a main clip first, then overlays on top of it"; return }
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding overlay…"
            val uris = opened(uris0)
            if (uris.isEmpty()) { busy = null; return@launch }
            val clips = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    persist(uri)
                    val info = MediaProbe.probe(ctx, uri) ?: return@mapNotNull null
                    if (!info.isImage && !info.hasVideo) return@mapNotNull null
                    VideoClip(
                        uri = uri.toString(), name = info.name, sourceDurationMs = info.durationMs,
                        startMs = 0L, endMs = if (info.isImage) MediaProbe.IMAGE_DEFAULT_MS else info.durationMs,
                        width = info.width, height = info.height, colorTransfer = info.colorTransfer,
                        fps = info.fps, isImage = info.isImage, hasAudio = info.hasAudio,
                        transform = ClipTransform(scale = 0.5f),
                    )
                }
            }
            busy = null
            if (clips.isEmpty()) { message = "Those files couldn't be opened as video or photos."; return@launch }
            var p = still(filmId) ?: return@launch
            val total = p.totalMs()
            var at = positionMs.safeIn(0L, (total - 200L).coerceAtLeast(0L))
            var last: String? = null
            for (c0 in clips) {
                val len = c0.lengthMs.coerceAtMost((total - at).coerceAtLeast(200L))
                val c = c0.copy(endMs = c0.startMs + len)
                val layer = TimelineOps.freeLayer(p, at, len)
                p = p.copy(overlays = p.overlays + OverlayClip(clip = c, offsetMs = at, layer = layer))
                last = c.id
                loadThumbs(c)
                at = (at + len).coerceAtMost((total - 200L).coerceAtLeast(0L))
            }
            commit(p)
            last?.let { selection = Selection.Clip(it) }
        }
    }

    /** Double exposure: [uri] fills the silhouette of the people in the shot at the playhead, for that whole shot. */
    fun addDoubleExposure(uri0: Uri, white: Boolean) {
        val p0 = project ?: return
        val i = p0.clipIndexAt(positionMs)
        if (i < 0) { message = "Add a clip with a person first."; return }
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding…"
            val uri = opened(listOf(uri0)).firstOrNull() ?: run { busy = null; return@launch }
            val info = withContext(Dispatchers.IO) { persist(uri); MediaProbe.probe(ctx, uri) }
            busy = null
            if (info == null || (!info.isImage && !info.hasVideo)) { message = "That file couldn't be opened as video or photo."; return@launch }
            val p = still(filmId) ?: return@launch
            val at = p.clipStartMs(i); val len = p.clips.getOrNull(i)?.lengthMs ?: return@launch
            var c = VideoClip(uri = uri.toString(), name = info.name, sourceDurationMs = info.durationMs,
                endMs = if (info.isImage) len else minOf(len, info.durationMs), width = info.width, height = info.height,
                colorTransfer = info.colorTransfer, fps = info.fps, isImage = info.isImage, hasAudio = false)
            c = c.copy(transform = c.transform.copy(scale = fillScale(c)))
            val layer = TimelineOps.freeLayer(p, at, c.lengthMs)
            commit(p.copy(overlays = p.overlays + OverlayClip(clip = c, offsetMs = at, layer = layer, blend = 1,
                people = OverlayClip.PEOPLE_INSIDE, backdrop = if (white) 0.95f else -0.95f)))
            loadThumbs(c)
            selection = Selection.Clip(c.id)
            message = "Double exposure added to this shot. Move or scale the picture on the preview; “Into scene” changes what's around the person."
        }
    }

    // ---- a new place behind the people
    val placeOverlay: OverlayClip? get() { val p = project ?: return null; selectedOverlay?.takeIf { it.place != null }?.let { return it }
        return p.overlays.firstOrNull { it.place != null && positionMs in it.offsetMs until it.endMs } }

    /** Puts [uri] (photo or video) behind the people of the shot at the playhead, for that whole shot. */
    fun setPlace(uri0: Uri) {
        val p0 = project ?: return
        val i = p0.clipIndexAt(positionMs); val shot = p0.clips.getOrNull(i) ?: run { message = "Put the playhead on a clip with a person."; return }
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding…"
            val uri = opened(listOf(uri0)).firstOrNull() ?: run { busy = null; return@launch }
            val info = withContext(Dispatchers.IO) { persist(uri); MediaProbe.probe(ctx, uri) }
            busy = null
            if (info == null || (!info.isImage && !info.hasVideo)) { message = "That file couldn't be opened as video or photo."; return@launch }
            val p = still(filmId) ?: return@launch
            val at = p.startMsOf(shot.id) ?: return@launch; val len = p.clips.firstOrNull { it.id == shot.id }?.lengthMs ?: return@launch
            // The place that was there before goes; its settings stay.
            val old = p.overlays.firstOrNull { it.place != null && it.offsetMs < at + len && it.endMs > at }
            var rest = p.overlays.filterNot { it.place != null && it.offsetMs < at + len && it.endMs > at }
            if (rest.any { it.layer == 0 && it.offsetMs < at + len && it.endMs > at }) rest = rest.map { it.copy(layer = it.layer + 1) }
            var c = VideoClip(uri = uri.toString(), name = info.name, sourceDurationMs = info.durationMs, endMs = if (info.isImage) len else minOf(len, info.durationMs),
                width = info.width, height = info.height, colorTransfer = info.colorTransfer, fps = info.fps, isImage = info.isImage, hasAudio = false)
            c = c.copy(transform = c.transform.copy(scale = fillScale(c)))
            // A video that is shorter than the shot starts again.
            val list = ArrayList<OverlayClip>(); var t = at
            while (t < at + len - 40 && list.size < 40) {
                val l = minOf(c.lengthMs, at + len - t)
                list += OverlayClip(clip = c.copy(id = com.cineforge.app.model.newId(), endMs = c.startMs + l), offsetMs = t, layer = 0, place = old?.place ?: com.cineforge.app.model.NewPlace()); t += l
            }
            commit(p.copy(overlays = list + rest))
            list.firstOrNull()?.let { loadThumbs(it.clip); selection = Selection.Clip(it.id) }
            note("New place added. Drag it on the preview to frame it.")
        }
    }

    /** Built-in backdrops: 0 dark studio, 1 white studio, 2 warm wall, 3 blue night. */
    fun setBackdrop(kind: Int) {
        val p = project ?: return
        viewModelScope.launch {
            val f = withContext(Dispatchers.Default) { runCatching { com.cineforge.app.engine.Backdrops.make(ctx, kind, frameAspect(p)) }.getOrNull() } ?: return@launch
            setPlace(Uri.fromFile(f))
        }
    }

    /** Edits the place on every piece of this shot. */
    fun updatePlace(f: (com.cineforge.app.model.NewPlace) -> com.cineforge.app.model.NewPlace) {
        val p = project ?: return; val o = placeOverlay ?: return
        val now = System.currentTimeMillis(); val undo = now - lastGradeUndoAt > 1500; lastGradeUndoAt = now
        val next = p.copy(overlays = p.overlays.map { if (it.place != null && it.clip.uri == o.clip.uri) it.copy(place = f(it.place)) else it })
        commit(next, rebuild = false, undoable = undo); syncHolder(next); redraw()
    }

    fun removePlace() { val p = project ?: return; val o = placeOverlay ?: return; clearSelection(); commit(p.copy(overlays = p.overlays.filterNot { it.place != null && it.clip.uri == o.clip.uri })) }

    /** The place moves with the camera of the shot. */
    fun placeFollows(on: Boolean) {
        val o = placeOverlay ?: return
        selection = Selection.Clip(o.id)
        if (on) { updateOverlay(o.id) { it.copy(clip = it.clip.copy(transform = it.clip.transform.copy(scale = it.clip.transform.scale * 1.2f))) }; stickToScene(true) }
        else updateOverlay(o.id, rebuild = true) { it.copy(plane = null, clip = it.clip.copy(transform = it.clip.transform.copy(scale = fillScale(it.clip)))) }
    }

    // ---- own templates
    class MyTemplate(val id: String, val name: String, val shots: Int, val ms: Long, val dir: File) { val thumb get() = File(dir, "thumb.jpg") }
    var myTemplates by mutableStateOf<List<MyTemplate>>(emptyList())
        private set
    private val templateDir get() = File(ctx.filesDir, "mytemplates")
    private val templateJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun loadMyTemplates() { viewModelScope.launch { myTemplates = withContext(Dispatchers.IO) {
        templateDir.listFiles { f -> File(f, "template.json").exists() }.orEmpty().sortedByDescending { it.lastModified() }.mapNotNull { d -> runCatching {
            val p = templateJson.decodeFromString(Project.serializer(), File(d, "template.json").readText()); MyTemplate(d.name, p.name, TimelineOps.slots(p), p.totalMs(), d) }.getOrNull() }
    } } }

    /** Keeps this edit's timing, look, moves, transitions, titles and music as a template. Files it needs are copied. */
    fun saveAsTemplate(name: String) {
        val p = project ?: return
        if (TimelineOps.slots(p) == 0) { message = "Add clips first."; return }
        val first = p.clips.first { !it.gap }; val th = store.thumbFile(p.id)
        viewModelScope.launch {
            busy = "Saving the template…"
            val ok = withContext(Dispatchers.IO) { runCatching {
                val d = File(templateDir, com.cineforge.app.model.newId()).apply { mkdirs() }
                fun keep(uri: String): String {
                    val u = Uri.parse(uri); val ext = (u.lastPathSegment ?: "").substringAfterLast('.', "").takeIf { it.length in 2..4 } ?: ctx.contentResolver.getType(u)?.substringAfterLast('/')?.take(5) ?: "bin"
                    val f = File(d, uri.hashCode().toUInt().toString(16) + "." + ext)
                    if (!f.exists()) ctx.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                    return Uri.fromFile(f).toString()
                }
                val t = TimelineOps.asTemplate(p.copy(name = name.ifBlank { "My template" }))
                // Titles, music and overlays travel with the template; the shots' own footage doesn't.
                val o = t.overlays.mapNotNull { x -> if (x.adjust) x else runCatching { x.copy(clip = x.clip.copy(uri = keep(x.clip.uri))) }.getOrNull() }
                val a = t.audio.mapNotNull { x -> runCatching { x.copy(uri = keep(x.uri), original = null) }.getOrNull() }
                File(d, "template.json").writeText(templateJson.encodeToString(Project.serializer(), t.copy(overlays = o, audio = a, lutUri = t.lutUri?.let { runCatching { keep(it) }.getOrNull() })))
                if (th.exists()) th.copyTo(File(d, "thumb.jpg"), true)
                else com.cineforge.app.engine.Bake.FrameReader(ctx).let { r -> r.at(first.uri, first.isImage, first.startMs, 320)?.let { b -> File(d, "thumb.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) } }; r.close() }
            }.onFailure { CrashLog.error("template-save", it) }.isSuccess }
            busy = null
            if (ok) { loadMyTemplates(); note("Template saved. Find it in Templates → Mine.") } else message = "The template couldn't be saved. Is the phone's storage full?"
        }
    }

    fun deleteTemplate(id: String) { viewModelScope.launch { withContext(Dispatchers.IO) { File(templateDir, id).deleteRecursively() }; loadMyTemplates() } }

    /** A new project from a template with other footage. The project that is open stays as it is. */
    fun useTemplate(id: String, uris0: List<Uri>) {
        if (uris0.isEmpty()) return
        val d = File(templateDir, id)
        viewModelScope.launch {
            busy = "Building your film…"
            val uris = opened(uris0)
            val made = withContext(Dispatchers.IO) { runCatching {
                val t = templateJson.decodeFromString(Project.serializer(), File(d, "template.json").readText())
                val media = uris.mapNotNull { u -> persist(u); val i = MediaProbe.probe(ctx, u) ?: return@mapNotNull null
                    if (!i.isImage && !i.hasVideo) null else VideoClip(uri = u.toString(), name = i.name, sourceDurationMs = i.durationMs, endMs = if (i.isImage) MediaProbe.IMAGE_DEFAULT_MS else i.durationMs, width = i.width, height = i.height, colorTransfer = i.colorTransfer, fps = i.fps, isImage = i.isImage, hasAudio = i.hasAudio) }
                check(media.isNotEmpty()) { "Those files couldn't be opened as video or photos." }
                val fa = frameAspect(t)
                fun fill(c: VideoClip): Float { val a = if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else fa; return if (a > fa) a / fa else fa / a }
                val g = Uri.fromFile(com.cineforge.app.engine.Titles.black(ctx, fa)).toString()
                TimelineOps.fillTemplate(t, media, "${t.name} ${projects.size + 1}", ::fill).let { q -> q.copy(clips = q.clips.map { if (it.gap) it.copy(uri = g) else it }) }.also { store.save(it) }
            } }
            busy = null
            made.onFailure { CrashLog.error("template-use", it); message = it.message ?: "The template couldn't be used." }
            made.getOrNull()?.let { q -> if (project != null) saveBlocking(); clearSelection(); open(q); q.clips.forEach { loadThumbs(it) }; q.clips.firstOrNull { !it.gap }?.let { saveProjectThumb(it) }; note("New project from your template.") }
        }
    }

    // ---- movie sounds
    var soundCues by mutableStateOf<List<com.cineforge.app.engine.MovieSounds.Cue>?>(null)
        private set
    var filmBusy by mutableStateOf<String?>(null)
        private set
    var cuePlaying by mutableStateOf<String?>(null)
        private set
    private val FILM_SOUND = " · film"
    val filmSounds: Int get() = project?.audio?.count { it.name.endsWith(FILM_SOUND) } ?: 0

    fun suggestSounds() {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add a clip first."; return }
        if (filmBusy != null) return
        if (player.playWhenReady) player.pause()
        filmBusy = "Watching your film…"
        viewModelScope.launch {
            try {
                val c = withContext(Dispatchers.Default) { com.cineforge.app.engine.MovieSounds.suggest(com.cineforge.app.engine.MovieSounds.watch(ctx, p) { f -> filmBusy = "Watching your film… ${(f * 100).toInt()}%" }) }
                soundCues = c
            } catch (e: Throwable) { CrashLog.error("movie-sounds", e); message = "That didn't work: ${e.message ?: e.javaClass.simpleName}" }
            finally { filmBusy = null }
        }
    }

    fun setCue(id: String, f: (com.cineforge.app.engine.MovieSounds.Cue) -> com.cineforge.app.engine.MovieSounds.Cue) { soundCues = soundCues?.map { if (it.id == id) f(it) else it } }

    private class CueFile(val file: File, val ms: Long, val gain: Float)
    private val cueSearch = HashMap<String, List<SoundResult>>()

    /** The sound of a cue: from the sound library when there is a key, else made by the app. */
    private suspend fun cueFile(c: com.cineforge.app.engine.MovieSounds.Cue): CueFile? = withContext(Dispatchers.IO) {
        if (c.kind != com.cineforge.app.engine.MovieSounds.Kind.STEPS && freesoundKey.isNotBlank()) runCatching {
            val all = cueSearch[c.query] ?: SoundLibrary.search(freesoundKey, c.query).also { cueSearch[c.query] = it }
            val good = if (c.kind == com.cineforge.app.engine.MovieSounds.Kind.BED) all.filter { it.durationSec >= min(12.0, c.lenMs / 1000.0) && it.durationSec <= 420 } else all.filter { it.durationSec <= 6 }
            val s = good.ifEmpty { all }.let { it.getOrNull(c.pick % it.size.coerceAtLeast(1)) }
            if (s != null) { val f = SoundLibrary.download(File(ctx.filesDir, "sounds"), s); return@withContext CueFile(f, (MediaProbe.probe(ctx, Uri.fromFile(f))?.durationMs ?: (s.durationSec * 1000).toLong()), 1f) }
        }.onFailure { CrashLog.error("cue-search", it) }
        val F = com.cineforge.app.engine.Foley
        when {
            c.kind == com.cineforge.app.engine.MovieSounds.Kind.STEPS -> CueFile(F.steps(ctx, c.times, c.lenMs, c.synth), c.lenMs, 0.8f)
            c.synth == "door" -> CueFile(F.door(ctx), 1600L, 1f)
            c.synth == "whoosh" -> CueFile(com.cineforge.app.engine.TrailerSounds.file(ctx, com.cineforge.app.engine.TrailerSounds.Kind.WHOOSH), 1600L, 0.9f)
            c.synth == "impact" -> CueFile(com.cineforge.app.engine.TrailerSounds.file(ctx, com.cineforge.app.engine.TrailerSounds.Kind.IMPACT), 3000L, 0.9f)
            c.synth.isEmpty() -> null
            else -> CueFile(F.bed(ctx, c.synth), F.BED_SEC * 1000L, when (c.synth) { "rain" -> 0.4f; "room" -> 0.4f; "city", "river" -> 0.6f; "night" -> 0.7f; else -> 0.95f })
        }
    }

    fun playCue(c: com.cineforge.app.engine.MovieSounds.Cue) {
        if (cuePlaying == c.id) { stopPreview(); cuePlaying = null; return }
        viewModelScope.launch {
            cuePlaying = c.id
            val f = runCatching { cueFile(c) }.getOrNull()
            if (f == null) { cuePlaying = null; note("This one needs a free Freesound key. Add it in Sounds."); return@launch }
            if (cuePlaying != c.id) return@launch
            val pl = previewer(); pause(); aiPreviewing = null; pl.setMediaItem(MediaItem.fromUri(Uri.fromFile(f.file))); pl.volume = (c.volume * f.gain * 1.4f).coerceIn(0f, 1f); pl.prepare(); pl.play()
            delay(8000); if (cuePlaying == c.id) { stopPreview(); cuePlaying = null }
        }
    }

    /** Lays the chosen sounds under the film, each on its place, with soft joins. */
    fun addCues() {
        val list = soundCues?.filter { it.on } ?: return
        if (list.isEmpty() || filmBusy != null) return
        stopPreview(); previewPlayer?.volume = 1f; cuePlaying = null
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val add = ArrayList<AudioClip>(); val miss = ArrayList<String>()
                list.forEachIndexed { i, c ->
                    filmBusy = "Adding sounds… ${i + 1} of ${list.size}"
                    val f = runCatching { cueFile(c) }.getOrNull(); if (f == null) { miss += c.name; return@forEachIndexed }
                    val vol = (c.volume * f.gain).coerceIn(0.02f, 1f); val uri = Uri.fromFile(f.file).toString()
                    if (c.kind != com.cineforge.app.engine.MovieSounds.Kind.BED) { add += AudioClip(uri = uri, name = c.name + FILM_SOUND, kind = AudioClip.KIND_SFX, sourceDurationMs = f.ms, endMs = min(f.ms, max(300L, if (c.kind == com.cineforge.app.engine.MovieSounds.Kind.STEPS) c.lenMs else f.ms)), offsetMs = c.atMs, volume = vol, fadeOutMs = 80L); return@forEachIndexed }
                    // A place's sound runs through the whole shot: repeated with a crossfade when it is too short.
                    val x = 900L; var at = c.atMs; val end = c.atMs + c.lenMs
                    while (at < end - 60 && add.size < 200) {
                        val l = min(f.ms, end - at); val more = at + l < end - 60
                        add += AudioClip(uri = uri, name = c.name + FILM_SOUND, kind = AudioClip.KIND_SFX, sourceDurationMs = f.ms, endMs = l, offsetMs = at, volume = vol, fadeInMs = min(if (at == c.atMs) 350L else x, l / 2), fadeOutMs = min(if (more) x else 350L, l / 2))
                        at += if (more) max(400L, l - x) else l
                    }
                }
                val p = still(filmId) ?: return@launch
                val base = p.audio.filterNot { it.name.endsWith(FILM_SOUND) }
                val lane = (base.maxOfOrNull { it.lane } ?: -1) + 1
                commit(p.copy(audio = base + add.map { it.copy(lane = lane) }))
                soundCues = null
                note("${list.size - miss.size} sound${if (list.size - miss.size == 1) "" else "s"} added under your film." + if (miss.isEmpty()) "" else " ${miss.joinToString()} needs your free Freesound key.")
            } finally { filmBusy = null }
        }
    }

    fun removeFilmSounds() { val p = project ?: return; commit(p.copy(audio = p.audio.filterNot { it.name.endsWith(FILM_SOUND) })) }

    // ---- 3D camera on a photo
    var cam3dBusy by mutableStateOf<String?>(null)
        private set
    val cam3dClip: VideoClip? get() { val p = project ?: return null; return (selectedClip?.takeIf { s -> p.clips.any { it.id == s.id } } ?: p.clips.getOrNull(p.clipIndexAt(positionMs)))?.takeIf { it.isImage && !it.gap } }

    fun setCam3D(move: Int, amount: Float) {
        val c = cam3dClip ?: run { message = "Put the playhead on a photo first."; return }
        if (cam3dBusy != null) return
        if (move < 0) { commit(project!!.mapClip(c.id) { it.copy(cam3d = null) }); return }
        val d = com.cineforge.app.engine.Photo3D.dir(ctx, c.uri)
        if (com.cineforge.app.engine.Photo3D.ready(d)) { commit(project!!.mapClip(c.id) { it.copy(cam3d = com.cineforge.app.model.Cam3D(move, amount, d.path)) }); return }
        if (player.playWhenReady) player.pause()
        cam3dBusy = "Looking at the photo…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { com.cineforge.app.engine.Photo3D.prepare(ctx, c.uri) { cam3dBusy = it } }
                val p = still(filmId) ?: return@launch
                commit(p.mapClip(c.id) { it.copy(cam3d = com.cineforge.app.model.Cam3D(move, amount, d.path)) })
            } catch (e: Throwable) { CrashLog.error("photo3d", e); message = "The 3D scene couldn't be built: ${e.message ?: e.javaClass.simpleName}" }
            finally { cam3dBusy = null }
        }
    }

    /** Photos of a restored project whose scenes aren't on this phone yet. */
    private fun rebuildScenes(p: Project) {
        val l = p.clips.filter { it.cam3d != null && !com.cineforge.app.engine.Photo3D.ready(com.cineforge.app.engine.Photo3D.dir(ctx, it.uri)) }
        if (l.isEmpty()) return
        viewModelScope.launch {
            for (c in l) runCatching { withContext(Dispatchers.Default) { com.cineforge.app.engine.Photo3D.prepare(ctx, c.uri) { cam3dBusy = it } } }.onFailure { CrashLog.error("photo3d", it) }
            cam3dBusy = null
            project?.takeIf { it.id == p.id }?.let { q -> commit(q.copy(clips = q.clips.map { c -> if (c.cam3d != null) c.copy(cam3d = c.cam3d.copy(data = com.cineforge.app.engine.Photo3D.dir(ctx, c.uri).path)) else c }), undoable = false) }
        }
    }

    /** Edits an overlay's own settings (blend, opacity, key, shape, animation). Live, no rebuild. */
    fun updateOverlay(id: String, rebuild: Boolean = false, f: (OverlayClip) -> OverlayClip) {
        val p = project ?: return
        val now = System.currentTimeMillis()
        val pushUndo = now - lastGradeUndoAt > 1500
        lastGradeUndoAt = now
        val next = p.mapOverlay(id, f)
        commit(next, rebuild = rebuild, undoable = pushUndo)
        syncHolder(next)
        redraw()
    }

    /** Moves an overlay on the timeline (start ms) and to a layer. */
    fun moveOverlay(id: String, offsetMs: Long, layer: Int) {
        val p = project ?: return
        val o = p.overlay(id) ?: return
        val maxStart = (p.totalMs() - 100L).coerceAtLeast(0L)
        val off = offsetMs.safeIn(0L, maxStart)
        commit(TimelineOps.moveOverlay(p, id, off, layer), rebuild = true, undoable = true)
        if (o.offsetMs != off) message = null
    }

    private fun splitOverlay(o: OverlayClip): Boolean {
        val p = project ?: return false
        val local = TimelineOps.frameMs(p, TimelineOps.frameAt(p, positionMs)) - o.offsetMs
        if (local < TimelineOps.MIN_MS || local > o.clip.lengthMs - TimelineOps.MIN_MS) {
            message = "Move the playhead inside the overlay (not at its edge) to split."
            return true
        }
        val c = o.clip
        val cut = c.startMs + (local * (if (c.isImage) 1f else c.speed)).toLong()
        val a = o.copy(clip = c.copy(endMs = cut))
        val b = o.copy(clip = c.copy(id = newId(), startMs = cut), offsetMs = o.offsetMs + local)
        commit(p.copy(overlays = p.overlays.flatMap { if (it.id == o.id) listOf(a, b) else listOf(it) }))
        selection = Selection.Clip(b.id)
        return true
    }

    /** Attaches the selected overlay to the subject under it in the main video (AI tracker). */
    fun trackOverlay() {
        val p = project ?: return
        val o = selectedOverlay ?: return
        val i = p.clipIndexAt(positionMs)
        if (i < 0) return
        val main = p.clips[i]
        if (main.isImage) { message = "Tracking needs a video under the overlay"; return }
        pause()
        val compUs = playheadCompUs(main)
        val a = holder.anim[main.id] ?: return
        val map = holder.mappingAt(main.id, compUs) ?: return
        val t = transformOf(o.clip)
        // Overlay centre / size in the frame → box in the main clip's source.
        val px = (0.5f + t.x) * a.canvasW
        val py = (0.5f + t.y) * a.canvasH
        val src = map.toSource(px.toDouble(), py.toDouble())
        val k = map.scaleAt(px.toDouble(), py.toDouble()).toFloat()
        val (sw, sh) = sourceSize(o.clip)
        val (pw, ph) = Geometry.pictureSize(t, sw, sh)
        val fit = kotlin.math.min(a.canvasW / pw, a.canvasH / ph) * t.scale
        val boxW = (pw * fit * k / a.srcW).coerceIn(0.03f, 0.9f)
        val boxH = (ph * fit * k / a.srcH).coerceIn(0.03f, 0.9f)
        val bx = (src[0].toFloat() / a.srcW).coerceIn(0f, 1f)
        val by = (src[1].toFloat() / a.srcH).coerceIn(0f, 1f)
        val anchorUs = a.timing.sourceUs(compUs)
        val key = "ov_" + o.id
        if (trackJobs[key]?.isActive == true) return
        trackProgress[key] = 0f
        trackJobs[key] = viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]
                    var last = -1f
                    SubjectTracker.track(
                        ctx, Uri.parse(main.uri), main.startMs * 1000L, main.endMs * 1000L, anchorUs, bx, by, boxW, boxH,
                        onProgress = { f -> if (f - last >= 0.01f) { last = f; viewModelScope.launch { trackProgress[key] = f } } },
                        isCancelled = { job?.isActive == false },
                    )
                }
                if (raw.size < 2) { message = "Couldn't follow the subject"; return@launch }
                val file = "trk_${key}_${System.currentTimeMillis()}.bin"
                withContext(Dispatchers.IO) { raw.save(File(trackDir, file)) }
                val box = withContext(Dispatchers.Default) { raw.refined() }
                synchronized(trackCache) { trackCache[file] = box }
                // Offset so the overlay stays where it is now relative to the subject.
                val b = holder.boxInFrame(main.id, box, compUs)
                val offX = if (b != null) (0.5f + t.x) - b[0] else 0f
                val offY = if (b != null) (0.5f + t.y) - b[1] else 0f
                val follow = com.cineforge.app.model.OverlayFollow(main.id, file, offX, offY, b?.get(2) ?: 0f, true, t.scale)
                lastGradeUndoAt = 0L
                updateOverlay(o.id) { it.copy(follow = follow) }
                message = "Overlay follows the subject"
            } finally {
                trackProgress.remove(key)
            }
        }
    }


    /**
     * Eyedropper: reads the overlay's own (un-keyed, un-graded) colour under frame point (fx, fy)
     * from its source frame, averaged over a small patch, and sets it as the key colour.
     */
    fun pickKeyColor(fx: Float, fy: Float) {
        val o = selectedOverlay ?: return
        eyedropper = false
        viewModelScope.launch {
            val color = sourceColor(o.clip, fx, fy, "Tap on the overlay to pick its screen colour") ?: return@launch
            lastGradeUndoAt = 0L
            updateOverlay(o.id) { it.copy(key = (it.key ?: com.cineforge.app.model.ChromaKey()).copy(enabled = true, color = color)) }
        }
    }

    /** Skin correction works around the skin tone under frame point (fx, fy). */
    private fun pickSkin(fx: Float, fy: Float) {
        val c = shotClip() ?: return
        viewModelScope.launch {
            val q = sourceColor(c, fx, fy, "Tap on the picture") ?: return@launch
            val r = ((q shr 16) and 255) / 255f; val g = ((q shr 8) and 255) / 255f; val b = (q and 255) / 255f
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val cb = (b - y) * 0.564f; val cr = (r - y) * 0.713f
            if (kotlin.math.hypot(cb, cr) < 0.012f) { message = "That spot has almost no colour. Tap a cheek or the forehead."; return@launch }
            lastGradeUndoAt = 0L
            update(params.copy(skinKey = listOf(cb, cr)))
            note("Skin tone picked. The sliders now work on this skin.")
        }
    }

    /** The clip's own (ungraded) colour under frame point (fx, fy) at the playhead, averaged over a small patch; tells the user when it can't. */
    private suspend fun sourceColor(clip: VideoClip, fx: Float, fy: Float, outside: String): Int? {
        val compUs = playheadCompUs(clip)
        val a = holder.anim[clip.id] ?: return null
        val map = holder.mappingAt(clip.id, compUs) ?: return null
        val s = map.toSource((fx * a.canvasW).toDouble(), (fy * a.canvasH).toDouble())
        val u = (s[0] / a.srcW).toFloat()
        val v = (s[1] / a.srcH).toFloat()
        if (u !in 0f..1f || v !in 0f..1f) { message = outside; return null }
        val srcUs = a.timing.sourceUs(compUs)
        val color = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = if (clip.isImage) {
                    com.cineforge.app.engine.Pictures.decode(ctx, Uri.parse(clip.uri)) { d, info ->
                        val k = 1280f / kotlin.math.max(info.size.width, info.size.height)
                        if (k < 1f) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
                        d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } else {
                    val r = com.cineforge.app.engine.SafeRetriever()
                    try {
                        r.setDataSource(ctx, Uri.parse(clip.uri))
                        r.getScaledFrameAtTime(srcUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST, 1280, 1280)
                    } finally { r.release() }
                } ?: return@runCatching null
                // If the frame came back unrotated, read it in display orientation.
                val swapped = (bmp.width > bmp.height) != (a.srcW > a.srcH) && kotlin.math.abs(a.srcW - a.srcH) > 1f
                val bx = if (swapped) v else u
                val by = if (swapped) 1f - u else v
                val cx = (bx * (bmp.width - 1)).toInt()
                val cy = (by * (bmp.height - 1)).toInt()
                var r = 0; var g = 0; var b = 0; var n = 0
                for (dy in -3..3) for (dx in -3..3) {
                    val x = (cx + dx).safeIn(0, bmp.width - 1)
                    val y = (cy + dy).safeIn(0, bmp.height - 1)
                    val px = bmp.getPixel(x, y)
                    r += (px shr 16) and 255; g += (px shr 8) and 255; b += px and 255; n++
                }
                ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
            }.getOrNull()
        }
        if (color == null) message = "Couldn't read that frame"
        return color
    }

    fun cancelOverlayTrack() { selectedOverlay?.let { trackJobs["ov_" + it.id]?.cancel() } }
    fun overlayTrackProgress(id: String): Float? = trackProgress["ov_$id"]
    fun untrackOverlay() { selectedOverlay?.let { o -> lastGradeUndoAt = 0L; updateOverlay(o.id) { it.copy(follow = null) } } }

    fun splitAtPlayhead() {
        val p = project ?: return
        val s = selection
        if (s is Selection.Clip) p.overlay(s.id)?.let { if (splitOverlay(it)) return }
        if (s is Selection.Audio) {
            val a = p.audio.firstOrNull { it.id == s.id } ?: return
            val local = TimelineOps.frameMs(p, TimelineOps.frameAt(p, positionMs)) - a.offsetMs
            if (local < TimelineOps.MIN_MS || local > a.lengthMs - TimelineOps.MIN_MS) {
                message = "Move the playhead inside the audio to split it."
                return
            }
            val first = a.copy(endMs = a.startMs + local, fadeOutMs = 0)
            val second = a.copy(id = newId(), startMs = a.startMs + local, offsetMs = a.offsetMs + local, fadeInMs = 0)
            commit(p.copy(audio = p.audio.flatMap { if (it.id == a.id) listOf(first, second) else listOf(it) }))
            return
        }
        val i = p.clipIndexAt(positionMs)
        if (i < 0) return
        val c = p.clips[i]
        if (c.gap) { note("That's empty space. Move the playhead onto a clip to split it."); return }
        if (TimelineOps.locked(p, "v")) { message = "The main track is locked."; return }
        val localTimeline = TimelineOps.frameMs(p, TimelineOps.frameAt(p, positionMs)) - p.clipStartMs(i)
        if (localTimeline < TimelineOps.MIN_MS || localTimeline > c.lengthMs - TimelineOps.MIN_MS) {
            message = "Move the playhead inside a clip (not at its edge) to split."
            return
        }
        val cut = c.startMs + (localTimeline * c.speed).toLong()
        val a = c.copy(endMs = cut)
        val b = c.copy(id = newId(), startMs = cut)
        val list = p.clips.toMutableList()
        list[i] = a
        list.add(i + 1, b)
        // Its detached sound is cut at the same place, so both halves keep theirs.
        val audio = p.audio.flatMap { s ->
            if (s.link != c.id || cut <= s.startMs + 1 || cut >= s.endMs - 1) listOf(s)
            else listOf(s.copy(endMs = cut, fadeOutMs = 0L), s.copy(id = newId(), startMs = cut, fadeInMs = 0L, link = b.id))
        }
        commit(p.copy(clips = list, audio = audio))
        selection = Selection.Clip(b.id)
    }

    fun deleteSelected() {
        val p = project ?: return
        when (val s = selection) {
            is Selection.Clip -> if (!deleteIds(setOf(s.id))) return
            is Selection.Audio -> if (!deleteIds(setOf(s.id))) return
            is Selection.Cut -> {
                setTransition(s.clipId, null)
                return
            }
            Selection.None -> return
        }
        selection = Selection.None
    }

    fun duplicateSelected() {
        val p = project ?: return
        when (val s = selection) {
            is Selection.Clip -> {
                p.overlay(s.id)?.let { o ->
                    val copy = o.copy(clip = o.clip.copy(id = newId()), layer = TimelineOps.freeLayer(p, o.offsetMs, o.clip.lengthMs), follow = null)
                    commit(p.copy(overlays = p.overlays + copy))
                    selection = Selection.Clip(copy.id)
                    return
                }
                val i = p.clips.indexOfFirst { it.id == s.id }
                if (i < 0) return
                val copy = p.clips[i].copy(id = newId())
                val list = p.clips.toMutableList()
                list.add(i + 1, copy)
                commit(p.copy(clips = list))
                selection = Selection.Clip(copy.id)
            }
            is Selection.Audio -> {
                val a = p.audio.firstOrNull { it.id == s.id } ?: return
                val copy = a.copy(id = newId(), offsetMs = a.offsetMs + a.lengthMs, link = null)
                commit(p.copy(audio = p.audio + copy))
                selection = Selection.Audio(copy.id)
            }
            is Selection.Cut, Selection.None -> Unit
        }
    }

    fun moveSelectedClip(direction: Int) {
        val p = project ?: return
        val s = selection as? Selection.Clip ?: return
        val i = p.clips.indexOfFirst { it.id == s.id }
        val j = i + direction
        if (i < 0 || j !in p.clips.indices) return
        val list = p.clips.toMutableList()
        val tmp = list[i]
        list[i] = list[j]
        list[j] = tmp
        commit(p.copy(clips = list))
    }

    private fun updateClip(id: String, f: (VideoClip) -> VideoClip) {
        val p = project ?: return
        commit(p.mapClip(id) { f(it) })
    }

    private fun updateAudio(id: String, f: (AudioClip) -> AudioClip) {
        val p = project ?: return
        commit(p.copy(audio = p.audio.map { if (it.id == id) f(it) else it }))
    }

    fun setClipTrim(id: String, start: Long, end: Long) = updateClip(id) { c ->
        val s = start.safeIn(0L, c.sourceDurationMs - 100)
        c.copy(startMs = s, endMs = end.safeIn(minOf(s + 100, c.sourceDurationMs), c.sourceDurationMs))
    }

    fun setClipSpeed(id: String, speed: Float) = updateClip(id) { it.copy(speed = speed.coerceIn(0.25f, 4f)) }

    // ---- Auto-edit: best moments, on the beat, with a Hollywood look
    var autoBusy by mutableStateOf<String?>(null)
        private set

    /**
     * Builds a new project from the clips and the music: the best moments (sharp, steady, well lit,
     * colourful) cut on the beat with a cinematic rhythm ([pace] 0 calm, 1 cinematic, 2 fast),
     * Hollywood transitions and the [look] template. [maxSec] 0 = the length of the song.
     * The original project is kept unchanged.
     */
    fun autoEdit(look: com.cineforge.app.ui.Template?, pace: Int, maxSec: Int) {
        val p = project ?: return
        if (autoBusy != null) return
        val music = p.audio.firstOrNull { it.kind == com.cineforge.app.model.AudioClip.KIND_MUSIC } ?: run {
            message = "Add a music track first (Audio → Music & sound). Auto-edit cuts your clips to its beat."; return
        }
        val sources = p.clips.distinctBy { it.uri }
        if (sources.isEmpty()) { message = "Add some clips first."; return }
        autoBusy = "Listening to the music…"
        viewModelScope.launch {
            try {
                val beats = withContext(Dispatchers.IO) { com.cineforge.app.engine.SoundDesign.beats(ctx, music.uri) }
                    ?: run { message = "Couldn't read the beat of this song."; return@launch }
                val sc = HashMap<String, FloatArray>()
                sources.forEachIndexed { i, c ->
                    autoBusy = "Finding the best moments… ${i + 1}/${sources.size}"
                    sc[c.uri] = withContext(Dispatchers.Default) { com.cineforge.app.engine.AutoEdit.score(ctx, c) }
                }
                autoBusy = "Building the edit…"
                // Beat times on the new timeline (the music keeps its position).
                val bt = beats.timesSec.map { (music.offsetMs + it * 1000 - music.startMs).toLong() }
                    .filter { it >= 0 && it <= music.offsetMs + music.lengthMs }
                val songEnd = music.offsetMs + music.lengthMs
                val end = if (maxSec > 0) min(songEnd, maxSec * 1000L) else songEnd
                val pattern = when (pace) { 0 -> intArrayOf(4, 4, 8); 2 -> intArrayOf(1, 2, 1, 1, 2); else -> intArrayOf(2, 4, 2, 2, 4) }
                val bounds = ArrayList<Long>()
                var bi = bt.indexOfFirst { it >= 800 }.coerceAtLeast(0)
                var k = 0
                while (bi < bt.size && bt[bi] <= end) { bounds += bt[bi]; bi += pattern[k % pattern.size]; k++ }
                if (bounds.isEmpty() || bounds.last() < end - 400) bounds += end
                val slots = ArrayList<Long>(); var prev = 0L
                for (b in bounds) { if (b - prev >= 400) { slots += b - prev; prev = b } }
                val picks = com.cineforge.app.engine.AutoEdit.pick(sources, sc, slots)
                if (picks.isEmpty()) { message = "Not enough footage for an edit to this song. Add more clips or choose a shorter length."; return@launch }
                val clips = picks.map { pk ->
                    pk.clip.copy(id = com.cineforge.app.model.newId(), startMs = pk.startMs, endMs = (pk.startMs + pk.lenMs).coerceAtMost(pk.clip.sourceDurationMs),
                        speed = 1f, rampPreset = 0, rampCurve = null, keyframes = emptyList(), grade = null, stab = null)
                }
                val tType = if (pace == 2) "swhip" else "dissolve"
                val tMs = when (pace) { 0 -> 1000L; 2 -> 450L; else -> 700L }
                val every = if (pace == 0) 2 else 4
                val trans = clips.mapIndexedNotNull { i, c -> if (i > 0 && i % every == 0) Transition(c.id, tType, tMs) else null }
                val np = p.copy(
                    id = com.cineforge.app.model.newId(), name = "${p.name} · Auto-edit", createdAt = System.currentTimeMillis(),
                    clips = clips, transitions = trans, overlays = emptyList(),
                    intro = Transition(Transition.INTRO, "dip", 1200L), outro = Transition(Transition.OUTRO, "dip", 1600L),
                    transitionSfx = if (pace == 2) 1 else p.transitionSfx,
                )
                withContext(Dispatchers.IO) { store.save(np) }
                open(np)
                look?.let { applyTemplate(it, keepColours = false, cinemaBars = true, wholeVideo = true) }
                message = "Auto-edit ready: ${clips.size} shots cut to the beat (${beats.bpm.toInt()} BPM)${look?.let { " with the ${it.name} look" } ?: ""}. Your original project is unchanged."
            } catch (e: Throwable) {
                CrashLog.error("autoedit", e)
                message = "Auto-edit didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                autoBusy = null
            }
        }
    }

    // ---------------------------------------------------------------- titles, trailer sounds, trailer builder
    var titleBusy by mutableStateOf(false)
        private set

    private fun frameAspect(p: Project) = com.cineforge.app.model.Project.aspectRatio(p.aspect)

    /** A title (transparent PNG) as an overlay at the playhead, with fades and a slow push for big titles. */
    fun addTitle(style: com.cineforge.app.engine.Titles.Style, l1: String, l2: String, durMs: Long, behindPeople: Boolean = false, fx: Int = 0) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add a clip first, then titles on top of it."; return }
        if (l1.isBlank() && l2.isBlank()) { message = "Type the title text first."; return }
        titleBusy = true
        viewModelScope.launch {
            try {
                val (f, letters) = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.renderWithLetters(ctx, style, l1.trim(), l2.trim(), frameAspect(p)) }
                placeTitle(f, style.label, durMs, push = style.push && fx != 1 && fx != 7, scaleTo = 1f, crawlH = 0f, people = if (behindPeople) OverlayClip.PEOPLE_BEHIND else OverlayClip.PEOPLE_FRONT, fx = fx, letters = letters)
            } finally { titleBusy = false }
        }
    }

    /** End credits: one tall image crawling up from below the frame to above it. */
    fun addCrawl(title: String, text: String, secPerScreen: Float = 9f) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add a clip first."; return }
        if (text.isBlank()) { message = "Type the credits first (one per line, \"Role: Name\")."; return }
        titleBusy = true
        viewModelScope.launch {
            try {
                val (f, hF) = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.crawl(ctx, title.trim(), text, frameAspect(p)) }
                val dur = ((1f + hF) * secPerScreen * 1000f).toLong().coerceIn(4000L, 180_000L)
                placeTitle(f, "End credits", dur, push = false, scaleTo = 1f, crawlH = hF)
            } finally { titleBusy = false }
        }
    }

    private fun placeTitle(f: java.io.File, name: String, durMs: Long, push: Boolean, scaleTo: Float, crawlH: Float, people: Int = 0, fx: Int = 0, letters: List<Float> = emptyList()) {
        var p = project ?: return
        val total = p.totalMs()
        val at = positionMs.safeIn(0L, (total - 500L).coerceAtLeast(0L))
        val len = durMs.coerceAtMost((total - at).coerceAtLeast(500L))
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        val fa = frameAspect(p)
        val tracks = ArrayList<KeyTrack>()
        var tr = ClipTransform(scale = scaleTo, autoFill = false)
        if (crawlH > 0f) {
            // Fit a tall image to the frame width: scale = image height in frame heights.
            tr = tr.copy(scale = crawlH)
            val y0 = 0.5f + crawlH / 2f; val y1 = -(0.5f + crawlH / 2f)
            tracks += KeyTrack("tx.y", listOf(Keyframe(0L, y0, Ease.LINEAR), Keyframe(len * 1000L, y1, Ease.LINEAR)))
            tr = tr.copy(y = y0)
        } else if (push) {
            tracks += KeyTrack("tx.scale", listOf(Keyframe(0L, 1f, Ease.LINEAR), Keyframe(len * 1000L, 1.045f, Ease.LINEAR)))
        }
        val clip = com.cineforge.app.model.VideoClip(
            uri = android.net.Uri.fromFile(f).toString(), name = name, sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS,
            startMs = 0L, endMs = len, width = o.outWidth, height = o.outHeight, isImage = true, hasAudio = false,
            transform = tr, keyframes = tracks,
        )
        val layer = TimelineOps.freeLayer(p, at, len)
        val fade = if (crawlH > 0f) 0L else 900L
        p = p.copy(overlays = p.overlays + OverlayClip(clip = clip, offsetMs = at, layer = layer, people = people,
            titleFx = fx, titleMs = com.cineforge.app.engine.TITLE_FX_TIME[fx.coerceIn(0, 8)], letters = letters,
            anim = com.cineforge.app.model.OverlayAnim(inType = if (fade > 0 && fx == 0) 1 else 0, inMs = fade, outType = if (fade > 0) 1 else 0, outMs = fade)))
        commit(p)
        selection = Selection.Clip(clip.id)
        message = "$name added at ${fmtSec(at)}. Move or trim it on the overlay track."
    }

    private fun fmtSec(ms: Long) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

    /** A trailer sound at the playhead (build-ups end there, hits start there). */
    fun addTrailerSound(k: com.cineforge.app.engine.TrailerSounds.Kind) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add a clip first."; return }
        titleBusy = true
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val f = withContext(Dispatchers.Default) { com.cineforge.app.engine.TrailerSounds.file(ctx, k) }
                val len = (k.sec * 1000).toLong()
                val at = if (k.peakAtEnd) positionMs - len else positionMs
                val skip = if (at < 0) -at else 0L
                addAudioLayer(android.net.Uri.fromFile(f).toString(), k.label, AudioClip.KIND_SFX, len, 0L)
                val cur = still(filmId) ?: return@launch
                val a = cur.audio.lastOrNull() ?: return@launch
                val total = cur.totalMs()
                val off = at.coerceAtLeast(0L)
                val end = min(len, skip + (total - off)).coerceAtLeast(skip + 200L)
                commit(cur.copy(audio = cur.audio.map { if (it.id == a.id) it.copy(startMs = skip, endMs = end, offsetMs = off, volume = 0.9f) else it }))
            } finally { titleBusy = false }
        }
    }

    var trailerBusy by mutableStateOf<String?>(null)
        private set

    /**
     * Builds a trailer as a NEW project: black title cards with booms, a slow act, a faster act,
     * a fast montage under a riser, a braam on the main title, and an end card.
     */
    /** Trailer genres: look, cards, slow-mo, shakes, film burns and sounds that fit. */
    class Genre(val name: String, val look: String, val cards: List<String>, val end: String, val ramp: Int,
                val shake: Boolean, val burn: Boolean, val whoosh: Boolean, val impacts: Boolean, val dissolveMs: Long, val tick: Boolean)
    val genres = listOf(
        Genre("Action", "Blockbuster", listOf("THIS SUMMER", "ONE CHANCE", "NO WAY BACK"), "COMING SOON", 2, true, true, false, true, 700L, true),
        Genre("Epic", "Anamorphic Epic", listOf("IN A WORLD", "BEYOND THE HORIZON", "ONE JOURNEY"), "COMING SOON", 1, false, true, false, false, 1100L, false),
        Genre("Thriller", "Night Thriller", listOf("SOME DOORS", "SHOULD STAY", "CLOSED"), "COMING SOON", 3, true, false, false, true, 500L, true),
        Genre("Drama", "Golden Drama", listOf("EVERY STORY", "HAS A HEART", "THIS IS OURS"), "SOON", 5, false, false, false, false, 1400L, false),
        Genre("Adventure", "Anamorphic Gold", listOf("SOMEWHERE OUT THERE", "THE ROAD CALLS", "GO"), "COMING SOON", 1, false, true, true, false, 800L, false),
    )

    fun buildTrailer(title: String, cards: List<String>, endCard: String, lengthSec: Int, genre: Int = -1) {
        val p = project ?: return
        if (trailerBusy != null) return
        val g0 = genres.getOrNull(genre)
        val sources = p.clips.filter { !it.isImage }.distinctBy { it.uri }
        if (sources.isEmpty()) { message = "Add some video clips first."; return }
        trailerBusy = "Finding the best moments…"
        viewModelScope.launch {
            try {
                val sc = HashMap<String, FloatArray>()
                sources.forEachIndexed { i, c ->
                    trailerBusy = "Finding the best moments… ${i + 1}/${sources.size}"
                    sc[c.uri] = withContext(Dispatchers.Default) { com.cineforge.app.engine.AutoEdit.score(ctx, c) }
                }
                trailerBusy = "Building the trailer…"
                // On the beat: with a song, every shot and card lasts whole beats from its first beat.
                val song = p.audio.firstOrNull { it.kind == AudioClip.KIND_MUSIC }
                var period = 0L; var firstBeatMs = 0L
                if (g0 != null && song != null) withContext(Dispatchers.Default) {
                    com.cineforge.app.engine.SoundDesign.beats(ctx, song.uri)?.let { b ->
                        if (b.bpm in 60.0..200.0) {
                            period = (60_000.0 / b.bpm).toLong()
                            firstBeatMs = (b.timesSec.firstOrNull { it * 1000 >= song.startMs }?.times(1000)?.toLong() ?: song.startMs) - song.startMs
                        }
                    }
                }
                fun q(ms: Long) = if (period > 0) max(1L, kotlin.math.round(ms.toDouble() / period).toLong()) * period else ms
                val k = (lengthSec / 30f).coerceIn(1f, 2f)
                val a1 = (3 * k).toInt(); val a2 = (4 * k).toInt(); val a3 = (6 * k).toInt()
                val slots = List(a1) { q(2600L) } + List(a2) { q(1500L) } + List(a3) { q(750L) }
                val picks = com.cineforge.app.engine.AutoEdit.pick(sources, sc, slots)
                if (picks.size < 4) { message = "Not enough footage for a trailer. Add more clips."; return@launch }
                val fa = frameAspect(p)
                val blackF = withContext(Dispatchers.IO) { com.cineforge.app.engine.Titles.black(ctx, fa) }
                fun black(ms: Long) = com.cineforge.app.model.VideoClip(uri = android.net.Uri.fromFile(blackF).toString(), name = "Black",
                    sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS, startMs = 0L, endMs = ms, width = 640, height = (640 / fa).toInt(),
                    isImage = true, hasAudio = false, grade = GradeParams())
                fun shot(i: Int) = picks[i].let { pk -> pk.clip.copy(id = com.cineforge.app.model.newId(), startMs = pk.startMs,
                    endMs = (pk.startMs + pk.lenMs).coerceAtMost(pk.clip.sourceDurationMs), speed = 1f, rampPreset = 0, rampCurve = null,
                    keyframes = emptyList(), stab = null, volume = 0.35f) }
                val n1 = min(a1, picks.size); val n2 = min(a2, picks.size - n1); val n3 = picks.size - n1 - n2
                val clips = ArrayList<com.cineforge.app.model.VideoClip>()
                val trans = ArrayList<Transition>()
                data class Card(val at: Long, val len: Long, val style: com.cineforge.app.engine.Titles.Style, val l1: String, val l2: String)
                val cardList = ArrayList<Card>()
                val hits = ArrayList<Pair<Long, com.cineforge.app.engine.TrailerSounds.Kind>>()
                var t = 0L
                val act2 = ArrayList<Int>(); val montage = ArrayList<Int>(); val actStarts = ArrayList<Int>()
                fun addCard(len0: Long, style: com.cineforge.app.engine.Titles.Style, l1: String, l2: String = "") {
                    val len = q(len0)
                    clips += black(len); if (l1.isNotBlank() || l2.isNotBlank()) cardList += Card(t, len, style, l1, l2); t += len
                }
                fun addShots(from: Int, count: Int, dissolve: Boolean, into: MutableList<Int>? = null) {
                    actStarts += clips.size
                    for (i in from until from + count) {
                        val c = shot(i); if (dissolve && i > from) trans += Transition(c.id, "dissolve", g0?.dissolveMs ?: 900L)
                        into?.add(clips.size)
                        clips += c; t += c.lengthMs
                    }
                }
                val c1 = cards.getOrNull(0).orEmpty().ifBlank { g0?.cards?.getOrNull(0).orEmpty() }
                val c2 = cards.getOrNull(1).orEmpty().ifBlank { g0?.cards?.getOrNull(1).orEmpty() }
                val c3 = cards.getOrNull(2).orEmpty().ifBlank { g0?.cards?.getOrNull(2).orEmpty() }
                addCard(2800L, com.cineforge.app.engine.Titles.Style.TRAILER, c1)
                addShots(0, n1, dissolve = true)
                hits += t to com.cineforge.app.engine.TrailerSounds.Kind.BOOM
                addCard(2300L, com.cineforge.app.engine.Titles.Style.TRAILER, c2)
                addShots(n1, n2, dissolve = false, into = act2)
                hits += t to com.cineforge.app.engine.TrailerSounds.Kind.IMPACT
                addCard(2000L, com.cineforge.app.engine.Titles.Style.TRAILER, c3)
                val montageStart = t
                addShots(n1 + n2, n3, dissolve = false, into = montage)
                val titleAt = t
                hits += t to com.cineforge.app.engine.TrailerSounds.Kind.BRAAM
                addCard(4200L, com.cineforge.app.engine.Titles.Style.FEATURE, title.ifBlank { p.name })
                addCard(3000L, com.cineforge.app.engine.Titles.Style.CREDIT, "", endCard.ifBlank { g0?.end ?: "COMING SOON" })
                // The genre's camera: slow motion on the hero shot, hits shaking the frame, film burns on act breaks.
                val montageCuts = ArrayList<Long>()
                if (g0 != null) {
                    fun key(id: String, us: Long, v: Float) = Keyframe(us, v, Ease.SMOOTH)
                    if (g0.ramp > 0) {
                        val pool = if (montage.size >= 3) montage else act2
                        pool.getOrNull(pool.size / 2)?.let { i -> clips[i] = clips[i].copy(rampPreset = g0.ramp) }
                    }
                    if (g0.shake) for (i in montage) {
                        val c = clips[i]; val s0 = c.startMs * 1000L
                        clips[i] = c.copy(keyframes = c.keyframes + KeyTrack("shake", listOf(key(c.id, s0, 0f), key(c.id, s0 + 40_000L, 1.1f), key(c.id, s0 + 300_000L, 0.4f), key(c.id, s0 + 800_000L, 0f))))
                    }
                    if (g0.burn) for (i in listOfNotNull(act2.firstOrNull(), montage.firstOrNull())) {
                        val c = clips[i]; val s0 = c.startMs * 1000L
                        clips[i] = c.copy(keyframes = c.keyframes + KeyTrack("filmBurn", listOf(key(c.id, s0, 0f), key(c.id, s0 + 400_000L, 1f), key(c.id, s0 + 1_000_000L, 0f))))
                    }
                    var tt = 0L
                    for ((i, c) in clips.withIndex()) { if (i in montage && i != montage.first()) montageCuts += tt; tt += c.lengthMs }
                }
                t = clips.sumOf { it.lengthMs }
                val total = t
                // Cards (overlays)
                val overlays = ArrayList<OverlayClip>()
                for (cd in cardList) {
                    val f = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.render(ctx, cd.style, cd.l1, cd.l2, fa) }
                    val len = cd.len - 300L
                    overlays += OverlayClip(clip = com.cineforge.app.model.VideoClip(uri = android.net.Uri.fromFile(f).toString(), name = "Title",
                        sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS, startMs = 0L, endMs = len, width = com.cineforge.app.engine.Titles.W,
                        height = (com.cineforge.app.engine.Titles.W / fa).toInt(), isImage = true, hasAudio = false, transform = ClipTransform(autoFill = false),
                        keyframes = listOf(KeyTrack("tx.scale", listOf(Keyframe(0L, 1f, Ease.LINEAR), Keyframe(len * 1000L, 1.05f, Ease.LINEAR))))),
                        offsetMs = cd.at + 150L, layer = 0,
                        anim = com.cineforge.app.model.OverlayAnim(inType = 1, inMs = 700L, outType = 1, outMs = 600L))
                }
                // The score: the project's music if it has one, else the drone bed; plus hits, a riser and a swell.
                val audio = ArrayList<AudioClip>()
                fun sfx(kind: com.cineforge.app.engine.TrailerSounds.Kind, at: Long, vol: Float = 0.9f) {
                    val f = com.cineforge.app.engine.TrailerSounds.file(ctx, kind)
                    val len = (kind.sec * 1000).toLong()
                    val off = if (kind.peakAtEnd) at - len else at
                    val skip = if (off < 0) -off else 0L
                    val o2 = off.coerceAtLeast(0L)
                    val end = min(len, skip + total - o2)
                    if (end - skip > 150) audio += AudioClip(uri = android.net.Uri.fromFile(f).toString(), name = kind.label, kind = AudioClip.KIND_SFX,
                        sourceDurationMs = len, startMs = skip, endMs = end, offsetMs = o2, volume = vol)
                }
                withContext(Dispatchers.Default) {
                    val music = p.audio.firstOrNull { it.kind == AudioClip.KIND_MUSIC }
                    if (music != null) { val st0 = music.startMs + firstBeatMs
                        audio += music.copy(id = com.cineforge.app.model.newId(), startMs = st0, offsetMs = 0L, endMs = min(music.endMs, st0 + titleAt), volume = 0.7f, fadeInMs = 1500L, fadeOutMs = 400L) }
                    else {
                        var at = 0L
                        while (at < titleAt) { sfx(com.cineforge.app.engine.TrailerSounds.Kind.DRONE, at, 0.6f); at += 40_000L }
                        audio.lastOrNull()?.let { d -> audio[audio.lastIndex] = d.copy(endMs = min(d.endMs, d.startMs + titleAt - d.offsetMs)) }
                    }
                    for ((at, kind) in hits) sfx(kind, at)
                    sfx(com.cineforge.app.engine.TrailerSounds.Kind.SWELL, hits.first().first, 0.7f)
                    sfx(com.cineforge.app.engine.TrailerSounds.Kind.RISER, titleAt, 0.8f)
                    if (titleAt - montageStart > 3000 && (g0 == null || g0.tick)) sfx(com.cineforge.app.engine.TrailerSounds.Kind.TICK, montageStart, 0.45f)
                    if (g0 != null) montageCuts.forEachIndexed { i, at ->
                        if (g0.impacts && i % 2 == 1) sfx(com.cineforge.app.engine.TrailerSounds.Kind.IMPACT, at, 0.55f)
                        if (g0.whoosh) sfx(com.cineforge.app.engine.TrailerSounds.Kind.WHOOSH, at - 250L, 0.5f)
                    }
                    sfx(com.cineforge.app.engine.TrailerSounds.Kind.SUBDROP, titleAt, 0.7f)
                    // Trim the ticking so it stops at the title.
                    for (i in audio.indices) {
                        val a = audio[i]
                        if (a.name == com.cineforge.app.engine.TrailerSounds.Kind.TICK.label) audio[i] = a.copy(endMs = min(a.endMs, a.startMs + titleAt - a.offsetMs))
                    }
                }
                val g = p.grade.let { if (it.bars == 0f && fa > 1.5f) it.copy(bars = 2.39f) else it }
                val np = p.copy(
                    id = com.cineforge.app.model.newId(), name = "${p.name} · Trailer", createdAt = System.currentTimeMillis(),
                    clips = clips, transitions = trans, overlays = overlays, audio = audio, grade = g,
                    intro = null, outro = null, transitionSfx = 0, duckMusic = false,
                )
                withContext(Dispatchers.IO) { store.save(np) }
                open(np)
                if (g0 != null) {
                    com.cineforge.app.ui.TEMPLATES.firstOrNull { it.name == g0.look }?.let { applyTemplate(it, keepColours = false, cinemaBars = true, wholeVideo = true) }
                    if (g0.shake) project?.let { cur -> commit(cur.copy(grade = cur.grade.copy(shakeType = 2))) }
                }
                message = if (g0 != null) "${g0.name} trailer ready (${total / 1000}s)${if (period > 0) ", cut on the beat" else ""}: ${picks.size} shots, the ${g0.look} look, slow motion, hits and title cards. Your original project is unchanged."
                    else "Trailer ready (${total / 1000}s): ${picks.size} shots, title cards, booms, a riser and a braam. Your original project is unchanged."
            } catch (e: Throwable) {
                CrashLog.error("trailer", e)
                message = "Trailer didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                trailerBusy = null
            }
        }
    }

    // ---------------------------------------------------------------- memories
    /** What is being prepared for the memories right now, or null. */
    var memoryBusy by mutableStateOf<String?>(null)
        private set
    /** An export that starts when the memories are ready. */
    var exportWaits by mutableStateOf(false)
        private set
    /** Goes up when a memory's pictures are ready (the panel shows them then). */
    var memoryTick by mutableIntStateOf(0)
        private set
    /** The gallery for memories is open, for this style. */
    var pickMemories by mutableStateOf<Int?>(null)
    /** A tool the editor opens when it appears. */
    var wantTool by mutableStateOf<String?>(null)
    private val memoryBad: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    private var memoryJob: kotlinx.coroutines.Job? = null
    private val memoryLock = kotlinx.coroutines.sync.Mutex()
    private val memoryCache = HashMap<String, Pair<List<Any?>, com.cineforge.app.engine.MemoriesRuntime>>()

    private fun cutKey(c: VideoClip) = "${c.uri}|${c.startMs}|${c.endMs}"
    private fun wantsCut(c: VideoClip) = c.memories?.needsCut == true && c.cam3d == null

    private fun memoryRuntime(p: Project, c: VideoClip, timing: ClipTiming): com.cineforge.app.engine.MemoriesRuntime? {
        val m = c.memories ?: return null; val store = com.cineforge.app.engine.MemoriesStore
        val items = m.items.filter { it.uri !in memoryBad }; if (items.isEmpty()) { memoryCache.remove(c.id); return null }
        val files = items.map { store.itemFile(ctx, it) }; val cut = if (wantsCut(c)) store.matteFor(ctx, c) else null
        // A piece of a split clip goes on with the story of the whole.
        val run = TimelineOps.memoryRun(p, c.id); val from = run.takeWhile { it.id != c.id }.sumOf { it.lengthMs } / 1000f; val total = maxOf(run.sumOf { it.lengthMs } / 1000f, from + timing.clipLengthUs / 1e6f)
        val zero = timing.clipStartUs / 1e6f - from
        val beats = if (m.beat) beatMarks.map { it / 1000f - zero }.filter { it > 0.05f && it < total }.toFloatArray() else FloatArray(0)
        // Frozen in another piece of a split clip: every piece shows that one still.
        var stillUs = -1L; var stillCut: java.io.File? = null
        if (m.freeze != 0 && run.size > 1) { var s = 0f; val at = (m.freezeAt * total).coerceAtMost(total - 0.05f); for (k in run) { val l = k.lengthMs / 1000f; if (at < s + l || k.id == run.last().id) { if (k.id != c.id) { stillUs = k.startMs * 1000L + ((at - s).coerceIn(0f, l) * 1e6f * k.speed).toLong(); stillCut = if (wantsCut(k)) store.matteFor(ctx, k) else null }; break }; s += l } }
        val fly = eyePlan(p, c)?.let { e -> com.cineforge.app.engine.EyeRun(e.times, e.track, e.eye, e.inPlate?.takeIf { com.cineforge.app.engine.EyeStore.hasPlate(it) }, e.outPlate?.takeIf { com.cineforge.app.engine.EyeStore.hasPlate(it) }, e.inCut, e.outCut, e.inUs, e.outUs) }
        val key = listOf(m, files, cut, from, total, beats.toList(), stillUs, stillCut, fly?.track, fly?.eye, fly?.inPlate, fly?.outPlate, fly?.inUs, fly?.outUs, fly?.inCut, fly?.outCut)
        memoryCache[c.id]?.let { if (it.first == key) return it.second }
        return com.cineforge.app.engine.MemoriesRuntime(m, files, cut, from, total, beats, if (c.isImage) "" else c.uri, c.fps, stillUs, stillCut, fly).also { memoryCache[c.id] = key to it }
    }

    /** "Into the eye" on [c]: when the camera flies, into which eye, and the stills it needs (made or not). */
    private class EyePlan(val times: com.cineforge.app.engine.EyeTimes, val track: com.cineforge.app.engine.EyeTrack, val eye: Int, val inClip: VideoClip, val inAt: Long, val inPlate: java.io.File?, val inUs: Long, val outClip: VideoClip, val outAt: Long, val outPlate: java.io.File?, val outUs: Long, val inCut: Float, val outCut: Float)
    private fun wantsEye(c: VideoClip) = c.memories?.look == com.cineforge.app.engine.MemoryStyle.EYE && c.cam3d == null && !c.gap
    private fun eyeKey(c: VideoClip) = "eye|${c.uri}|${c.startMs}|${c.endMs}"
    /** Null while nobody has looked for the eyes yet, or when none can be used. */
    private fun eyePlan(p: Project, c: VideoClip): EyePlan? {
        if (!wantsEye(c)) return null; val m = c.memories ?: return null; val store = com.cineforge.app.engine.EyeStore; val mine = store.trackFor(ctx, c) ?: return null
        val n = m.items.count { it.uri !in memoryBad }; if (n == 0) return null; val run = TimelineOps.memoryRun(p, c.id); val total = run.sumOf { it.lengthMs } / 1000f; if (total < 0.3f) return null
        val w = com.cineforge.app.engine.EyeTimes(m, n, total)
        val plan by lazy { TransitionPlanner.plan(p) }
        /** The piece that is shown at [q] seconds, and the moment of the file in it. */
        fun source(q: Float): Pair<VideoClip, Long> {
            var s = 0f; for (k in run) { val l = k.lengthMs / 1000f; if (q < s + l || k.id == run.last().id) { val d = (q - s).coerceIn(0f, l); if (k.isImage) return k to 0L
                val i = p.clips.indexOfFirst { it.id == k.id }; val ct = plan.getOrNull(i); val ramp = ct?.let { TransitionPlanner.rampSegments(k, it) }
                val t = if (ramp != null) ClipTiming.withRamp(0L, k.lengthMs * 1000L, k.startMs * 1000L, k.speed, ramp.first, ramp.second) else ClipTiming(0L, k.lengthMs * 1000L, k.startMs * 1000L, k.speed); return k to t.sourceUs((d * 1e6f).toLong()) }; s += l }
            return c to c.startMs * 1000L
        }
        // Whoever stands still is flown into as they stand there.
        val stop = (m.freezeAt * total).coerceAtMost(total - 0.05f); fun seen(q: Float) = source(if (m.freeze == 2 || m.freeze == 1 && q >= stop) stop else q)
        val (a, au) = seen(w.in_); val (b, bu) = seen(w.out); val ta = store.trackFor(ctx, a) ?: mine; val tb = store.trackFor(ctx, b) ?: mine
        val eye = when (m.eye) { 1 -> 0; 2 -> 1; else -> if (ta === tb) ta.better(au, bu) else ta.better(au) }
        /** The moments the film shows between [f] and [t] seconds, as far as they're in the same file. */
        fun span(k: VideoClip, f: Float, t: Float): LongRange { val x = seen(f); val y = seen(t); val l = (if (x.first.uri == k.uri) x.second else seen((f + t) / 2f).second); val h = (if (y.first.uri == k.uri) y.second else l); return minOf(l, h)..maxOf(l, h) }
        fun pick(t: com.cineforge.app.engine.EyeTrack, k: VideoClip, us: Long, r: LongRange): Long { val at = t.best(us, eye, r.first, r.last); if (at < 0L) return at; val w0 = if (at in r && r.last > r.first) r else (us - 420_000L)..(us + 420_000L); return if (at in w0) store.nearPlate(ctx, k.uri, at, eye, w0.first, w0.last) ?: at else at }
        var pa = pick(ta, a, au, span(a, w.inFrom, w.inTo)); var pb = pick(tb, b, bu, span(b, w.outFrom, w.outTo)); if (pa < 0L) pa = pb; if (pb < 0L) pb = pa; if (pa < 0L) return EyePlan(w, mine, eye, a, -1L, null, au, b, -1L, null, bu, w.in_, w.out)
        /** When the film shows the very moment of the still: there they change over, and nobody sees it. */
        fun cut(us: Long, f: Float, t: Float, else_: Float): Float { var best = else_; var d = 30_000L; var q = f; while (q <= t) { val e = kotlin.math.abs(seen(q).second - us); if (e < d) { d = e; best = q }; q += 1f / 120f }; return best }
        val ca = cut(pa, w.inFrom, w.inTo, w.in_); val cb = cut(pb, w.outFrom, w.outTo, w.out)
        fun file(k: VideoClip, us: Long) = store.plateFile(ctx, k.uri, us, eye).takeIf { it.name !in memoryBad }
        val fa = file(a, pa); val fb = file(b, pb); return EyePlan(w, mine, eye, a, pa, fa ?: fb, seen(ca).second, b, pb, fb ?: fa, seen(cb).second, ca, cb)
    }

    /** What to know about the eye in the clip, or null when all is well. */
    fun eyeNote(c: VideoClip): String? {
        if (!wantsEye(c) || memoryBusy != null) return null; val p = project ?: return null; if (eyeKey(c) in memoryBad) return "This clip couldn't be searched for an eye. The memories play without the flight."
        val e = eyePlan(playable(p), c) ?: return null; val f = e.inPlate ?: return "No open eye found here. Use a clip where your face is close and well lit, with your eyes open. Without it the memories simply play."
        val h = com.cineforge.app.engine.EyeStore.head(f) ?: return null; val px = h.r * (if (c.width > 0) c.width else 1920)
        return if (px < 7f) "Your eye is small in this clip. A closer shot looks better." else if (h.around < 0.12f) "This clip is very dark. It works, more light looks better." else null
    }

    /** What still has to be made: a memory's pictures, (null) the cut-out of the person, or for the flight into an eye its path through the clip (-1) and the stills (their moment and eye). */
    private class EyeJob(val clip: VideoClip, val us: Long, val eye: Int, val file: java.io.File?)
    private fun eyeMissing(p: Project, c: VideoClip): List<EyeJob> {
        if (!wantsEye(c) || c.memories?.items.isNullOrEmpty()) return emptyList(); val store = com.cineforge.app.engine.EyeStore
        if (store.trackFor(ctx, c) == null) return if (eyeKey(c) in memoryBad) emptyList() else listOf(EyeJob(c, -1L, 0, null))
        val e = eyePlan(p, c) ?: return emptyList(); return listOf(Triple(e.inClip, e.inAt, e.inPlate), Triple(e.outClip, e.outAt, e.outPlate)).filter { it.third != null && it.second >= 0L && !store.hasPlate(it.third!!) }.map { EyeJob(it.first, it.second, e.eye, it.third) }.distinctBy { it.file }
    }
    private fun memoriesMissing(p: Project): List<Pair<VideoClip, Any?>> {
        val store = com.cineforge.app.engine.MemoriesStore
        return p.clips.filter { it.memories != null && !it.gap }.flatMap { c ->
            c.memories!!.items.filter { it.uri !in memoryBad && !store.has(ctx, it) }.map { c to it } +
                if (c.memories.items.isNotEmpty() && wantsCut(c) && cutKey(c) !in memoryBad && store.matteFor(ctx, c) == null) listOf(c to null) else emptyList()
        } + p.clips.filter { wantsEye(it) }.flatMap { c -> eyeMissing(p, c).map { c to it } }.distinctBy { (it.second as EyeJob).let { j -> j.file?.name ?: eyeKey(j.clip) } }
    }

    /** Makes everything that is missing for [film] (asked again after every file, so edits meanwhile count). */
    private suspend fun makeMemories(film: () -> Project?, tell: (String) -> Unit) = memoryLock.withLock {
        val store = com.cineforge.app.engine.MemoriesStore; var made = 0; val t0 = System.currentTimeMillis()
        while (true) {
            val need = film()?.let { memoriesMissing(it) }.orEmpty(); if (need.isEmpty()) break
            val items = need.mapNotNull { it.second as? com.cineforge.app.engine.MemoryItem }.distinct()
            if (items.isNotEmpty()) {
                val all = film()!!.clips.flatMap { it.memories?.items.orEmpty() }.distinct().size
                tell("Preparing memories ${(all - items.size + 1).coerceAtLeast(1)} of $all…")
                // Two at a time: every video needs a decoder, and the preview has its own.
                coroutineScope {
                    items.take(2).map { i -> async(Dispatchers.Default) { if (!store.makeItem(ctx, i) { !isActive }) { ensureActive(); memoryBad += i.uri; CrashLog.log("memories", "can't read ${i.uri}"); withContext(Dispatchers.Main) { message = "One of your memories can't be opened (deleted or moved?), so it is left out." } } } }.awaitAll()
                }
                made += minOf(2, items.size)
            } else if (need.any { it.second is EyeJob }) {
                val jobs = need.mapNotNull { it.second as? EyeJob }; val store = com.cineforge.app.engine.EyeStore; val look = jobs.firstOrNull { it.us < 0L }
                if (look != null) {
                    val c = look.clip; tell("Finding your eye…"); withContext(Dispatchers.Default) {
                        var said = -1
                        val ok = try { store.makeTrack(ctx, c, { !isActive || film()?.clips?.none { it.uri == c.uri && it.startMs == c.startMs && it.endMs == c.endMs && wantsEye(it) } != false }) { f -> val q = (f * 100).toInt(); if (q != said) { said = q; viewModelScope.launch(Dispatchers.Main) { if (memoryLock.isLocked) tell("Finding your eye… $q%") } } } }
                        catch (e: com.cineforge.app.engine.VideoFrames.Cancelled) { null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { CrashLog.error("memories-eye", e); false }
                        ensureActive(); if (ok == false) memoryBad += eyeKey(c)
                    }
                } else {
                    // One by one (each needs a few hundred MB for a moment): where the camera flies in, then where it comes out.
                    tell(if (jobs.size > 1) "Getting close to your eye…" else "Almost there, getting close to your eye…"); withContext(Dispatchers.Default) { jobs.first().let { j ->
                        val t = store.trackFor(ctx, j.clip); val ok = try { t != null && store.makePlate(ctx, j.clip, t, j.us, j.eye) { !isActive } } catch (e: com.cineforge.app.engine.VideoFrames.Cancelled) { null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { CrashLog.error("memories-eye", e); false }
                        ensureActive(); if (ok == false) j.file?.let { memoryBad += it.name }
                    } }
                }
                made++
            } else {
                val c = need.first().first; tell("Cutting you out…")
                withContext(Dispatchers.Default) {
                    var said = -1
                    val ok = try { store.makeMatte(ctx, c, { !isActive || film()?.clips?.none { it.uri == c.uri && it.startMs == c.startMs && it.endMs == c.endMs && wantsCut(it) } != false }) { f ->
                        val q = (f * 100).toInt(); if (q != said) { said = q; viewModelScope.launch(Dispatchers.Main) { if (memoryLock.isLocked) tell("Cutting you out… $q%") } } } }
                    catch (e: com.cineforge.app.engine.VideoFrames.Cancelled) { null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { CrashLog.error("memories-cut", e); false }
                    ensureActive()
                    if (ok == false) { memoryBad += cutKey(c); withContext(Dispatchers.Main) { message = "You couldn't be cut out of this clip. The memories play without someone in front." } }
                    else if (ok == true && (store.matteFor(ctx, c)?.let { store.matte(it) }?.cover ?: 1f) <= 0.004f) withContext(Dispatchers.Main) { message = "No person found in this clip. The memories play without someone in front." }
                }
                made++
            }
            memoryTick++
            project?.let { syncHolder(playable(it)) }; redraw()
        }
        // The cut-out needs up to 1 GB; give it back now, the film needs the room.
        if (made > 0) { withContext(Dispatchers.Default) { com.cineforge.app.engine.Ort.free() }; CrashLog.log("memories", "$made files made in ${(System.currentTimeMillis() - t0) / 1000} s") }
    }

    /** The shot's shape isn't the film's: around a cut-out person there would be a straight edge and emptiness. */
    fun memoryOffShape(c: VideoClip): Boolean { val p = project ?: return false; if (c.width <= 0 || c.height <= 0) return false; val r = c.width.toFloat() / c.height / frameAspect(p); return r > 1.06f || r < 0.94f }
    private val moved = setOf("tx.x", "tx.y", "tx.scale")

    /** [c] zoomed until it fills the frame; it slides so the person stays in it. */
    private fun filled(p: Project, c: VideoClip): VideoClip {
        val fa = frameAspect(p); val sa = c.width.toFloat() / c.height; val wide = sa > fa; val all = maxOf(sa / fa, fa / sa)
        val store = com.cineforge.app.engine.MemoriesStore; val b = if (wantsEye(c)) null else store.matteFor(ctx, c)?.let { store.matte(it) }?.takeIf { it.cover > 0.004f }
        val e = if (wantsEye(c)) com.cineforge.app.engine.EyeStore.trackFor(ctx, c)?.takeIf { it.seen > 0.1f } else null; fun middle(us: Long, about: Long) = if (b != null) b.middle(us, about) else e?.middle(us, about)
        // A close-up would hide every memory: then the person gets nine tenths of the width and stands at the bottom, so nothing is cut in mid-air.
        val close = wide && b != null && b.wide * all > 1f; val k = if (close) (0.9f / b!!.wide.coerceAtLeast(0.05f)).safeIn(1f, all) else all; val lim = (k - 1f) / 2f
        val base = c.copy(transform = c.transform.copy(x = 0f, y = if (close) (1f - k * fa / sa) / 2f else 0f, scale = k), keyframes = c.keyframes.filter { it.id !in moved })
        if (b == null && e == null) return base
        fun at(m: Pair<Float, Float>) = (-((if (wide) m.first else m.second - (if (e != null) -0.06f else 0.1f)) - 0.5f) * k).safeIn(-lim, lim)
        fun still(v: Float) = base.copy(transform = if (wide) base.transform.copy(x = v) else base.transform.copy(y = v))
        if (c.isImage) return middle(0L, 1_000L)?.let { still(at(it)) } ?: base
        var last: Float? = null
        val keys = (c.startMs..c.endMs step 250L).mapNotNull { t -> (middle(t * 1000L, 900_000L)?.let { at(it) } ?: last)?.let { last = it; Keyframe(t * 1000L, it, Ease.LINEAR) } }
        if (keys.isEmpty()) return base
        if (keys.maxOf { it.v } - keys.minOf { it.v } < 0.05f) return still(keys.map { it.v }.average().toFloat())
        return base.copy(keyframes = base.keyframes + KeyTrack(if (wide) "tx.x" else "tx.y", keys))
    }

    /** Fills the frame by itself once the person is known (unless the shot was framed by hand or should stay whole). */
    private fun fillMemories() {
        val p = project ?: return; if (p.isPhoto) return
        val store = com.cineforge.app.engine.MemoriesStore
        fun open(c: VideoClip) = c.memories?.let { it.items.isNotEmpty() && !it.whole } == true && (wantsCut(c) || wantsEye(c)) && c.transform.isIdentity && c.keyframes.none { it.id in moved } && memoryOffShape(c) && (if (wantsEye(c)) (com.cineforge.app.engine.EyeStore.trackFor(ctx, c)?.seen ?: 0f) > 0.1f else (store.matteFor(ctx, c)?.let { store.matte(it) }?.cover ?: 0f) > 0.004f)
        if (p.clips.none { open(it) }) return
        val n = p.copy(clips = p.clips.map { if (open(it)) filled(p, it) else it }); commit(n, rebuild = false, undoable = false); syncHolder(playable(n)); redraw()
    }

    fun setMemoryFill(on: Boolean) {
        val p = project ?: return; val run = TimelineOps.memoryRun(p, memoryClip?.id ?: return).map { it.id }.toSet()
        val n = p.copy(clips = p.clips.map { c -> if (c.id !in run) c else (if (on) filled(p, c) else c.copy(transform = c.transform.copy(x = 0f, y = 0f, scale = 1f), keyframes = c.keyframes.filter { it.id !in moved })).let { it.copy(memories = it.memories?.copy(whole = !on)) } })
        commit(n, rebuild = false); syncHolder(playable(n)); redraw()
    }

    private fun ensureMemories(p: Project) {
        if (p.clips.any { it.memories != null }) viewModelScope.launch { fillMemories() }
        if (memoryJob?.isActive == true || memoriesMissing(p).isEmpty()) return
        memoryJob = viewModelScope.launch {
            try { makeMemories({ project?.takeIf { !it.isPhoto }?.let { playable(it) } }) { memoryBusy = it; if (exportWaits) busy = "$it The export starts after this." } }
            finally { memoryBusy = null; if (exportWaits) busy = null }
            if (exportWaits) { exportWaits = false; export() }
        }
    }

    /** The clip the Memories panel works on: the selected one, else the one at the playhead. */
    val memoryClip: VideoClip? get() = project?.let { p -> val sel = (selection as? Selection.Clip)?.id; p.clips.firstOrNull { it.id == sel && !it.gap } ?: p.clips.getOrNull(p.clipIndexAt(positionMs))?.takeIf { !it.gap } ?: p.clips.firstOrNull { it.memories != null } }


    private suspend fun memoryItems(uris0: List<Uri>): List<com.cineforge.app.engine.MemoryItem> {
        val uris = opened(uris0)
        return withContext(Dispatchers.IO) {
            uris.mapNotNull { u ->
                persist(u); val i = MediaProbe.probe(ctx, u) ?: return@mapNotNull null; if (!i.isImage && !i.hasVideo) return@mapNotNull null
                // The first second of a video is often shaky: a moment from further in says more.
                val from = if (i.isImage) 0L else ((i.durationMs - (com.cineforge.app.engine.MemoriesStore.SECONDS * 1000).toLong()).coerceAtLeast(0L) * 0.3f).toLong()
                com.cineforge.app.engine.MemoryItem(u.toString(), i.isImage, from, i.durationMs, i.width, i.height)
            }
        }
    }

    /** [style] with its own settings. */
    private fun styled(m: com.cineforge.app.engine.Memories?, style: Int): com.cineforge.app.engine.Memories =
        (m ?: com.cineforge.app.engine.Memories()).copy(style = style, front = com.cineforge.app.engine.MemoryStyle.of(style).front)

    fun addMemories(uris: List<Uri>, style: Int) {
        val id = memoryClip?.id ?: run { message = "Put the playhead on a clip first."; return }
        if (uris.isEmpty()) return
        val filmId = project?.id
        viewModelScope.launch {
            busy = "Adding…"; val new = memoryItems(uris); busy = null
            if (new.isEmpty()) { message = "Those files couldn't be opened as video or photos."; return@launch }
            val p = still(filmId) ?: return@launch; val c = p.clips.firstOrNull { it.id == id } ?: return@launch
            val m = c.memories ?: styled(null, style); val max = com.cineforge.app.engine.Memories.MAX
            val items = (m.items + new).distinctBy { it.uri to it.startMs }.take(max); memoryBad.removeAll(items.map { it.uri }.toSet())
            val run = TimelineOps.memoryRun(p, id).map { it.id }.toSet()
            commit(p.copy(clips = p.clips.map { if (it.id in run) it.copy(memories = m.copy(items = items)) else it }), rebuild = m.items.isEmpty()); project?.let { syncHolder(playable(it)) }; redraw()
            if (m.items.size + new.size > max) message = "$max memories are the most one clip can hold."
            else if (new.size < uris.size) message = "${uris.size - new.size} file${if (uris.size - new.size == 1) "" else "s"} couldn't be opened."
        }
    }

    /** New memories come on the beat of the music, as soon as the beat is known. */
    /** Where the playhead is in the whole run of the memories (0..1), for "freeze here". */
    fun memoryMoment(): Float {
        val p = project ?: return 0f; val c = memoryClip ?: return 0f; val run = TimelineOps.memoryRun(p, c.id); val first = p.clips.indexOfFirst { it.id == run.firstOrNull()?.id }; if (first < 0) return 0f
        return ((positionMs - p.clipStartMs(first)).toFloat() / run.sumOf { it.lengthMs }.coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    fun memorySeconds(): Float { val p = project ?: return 0f; val c = memoryClip ?: return 0f; return TimelineOps.memoryRun(p, c.id).sumOf { it.lengthMs } / 1000f }

    fun toggleMemoryBeat() {
        val p = project ?: return; val m = memoryClip?.memories ?: return
        if (m.beat) { updateMemories(undo = true) { it.copy(beat = false) }; return }
        if (p.audio.none { it.kind == com.cineforge.app.model.AudioClip.KIND_MUSIC }) { message = "Add music first. Then new memories come on its beat."; return }
        updateMemories(undo = true) { it.copy(beat = true) }
        if (beatMarks.isEmpty()) { refreshBeats(p); viewModelScope.launch { beatJob?.join(); if (beatMarks.isEmpty()) message = "No clear beat was found in this music." } }
    }

    fun setMemoryStyle(style: Int) { updateMemories(undo = true) { styled(it, style) }; restartMemory() }

    /** Shows the new look from its start. */
    private fun restartMemory() { val p = project ?: return; val at = p.startMsOf(TimelineOps.memoryRun(p, memoryClip?.id ?: return).firstOrNull()?.id ?: return) ?: return; seek(at); if (!going()) togglePlay() }

    fun updateMemories(undo: Boolean = false, f: (com.cineforge.app.engine.Memories) -> com.cineforge.app.engine.Memories) {
        val p = project ?: return; val c = memoryClip ?: return; val m = c.memories ?: return
        val now = System.currentTimeMillis(); val push = undo || now - lastGradeUndoAt > 1500; lastGradeUndoAt = now
        val n = f(m); if (n == m) return
        // All pieces of a split clip change together, so they stay one story.
        val run = TimelineOps.memoryRun(p, c.id).map { it.id }.toSet()
        commit(p.copy(clips = p.clips.map { if (it.id in run) it.copy(memories = n) else it }), rebuild = n.items.isEmpty() != m.items.isEmpty(), undoable = push); project?.let { syncHolder(playable(it)) }; redraw()
    }

    /** The sliders, and background go back to how the style comes; pictures stay. */
    fun resetMemories() = updateMemories(undo = true) { m -> styled(null, m.style).copy(items = m.items, seed = m.seed, whole = m.whole) }

    fun removeMemories() { val p = project ?: return; val c = memoryClip ?: return; if (c.memories == null) return; val run = TimelineOps.memoryRun(p, c.id).map { it.id }.toSet(); commit(p.copy(clips = p.clips.map { if (it.id in run) it.copy(memories = null) else it })) }

    /** Another moment of a video memory. */
    fun otherMoment(i: Int) = updateMemories(undo = true) { m ->
        val it = m.items.getOrNull(i) ?: return@updateMemories m; val room = (it.lenMs - (com.cineforge.app.engine.MemoriesStore.SECONDS * 1000).toLong()).coerceAtLeast(0L)
        if (it.image || room < 400) m else m.copy(items = m.items.toMutableList().also { l -> l[i] = it.copy(startMs = (it.startMs + maxOf(room * 23 / 100, 500L)) % room) })
    }

    fun moveMemory(i: Int, by: Int) = updateMemories(undo = true) { m -> val j = i + by; if (i !in m.items.indices || j !in m.items.indices) m else m.copy(items = m.items.toMutableList().also { it.add(j, it.removeAt(i)) }) }
    fun dropMemory(i: Int) { val m = memoryClip?.memories ?: return; if (m.items.size <= 1) removeMemories() else updateMemories(undo = true) { it.copy(items = it.items.filterIndexed { k, _ -> k != i }) } }

    /** A new film straight from the home screen: your shot [me], your memories and a style. */
    fun createMemories(me: Uri, uris: List<Uri>, style: Int, aspect: String) {
        if (busy != null) return
        viewModelScope.launch {
            busy = "Opening your files…"
            try {
                val u = opened(listOf(me)).firstOrNull(); val info = u?.let { withContext(Dispatchers.IO) { persist(it); MediaProbe.probe(ctx, it) } }
                if (u == null || info == null || (!info.isImage && !info.hasVideo)) { message = "Your video couldn't be opened."; return@launch }
                val items = memoryItems(uris).take(com.cineforge.app.engine.Memories.MAX)
                if (items.isEmpty()) { message = "Those memories couldn't be opened as video or photos."; return@launch }
                val clip = VideoClip(uri = u.toString(), name = info.name, sourceDurationMs = info.durationMs, endMs = if (info.isImage) 10_000L else info.durationMs,
                    width = info.width, height = info.height, colorTransfer = info.colorTransfer, fps = info.fps, isImage = info.isImage, memories = styled(null, style).copy(items = items))
                val names = projects.map { it.name }.toSet()
                val p = Project(name = generateSequence(1) { it + 1 }.map { if (it == 1) "Memories" else "Memories $it" }.first { it !in names },
                    aspect = aspect.ifEmpty { Project.original(info.width, info.height) }, frameSet = aspect.isNotEmpty())
                withContext(Dispatchers.IO) { store.save(p) }
                wantTool = com.cineforge.app.ui.Tool.MEMORIES.name
                open(p); commit(p.copy(clips = listOf(clip)), undoable = false)
                loadThumbs(clip); saveProjectThumb(clip); queueProxies(listOf(clip).filter { com.cineforge.app.engine.Proxies.recommended(it) })
            } finally { busy = null }
        }
    }

    // ---------------------------------------------------------------- superpowers
    var powerBusy by mutableStateOf<String?>(null)
        private set
    /** 0 everyone, 1 the tapped person, 2 the tapped object. */
    var powerTarget by mutableIntStateOf(0)
    var powerTap by mutableStateOf<FloatArray?>(null)
    private var powerTapNew = false
    var portalPos by mutableStateOf(floatArrayOf(0.5f, 0.55f))
    var portalImage by mutableStateOf<String?>(null)
    private val powerCache = HashMap<com.cineforge.app.model.ClipPowers, com.cineforge.app.engine.PowerRuntime?>()

    private fun powerRuntime(pw: com.cineforge.app.model.ClipPowers?): com.cineforge.app.engine.PowerRuntime? {
        if (pw == null || pw.events.isEmpty()) return null
        return synchronized(powerCache) { powerCache.getOrPut(pw) { com.cineforge.app.engine.Powers.runtime(pw) } }
    }

    val powerClipInfo: com.cineforge.app.model.ClipPowers? get() = project?.let { p -> p.clips.firstOrNull { playheadInside(it) }?.powers }

    fun setPortalImage(uri0: Uri) {
        viewModelScope.launch {
            val uri = opened(listOf(uri0)).firstOrNull() ?: return@launch
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(File(ctx.filesDir, "powers").also { it.mkdirs() }, "world_${System.currentTimeMillis()}.jpg")
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { i.copyTo(it) } }; out
                }.getOrNull()
            }
            portalImage = f?.absolutePath
            message = if (f != null) "The portal will open onto this picture." else "Couldn't read that picture."
        }
    }

    /** Frame point (0..1) → source point of [c] (the source is fitted inside the frame). */
    private fun toSource(c: VideoClip, x: Float, y: Float): FloatArray {
        val fa = frameAspect(project ?: return floatArrayOf(x, y))
        val sa = if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else fa
        val dw: Float; val dh: Float
        if (sa > fa) { dw = 1f; dh = fa / sa } else { dh = 1f; dw = sa / fa }
        return floatArrayOf(((x - (1f - dw) / 2f) / dw).coerceIn(0f, 1f), ((y - (1f - dh) / 2f) / dh).coerceIn(0f, 1f))
    }

    /**
     * Adds a power at the playhead to the clip there. The first time (or for a new target) the target is
     * found and followed through the clip and, for powers that make it vanish, a clean background is built.
     */
    fun addPower(kind: Int, style: Int = 0, color: Int = 0, durSec: Float = 1f, strength: Float = 1f, size: Float = 0.3f) {
        val p = project ?: return
        val c = shotClip() ?: return
        if (c.isImage) { message = "Powers work on video clips."; return }
        if (powerBusy != null) return
        val tap = powerTap
        if (powerTarget != 0 && tap == null) { message = "Tap the person or object first (Pick target)."; return }
        if (player.playWhenReady) player.pause()
        val local = (positionMs - (p.startMsOf(c.id) ?: 0L)).safeIn(0L, c.lengthMs)
        val at = c.sourceUsAt(local)
        val E = com.cineforge.app.model.PowerEvent
        val needPlate = E.needsPlate(kind)
        var pp = if (kind == E.PORTAL) toSource(c, portalPos[0], portalPos[1]) else floatArrayOf(0.5f, 0.55f)
        var ppF0 = false
        // Locked to the scene: the portal is placed in first-frame coordinates, so it stays put as the camera moves.
        c.powers?.takeIf { it.lock && it.cam != null }?.let { pw0 ->
            if (kind == E.PORTAL) com.cineforge.app.engine.Powers.loadCam(File(pw0.cam!!))?.let { cam ->
                com.cineforge.app.engine.Powers.camAt(cam, at)?.let { h ->
                    val f = com.cineforge.app.engine.Geometry.apply(com.cineforge.app.engine.Geometry.inv(h), pp[0].toDouble(), pp[1].toDouble())
                    pp = floatArrayOf(f[0].toFloat(), f[1].toFloat()); ppF0 = true
                }
            }
        }
        var ev = com.cineforge.app.model.PowerEvent(kind, if (kind == E.REMOVE) c.startMs * 1000L else at, (durSec * 1e6f).toLong(),
            style, color, strength, pp[0], pp[1], size, if (kind == E.PORTAL) portalImage else null, f0 = ppF0)
        val cur = c.powers
        val fresh = cur == null || cur.target != powerTarget || (powerTarget != 0 && powerTapNew)
        val tapSrc = tap?.let { toSource(c, it[0], it[1]) }
        powerBusy = "Getting ready…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                var pw = if (fresh) com.cineforge.app.model.ClipPowers(target = powerTarget, events = cur?.events.orEmpty()) else cur!!
                val dir = File(ctx.filesDir, "powers").also { it.mkdirs() }
                if (fresh && powerTarget != 0 && tapSrc != null) {
                    powerBusy = "Finding what you tapped…"
                    val f = withContext(Dispatchers.Default) {
                        val r = com.cineforge.app.engine.SafeRetriever()
                        val bmp = try {
                            r.setDataSource(ctx, Uri.parse(c.uri))
                            val sw = if (c.width > 0) c.width else 1920; val sh = if (c.height > 0) c.height else 1080
                            val k = 640f / maxOf(sw, sh)
                            r.getScaledFrameAtTime(at, android.media.MediaMetadataRetriever.OPTION_CLOSEST, (sw * k).toInt().coerceAtLeast(16), (sh * k).toInt().coerceAtLeast(16)) ?: error("couldn't read the frame")
                        } finally { r.release() }
                        val b = com.cineforge.app.engine.Powers.boxUnderTap(ctx, bmp, powerTarget, tapSrc[0], tapSrc[1])
                            ?: error(if (powerTarget == 2) "no object found where you tapped" else "no person found where you tapped")
                        bmp.recycle()
                        val tr = com.cineforge.app.engine.SubjectTracker.track(ctx, Uri.parse(c.uri), c.startMs * 1000L, c.endMs * 1000L, at,
                            b[0], b[1], b[2].coerceIn(0.02f, 1f), b[3].coerceIn(0.02f, 1f),
                            onProgress = { x -> powerBusy = "Following it through the clip… ${(x * 100).toInt()}%" }, isCancelled = { false })
                        File(dir, "track_${System.currentTimeMillis()}.bin").also { tr.save(it) }
                    }
                    pw = pw.copy(track = f.absolutePath)
                    powerTapNew = false
                }
                if (needPlate && pw.plate == null) {
                    val box = pw.track?.let { com.cineforge.app.engine.BoxTrack.load(File(it)) }
                    val cin = project?.cinemaFx == true
                    val pl = withContext(Dispatchers.Default) {
                        com.cineforge.app.engine.Powers.buildPlate(ctx, c, pw.target, box, dir, { powerBusy = it }, { false }, cin)
                    }
                    pw = pw.copy(plate = pl.plate.absolutePath, cam = pl.cam?.absolutePath, plateBox = pl.box)
                }
                if (kind == E.FREEZE) {
                    // The still: the frame at the playhead and where the target is in it.
                    powerBusy = "Freezing the moment…"
                    val box = pw.track?.let { com.cineforge.app.engine.BoxTrack.load(File(it)) }
                    val files = withContext(Dispatchers.Default) {
                        val r = com.cineforge.app.engine.SafeRetriever()
                        val bmp = try {
                            r.setDataSource(ctx, Uri.parse(c.uri))
                            val sw = if (c.width > 0) c.width else 1920; val sh = if (c.height > 0) c.height else 1080
                            val k = minOf(1f, 3840f / maxOf(sw, sh))
                            r.getScaledFrameAtTime(at, android.media.MediaMetadataRetriever.OPTION_CLOSEST, (sw * k).toInt(), (sh * k).toInt()) ?: error("couldn't read the frame")
                        } finally { r.release() }
                        val small = Bitmap.createScaledBitmap(bmp, 640, (640 * bmp.height / bmp.width).coerceAtLeast(16), true)
                        val mt = if (pw.target != 2 && com.cineforge.app.engine.Matting.available(ctx)) com.cineforge.app.engine.Matting(ctx) else null
                        val m = if (mt != null) mt.alpha(small, 0.5f, passes = 3).also { a ->
                            if (pw.target == 1) com.cineforge.app.engine.Powers.boxAt(box, at)?.let { b -> com.cineforge.app.engine.Powers.gate(a, small.width, small.height, b) } }
                        else com.cineforge.app.engine.Powers.maskFor(ctx, small, pw.target, com.cineforge.app.engine.Powers.boxAt(box, at), false)
                        val px = IntArray(m.size) { i -> val v = (m[i].coerceIn(0f, 1f) * 255).toInt(); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
                        val mb = Bitmap.createBitmap(px, small.width, small.height, Bitmap.Config.ARGB_8888); small.recycle()
                        val st = System.currentTimeMillis()
                        val fi = File(dir, "freeze_$st.jpg").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) } }; bmp.recycle()
                        val fm = File(dir, "freeze_mask_$st.png").also { f -> f.outputStream().use { mb.compress(Bitmap.CompressFormat.PNG, 100, it) } }; mb.recycle()
                        fi to fm
                    }
                    ev = ev.copy(image = files.first.absolutePath, image2 = files.second.absolutePath)
                }
                val now = still(filmId) ?: return@launch
                val evs = (now.clips.firstOrNull { it.id == c.id }?.powers?.events ?: pw.events).let { old ->
                    if (kind == E.REMOVE) old.filter { it.kind != E.REMOVE } + ev else old + ev
                }
                commit(now.mapClip(c.id) { it.copy(powers = pw.copy(events = evs)) })
                message = when (kind) {
                    E.REMOVE -> "Removed from the whole clip. Undo to bring it back."
                    E.CLOAK -> if (style == 1) "Cloak on from the playhead: light bends around them." else if (style == 2) "They reappear at the playhead." else "They vanish from the playhead."
                    E.TELEPORT -> if (style == 0) "Teleport out at the playhead (energy builds up first)." else "Teleport in at the playhead."
                    E.TRAILS -> "Speed trails for ${"%.1f".format(durSec)}s from the playhead."
                    E.FREEZE -> "The world freezes at the playhead for ${"%.1f".format(durSec)}s; only they keep moving."
                    E.DUST -> "They crumble to dust from the playhead."
                    E.CLONES -> "${size.toInt()} clones join them from the playhead."
                    else -> if (ppF0) "Portal opens at the playhead, locked to the scene." else "Portal opens at the playhead."
                }
            } catch (e: Throwable) {
                CrashLog.error("powers", e); message = "Couldn't add it: ${e.message ?: e.javaClass.simpleName}"
            } finally { powerBusy = null }
        }
    }

    /** Cinema quality for superpowers (export): the clip's clean background is rebuilt at full size. */
    fun setCinemaFx(on: Boolean) {
        val p = project ?: return
        // Backgrounds made at the other quality are rebuilt the next time a power needs one.
        val clips = p.clips.map { c -> c.powers?.let { pw -> if (pw.plate != null) c.copy(powers = pw.copy(plate = null, cam = null)) else c } ?: c }
        commit(p.copy(cinemaFx = on, clips = clips))
        val stale = clips.any { c -> c.powers?.let { pw -> pw.plate == null && pw.events.any { it.kind <= com.cineforge.app.model.PowerEvent.TELEPORT } } == true }
        message = if (on) "Cinema quality on: exports use full-size AI masks${if (stale) ". Tap Rebuild backgrounds so erased areas are full resolution too" else ""}." else "Cinema quality off: faster exports."
    }

    /** Rebuilds the clean background of the clip at the playhead (after a quality change). */
    fun rebuildPlate() {
        val p = project ?: return
        val c = shotClip() ?: return
        val pw = c.powers ?: run { message = "No powers on this clip."; return }
        if (powerBusy != null) return
        powerBusy = "Getting ready…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val box = pw.track?.let { com.cineforge.app.engine.BoxTrack.load(File(it)) }
                val cin = p.cinemaFx
                val pl = withContext(Dispatchers.Default) {
                    com.cineforge.app.engine.Powers.buildPlate(ctx, c, pw.target, box, File(ctx.filesDir, "powers"), { powerBusy = it }, { false }, cin)
                }
                val now = still(filmId) ?: return@launch
                commit(now.mapClip(c.id) { it.copy(powers = (it.powers ?: pw).copy(plate = pl.plate.absolutePath, cam = pl.cam?.absolutePath, plateBox = pl.box)) })
                message = "Clean background rebuilt${if (cin) " at full resolution" else ""}."
            } catch (e: Throwable) { CrashLog.error("powers", e); message = "Couldn't rebuild it: ${e.message ?: e.javaClass.simpleName}" }
            finally { powerBusy = null }
        }
    }

    val lamaReady: Boolean get() = com.cineforge.app.engine.Lama.ready(ctx)
    var lamaProgress by mutableStateOf<Float?>(null)
        private set

    fun downloadLama() {
        if (lamaProgress != null) return
        lamaProgress = 0f
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { com.cineforge.app.engine.Lama.download(ctx) { f -> lamaProgress = f } }
                message = "Sharp fill model ready."
            } catch (e: Throwable) { CrashLog.error("lama", e); message = "Couldn't download it: ${e.message ?: e.javaClass.simpleName}" }
            finally { lamaProgress = null }
        }
    }

    // ------------------------------------------------ auto captions
    var captionBusy by mutableStateOf<String?>(null)
        private set
    val captionsReady: Boolean get() = com.cineforge.app.engine.Captions.ready(ctx)
    val captionCount: Int get() = project?.overlays?.count { it.clip.name == "Caption" } ?: 0

    fun downloadCaptionModel() {
        if (captionBusy != null) return
        captionBusy = "Downloading the speech model…"
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { com.cineforge.app.engine.Captions.download(ctx) { f -> captionBusy = "Downloading the speech model… ${(f * 100).toInt()}%" } }
                message = "Speech model ready: captions now work offline."
            } catch (e: Throwable) { CrashLog.error("captions", e); message = "Couldn't download it: ${e.message ?: e.javaClass.simpleName}" }
            finally { captionBusy = null }
        }
    }

    /**
     * Listens to the clips' sound (and voice layers) and adds timed captions on the overlay track.
     * [language] null = detect; [style] "", "cinema" or "bold". Earlier auto captions are replaced.
     */
    /** Places where someone may be speaking: source file, stretch of it, where it plays and how fast. */
    private class Talk(val clipId: String?, val uri: String, val from: Long, val to: Long, val at: Long, val speed: Float)
    private fun talks(p: Project): List<Talk> {
        val linked = p.audio.mapNotNull { it.link }.toSet()
        return p.clips.mapIndexedNotNull { i, c -> if (!c.isImage && c.hasAudio && (c.volume > 0.01f || c.id in linked)) Talk(c.id, c.uri, c.startMs, c.endMs, p.clipStartMs(i), c.speed) else null } +
            p.audio.filter { it.kind == AudioClip.KIND_VOICE && it.link == null }.map { a -> Talk(null, a.uri, a.startMs, a.endMs, a.offsetMs, 1f) }
    }

    /** Listens to everything said (each file once) and gives the words of every place. */
    private suspend fun listen(p: Project, language: String?): List<Pair<Talk, List<com.cineforge.app.model.Word>>> {
        val list = talks(p)
        // Pieces of one file are heard together, from the first to the last used moment.
        val files = list.groupBy { it.uri }.mapValues { (_, l) -> l.minOf { it.from } to l.maxOf { it.to } }
        val heard = HashMap<String, List<com.cineforge.app.model.Word>>()
        files.entries.forEachIndexed { i, (uri, r) ->
            heard[uri] = withContext(Dispatchers.Default) { com.cineforge.app.engine.Speech.words(ctx, uri, r.first, r.second, language) { f -> captionBusy = "Listening… ${((i + f) * 100 / files.size).toInt()}%" } }
        }
        return list.map { t -> t to heard[t.uri].orEmpty().filter { (it.a + it.b) / 2 in t.from until t.to } }
    }

    /** [wordFx] < 0 = plain captions in [style]; else word by word in that look. */
    fun makeCaptions(language: String?, style: String, wordFx: Int = -1, accent: Int = 0xFFD54A) {
        val p = project ?: return
        if (captionBusy != null) return
        if (!com.cineforge.app.engine.Captions.ready(ctx)) { message = "Get the speech model first (once, ~80 MB)."; return }
        if (player.playWhenReady) player.pause()
        captionBusy = "Listening…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val said = listen(p, language)
                if (said.isEmpty()) { message = "Nothing with sound to caption."; return@launch }
                class Cap(val a: Long, val b: Long, val words: List<Pair<Long, String>>)
                val caps = said.flatMap { (t, ws) ->
                    com.cineforge.app.model.Script.lines(ws, if (wordFx == 1 || wordFx == 2) 24 else 42, when (wordFx) { 4 -> 1; 1, 2 -> 4; else -> 12 }).map { l ->
                        fun at(ms: Long) = t.at + ((ms - t.from) / t.speed).toLong().coerceAtLeast(0L)
                        Cap(at(l.first().a), at(l.last().b), l.map { at(it.a) to it.t })
                    }
                }.sortedBy { it.a }
                if (caps.isEmpty()) { message = "No speech found."; return@launch }
                captionBusy = "Writing ${caps.size} captions…"
                val ovs = captionLayers(caps.map { Triple(it.a, it.b, it.words) }, p, style, wordFx, accent)
                val now = still(filmId) ?: return@launch
                commit(now.copy(overlays = now.overlays.filter { it.clip.name != "Caption" } + ovs))
                note("${ovs.size} captions added. Move or delete any of them on the timeline.")
            } catch (e: Throwable) { CrashLog.error("captions", e); message = "Captions didn't work: ${e.message ?: e.javaClass.simpleName}" }
            finally { captionBusy = null }
        }
    }

    /** Caption overlays for (start, end, words with their times) on the timeline. */
    private suspend fun captionLayers(caps: List<Triple<Long, Long, List<Pair<Long, String>>>>, p: Project, style: String, wordFx: Int, accent: Int): List<OverlayClip> {
        val fa = frameAspect(p)
        val layer = TimelineOps.overlayTracks(p.copy(overlays = p.overlays.filter { it.clip.name != "Caption" })).coerceAtLeast(1)
        return withContext(Dispatchers.Default) {
            caps.mapIndexed { i, (a, b, ws) ->
                val next = caps.getOrNull(i + 1)?.first ?: Long.MAX_VALUE
                val end = minOf(next, maxOf(b + (if (wordFx == 4) 0L else 220L), a + 350L))
                val text = ws.map { it.second }
                val (f, cells) = if (wordFx >= 0) com.cineforge.app.engine.Titles.captionWords(ctx, if (wordFx == 4) text.map { it.trim('.', ',', ';', ':') } else text, wordFx == 4, fa)
                    else com.cineforge.app.engine.Titles.render(ctx, com.cineforge.app.engine.Titles.Style.CAPTION, text.joinToString(" "), style, fa, 1920) to emptyList()
                val w = if (wordFx >= 0) 2160 else 1920
                OverlayClip(clip = VideoClip(uri = Uri.fromFile(f).toString(), name = "Caption", sourceDurationMs = MediaProbe.IMAGE_MAX_MS, endMs = (end - a).coerceAtLeast(120L), width = w, height = (w / fa).toInt(),
                    isImage = true, hasAudio = false, transform = ClipTransform(autoFill = false)), offsetMs = a, layer = layer,
                    anim = com.cineforge.app.model.OverlayAnim(inType = if (wordFx == 1 || wordFx == 4) 0 else 1, inMs = 90L, outType = if (wordFx == 4) 0 else 1, outMs = 110L),
                    letters = cells, words = if (wordFx >= 0) ws.map { (it.first - a).coerceAtLeast(0L) } else emptyList(), wordFx = wordFx.coerceAtLeast(0), accent = accent)
            }
        }
    }

    /** Look and colour of every word-by-word caption. */
    fun restyleCaptions(fx: Int, accent: Int) {
        val p = project ?: return
        val next = p.copy(overlays = p.overlays.map { if (it.words.isNotEmpty()) it.copy(wordFx = if (it.wordFx == 4) 4 else fx, accent = accent) else it })
        commit(next, rebuild = false); syncHolder(next); redraw()
    }

    // ---- editing by the text

    /** What is said, per clip of the film as it is now; null until it was listened to. */
    class Said(val clipId: String, val clip: VideoClip, val at: Long, val words: List<com.cineforge.app.model.Word>)
    var scriptOf by mutableStateOf<Map<String, List<com.cineforge.app.model.Word>>?>(null)
        private set

    fun said(): List<Said> {
        val p = project ?: return emptyList(); val s = scriptOf ?: return emptyList()
        return p.clips.mapIndexedNotNull { i, c -> s[c.uri]?.filter { (it.a + it.b) / 2 in c.startMs until c.endMs }?.takeIf { it.isNotEmpty() && !c.isImage }?.let { Said(c.id, c, p.clipStartMs(i), it) } }
    }

    fun listenForText(language: String?) {
        val p = project ?: return
        if (captionBusy != null) return
        if (!com.cineforge.app.engine.Captions.ready(ctx)) { message = "Get the speech model first (once, ~80 MB)."; return }
        if (player.playWhenReady) player.pause()
        captionBusy = "Listening…"
        viewModelScope.launch {
            try {
                val r = listen(p, language)
                scriptOf = r.filter { it.first.clipId != null }.groupBy { it.first.uri }.mapValues { (_, l) -> l.flatMap { it.second }.distinct().sortedBy { it.a } }
                if (said().isEmpty()) message = "No speech found in the clips."
            } catch (e: Throwable) { CrashLog.error("script", e); message = "Couldn't listen to it: ${e.message ?: e.javaClass.simpleName}" }
            finally { captionBusy = null }
        }
    }

    /** Tests: these cues instead of the suggested ones. */
    fun testCues(c: List<com.cineforge.app.engine.MovieSounds.Cue>) { soundCues = c }

    /** Tests: the first try of an export counts as stuck. */
    var testStall = false

    /** Tests: opens this tool's panel. */
    var testTool by mutableStateOf<String?>(null)

    /** Tests: captions from given words. */
    fun testCaptions(ws: List<com.cineforge.app.model.Word>, wordFx: Int, accent: Int) { viewModelScope.launch {
        val p = project ?: return@launch
        val o = captionLayers(com.cineforge.app.model.Script.lines(ws, 42, 12).map { l -> Triple(l.first().a, l.last().b, l.map { it.a to it.t }) }, p, "", wordFx, accent)
        commit(p.copy(overlays = p.overlays + o))
    } }

    /** Tests: words without the speech model. */
    fun testScript(uri: String, words: List<com.cineforge.app.model.Word>) { scriptOf = mapOf(uri to words) }

    /** Cuts words [picked] (clip id → word positions in [said]) out of the film. */
    fun cutWords(sel: Map<String, Set<Int>>) {
        var p = project ?: return
        val old = p; val list = said()
        for (s in list.reversed()) { val d = sel[s.clipId] ?: continue; if (d.isNotEmpty()) p = TimelineOps.cutOut(p, s.clipId, com.cineforge.app.model.Script.rangesOf(s.words, d), gapUri) }
        finishCut(old, p, sel.values.sumOf { it.size }.let { "$it word${if (it == 1) "" else "s"} cut out." })
    }

    private fun finishCut(old: Project, p: Project, what: String) {
        if (p == old) { message = if (TimelineOps.locked(old, "v")) "The main track is locked." else "Nothing was cut. Clips with a speed ramp can't be cut by text."; return }
        val less = (old.totalMs() - p.totalMs()) / 1000f
        applyEdit(p, positionMs.coerceAtMost((p.totalMs() - 1).coerceAtLeast(0L)))
        note("$what The film is %.1f s shorter.".format(less))
    }

    /** Takes long pauses out of every clip that was listened to. */
    fun cutPauses() {
        var p = project ?: return; val old = p; var n = 0
        for (s in said().reversed()) { val r = com.cineforge.app.model.Script.pauses(s.words, s.clip.startMs, s.clip.endMs); n += r.size; if (r.isNotEmpty()) p = TimelineOps.cutOut(p, s.clipId, r, gapUri) }
        if (n == 0) { note("No pauses longer than 0.6 s."); return }
        finishCut(old, p, "$n pause${if (n == 1) "" else "s"} cut out.")
    }

    fun cutFillers() {
        val sel = said().associate { s -> s.clipId to s.words.indices.filter { com.cineforge.app.model.Script.isFiller(s.words[it]) }.toSet() }.filterValues { it.isNotEmpty() }
        if (sel.isEmpty()) note("No “um” or “uh” found.") else cutWords(sel)
    }

    fun setScript(t: String) { val p = project ?: return; if (t != p.script) commit(p.copy(script = t), rebuild = false, undoable = false) }

    fun removeCaptions() {
        val p = project ?: return
        commit(p.copy(overlays = p.overlays.filter { it.clip.name != "Caption" })); message = "Captions removed."
    }

    // ------------------------------------------------ locked to the scene
    /** Tracks the camera through the clip so portals, fire, sparks and explosions stay put in the scene. */
    fun lockToScene(on: Boolean = true) {
        val p = project ?: return
        val c = shotClip() ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        if (!on) { commit(p.mapClip(c.id) { it.copy(powers = it.powers?.copy(lock = false)) }); message = "Effects follow the frame again."; return }
        if (powerBusy != null) return
        val local = (positionMs - (p.startMsOf(c.id) ?: 0L)).safeIn(0L, c.lengthMs)
        val at = c.sourceUsAt(local)
        powerBusy = "Getting ready…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                var pw = c.powers ?: com.cineforge.app.model.ClipPowers(target = powerTarget)
                if (pw.cam == null) {
                    val box = pw.track?.let { com.cineforge.app.engine.BoxTrack.load(File(it)) }
                    val f = withContext(Dispatchers.Default) {
                        val t = com.cineforge.app.engine.Powers.trackCamera(ctx, c, box, { powerBusy = it }, { false })
                        File(File(ctx.filesDir, "powers").also { it.mkdirs() }, "cam_${System.currentTimeMillis()}.bin").also { com.cineforge.app.engine.Powers.saveCam(t, it) }
                    }
                    pw = pw.copy(cam = f.absolutePath)
                }
                val now = still(filmId) ?: return@launch
                commit(now.mapClip(c.id) { it.copy(powers = (it.powers ?: pw).copy(cam = pw.cam, lock = true, lockAtUs = at)) })
                message = "Locked to the scene: fire, sparks, explosions and new portals now stay put as the camera moves (place them, then lock)."
            } catch (e: Throwable) { CrashLog.error("powers", e); message = "Couldn't track the camera: ${e.message ?: e.javaClass.simpleName}" }
            finally { powerBusy = null }
        }
    }

    // ------------------------------------------------ touch-up brush
    val fixStrokes = androidx.compose.runtime.mutableStateListOf<FloatArray>()
    var fixAdd by mutableStateOf(true)
    var fixBrush by androidx.compose.runtime.mutableFloatStateOf(0.03f)
    var fixPainting by mutableStateOf(false)
    var showSelection by mutableStateOf(false)
        private set

    fun showSelectionOn(on: Boolean) { showSelection = on; holder.showPowerMask = on; redraw() }

    /** Saves the painted touch-up for this moment (± [holdSec]; a negative value = the whole clip). */
    fun saveFix(holdSec: Float) {
        val p = project ?: return
        val c = shotClip() ?: return
        val pw = c.powers ?: run { message = "Add a power first, then touch up its selection."; return }
        if (fixStrokes.isEmpty()) { message = "Paint on the picture first."; return }
        val local = (positionMs - (p.startMsOf(c.id) ?: 0L)).safeIn(0L, c.lengthMs)
        val at = c.sourceUsAt(local)
        val box = pw.track?.let { com.cineforge.app.engine.BoxTrack.load(File(it)) }
        val cam = pw.cam?.let { com.cineforge.app.engine.Powers.loadCam(File(it)) }
        val b = box?.let { bt -> bt.indexAt(at).takeIf { it >= 0 }?.let { i -> floatArrayOf(bt.cx[i], bt.cy[i], bt.h[i].coerceAtLeast(0.02f)) } }
        val hm = if (b == null) com.cineforge.app.engine.Powers.camAt(cam, at)?.let { com.cineforge.app.engine.Geometry.inv(it) } else null
        val fa = frameAspect(p)
        val sa = if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else fa
        val dh = if (sa > fa) fa / sa else 1f
        val out = ArrayList<Float>()
        for (st in fixStrokes) {
            val q = toSource(c, st[0], st[1]); val r = st[2] / dh
            if (b != null) { out += (q[0] - b[0]) / b[2]; out += (q[1] - b[1]) / b[2]; out += r / b[2] }
            else if (hm != null) { val f = com.cineforge.app.engine.Geometry.apply(hm, q[0].toDouble(), q[1].toDouble()); out += f[0].toFloat(); out += f[1].toFloat(); out += r }
            else { out += q[0]; out += q[1]; out += r }
        }
        val hold = if (holdSec < 0) Long.MAX_VALUE / 4 else (holdSec * 1e6f).toLong()
        val fix = com.cineforge.app.model.MaskFix(at, hold, fixAdd, out, rel = b != null, f0 = b == null && hm != null)
        commit(p.mapClip(c.id) { it.copy(powers = pw.copy(fixes = pw.fixes + fix)) })
        fixStrokes.clear()
        message = (if (fixAdd) "Added to the selection" else "Taken out of the selection") + (if (holdSec < 0) " for the whole clip." else " around this moment.") + (if (b != null) " It follows them." else "")
    }

    fun clearFixes() {
        val p = project ?: return
        val c = shotClip() ?: return
        commit(p.mapClip(c.id) { it.copy(powers = it.powers?.copy(fixes = emptyList())) }); message = "Touch-ups removed."
    }

    fun undoLastPower() {
        val p = project ?: return
        val c = shotClip() ?: return
        val pw = c.powers ?: run { message = "No powers on this clip."; return }
        commit(p.mapClip(c.id) { it.copy(powers = if (pw.events.size <= 1) null else pw.copy(events = pw.events.dropLast(1))) })
        message = "Last power removed."
    }

    fun clearPowers() {
        val p = project ?: return
        val c = shotClip() ?: return
        commit(p.mapClip(c.id) { it.copy(powers = null) }); message = "All powers removed from this clip."
    }

    // ---------------------------------------------------------------- depth moves / sky
    val depthAvailable: Boolean get() = com.cineforge.app.engine.LiveDepth.available(ctx)

    /** One-tap camera moves made from AI depth, as keyframes over the clip (edit them in Keyframes → Graph). */
    fun depthMove(kind: Int) {
        val p = project ?: return
        if (!depthAvailable) { message = "The depth AI model isn't in this build."; return }
        val c = selectedClip?.takeIf { p.clips.any { x -> x.id == it.id } } ?: p.clips.firstOrNull { playheadInside(it) } ?: run { message = "Put the playhead on a clip first."; return }
        val a = c.startMs * 1000L; val b = c.sourceUsAt(c.lengthMs)
        fun tr(id: String, v0: Float, v1: Float) = KeyTrack(id, listOf(Keyframe(a, v0, Ease.SMOOTH), Keyframe(b, v1, Ease.SMOOTH)))
        val ids = setOf("parX", "parY", "dolly", "depthFocus")
        val (tracks, base) = when (kind) {
            0 -> listOf(tr("parX", -1f, 1f)) to null                                    // slide: orbit feel
            1 -> listOf(tr("parY", 1f, -1f)) to null                                    // rise
            2 -> listOf(tr("dolly", 0f, 1f)) to null                                    // vertigo: background grows
            3 -> listOf(tr("dolly", 1f, 0f)) to null                                    // reverse vertigo
            4 -> listOf(tr("depthFocus", 0.92f, 0.2f)) to { g: GradeParams -> g.copy(depthBlur = maxOf(g.depthBlur, 0.5f)) }   // rack focus near → far
            else -> emptyList<KeyTrack>() to null
        }
        val keep = c.keyframes.filter { it.id !in ids }
        val g0 = c.grade ?: inheritedGrade(c)
        val g = (base?.invoke(g0) ?: g0).let { if (kind == 5) it.copy(parX = 0f, parY = 0f, dolly = 0f, depthBlur = 0f) else it }
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = keep + tracks, grade = if (base != null || kind == 5 || c.grade != null) g else c.grade))
        selection = Selection.Clip(c.id)
        message = when (kind) {
            5 -> "Depth moves removed from this clip."
            else -> "Added to clip ${p.clips.indexOf(c) + 1}. The first preview frames compute depth; shape the move in Keyframes → Graph."
        }
    }

    fun setSkyImage(uri0: Uri) {
        viewModelScope.launch { val uri = opened(listOf(uri0)).firstOrNull() ?: return@launch; update(params.copy(skyType = 6, skyImage = uri.toString())) }
    }

    // ---------------------------------------------------------------- film motion, look from a still, freeze frame
    fun setFilmMotion(shutterDeg: Int, cine24: Boolean) {
        val p = project ?: return
        commit(p.copy(shutterDeg = shutterDeg, cine24 = cine24))
    }

    var lookBusy by mutableStateOf(false)
        private set

    /** Matches the current grade's result to a still from a film (applied after the look, per clip or all). */
    fun lookFromStill(uri0: Uri) {
        if (lookBusy) return
        lookBusy = true
        if (player.playWhenReady) player.pause()
        viewModelScope.launch {
            try {
                val uri = opened(listOf(uri0)).firstOrNull() ?: return@launch
                val ref = withContext(Dispatchers.IO) {
                    val b = com.cineforge.app.engine.Pictures.decode(ctx, uri) { d, info ->
                        val s = 320f / maxOf(info.size.width, info.size.height)
                        if (s < 1f) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                        d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }.copy(Bitmap.Config.ARGB_8888, false)
                    // Ignore letterbox bars in the reference.
                    val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                    com.cineforge.app.engine.ColorMatch.statsOf(px.filter { v -> ((v shr 16) and 255) + ((v shr 8) and 255) + (v and 255) > 12 }.toIntArray())
                }
                // The shot as it looks now (without an earlier look match).
                update(params.copy(lookMatch = null))
                val frame = kotlinx.coroutines.suspendCancellableCoroutine<Bitmap?> { cont ->
                    holder.stillSink = { b -> if (cont.isActive) runCatching { cont.resume(b) } }
                    redraw()
                    viewModelScope.launch { delay(2500); if (cont.isActive) { holder.stillSink = null; runCatching { cont.resume(null) } } }
                } ?: run { message = "Couldn't read the shot. Pause on it and try again."; return@launch }
                val cur = withContext(Dispatchers.Default) {
                    val s = Bitmap.createScaledBitmap(frame, 320, (320f * frame.height / frame.width).toInt().coerceAtLeast(2), true)
                    val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height); frame.recycle()
                    com.cineforge.app.engine.ColorMatch.statsOf(px.filter { v -> ((v shr 16) and 255) + ((v shr 8) and 255) + (v and 255) > 12 }.toIntArray())
                }
                update(params.copy(lookMatch = com.cineforge.app.engine.ColorMatch.lookTransfer(cur, ref), lookMatchAmt = 1f))
                message = "Look matched to the still. Lower the strength if it's too strong."
            } catch (e: Throwable) {
                CrashLog.error("lookstill", e); message = "Couldn't match the look: ${e.message ?: e.javaClass.simpleName}"
            } finally { lookBusy = false }
        }
    }

    /**
     * Freeze frame at the playhead: the moment holds for [holdMs] with a slow push-in, a flash and an
     * impact. Style 1 = character intro (black & white freeze + name), 2 = colour pop (desaturated + bright).
     */
    fun freezeFrame(style: Int, name: String, holdMs: Long = 2500L) {
        val p = project ?: return
        val i = p.clipIndexAt(positionMs)
        val c = p.clips.getOrNull(i) ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        if (player.playWhenReady) player.pause()
        val local = positionMs - p.clipStartMs(i)
        val filmId = project?.id
        viewModelScope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    val r = com.cineforge.app.engine.SafeRetriever()
                    try {
                        r.setDataSource(ctx, Uri.parse(c.uri))
                        // At most 4K wide: an 8K frame would not fit in memory, and the freeze is pushed in anyway.
                        val sw = if (c.width > 0) c.width else 3840; val sh = if (c.height > 0) c.height else 2160
                        val k = minOf(1f, 3840f / maxOf(sw, sh))
                        val b = r.getScaledFrameAtTime(c.sourceUsAt(local.safeIn(0L, c.lengthMs)), android.media.MediaMetadataRetriever.OPTION_CLOSEST,
                            (sw * k).toInt().coerceAtLeast(2), (sh * k).toInt().coerceAtLeast(2)) ?: return@runCatching null
                        val out = java.io.File(java.io.File(ctx.filesDir, "freezes").also { it.mkdirs() }, "freeze_${System.currentTimeMillis()}.jpg")
                        out.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 96, it) }
                        Triple(out, b.width, b.height).also { b.recycle() }
                    } finally { runCatching { r.release() } }
                }.getOrNull()
            } ?: run { message = "Couldn't grab that frame."; return@launch }
            val (file, fw, fh) = f
            val cur = still(filmId) ?: return@launch
            val idx = cur.clips.indexOfFirst { it.id == c.id }
            if (idx < 0) return@launch
            val cut = c.startMs + (local * c.speed).toLong()
            val a = c.copy(endMs = cut)
            val b = c.copy(id = newId(), startMs = cut)
            val g0 = c.grade ?: inheritedGrade(c)
            val g = when (style) {
                1 -> g0.copy(saturation = -1f, contrast = (g0.contrast + 0.15f).coerceAtMost(1f), vignette = maxOf(g0.vignette, 0.35f), grain = maxOf(g0.grain, 0.06f))
                2 -> g0.copy(saturation = (g0.saturation - 0.6f).coerceAtLeast(-1f), exposure = g0.exposure + 0.25f, bloom = maxOf(g0.bloom, 0.12f))
                else -> g0
            }
            val still = com.cineforge.app.model.VideoClip(uri = Uri.fromFile(file).toString(), name = "Freeze", sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS,
                startMs = 0L, endMs = holdMs, width = fw, height = fh, isImage = true, hasAudio = false, transform = c.transform, grade = g,
                keyframes = if (style == 3) {
                    // Bullet time: the frozen moment, the camera swinging round it in 3D (AI depth), pushing in.
                    val e = holdMs * 1000L
                    listOf(
                        KeyTrack("parX", listOf(Keyframe(0L, -2.2f, Ease.SMOOTH), Keyframe(e, 2.2f, Ease.SMOOTH))),
                        KeyTrack("parY", listOf(Keyframe(0L, 0.5f, Ease.SMOOTH), Keyframe(e / 2, -0.3f, Ease.SMOOTH), Keyframe(e, 0.5f, Ease.SMOOTH))),
                        KeyTrack("dolly", listOf(Keyframe(0L, 0f, Ease.SMOOTH), Keyframe(e, 0.35f, Ease.SMOOTH))),
                        KeyTrack("tx.scale", listOf(Keyframe(0L, c.transform.scale * 1.04f, Ease.SMOOTH), Keyframe(e, c.transform.scale * 1.1f, Ease.SMOOTH))),
                    )
                } else listOf(KeyTrack("tx.scale", listOf(Keyframe(0L, c.transform.scale, Ease.SMOOTH), Keyframe(holdMs * 1000L, c.transform.scale * 1.12f, Ease.SMOOTH)))))
            val list = cur.clips.toMutableList()
            val parts = buildList { if (local >= 100) add(a); add(still); if (c.lengthMs - local >= 100) add(b) }
            list.removeAt(idx); list.addAll(idx, parts)
            var np = cur.copy(clips = list, transitions = cur.transitions + Transition(still.id, "flash", 360L, direction = 0))
            // Impact on the freeze.
            val sfx = withContext(Dispatchers.Default) { com.cineforge.app.engine.TrailerSounds.file(ctx, if (style == 3) com.cineforge.app.engine.TrailerSounds.Kind.WHOOSH else com.cineforge.app.engine.TrailerSounds.Kind.IMPACT) }
            val at = np.clipStartMs(np.clips.indexOfFirst { it.id == still.id })
            np = np.copy(audio = np.audio + AudioClip(uri = Uri.fromFile(sfx).toString(), name = "Impact", kind = AudioClip.KIND_SFX,
                sourceDurationMs = 3000L, startMs = 0L, endMs = minOf(3000L, np.totalMs() - at).coerceAtLeast(200L), offsetMs = at, volume = 0.8f))
            commit(np)
            if (style == 1 && name.isNotBlank()) {
                positionMs = at + 200
                addTitle(com.cineforge.app.engine.Titles.Style.LOWER_THIRD, name.trim(), "", holdMs - 300)
            }
            message = if (style == 3) "Bullet time added (${holdMs / 1000.0}s). The first preview frames compute depth." else "Freeze frame added (${holdMs / 1000.0}s)."
        }
    }

    // ---------------------------------------------------------------- denoise, object removal
    fun setDenoise(id: String?, amount: Float) {
        val p = project ?: return
        commit(if (id == null) p.copy(clips = p.clips.map { if (it.isImage) it else it.copy(denoise = amount) }) else p.mapClip(id) { it.copy(denoise = amount) })
    }

    /** Brush strokes for object removal: x, y (0..1 in the frame), radius (frame heights). */
    val removeStrokes = androidx.compose.runtime.mutableStateListOf<FloatArray>()
    var removeBrush by androidx.compose.runtime.mutableFloatStateOf(0.04f)
    var removeBusy by mutableStateOf<String?>(null)
        private set

    /**
     * Removes what was painted from the clip at the playhead (locked-off shots): [moving] = something
     * passing through (the clean background is the per-pixel median of many frames); otherwise a still
     * object (filled from its surroundings). The result is a patch on the overlay track, graded like the shot.
     */
    fun removeObject(moving: Boolean) {
        val p = project ?: return
        if (removeStrokes.isEmpty()) { message = "Paint over what to remove first."; return }
        val i = p.clipIndexAt(positionMs)
        val c = p.clips.getOrNull(i) ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        val t = c.transform
        if (kotlin.math.abs(t.scale - 1f) > 0.01f || t.x != 0f || t.y != 0f || t.rotation != 0f || t.cropX0 != 0f || t.cropY0 != 0f || t.cropX1 != 1f || t.cropY1 != 1f) {
            message = "Object removal needs the clip without zoom, move or crop (reset Transform first)."; return
        }
        if (player.playWhenReady) player.pause()
        val strokes = removeStrokes.toList()
        val fa = frameAspect(p)
        val clipStart = p.clipStartMs(i)
        val local = (positionMs - clipStart).safeIn(0L, c.lengthMs)
        removeBusy = "Reading frames…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.Default) {
                    check(org.opencv.android.OpenCVLoader.initLocal())
                    val r = com.cineforge.app.engine.SafeRetriever()
                    try {
                        r.setDataSource(ctx, Uri.parse(c.uri))
                        val sw0 = if (c.width > 0) c.width else 1920; val sh0 = if (c.height > 0) c.height else 1080
                        val k0 = minOf(1f, 1920f / maxOf(sw0, sh0))
                        val probe = r.getScaledFrameAtTime(c.sourceUsAt(local), android.media.MediaMetadataRetriever.OPTION_CLOSEST,
                            (sw0 * k0).toInt().coerceAtLeast(16), (sh0 * k0).toInt().coerceAtLeast(16)) ?: error("no frame")
                        val sc = minOf(1f, 1920f / maxOf(probe.width, probe.height))
                        val w = (probe.width * sc).toInt().coerceAtLeast(16); val h = (probe.height * sc).toInt().coerceAtLeast(16)
                        val base = Bitmap.createScaledBitmap(probe, w, h, true); if (base !== probe) probe.recycle()
                        // Mask in source pixels (the source is fitted inside the frame).
                        val sa = w.toFloat() / h
                        val dispW: Float; val dispH: Float
                        if (sa > fa) { dispW = 1f; dispH = fa / sa } else { dispH = 1f; dispW = sa / fa }
                        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val cv = android.graphics.Canvas(mask)
                        val pt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
                        for (s in strokes) {
                            val sx = ((s[0] - (1f - dispW) / 2f) / dispW) * w
                            val sy = ((s[1] - (1f - dispH) / 2f) / dispH) * h
                            cv.drawCircle(sx, sy, s[2] / dispH * h, pt)
                        }
                        val mi = IntArray(w * h); mask.getPixels(mi, 0, w, 0, 0, w, h); mask.recycle()
                        val mPx = ByteArray(w * h) { k -> (mi[k] ushr 24).toByte() }
                        val hard = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1); hard.put(0, 0, mPx)
                        // Grow a little (the object's soft edge / shadow) and feather.
                        val grown = org.opencv.core.Mat()
                        org.opencv.imgproc.Imgproc.dilate(hard, grown, org.opencv.imgproc.Imgproc.getStructuringElement(org.opencv.imgproc.Imgproc.MORPH_ELLIPSE, org.opencv.core.Size(9.0, 9.0)))
                        val soft = org.opencv.core.Mat()
                        org.opencv.imgproc.Imgproc.GaussianBlur(grown, soft, org.opencv.core.Size(0.0, 0.0), h * 0.006)
                        val box = org.opencv.imgproc.Imgproc.boundingRect(grown)
                        if (box.width <= 0) error("Nothing painted inside the picture.")
                        val pad = (h * 0.03).toInt()
                        val bx = (box.x - pad).coerceAtLeast(0); val by = (box.y - pad).coerceAtLeast(0)
                        val bw = (box.x + box.width + pad).coerceAtMost(w) - bx; val bh = (box.y + box.height + pad).coerceAtMost(h) - by
                        val clean = IntArray(bw * bh)
                        base.getPixels(clean, 0, bw, bx, by, bw, bh)
                        if (moving) {
                            val k = 17
                            val stacks = Array(k) { IntArray(bw * bh) }
                            var got = 0
                            for (j in 0 until k) {
                                removeBusy = "Reading frames… ${j + 1}/$k"
                                val tUs = c.startMs * 1000L + ((c.endMs - c.startMs) * 1000L) * (j * 2 + 1) / (k * 2)
                                val fr = r.getScaledFrameAtTime(tUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST, w, h) ?: continue
                                val f2 = if (fr.width != w || fr.height != h) Bitmap.createScaledBitmap(fr, w, h, true) else fr
                                f2.getPixels(stacks[got], 0, bw, bx, by, bw, bh); got++
                                if (f2 !== fr) f2.recycle(); fr.recycle()
                            }
                            if (got < 5) error("Couldn't read enough frames.")
                            removeBusy = "Building the clean background…"
                            val rr = IntArray(got); val gg = IntArray(got); val b2 = IntArray(got)
                            for (q in 0 until bw * bh) {
                                for (j in 0 until got) { val v = stacks[j][q]; rr[j] = (v shr 16) and 255; gg[j] = (v shr 8) and 255; b2[j] = v and 255 }
                                rr.sort(0, got); gg.sort(0, got); b2.sort(0, got)
                                val m = got / 2
                                clean[q] = (0xFF shl 24) or (rr[m] shl 16) or (gg[m] shl 8) or b2[m]
                            }
                        } else {
                            removeBusy = "Filling from the surroundings…"
                            val roi = org.opencv.core.Mat(bh, bw, org.opencv.core.CvType.CV_8UC3)
                            val bytes = ByteArray(bw * bh * 3)
                            for (q in 0 until bw * bh) { val v = clean[q]; bytes[q * 3] = ((v shr 16) and 255).toByte(); bytes[q * 3 + 1] = ((v shr 8) and 255).toByte(); bytes[q * 3 + 2] = (v and 255).toByte() }
                            roi.put(0, 0, bytes)
                            val mroi = grown.submat(by, by + bh, bx, bx + bw)
                            val dst = org.opencv.core.Mat()
                            org.opencv.photo.Photo.inpaint(roi, mroi, dst, (h * 0.008).coerceAtLeast(3.0), org.opencv.photo.Photo.INPAINT_TELEA)
                            val ob = ByteArray(bw * bh * 3); dst.get(0, 0, ob); dst.release(); mroi.release()
                            for (q in 0 until bw * bh) clean[q] = (0xFF shl 24) or ((ob[q * 3].toInt() and 255) shl 16) or ((ob[q * 3 + 1].toInt() and 255) shl 8) or (ob[q * 3 + 2].toInt() and 255)
                            roi.release()
                        }
                        // Patch: the clean pixels with the feathered mask as alpha, full frame size.
                        val alpha = ByteArray(w * h); soft.get(0, 0, alpha)
                        val patch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val row = IntArray(bw * bh)
                        for (yy in 0 until bh) for (xx in 0 until bw) {
                            val a = alpha[(by + yy) * w + bx + xx].toInt() and 255
                            val v = clean[yy * bw + xx]
                            row[yy * bw + xx] = (a shl 24) or (v and 0xFFFFFF)
                        }
                        patch.setPixels(row, 0, bw, bx, by, bw, bh)
                        hard.release(); grown.release(); soft.release(); base.recycle()
                        val f = java.io.File(java.io.File(ctx.filesDir, "patches").also { it.mkdirs() }, "patch_${System.currentTimeMillis()}.png")
                        f.outputStream().use { patch.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        patch.recycle()
                        Triple(f, w, h)
                    } finally { runCatching { r.release() } }
                }
                val (f, w, h) = res
                val cur = still(filmId) ?: return@launch
                val layer = TimelineOps.freeLayer(cur, clipStart, c.lengthMs)
                val patchClip = com.cineforge.app.model.VideoClip(uri = Uri.fromFile(f).toString(), name = "Removal patch",
                    sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS, startMs = 0L, endMs = c.lengthMs, width = w, height = h,
                    isImage = true, hasAudio = false, transform = c.transform)
                commit(cur.copy(overlays = cur.overlays + OverlayClip(clip = patchClip, offsetMs = clipStart, layer = layer, gradeLike = c.id)))
                removeStrokes.clear()
                message = "Removed. If you see a seam, paint a little wider and try again (undo first)."
            } catch (e: Throwable) {
                CrashLog.error("remove", e); message = "Couldn't remove it: ${e.message ?: e.javaClass.simpleName}"
            } finally { removeBusy = null }
        }
    }

    // ---------------------------------------------------------------- auto grade
    var gradeBusy by mutableStateOf<String?>(null)
        private set
    /** Shot measurements by clip (uri + trim), so changing the style or strength is instant. */
    private val shotCache = HashMap<String, com.cineforge.app.engine.AutoGrade.Shot?>()
    var autoScenes by mutableStateOf<Map<String, com.cineforge.app.engine.AutoGrade.Scene>>(emptyMap())
        private set

    private fun shotKey(c: com.cineforge.app.model.VideoClip) = "${c.uri}|${c.startMs}|${c.endMs}"

    /** Grades every clip: corrected to a matched neutral base, then the film style for its scene. */
    private var pendingAuto: (() -> Unit)? = null

    /** Measures again on the next auto grade (after the clips were changed or trimmed). */
    fun forgetShots() { shotCache.clear() }

    fun autoGrade(genre: com.cineforge.app.engine.AutoGrade.Genre, strength: Float, bars: Boolean, finish: Boolean) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add some clips first."; return }
        // A tap while it's working: the newest choice runs right after.
        if (gradeBusy != null) { pendingAuto = { autoGrade(genre, strength, bars, finish) }; return }
        gradeBusy = "Looking at your shots…"
        viewModelScope.launch {
            try {
                autoGradeNow(genre, strength, bars, finish) { gradeBusy = it }
            } catch (e: Throwable) {
                CrashLog.error("autograde", e); message = "Auto grade didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally { gradeBusy = null; pendingAuto?.let { pendingAuto = null; it() } }
        }
    }

    private suspend fun autoGradeNow(genre: com.cineforge.app.engine.AutoGrade.Genre, strength: Float, bars: Boolean, finish: Boolean, progress: (String) -> Unit) {
        val p = project ?: return
            run {
                val todo = p.clips.filter { !shotCache.containsKey(shotKey(it)) }
                todo.forEachIndexed { i, c ->
                    progress("Looking at your shots… ${i + 1}/${todo.size}")
                    shotCache[shotKey(c)] = withContext(Dispatchers.IO) { com.cineforge.app.engine.AutoGrade.analyze(ctx, c) }
                }
                // The colours from before are kept, for None.
                val cur = marked(project ?: return, null)
                val unread = cur.clips.count { shotCache[shotKey(it)] == null }
                todo.filter { shotCache[shotKey(it)] == null }.forEach { shotCache.remove(shotKey(it)) }   // try again next time
                if (unread == cur.clips.size) { message = "Couldn't read your clips to measure them. Please send a report (Settings, Report a problem)."; CrashLog.log("autograde", "no frames from ${cur.clips.size} clips"); return }
                val scenes = HashMap<String, com.cineforge.app.engine.AutoGrade.Scene>()
                val clips = cur.clips.map { c ->
                    val s = shotCache[shotKey(c)] ?: return@map c
                    scenes[c.id] = s.scene
                    val keep = c.grade ?: cur.grade
                    val corr = com.cineforge.app.engine.AutoGrade.correction(s, keep.inputLut != null)
                    val look = com.cineforge.app.engine.AutoGrade.look(genre, s.scene, finish)
                    c.copy(grade = com.cineforge.app.engine.AutoGrade.combine(corr, look, strength, bars, keep))
                }
                // New clips you add later start from the same style.
                val base = com.cineforge.app.engine.AutoGrade.combine(GradeParams(), com.cineforge.app.engine.AutoGrade.look(genre, com.cineforge.app.engine.AutoGrade.Scene.DAY, finish), strength, bars, cur.grade)
                lastGradeUndoAt = 0L
                commit(cur.copy(clips = clips, grade = base, autoGenre = genre.name, autoStrength = strength, autoBars = bars, autoFinish = finish), rebuild = false)
                syncHolder(project ?: return)
                redraw()
                autoScenes = scenes
                val nNight = scenes.values.count { it == com.cineforge.app.engine.AutoGrade.Scene.NIGHT }
                val nGold = scenes.values.count { it == com.cineforge.app.engine.AutoGrade.Scene.GOLDEN }
                message = "${genre.label} grade on ${clips.size - unread} clips" + (if (nNight + nGold > 0) " ($nGold golden hour, $nNight night shots adapted)" else "") +
                    (if (unread > 0) " ($unread couldn't be read)" else "") + ". Undo to go back."
            }
    }

    // ---------------------------------------------------------------- AI: scene split, shot finder, smart reframe
    var visionBusy by mutableStateOf<String?>(null)
        private set

    /** Splits long recordings (the selected clip, else every clip over 20 s) at each change of shot. */
    fun splitScenes() {
        val p = project ?: return
        if (visionBusy != null) return
        val sel = selectedClip?.takeIf { s -> p.clips.any { it.id == s.id } }
        val targets = if (sel != null) listOf(sel) else p.clips.filter { !it.isImage && it.lengthMs >= 20_000L }
        if (targets.isEmpty()) { message = "No long clips to split (select one, or add recordings over 20 s)."; return }
        visionBusy = "Finding the shots…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val cuts = HashMap<String, List<Long>>()
                targets.forEachIndexed { i, c ->
                    cuts[c.id] = withContext(Dispatchers.Default) { com.cineforge.app.engine.AiVision.sceneCuts(ctx, c) { f -> visionBusy = "Finding the shots… clip ${i + 1}/${targets.size} ${(f * 100).toInt()}%" } }
                }
                val cur = still(filmId) ?: return@launch
                var added = 0
                val clips = cur.clips.flatMap { c ->
                    val cs = cuts[c.id]
                    if (cs.isNullOrEmpty()) listOf(c) else {
                        val bounds = listOf(c.startMs) + cs + listOf(c.endMs)
                        added += cs.size
                        bounds.zipWithNext().mapIndexed { k, (a, b) -> if (k == 0) c.copy(startMs = a, endMs = b) else c.copy(id = newId(), startMs = a, endMs = b) }
                    }
                }
                if (added == 0) { message = "No shot changes found: it's one continuous shot."; return@launch }
                commit(cur.copy(clips = clips))
                message = "Split into ${added + targets.size} shots ($added cuts found)."
            } catch (e: Throwable) { CrashLog.error("scenes", e); message = "Scene split didn't work: ${e.message}" } finally { visionBusy = null }
        }
    }

    var shotIndex by mutableStateOf<Map<String, List<com.cineforge.app.engine.AiVision.Moment>>>(emptyMap())
        private set

    /** Builds (or loads) the AI index of every video in the project. */
    fun indexShots() {
        val p = project ?: return
        if (visionBusy != null) return
        val vids = p.clips.filter { !it.isImage }.distinctBy { it.uri }
        if (vids.isEmpty()) return
        visionBusy = "Looking through your clips…"
        viewModelScope.launch {
            try {
                val m = HashMap(shotIndex)
                vids.forEachIndexed { i, c ->
                    if (!m.containsKey(c.uri)) m[c.uri] = withContext(Dispatchers.Default) {
                        com.cineforge.app.engine.AiVision.index(ctx, c) { f -> visionBusy = "Looking through your clips… ${i + 1}/${vids.size} ${(f * 100).toInt()}%" }
                    }
                }
                shotIndex = m
            } catch (e: Throwable) { CrashLog.error("index", e) } finally { visionBusy = null }
        }
    }

    /** Puts a 3-second moment from a source video into the timeline after the clip at the playhead. */
    fun addMoment(uri: String, ms: Long) {
        val p = project ?: return
        val t = p.clips.firstOrNull { it.uri == uri } ?: return
        val s = (ms - 1500L).safeIn(0L, (t.sourceDurationMs - 3000L).coerceAtLeast(0L))
        val c = t.copy(id = newId(), startMs = s, endMs = (s + 3000L).coerceAtMost(t.sourceDurationMs), speed = 1f, keyframes = emptyList(),
            rampPreset = 0, rampCurve = null, stab = null, maskTracks = emptyList())
        val i = p.clipIndexAt(positionMs).let { if (it < 0) p.clips.lastIndex else it }
        val list = p.clips.toMutableList(); list.add(i + 1, c)
        commit(p.copy(clips = list))
        selection = Selection.Clip(c.id)
        message = "Added after clip ${i + 1}."
    }

    /**
     * Changes the film's frame shape and keeps every shot's subject in it: faces first, else the main
     * subject, followed smoothly like a camera operator (keyframes you can edit in Keyframes).
     */
    fun smartReframe(aspect: String) {
        val p = project ?: return
        if (visionBusy != null) return
        visionBusy = "Following your subjects…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val fa = com.cineforge.app.model.Project.aspectRatio(aspect)
                val vids = p.clips.filter { !it.isImage }
                val paths = HashMap<String, List<Triple<Long, Float, Float>>>()
                vids.forEachIndexed { i, c ->
                    paths[c.id] = withContext(Dispatchers.Default) { com.cineforge.app.engine.AiVision.subjectPath(ctx, c) { f -> visionBusy = "Following your subjects… ${i + 1}/${vids.size} ${(f * 100).toInt()}%" } }
                }
                val cur = still(filmId) ?: return@launch
                val clips = cur.clips.map { c ->
                    val path = paths[c.id]
                    val sa = if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else 16f / 9f
                    val base = c.transform.copy(x = 0f, y = 0f)
                    val keep = c.keyframes.filter { it.id != "tx.x" && it.id != "tx.y" && it.id != "tx.scale" }
                    if (path.isNullOrEmpty() || c.isImage) return@map c.copy(transform = base.copy(scale = maxOf(sa / fa, fa / sa)), keyframes = keep)
                    // Fill the new frame, then slide so the subject stays in it (never showing an edge).
                    val k = maxOf(sa / fa, fa / sa)
                    val wide = sa > fa
                    val lim = (k - 1f) / 2f
                    val keys = path.map { (ms, x, y) -> Keyframe(ms * 1000L, (-((if (wide) x else y) - 0.5f) * k).safeIn(-lim, lim), Ease.SMOOTH) }
                    // Only keys where the framing actually moves (holds stay holds).
                    val lean = keys.filterIndexed { i, kf -> i == 0 || i == keys.lastIndex || kotlin.math.abs(kf.v - keys[i - 1].v) > 1e-4f || kotlin.math.abs(kf.v - keys[i + 1].v) > 1e-4f }
                    val track = KeyTrack(if (wide) "tx.x" else "tx.y", lean)
                    c.copy(transform = base.copy(scale = k), keyframes = keep + track)
                }
                commit(cur.copy(aspect = aspect, clips = clips))
                message = "Reframed to $aspect: every shot follows its subject. Fine-tune any shot in Keyframes."
            } catch (e: Throwable) { CrashLog.error("reframe", e); message = "Smart reframe didn't work: ${e.message}" } finally { visionBusy = null }
        }
    }

    // ---------------------------------------------------------------- AI generative fill (video), AI upscale (photo)
    var fillBusy by mutableStateOf<String?>(null)
        private set
    private var fillTransformer: Transformer? = null

    /**
     * Removes what was painted from the clip at the playhead with AI generative fill on every frame, as a
     * new rendered clip that replaces it. [follow] = the region follows the painted object (tracked).
     */
    fun aiFill(follow: Boolean) {
        val p = project ?: return
        if (removeStrokes.isEmpty()) { message = "Paint over what to remove first."; return }
        if (fillBusy != null) return
        val i = p.clipIndexAt(positionMs)
        val c = p.clips.getOrNull(i) ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        if (player.playWhenReady) player.pause()
        val fa = frameAspect(p)
        val sa = if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else fa
        val dispW: Float; val dispH: Float
        if (sa > fa) { dispW = 1f; dispH = fa / sa } else { dispH = 1f; dispW = sa / fa }
        // Frame → source coordinates (the source is fitted inside the frame).
        val strokes = removeStrokes.map { s -> floatArrayOf((s[0] - (1f - dispW) / 2f) / dispW, (s[1] - (1f - dispH) / 2f) / dispH, s[2] / dispH) }
        val anchorUs = c.sourceUsAt((positionMs - p.clipStartMs(i)).safeIn(0L, c.lengthMs))
        fillBusy = "Preparing…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                var track: com.cineforge.app.engine.BoxTrack? = null
                if (follow) {
                    fillBusy = "Following the object…"
                    val x0 = strokes.minOf { it[0] - it[2] * 0.6f }; val x1 = strokes.maxOf { it[0] + it[2] * 0.6f }
                    val y0 = strokes.minOf { it[1] - it[2] }; val y1 = strokes.maxOf { it[1] + it[2] }
                    track = withContext(Dispatchers.Default) {
                        com.cineforge.app.engine.SubjectTracker.track(ctx, Uri.parse(c.uri), c.startMs * 1000L, c.endMs * 1000L, anchorUs,
                            (x0 + x1) / 2f, (y0 + y1) / 2f, (x1 - x0).coerceIn(0.02f, 1f), (y1 - y0).coerceIn(0.02f, 1f),
                            onProgress = { f -> fillBusy = "Following the object… ${(f * 100).toInt()}%" }, isCancelled = { false })
                    }
                }
                val out = File(File(ctx.filesDir, "ai").also { it.mkdirs() }, "fill_${System.currentTimeMillis()}.mp4")
                val totalUs = (c.endMs - c.startMs) * 1000L
                val effect = com.cineforge.app.engine.InpaintEffect(ctx, strokes, track, anchorUs, c.startMs * 1000L) { pts ->
                    fillBusy = "AI filling every frame… ${(pts * 100 / totalUs.coerceAtLeast(1)).coerceIn(0, 99)}% (keep the app open)"
                }
                val item = androidx.media3.transformer.EditedMediaItem.Builder(
                    MediaItem.Builder().setUri(Uri.parse(c.uri)).setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()).build())
                    .setEffects(androidx.media3.transformer.Effects(emptyList(), listOf(effect))).build()
                val comp = Composition.Builder(androidx.media3.transformer.EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)))
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
                val px = maxOf(c.width, c.height).coerceAtLeast(1920)
                // This file replaces the clip and is encoded again in the export: keep it close to lossless.
                val bitrate = if (px >= 3800) 140_000_000 else 60_000_000
                val ok = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
                    val t = Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H265)
                        .setEncoderFactory(DefaultEncoderFactory.Builder(ctx).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build()).setEnableFallback(true).build())
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(true) }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                CrashLog.log("aifill", exportException); if (cont.isActive) cont.resume(false)
                            }
                        }).build()
                    fillTransformer = t
                    t.start(comp, out.absolutePath)
                    cont.invokeOnCancellation { runCatching { t.cancel() } }
                }
                fillTransformer = null
                if (!ok) { out.delete(); message = "AI fill didn't finish (see the crash log)."; return@launch }
                val cur = still(filmId) ?: return@launch
                val len = c.endMs - c.startMs
                val shift = c.startMs * 1000L
                commit(cur.mapClip(c.id) { cl ->
                    cl.copy(uri = Uri.fromFile(out).toString(), name = cl.name + " (AI fill)", startMs = 0L, endMs = len, sourceDurationMs = len,
                        colorTransfer = 0, stab = null, maskTracks = emptyList(),
                        keyframes = cl.keyframes.map { tr -> tr.copy(keys = tr.keys.map { kf -> kf.copy(tUs = (kf.tUs - shift).coerceAtLeast(0L)) }) })
                })
                removeStrokes.clear()
                message = "AI fill done: the clip now plays the cleaned version (undo to go back)."
            } catch (e: Throwable) {
                CrashLog.error("aifill", e); message = "AI fill didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally { fillBusy = null; fillTransformer = null }
        }
    }

    fun cancelAiFill() { runCatching { fillTransformer?.cancel() }; fillTransformer = null; fillBusy = null }

    // ---- AI upscale of a video clip
    var upscaleBusy by mutableStateOf<String?>(null)
        private set
    private var upscaleJob: kotlinx.coroutines.Job? = null
    @Volatile private var upscaleStop = false
    val upscaleClip: VideoClip? get() { val p = project ?: return null; return (selectedClip?.takeIf { s -> p.clips.any { it.id == s.id } } ?: p.clips.getOrNull(p.clipIndexAt(positionMs)))?.takeIf { !it.isImage } }

    /** Rebuilds the used part of the clip up to 4K; the result takes the clip's place. [fine] = AI on every 3rd frame, else every 8th. */
    fun upscaleVideo(fine: Boolean) {
        val c = upscaleClip ?: run { message = "Put the playhead on a video clip."; return }
        if (upscaleBusy != null) return
        val E = com.cineforge.app.engine.UpscaleEffect
        val k = E.scaleFor(c.width, c.height); if (k == 0) { message = "This clip is already about 4K."; return }
        if (player.playWhenReady) player.pause()
        val (ow, oh) = E.outSize(c.width, c.height, k); val lenUs = (c.endMs - c.startMs) * 1000L; val every = if (fine) 3 else 8
        upscaleStop = false; upscaleBusy = "Preparing…"; val began = System.currentTimeMillis()
        val filmId = project?.id
        upscaleJob = viewModelScope.launch {
            val out = File(File(ctx.filesDir, "ai").also { it.mkdirs() }, "up_${System.currentTimeMillis()}.mp4")
            try {
                val e = com.cineforge.app.engine.UpscaleEffect(ctx, k, every, { pts, _ ->
                    val f = (pts.toDouble() / lenUs.coerceAtLeast(1)).coerceIn(0.0, 1.0); val gone = System.currentTimeMillis() - began
                    val left = if (f > 0.004) (gone / f - gone) / 60_000 else -1.0
                    upscaleBusy = "Rebuilding detail… ${(f * 100).toInt()}%" + if (left < 0) "" else if (left < 1) ", under a minute left" else ", about ${kotlin.math.ceil(left).toInt()} min left"
                }, { upscaleStop })
                val item = androidx.media3.transformer.EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.parse(c.uri)).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()).build()).setEffects(androidx.media3.transformer.Effects(emptyList(), listOf(e))).build()
                val comp = Composition.Builder(androidx.media3.transformer.EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item))).setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
                val rate = com.cineforge.app.engine.Bake.bitrate(minOf(ow, oh))
                try { com.cineforge.app.engine.Bake.render(ctx, comp, out, rate, intra = false) {} }
                catch (x: ExportException) {
                    // No HEVC encoder for this size: H.264 then.
                    if (upscaleStop || x.errorCode != ExportException.ERROR_CODE_ENCODER_INIT_FAILED && x.errorCode != ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED) throw x
                    CrashLog.error("upscale-hevc", x); com.cineforge.app.engine.Bake.render(ctx, comp, out, rate, intra = false, h264 = true) {}
                }
                val cur = still(filmId) ?: return@launch; val len = c.endMs - c.startMs; val shift = c.startMs * 1000L
                commit(cur.mapClip(c.id) { cl -> cl.copy(uri = Uri.fromFile(out).toString(), name = cl.name + " (AI 4K)", startMs = 0L, endMs = len, sourceDurationMs = len, width = ow, height = oh, colorTransfer = 0, stab = null, maskTracks = emptyList(),
                    keyframes = cl.keyframes.map { tr -> tr.copy(keys = tr.keys.map { kf -> kf.copy(tUs = (kf.tUs - shift).coerceAtLeast(0L)) }) }) })
                project?.clips?.firstOrNull { it.id == c.id }?.let { n -> loadThumbs(n); if (com.cineforge.app.engine.Proxies.recommended(n)) queueProxies(listOf(n)) }
                note("Done: the clip is now ${ow}×$oh. Undo brings the original back.")
            } catch (e: kotlinx.coroutines.CancellationException) { out.delete(); throw e
            } catch (e: Throwable) { out.delete(); if (!upscaleStop) { CrashLog.error("upscale-video", e); message = "The upscale didn't finish: ${e.message ?: e.javaClass.simpleName}" } }
            finally { upscaleBusy = null }
        }
    }

    fun cancelUpscale() { upscaleStop = true; upscaleJob?.cancel(); upscaleBusy = null }

    /** Photo: AI upscale (Real-ESRGAN) of the graded photo, 2× or 4×, saved to the gallery. */
    fun upscalePhoto(scale: Int, format: com.cineforge.app.engine.PhotoRenderer.Format) {
        val p = project ?: return
        val c = p.clips.firstOrNull() ?: return
        if (photoSaving) return
        photoSaving = true
        val snap = holder.snapshot()
        viewModelScope.launch {
            try {
                photoProgress = "Grading…"
                // Input size so the result stays within ~64 MP (memory and time).
                val maxIn = if (scale >= 4) 2000 else 4000
                val d = withContext(Dispatchers.IO) { com.cineforge.app.engine.PhotoRenderer.decode(ctx, Uri.parse(c.uri), maxIn) }
                val img = withContext(Dispatchers.Default) { com.cineforge.app.engine.PhotoGeometry.apply(d.bitmap, c.transform) }
                val graded = com.cineforge.app.engine.PhotoRenderer.render(snap, c.id, img, com.cineforge.app.engine.PhotoRenderer.MAX_SIDE)
                if (img !== d.bitmap) img.recycle(); d.bitmap.recycle()
                val g8 = if (graded.config == Bitmap.Config.ARGB_8888) graded else graded.copy(Bitmap.Config.ARGB_8888, false)
                val up = withContext(Dispatchers.Default) {
                    com.cineforge.app.engine.AiImage.upscale(ctx, g8, scale) { f -> photoProgress = "AI upscaling… ${(f * 100).toInt()}%" }
                }
                graded.recycle()
                photoProgress = "Saving…"
                val gm: Any? = if (format == com.cineforge.app.engine.PhotoRenderer.Format.JPEG && android.os.Build.VERSION.SDK_INT >= 34)
                    withContext(Dispatchers.Default) { runCatching { com.cineforge.app.engine.UltraHdr.make(ctx, up) }.getOrNull() } else null
                withContext(Dispatchers.IO) { com.cineforge.app.engine.PhotoRenderer.save(ctx, up, "${p.name}_ai${scale}x_${System.currentTimeMillis() / 1000}", format, gm) }
                message = "AI ${scale}× saved to Photos → Pictures/Amarudu (${up.width} × ${up.height})."
                up.recycle()
            } catch (e: Throwable) {
                CrashLog.error("upscale", e)
                message = if (e is OutOfMemoryError) "Not enough memory for that size: try 2×." else "AI upscale didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally { photoSaving = false; photoProgress = null }
        }
    }

    // ---------------------------------------------------------------- make it a movie
    var movieBusy by mutableStateOf<String?>(null)
        private set

    /**
     * One tap from clips (+ the project's song) to a finished film, as a NEW project: best moments cut to the
     * beat, opening title, end credits, shaky shots stabilised, film motion blur, Auto Grade in [genre],
     * the song mixed under voices with fades. Your project stays as it is.
     */
    fun makeMovie(genre: com.cineforge.app.engine.AutoGrade.Genre, lengthSec: Int, pace: Int, title: String, director: String,
                  stabilize: Boolean, motionBlur: Boolean, credits: Boolean, bars: Boolean) {
        val p = project ?: return
        if (movieBusy != null) return
        val sources = p.clips.filter { !it.isImage }.distinctBy { it.uri }
        if (sources.isEmpty()) { message = "Add your video clips first."; return }
        movieBusy = "Finding the best moments…"
        viewModelScope.launch {
            try {
                val music = p.audio.firstOrNull { it.kind == AudioClip.KIND_MUSIC }
                val sc = HashMap<String, FloatArray>()
                sources.forEachIndexed { i, c ->
                    movieBusy = "Finding the best moments… ${i + 1}/${sources.size}"
                    sc[c.uri] = withContext(Dispatchers.Default) { com.cineforge.app.engine.AutoEdit.score(ctx, c) }
                }
                // ---- the cut: on the beat when there's a song, otherwise at a steady film pace
                movieBusy = "Cutting…"
                val creditLen = if (credits) 9000L else 0L
                val slots = ArrayList<Long>()
                val beats = music?.let { withContext(Dispatchers.IO) { com.cineforge.app.engine.SoundDesign.beats(ctx, it.uri) } }
                val songLen = music?.let { it.lengthMs } ?: 0L
                val want = when {
                    lengthSec > 0 -> lengthSec * 1000L
                    music != null -> songLen
                    else -> 45_000L
                }
                val picEnd = (if (music != null) minOf(want, songLen) else want) - creditLen
                if (beats != null && music != null) {
                    val bt = beats.timesSec.map { (it * 1000 - music.startMs).toLong() }.filter { it in 0..picEnd }
                    val pattern = when (pace) { 0 -> intArrayOf(8, 8, 4); 2 -> intArrayOf(2, 2, 1, 2, 4); else -> intArrayOf(4, 4, 2, 4, 8) }
                    var prev = 0L; var bi = bt.indexOfFirst { it >= 2500 }.coerceAtLeast(0); var k = 0
                    while (bi in bt.indices) { val b = bt[bi]; if (b - prev >= 450) { slots += b - prev; prev = b }; bi += pattern[k++ % pattern.size] }
                    if (picEnd - prev > 600) slots += picEnd - prev
                } else {
                    val len = when (pace) { 0 -> 3600L; 2 -> 1400L; else -> 2300L }
                    var t = 0L; var k = 0
                    while (t < picEnd - 600) { val l = if (k == 0) len + 1500 else len; slots += minOf(l, picEnd - t); t += l; k++ }
                }
                val picks = com.cineforge.app.engine.AutoEdit.pick(sources, sc, slots)
                if (picks.size < 2) { message = "Not enough footage for a movie of that length. Add more clips or pick a shorter length."; return@launch }
                val hasVoices = sources.any { it.hasAudio }
                val clips = ArrayList(picks.map { pk ->
                    pk.clip.copy(id = com.cineforge.app.model.newId(), startMs = pk.startMs, endMs = (pk.startMs + pk.lenMs).coerceAtMost(pk.clip.sourceDurationMs),
                        speed = 1f, rampPreset = 0, rampCurve = null, keyframes = emptyList(), grade = null, stab = null,
                        volume = if (music != null) 0.7f else 1f)
                })
                val every = when (pace) { 0 -> 3; 2 -> 7; else -> 5 }
                val trans = clips.mapIndexedNotNull { i, c -> if (i > 0 && i % every == 0) Transition(c.id, "dissolve", if (pace == 0) 1200L else 800L) else null }.toMutableList()
                val fa = frameAspect(p)
                val overlays = ArrayList<OverlayClip>()
                // ---- opening title
                movieBusy = "Titles…"
                val picTotal = clips.sumOf { it.lengthMs }
                val name = title.ifBlank { p.name }
                run {
                    val f = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.render(ctx, com.cineforge.app.engine.Titles.Style.FEATURE, name, "", fa) }
                    val len = minOf(4800L, picTotal - 800L).coerceAtLeast(1500L)
                    overlays += OverlayClip(clip = com.cineforge.app.model.VideoClip(uri = Uri.fromFile(f).toString(), name = "Title",
                        sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS, startMs = 0L, endMs = len, width = com.cineforge.app.engine.Titles.W,
                        height = (com.cineforge.app.engine.Titles.W / fa).toInt(), isImage = true, hasAudio = false, transform = ClipTransform(autoFill = false),
                        keyframes = listOf(KeyTrack("tx.scale", listOf(Keyframe(0L, 1f, Ease.LINEAR), Keyframe(len * 1000L, 1.045f, Ease.LINEAR))))),
                        offsetMs = 700L, layer = 0, anim = com.cineforge.app.model.OverlayAnim(inType = 1, inMs = 1000L, outType = 1, outMs = 900L))
                }
                // ---- end credits on black
                if (credits) {
                    val text = buildString {
                        if (director.isNotBlank()) append("Directed by: ${director.trim()}\n")
                        if (director.isNotBlank()) append("Edited by: ${director.trim()}\n")
                        if (music != null) append("Music: ${music.name.substringBeforeLast('.').ifBlank { "Score" }}\n")
                        append("\nThank you for watching")
                    }
                    val (f, hF) = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.crawl(ctx, name, text, fa) }
                    val blackF = withContext(Dispatchers.IO) { com.cineforge.app.engine.Titles.black(ctx, fa) }
                    val black = com.cineforge.app.model.VideoClip(uri = Uri.fromFile(blackF).toString(), name = "Black", sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS,
                        startMs = 0L, endMs = creditLen, width = 640, height = (640 / fa).toInt(), isImage = true, hasAudio = false, grade = GradeParams())
                    trans += Transition(black.id, "dip", 1400L)
                    clips += black
                    val y0 = 0.5f + hF / 2f; val y1 = -(0.5f + hF / 2f)
                    overlays += OverlayClip(clip = com.cineforge.app.model.VideoClip(uri = Uri.fromFile(f).toString(), name = "End credits",
                        sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS, startMs = 0L, endMs = creditLen - 200L,
                        isImage = true, hasAudio = false, transform = ClipTransform(scale = hF, y = y0, autoFill = false),
                        keyframes = listOf(KeyTrack("tx.y", listOf(Keyframe(0L, y0, Ease.LINEAR), Keyframe((creditLen - 200L) * 1000L, y1, Ease.LINEAR))))),
                        offsetMs = picTotal + 100L, layer = 0)
                }
                val total = clips.sumOf { it.lengthMs }
                // ---- sound: the song under everything, fading in and out; ducked under voices
                val audio = ArrayList<AudioClip>()
                if (music != null) audio += music.copy(id = com.cineforge.app.model.newId(), offsetMs = 0L,
                    endMs = minOf(music.endMs, music.startMs + total), volume = 0.85f, fadeInMs = 900L, fadeOutMs = 3000L)
                val np = p.copy(
                    id = com.cineforge.app.model.newId(), name = "$name · Movie", createdAt = System.currentTimeMillis(),
                    clips = clips, transitions = trans, overlays = overlays, audio = audio,
                    intro = Transition(Transition.INTRO, "dip", 1400L), outro = if (credits) null else Transition(Transition.OUTRO, "dip", 1800L),
                    duckMusic = music != null && hasVoices, shutterDeg = if (motionBlur) 180 else 0, transitionSfx = 0, multicam = emptyList(),
                )
                withContext(Dispatchers.IO) { store.save(np) }
                open(np)
                // ---- steady the shaky shots
                if (stabilize) {
                    val vids = np.clips.filter { !it.isImage }
                    vids.forEachIndexed { i, c ->
                        movieBusy = "Steadying shaky shots… ${i + 1}/${vids.size}"
                        runCatching {
                            val data = withContext(Dispatchers.Default) {
                                StabAnalyzer.analyze(ctx, Uri.parse(c.uri), c.startMs * 1000L, c.endMs * 1000L, onProgress = {}, isCancelled = { false })
                            }
                            if (data.size >= 3) {
                                var jit = 0.0
                                for (k in 1 until data.size - 1) jit += kotlin.math.abs(data.dx[k] - (data.dx[k - 1] + data.dx[k + 1]) / 2) + kotlin.math.abs(data.dy[k] - (data.dy[k - 1] + data.dy[k + 1]) / 2)
                                jit /= (data.size - 2)
                                if (jit > 0.0025) {
                                    val file = "stab_" + (c.uri + "|" + c.startMs + "|" + c.endMs).hashCode().toUInt().toString(16) + ".bin"
                                    withContext(Dispatchers.IO) { data.save(File(stabDir, file)) }
                                    synchronized(stabDataCache) { stabDataCache[file] = data }
                                    val now = project?.clips?.firstOrNull { it.id == c.id } ?: return@runCatching
                                    lastGradeUndoAt = 0L
                                    commitClip(now.copy(stab = StabSettings(mode = StabSettings.MODE_SMOOTH, strength = 0.6f, data = file, rangeStartMs = c.startMs, rangeEndMs = c.endMs)))
                                }
                            }
                        }.onFailure { CrashLog.log("movie-stab", it) }
                    }
                }
                // ---- the grade
                autoGradeNow(genre, 0.85f, bars, true) { movieBusy = it }
                message = "Your movie is ready: ${clips.size} shots, ${total / 1000}s, ${genre.label} grade" +
                    (if (music != null) ", cut to the music" else "") + ". Your original project is unchanged."
            } catch (e: Throwable) {
                CrashLog.error("movie", e); message = "Couldn't make the movie: ${e.message ?: e.javaClass.simpleName}"
            } finally { movieBusy = null }
        }
    }

    // ---------------------------------------------------------------- multicam
    var mcBusy by mutableStateOf<String?>(null)
        private set
    /** Angle cuts tapped during playback (timeline ms, angle), applied when playback stops. */
    private val pendingCuts = ArrayList<Pair<Long, Int>>()
    var pendingCutCount by mutableIntStateOf(0)
        private set

    /** Syncs the chosen recordings by their sound and opens a new multicam project. */
    fun createMulticam(uris: List<String>, audioUri: String) {
        val p = project ?: return
        if (uris.size < 2) { message = "Pick at least two camera recordings."; return }
        if (mcBusy != null) return
        val templ = uris.mapNotNull { u -> p.clips.firstOrNull { it.uri == u } }
        mcBusy = "Listening to the cameras…"
        viewModelScope.launch {
            try {
                val env = templ.mapIndexed { i, c ->
                    mcBusy = "Listening to the cameras… ${i + 1}/${templ.size}"
                    withContext(Dispatchers.Default) { com.cineforge.app.engine.Multicam.envelope(ctx, c.uri) }
                }
                val ref = templ.indexOfFirst { it.uri == audioUri }.coerceAtLeast(0)
                val re = env[ref] ?: run { message = "The audio camera has no usable sound."; return@launch }
                mcBusy = "Lining up the angles…"
                val offs = LongArray(templ.size); val conf = FloatArray(templ.size) { 1f }
                val failed = ArrayList<String>()
                for (i in templ.indices) {
                    if (i == ref) continue
                    val e = env[i]
                    if (e == null) { failed += templ[i].name; continue }
                    val r = withContext(Dispatchers.Default) { com.cineforge.app.engine.Multicam.offset(re, e) }
                    offs[i] = r.offsetMs; conf[i] = r.confidence
                    if (r.confidence < 0.08f) failed += templ[i].name
                }
                val minOff = offs.minOrNull() ?: 0L
                val angles = templ.mapIndexed { i, c ->
                    com.cineforge.app.model.McAngle(uri = c.uri, name = c.name.ifBlank { "Camera ${i + 1}" }, durationMs = c.sourceDurationMs,
                        offsetMs = offs[i] - minOff, width = c.width, height = c.height, fps = c.fps, colorTransfer = c.colorTransfer, hasAudio = c.hasAudio)
                }
                val master = angles[ref]
                val end = angles.maxOf { it.offsetMs + it.durationMs }
                // Main track: the audio camera where it has footage, other angles to fill before / after it.
                val clips = ArrayList<com.cineforge.app.model.VideoClip>()
                var t = 0L
                while (t < end - 100) {
                    val cover = angles.withIndex().filter { (_, a) -> t >= a.offsetMs && t < a.offsetMs + a.durationMs - 100 }
                    if (cover.isEmpty()) {
                        val next = angles.filter { it.offsetMs > t }.minOfOrNull { it.offsetMs } ?: break
                        t = next; continue
                    }
                    val pick = cover.firstOrNull { it.index == ref } ?: cover.maxBy { it.value.offsetMs + it.value.durationMs }
                    val a = pick.value
                    val segEnd = if (pick.index == ref) a.offsetMs + a.durationMs
                        else minOf(a.offsetMs + a.durationMs, if (master.offsetMs > t) master.offsetMs else Long.MAX_VALUE)
                    clips += mcClip(templ[pick.index], a, t, segEnd)
                    t = segEnd
                }
                val audio = listOf(AudioClip(uri = master.uri, name = "${master.name} (sound)", kind = AudioClip.KIND_VIDEO,
                    sourceDurationMs = master.durationMs, startMs = maxOf(0L, -master.offsetMs), endMs = master.durationMs, offsetMs = master.offsetMs, volume = 1f))
                val np = p.copy(id = com.cineforge.app.model.newId(), name = "${p.name} · Multicam", createdAt = System.currentTimeMillis(),
                    clips = clips, transitions = emptyList(), overlays = emptyList(), audio = audio, intro = null, outro = null, multicam = angles)
                withContext(Dispatchers.IO) { store.save(np) }
                open(np)
                message = "Multicam ready: ${angles.size} angles synced by sound." +
                    (if (failed.isNotEmpty()) " Check ${failed.joinToString()}: its sound didn't match well." else "") +
                    " Play and tap an angle to cut to it."
            } catch (e: Throwable) {
                CrashLog.error("multicam", e)
                message = "Multicam sync didn't work: ${e.message ?: e.javaClass.simpleName}"
            } finally { mcBusy = null }
        }
    }

    private fun mcClip(t: com.cineforge.app.model.VideoClip, a: com.cineforge.app.model.McAngle, from: Long, to: Long) =
        t.copy(id = com.cineforge.app.model.newId(), startMs = from - a.offsetMs, endMs = to - a.offsetMs, speed = 1f, volume = 0f,
            rampPreset = 0, rampCurve = null, keyframes = emptyList(), stab = null, maskTracks = emptyList())

    /** Which angle is on screen at the playhead (-1 = none). */
    fun angleAtPlayhead(): Int {
        val p = project ?: return -1
        val i = p.clipIndexAt(positionMs)
        val c = p.clips.getOrNull(i) ?: return -1
        return p.multicam.indexOfFirst { it.uri == c.uri }
    }

    /** Cut to angle [k] at the playhead (or queue it while playing: cuts land when you stop). */
    fun cutToAngle(k: Int) {
        val p = project ?: return
        if (player.isPlaying) {
            pendingCuts += positionMs to k
            pendingCutCount = pendingCuts.size
            return
        }
        val next = cutAt(p, positionMs, k) ?: return
        commit(next)
    }

    private fun applyPendingCuts() {
        if (pendingCuts.isEmpty()) return
        var p = project ?: return
        for ((t, k) in pendingCuts.sortedBy { it.first }) p = cutAt(p, t, k, quiet = true) ?: p
        pendingCuts.clear(); pendingCutCount = 0
        commit(p)
    }

    private fun cutAt(p: Project, t: Long, k: Int, quiet: Boolean = false): Project? {
        val a = p.multicam.getOrNull(k) ?: return null
        if (t < a.offsetMs || t >= a.offsetMs + a.durationMs - 100) { if (!quiet) message = "${a.name} has no footage here."; return null }
        val i = p.clipIndexAt(t)
        if (i < 0) return null
        val c = p.clips[i]
        if (c.uri == a.uri) return null
        val s = p.clipStartMs(i)
        val local = t - s
        val tail = c.lengthMs - local
        val e = minOf(t + tail, a.offsetMs + a.durationMs)
        val templ = p.clips.firstOrNull { it.uri == a.uri } ?: c.copy(uri = a.uri, name = a.name, width = a.width, height = a.height,
            fps = a.fps, colorTransfer = a.colorTransfer, sourceDurationMs = a.durationMs, grade = null, transform = com.cineforge.app.engine.ClipTransform())
        val out = ArrayList<com.cineforge.app.model.VideoClip>()
        if (local >= 100) out += c.copy(endMs = c.startMs + local)
        out += mcClip(templ, a, t, e)
        if (e < t + tail - 100) out += c.copy(id = newId(), startMs = c.startMs + (e - s))
        val list = p.clips.toMutableList(); list.removeAt(i); list.addAll(i, out)
        // Merge neighbours that are the same angle and continuous.
        val merged = ArrayList<com.cineforge.app.model.VideoClip>()
        for (cl in list) {
            val last = merged.lastOrNull()
            if (last != null && last.uri == cl.uri && last.endMs == cl.startMs && last.speed == cl.speed) merged[merged.lastIndex] = last.copy(endMs = cl.endMs)
            else merged += cl
        }
        return p.copy(clips = merged)
    }

    // ---- colour match
    var matchBusy by mutableStateOf<String?>(null)
        private set

    /** Matches every other clip's colour to [refId] (the reference keeps its look). */
    fun matchAllTo(refId: String) {
        val p = project ?: return
        val ref = p.clips.firstOrNull { it.id == refId } ?: return
        if (ref.isImage) { message = "Pick a video clip as the reference."; return }
        matchBusy = "Reading the reference…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val rs = withContext(Dispatchers.IO) { com.cineforge.app.engine.ColorMatch.stats(ctx, ref) }
                    ?: run { message = "Couldn't read the reference clip."; return@launch }
                val cache = HashMap<String, FloatArray?>()
                val others = p.clips.filter { it.id != ref.id && !it.isImage }
                others.forEachIndexed { i, c ->
                    matchBusy = "Matching ${i + 1}/${others.size}…"
                    if (!cache.containsKey(c.uri + c.startMs)) cache[c.uri + c.startMs] = withContext(Dispatchers.IO) { com.cineforge.app.engine.ColorMatch.stats(ctx, c) }
                }
                val cur = still(filmId) ?: return@launch
                commit(cur.copy(clips = cur.clips.map { c ->
                    when {
                        c.id == ref.id -> c.copy(match = null)
                        c.isImage -> c
                        else -> cache[c.uri + c.startMs]?.let { st -> c.copy(match = com.cineforge.app.engine.ColorMatch.transfer(st, rs), matchAmount = 1f) } ?: c
                    }
                }))
                message = "Colour matched ${others.size} clip${if (others.size == 1) "" else "s"} to clip ${p.clips.indexOf(ref) + 1}."
            } finally {
                matchBusy = null
            }
        }
    }

    fun setMatchAmount(a: Float) {
        val p = project ?: return
        commit(p.copy(clips = p.clips.map { if (it.match != null) it.copy(matchAmount = a) else it }))
    }

    fun clearMatch() {
        val p = project ?: return
        commit(p.copy(clips = p.clips.map { it.copy(match = null) }))
    }

    val hasMatch: Boolean get() = project?.clips?.any { it.match != null } == true

    // ---- cut to the beat
    var beatBusy by mutableStateOf(false)
        private set
    /** Beat times on the timeline (ms) of the music track, for the timeline markers. */
    var beatMarks by mutableStateOf<List<Long>>(emptyList())
        private set

    /**
     * Trims every clip so each cut lands on a beat of the music (every [every] beats). Clips only
     * use footage they have; a clip too short for the next beat keeps the last beat it can reach.
     */
    fun cutToBeat(every: Int) {
        val p = project ?: return
        val music = p.audio.firstOrNull { it.kind == com.cineforge.app.model.AudioClip.KIND_MUSIC } ?: run {
            message = "Add a music track first (Audio → Music & sound), then cut to its beat."; return
        }
        if (p.clips.size < 2) { message = "Cut to the beat needs at least two clips."; return }
        beatBusy = true
        viewModelScope.launch {
            try {
                val b = withContext(Dispatchers.IO) { com.cineforge.app.engine.SoundDesign.beats(ctx, music.uri) }
                if (b == null) { message = "Couldn't read the beat of this song."; return@launch }
                val marks = b.timesSec.map { (music.offsetMs + it * 1000 - music.startMs).toLong() }
                    .filter { it >= music.offsetMs && it <= music.offsetMs + music.lengthMs }
                val grid = marks.filterIndexed { i, _ -> i % every.coerceAtLeast(1) == 0 }
                beatMarks = marks
                var start = 0L
                var changed = 0
                val now = still(p.id) ?: return@launch
                val clips = now.clips.mapIndexed { i, c ->
                    if (i == now.clips.lastIndex || c.hasRamp) { start += c.lengthMs; return@mapIndexed c }
                    val maxLen = if (c.isImage) 20_000L else ((c.sourceDurationMs - c.startMs) / c.speed).toLong()
                    val want = start + c.lengthMs
                    val cut = grid.filter { it > start + 600 && it <= start + maxLen }.minByOrNull { kotlin.math.abs(it - want) }
                    if (cut == null) { start += c.lengthMs; return@mapIndexed c }
                    val len = cut - start
                    val nc = if (c.isImage) c.copy(endMs = c.startMs + len) else c.copy(endMs = (c.startMs + len * c.speed).toLong().coerceAtMost(c.sourceDurationMs))
                    changed++
                    start += nc.lengthMs
                    nc
                }
                commit(now.copy(clips = clips))
                message = "Cut to the beat: ${changed} cut${if (changed == 1) "" else "s"} moved onto the beat (${b.bpm.toInt()} BPM, every ${every} beat${if (every > 1) "s" else ""})."
            } finally {
                beatBusy = false
            }
        }
    }

    // ---------------------------------------------------------------- scopes, compare, stills
    /** 0 off, 1 before / after, 2 reference still. */
    var compare by mutableIntStateOf(0)
        private set
    var splitX by androidx.compose.runtime.mutableFloatStateOf(0.5f)
        private set
    var falseColor by mutableStateOf(false)
        private set
    var stills by mutableStateOf<List<java.io.File>>(emptyList())
        private set
    var refStillFile by mutableStateOf<java.io.File?>(null)
        private set

    fun setCompareMode(m: Int) {
        val mode = if (m == 2 && holder.refStill == null) 1 else m
        compare = mode
        holder.splitX = if (mode == 0) 0f else splitX
        holder.splitSrc = if (mode == 2) 1 else 0
        redraw()
    }

    fun setSplit(x: Float) {
        splitX = x.coerceIn(0.02f, 0.98f)
        if (compare != 0) holder.splitX = splitX
        redraw()
    }

    fun setFalseColour(on: Boolean) { falseColor = on; holder.falseColor = on; redraw() }

    /** Leaving the scopes panel: back to the normal picture (the scope on the preview stays). */
    fun endCompare() {
        setCompareMode(0)
        if (falseColor) setFalseColour(false)
    }

    private val stillDir get() = java.io.File(ctx.filesDir, "stills").also { it.mkdirs() }

    fun loadStills() { stills = stillDir.listFiles { f -> f.name.endsWith(".jpg") }?.sortedByDescending { it.lastModified() } ?: emptyList() }

    /** Saves the graded frame on screen as a reference still (kept across projects). */
    fun grabStill() {
        if (player.playWhenReady) player.pause()
        holder.stillSink = { bmp ->
            viewModelScope.launch {
                val f = withContext(Dispatchers.IO) {
                    val f = java.io.File(stillDir, "still_${System.currentTimeMillis()}.jpg")
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    bmp.recycle(); f
                }
                loadStills()
                message = "Still saved. Tap it to compare with any shot."
                useStill(f)
            }
        }
        // Grab the picture without the split line or false colour.
        val c = compare; val fc = falseColor
        holder.splitX = 0f; holder.falseColor = false
        redraw()
        viewModelScope.launch { delay(400); holder.splitX = if (c == 0) 0f else splitX; holder.falseColor = fc }
    }

    fun useStill(f: java.io.File) {
        viewModelScope.launch {
            val b = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(f.path) } ?: return@launch
            holder.refStill = b
            holder.refVersion++
            refStillFile = f
            setCompareMode(2)
        }
    }

    fun deleteStill(f: java.io.File) {
        f.delete()
        if (refStillFile == f) { refStillFile = null; holder.refStill = null; if (compare == 2) setCompareMode(0) }
        loadStills()
    }

    var lutBusy by mutableStateOf(false)
        private set

    /**
     * Exports the colour of the current grade (selected clip, else the clip under the playhead / all clips)
     * as a 33-point .cube LUT in Downloads/Amarudu, for Resolve, Premiere, Final Cut, LumaFusion, cameras…
     * Only per-pixel colour goes in (exposure, contrast, wheels, curves, HSL, looks, LUTs, colour match);
     * grain, glow, flares, vignette, masks and bars can't live in a LUT and are left out.
     */
    fun exportLut() {
        val p = project ?: return
        if (lutBusy) return
        val clip = selectedClip ?: p.clips.firstOrNull { playheadInside(it) }
        val clipId = clip?.id ?: ""
        lutBusy = true
        viewModelScope.launch {
            val res = runCatching {
                val src = holder.snapshot()
                val g0 = src.paramsFor(clip?.id)
                val g = g0.copy(
            skinPeople = false, skinLine = if (g0.skinPeople) 0f else g0.skinLine, skinHue = if (g0.skinPeople) 0f else g0.skinHue, skinSat = if (g0.skinPeople) 0f else g0.skinSat, skinLum = if (g0.skinPeople) 0f else g0.skinLum,
                    grain = 0f, halation = 0f, bloom = 0f, anamorphic = 0f, lightStreaks = 0f, weave = 0f, flicker = 0f,
                    mist = 0f, vignette = 0f, sharpen = 0f, clarity = 0f, chromatic = 0f, bars = 0f, masks = emptyList(),
                    // Spatial / AI effects can't live in a LUT either.
                    rain = 0f, snow = 0f, dust = 0f, embers = 0f, fog = 0f, leak = 0f, skyType = 0,
                    depthFog = 0f, depthBlur = 0f, parX = 0f, parY = 0f, dolly = 0f, relight = 0f, rimLight = 0f, skinSmooth = 0f,
                    night = 0f, rays = 0f, rackAx = -1f, vertigo = 0f, lensType = 0, storm = 0f, lightning = 0f, haze = 0f, neon = 0f, lensRain = 0f, diopter = false, shake = 0f, filmGate = 0, filmDamage = 0f, filmBurn = 0f, pov = 0, tilt = 0f, vfxType = 0, vfx2Type = 0,
                )
                val h = src.also { it.params = g; it.clipParams = if (clip != null) mapOf(clipId to g) else emptyMap(); it.anim = emptyMap(); it.overlays = emptyList() }
                val n = 33
                val lattice = Bitmap.createBitmap(n * n, n, Bitmap.Config.ARGB_8888)
                val px = IntArray(n * n * n)
                for (b in 0 until n) for (gg in 0 until n) for (r in 0 until n) {
                    fun c(v: Int) = (v * 255f / (n - 1) + 0.5f).toInt()
                    px[gg * n * n + b * n + r] = (0xFF shl 24) or (c(r) shl 16) or (c(gg) shl 8) or c(b)
                }
                lattice.setPixels(px, 0, n * n, 0, 0, n * n, n)
                val out = com.cineforge.app.engine.PhotoRenderer.render(h, clipId, lattice, n * n)
                val o = IntArray(n * n * n)
                out.getPixels(o, 0, n * n, 0, 0, n * n, n)
                lattice.recycle(); out.recycle()
                val name = (if (clip != null) "${p.name} clip ${p.clips.indexOf(clip) + 1}" else p.name)
                    .replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "Grade" }
                val sb = StringBuilder(n * n * n * 24)
                sb.append("TITLE \"").append(name).append("\"\n# Made with ").append(BuildConfigInfo.APP_NAME).append(" (Rec.709 in, Rec.709 out)\nLUT_3D_SIZE ").append(n).append("\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n")
                for (b in 0 until n) for (gg in 0 until n) for (r in 0 until n) {
                    val v = o[gg * n * n + b * n + r]
                    sb.append("%.6f %.6f %.6f\n".format(java.util.Locale.US, ((v shr 16) and 255) / 255f, ((v shr 8) and 255) / 255f, (v and 255) / 255f))
                }
                withContext(Dispatchers.IO) {
                    val file = "${BuildConfigInfo.APP_NAME}_${name.replace(' ', '_')}.cube"
                    val values = android.content.ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file)
                        put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + BuildConfigInfo.APP_NAME)
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file")
                    ctx.contentResolver.openOutputStream(uri)!!.use { it.write(sb.toString().toByteArray()) }
                    file
                }
            }
            lutBusy = false
            message = res.fold({ "LUT saved: Downloads/${BuildConfigInfo.APP_NAME}/$it (colour only, no grain, glow or masks)" }, { "LUT export failed: ${it.message}" })
        }
    }

    private var beatKey: String? = null
    private var beatJob: kotlinx.coroutines.Job? = null
    /** Snap trims to the beat when beats are known. */
    var beatSnap by mutableStateOf(true)

    /** Keeps the timeline's beat markers in step with the music track (found in the background). */
    private fun refreshBeats(p: Project) {
        val music = p.audio.firstOrNull { it.kind == com.cineforge.app.model.AudioClip.KIND_MUSIC }
        val key = music?.let { "${it.uri}|${it.offsetMs}|${it.startMs}|${it.endMs}" }
        if (key == beatKey) return
        beatKey = key
        if (music == null) { beatMarks = emptyList(); return }   // (the next syncHolder takes them out of the memories too)
        beatJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { com.cineforge.app.engine.SoundDesign.beats(ctx, music.uri) }
            // Not readable just now (the phone's decoders can all be busy): it's tried again at the next edit, not given up for good.
            val b = found ?: run { if (beatKey == key) beatKey = null; return@launch }
            if (beatKey != key) return@launch
            beatMarks = b.timesSec.map { (music.offsetMs + it * 1000 - music.startMs).toLong() }
                .filter { it >= music.offsetMs && it <= music.offsetMs + music.lengthMs }
            project?.let { q -> if (q.clips.any { it.memories?.beat == true }) { syncHolder(playable(q)); redraw() } }
        }
    }

    /** Trim with the cut snapped to the nearest beat (within 150 ms) when beat snap is on. */
    fun setClipTrimSnapped(id: String, start: Long, end: Long) {
        val p = project ?: return
        val c = p.clips.firstOrNull { it.id == id } ?: return setClipTrim(id, start, end)
        val clipStart = p.startMsOf(id)
        if (!beatSnap || beatMarks.isEmpty() || clipStart == null || c.hasRamp) return setClipTrim(id, start, end)
        val cut = clipStart + ((end - start) / c.speed).toLong()
        val b = beatMarks.minByOrNull { kotlin.math.abs(it - cut) }
        if (b == null || kotlin.math.abs(b - cut) > 150 || b <= clipStart + 300) return setClipTrim(id, start, end)
        setClipTrim(id, start, start + ((b - clipStart) * c.speed).toLong())
    }

    // ---- sound design
    fun setDuckMusic(on: Boolean) {
        val p = project ?: return
        commit(p.copy(duckMusic = on), rebuild = true)
        if (on) analyzeClipSound()
    }

    fun cycleTransitionSfx() {
        val p = project ?: return
        commit(p.copy(transitionSfx = (p.transitionSfx + 1) % 3), rebuild = true)
    }

    /** Measures every clip's own sound in the background (for ducking), then rebuilds the preview. */
    fun analyzeClipSound() {
        val p = project ?: return
        val todo = p.clips.filter { !it.isImage && it.hasAudio && com.cineforge.app.engine.SoundDesign.levels[it.uri] == null }.map { it.uri }.distinct()
        if (todo.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { todo.forEach { com.cineforge.app.engine.SoundDesign.analyze(ctx, it) } }
            rebuild()
        }
    }

    fun setRampPreset(id: String, preset: Int) = updateClip(id) { it.copy(rampPreset = preset, rampCurve = null) }

    /** Your own ramp from the graph (null = off). */
    fun setRampCurve(id: String, points: List<Float>?) = updateClip(id) { it.copy(rampCurve = points, rampPreset = 0) }

    // ---- Cinematic focus: AI background blur (the "Cinematic focus" mask)
    private var pendingFocusBlur: Float? = null

    /** Keeps [target] (Subject / People; Object = tap) sharp and blurs the rest like a big-sensor lens. */
    fun cinematicFocus(target: MaskType, blur: Float) {
        val g = params
        val rest = g.masks.filterNot { it.name == FOCUS_NAME }
        if (rest.size >= MAX_MASKS) { message = "Remove a mask first (up to $MAX_MASKS)"; return }
        lastGradeUndoAt = 0L
        update(g.copy(masks = rest))
        if (target == MaskType.OBJECT) { pendingFocusBlur = blur; pickingObject = true; return }
        if (project?.isPhoto == true) {
            val uri = project?.clips?.firstOrNull()?.uri ?: return
            runAi("Finding the ${target.label.lowercase()}…") {
                val cov = if (target == MaskType.PEOPLE) peopleOf(uri) else subjectOf(uri)
                addRasterMask(focusMask(target, blur), cov)
            }
        } else {
            val m = focusMask(target, blur)
            update(params.copy(masks = params.masks + m))
            selectMask(m.id)
        }
    }

    private fun focusMask(t: MaskType, blur: Float) =
        Mask.create(t).copy(invert = true, name = FOCUS_NAME, exposure = 0f, sharpness = -blur.coerceIn(0.05f, 1f), feather = 0.12f)

    fun setFocusBlur(blur: Float) {
        params.masks.filter { it.name == FOCUS_NAME || it.name == FOCUS_NAME_2 }.forEach { m ->
            updateMask(m.id) { it.copy(sharpness = -blur.coerceIn(0.05f, 1f)) }
        }
    }

    fun clearCinematicFocus() {
        lastGradeUndoAt = 0L
        update(params.copy(masks = params.masks.filterNot { it.name == FOCUS_NAME || it.name == FOCUS_NAME_2 }))
    }

    // ---- Rack focus: the focus moves from the current subject to a second one around the playhead
    private var pendingRackMs: Long? = null

    /** Moves the focus from the Cinematic focus subject to [target] over [durationMs], centred on the playhead. */
    fun rackFocus(target: MaskType, durationMs: Long = 1200L) {
        val p = project ?: return
        if (p.isPhoto) return
        val a = params.masks.firstOrNull { it.name == FOCUS_NAME } ?: run { message = "Set the first focus (Subject, People or an object) first."; return }
        val others = params.masks.filterNot { it.name == FOCUS_NAME_2 }
        if (others.size >= MAX_MASKS) { message = "Remove a mask first (up to $MAX_MASKS)"; return }
        if (target == MaskType.OBJECT) { pendingRackMs = durationMs; pickingObject = true; return }
        makeRack(a, focusMask(target, -a.sharpness).copy(name = FOCUS_NAME_2), durationMs)
    }

    private fun makeRack(a: Mask, b: Mask, durationMs: Long) {
        val p = project ?: return
        val c = p.clips.firstOrNull { playheadInside(it) } ?: return
        val start = p.startMsOf(c.id) ?: return
        val local = (positionMs - start).safeIn(0L, c.lengthMs)
        val t0 = c.sourceUsAt((local - durationMs / 2).safeIn(0L, c.lengthMs))
        val t1 = c.sourceUsAt((local + durationMs / 2).safeIn(0L, c.lengthMs))
        lastGradeUndoAt = 0L
        update(params.copy(masks = params.masks.filterNot { it.name == FOCUS_NAME_2 } + b))
        val ids = setOf(maskTrackId(a.id, "opacity"), maskTrackId(b.id, "opacity"))
        updateClip(c.id) { cc ->
            cc.copy(keyframes = cc.keyframes.filterNot { it.id in ids } +
                KeyTrack(maskTrackId(a.id, "opacity"), listOf(Keyframe(t0, 1f, Ease.SMOOTH), Keyframe(t1, 0f, Ease.SMOOTH))) +
                KeyTrack(maskTrackId(b.id, "opacity"), listOf(Keyframe(t0, 0f, Ease.SMOOTH), Keyframe(t1, 1f, Ease.SMOOTH))))
        }
        message = "Rack focus set: the focus moves to the second subject over ${"%.1f".format(durationMs / 1000f)} s around the playhead."
    }

    val hasRack: Boolean get() = params.masks.any { it.name == FOCUS_NAME_2 }

    val focusMask: Mask? get() = params.masks.firstOrNull { it.name == FOCUS_NAME }

    fun setSmoothSlowMo(id: String, on: Boolean) = updateClip(id) { it.copy(smoothSlowMo = on) }

    fun setClipVolume(id: String, v: Float) = updateClip(id) { it.copy(volume = v.coerceIn(0f, 1f)) }

    // ---------------------------------------------------------------- transitions

    val selectedCut: String?
        get() = (selection as? Selection.Cut)?.clipId?.takeIf { id ->
            id == Transition.INTRO || id == Transition.OUTRO || project?.clips?.drop(1)?.any { it.id == id } == true
        }

    fun selectCut(clipId: String) {
        selection = Selection.Cut(clipId)
    }

    /** Selects the cut nearest the playhead (for the main toolbar's Transitions button). */
    fun selectNearestCut(): Boolean {
        val p = project ?: return false
        if (p.clips.isEmpty()) return false
        // Start, end and every cut are candidates: pick the nearest to the playhead.
        var bestId = Transition.INTRO
        var bestDist = positionMs
        val endDist = abs(p.totalMs() - positionMs)
        if (endDist < bestDist) { bestDist = endDist; bestId = Transition.OUTRO }
        for (i in 1 until p.clips.size) {
            val d = abs(p.clipStartMs(i) - positionMs)
            if (d < bestDist) { bestDist = d; bestId = p.clips[i].id }
        }
        selection = Selection.Cut(bestId)
        return true
    }

    /** Sets (or with null, removes) the transition on the cut before [clipId]. */
    fun setTransition(clipId: String, t: Transition?, preview: Boolean = false) {
        val p = project ?: return
        when (clipId) {
            Transition.INTRO -> commit(p.copy(intro = t?.copy(clipId = clipId)))
            Transition.OUTRO -> commit(p.copy(outro = t?.copy(clipId = clipId)))
            else -> {
                val others = p.transitions.filterNot { it.clipId == clipId }
                commit(p.copy(transitions = if (t == null) others else others + t.copy(clipId = clipId)))
            }
        }
        if (preview && t != null) previewCut(clipId, t.durationMs)
    }

    fun applyTransitionToAll(t: Transition) {
        val p = project ?: return
        commit(p.copy(transitions = p.clips.drop(1).map { t.copy(clipId = it.id) }))
        message = "Applied ${TransitionType.of(t.type)?.label ?: "transition"} to ${p.clips.size - 1} cuts."
    }

    /** A different cinematic transition on every cut, tuned to read well (no repeats back to back). */
    fun randomCinematicAll() {
        val p = project ?: return
        if (p.clips.size < 2) return
        var last: TransitionType? = null
        val list = p.clips.drop(1).map { c ->
            val type = TransitionType.RANDOM_POOL.filter { it != last }.random()
            last = type
            Transition(
                clipId = c.id, type = type.id, durationMs = type.defaultMs,
                direction = if (type.variants.isEmpty()) 0 else (type.variants.indices).random(),
                intensity = 1f, easing = 1,
            )
        }
        commit(p.copy(transitions = list))
        message = "Random cinematic transitions on ${list.size} cuts."
    }

    private var previewJob: Job? = null

    /** Plays the cut from just before to just after the transition. */
    fun previewCut(clipId: String, durationMs: Long) {
        val p = project ?: return
        if (!compositionSet) return
        val total = p.totalMs()
        val (from, to) = when (clipId) {
            Transition.INTRO -> 0L to durationMs + 800
            Transition.OUTRO -> (total - durationMs - 800).coerceAtLeast(0L) to total
            else -> {
                val i = p.clips.indexOfFirst { it.id == clipId }
                if (i <= 0) return
                val cut = p.clipStartMs(i)
                (cut - durationMs / 2 - 700).coerceAtLeast(0L) to cut + durationMs / 2 + 700
            }
        }
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            delay(120) // let the rebuilt composition settle
            seek(from)
            player.play()
            while (isActive && player.isPlaying.not()) delay(30)
            while (isActive && player.isPlaying && positionMs < to) delay(30)
            if (player.playWhenReady) player.pause()
        }
    }

    fun setAllClipsVolume(v: Float) {
        val p = project ?: return
        commit(p.copy(clips = p.clips.map { it.copy(volume = v) }))
    }

    fun setAudioTrim(id: String, start: Long, end: Long) = updateAudio(id) { a ->
        val s = start.safeIn(0L, a.sourceDurationMs - 100)
        a.copy(startMs = s, endMs = end.safeIn(minOf(s + 100, a.sourceDurationMs), a.sourceDurationMs))
    }

    fun setAudioVolume(id: String, v: Float) = updateAudio(id) { it.copy(volume = v.coerceIn(0f, 1f)) }

    fun setAudioFades(id: String, fadeIn: Long, fadeOut: Long) =
        updateAudio(id) { it.copy(fadeInMs = fadeIn, fadeOutMs = fadeOut) }

    fun setAudioOffset(id: String, offset: Long) = updateAudio(id) { it.copy(offsetMs = offset.coerceAtLeast(0L)) }

    // ---------------------------------------------------------------- voice-over

    fun startRecording() {
        if (isRecording || project == null) return
        try {
            recordStartTimeline = positionMs
            recorder.start()
            recordStartedAt = System.currentTimeMillis()
            recordMs = 0L
            isRecording = true
            runCatching { player.volume = 0f }
            if (compositionSet && !player.isPlaying) player.play()
        } catch (e: Exception) {
            message = "Couldn't start recording: ${e.message}"
        }
    }

    fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        player.pause()
        runCatching { player.volume = 1f }
        val f = recorder.stop()
        if (f == null) {
            message = "Nothing was recorded."
            return
        }
        val dur = System.currentTimeMillis() - recordStartedAt
        addAudioLayer(Uri.fromFile(f).toString(), "Voice-over", AudioClip.KIND_VOICE, dur.coerceAtLeast(300L), recordStartTimeline)
    }

    // ---------------------------------------------------------------- sound library

    fun saveFreesoundKey(key: String) {
        freesoundKey = key.trim()
        prefs.edit().putString("freesound_key", freesoundKey).apply()
        soundError = null
    }

    fun searchScene(text: String) {
        if (text.isBlank()) return
        val terms = SoundLibrary.sceneToTerms(text)
        soundTerms = terms
        terms.firstOrNull()?.let { searchSounds(it) }
    }

    fun searchSounds(query: String) {
        if (freesoundKey.isBlank()) {
            soundError = "Add your free Freesound key first."
            return
        }
        viewModelScope.launch {
            soundLoading = true
            soundError = null
            try {
                val results = withContext(Dispatchers.IO) { SoundLibrary.search(freesoundKey, query) }
                soundResults = results
                if (results.isEmpty()) soundError = "No sounds found. Try other words."
            } catch (e: Exception) {
                soundError = e.message ?: "Search failed. Check your internet connection."
            } finally {
                soundLoading = false
            }
        }
    }

    fun togglePreview(s: SoundResult) {
        if (previewingId == s.id) {
            stopPreview()
            return
        }
        val p = previewer()
        pause()
        aiPreviewing = null
        p.setMediaItem(MediaItem.fromUri(s.previewUrl))
        p.prepare()
        p.play()
        previewingId = s.id
    }

    fun stopPreview() {
        previewPlayer?.stop()
        previewingId = -1L
        aiPreviewing = null
    }

    private fun previewer(): ExoPlayer = previewPlayer ?: ExoPlayer.Builder(ctx).build().also { pl ->
        previewPlayer = pl
        pl.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    previewingId = -1L
                    aiPreviewing = null
                }
            }
        })
    }

    // ---------------------------------------------------------------- AI Studio

    fun saveHfToken(token: String) {
        hfToken = token.trim()
        prefs.edit().putString("hf_token", hfToken).apply()
        aiError = null
    }

    private fun loadAiHistory() {
        viewModelScope.launch {
            aiHistory = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(aiDir, "library.json")
                    if (!f.exists()) emptyList()
                    else aiJson.decodeFromString(ListSerializer(AiSound.serializer()), f.readText())
                        .filter { File(it.path).exists() }
                }.getOrDefault(emptyList())
            }
        }
    }

    private fun saveAiHistory(list: List<AiSound>) {
        aiHistory = list
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(aiDir, "library.json").writeText(aiJson.encodeToString(ListSerializer(AiSound.serializer()), list)) }
        }
    }

    fun cancelAi() {
        aiJob?.cancel()
        aiJob = null
        aiBusy = false
        aiStatus = null
    }

    /** Creates a sound / score with Stable Audio 3, or a song with ACE-Step 1.5. */
    fun generateAi(
        mode: AiMode,
        title: String,
        prompt: String,
        seconds: Int,
        best: Boolean,
        lyrics: String = "",
        language: String = "en",
        instrumental: Boolean = false,
    ) {
        if (aiBusy || prompt.isBlank()) return
        if (mode == AiMode.SONG && hfToken.isBlank()) {
            aiError = "Songs need your free Hugging Face token (see below)."
            return
        }
        aiError = null
        aiBusy = true
        aiStatus = "Connecting to the AI server…"
        stopPreview()
        aiJob = viewModelScope.launch {
            try {
                val sound = withContext(Dispatchers.IO) {
                    val id = newId()
                    val token = hfToken.ifBlank { null }
                    val (host, engine, data, api) = when (mode) {
                        AiMode.SONG -> Quad(AceStep.HOST, AceStep.ENGINE, AceStep.songRequest(prompt, lyrics, seconds, language, instrumental, 0), "generation_wrapper")
                        else -> Quad(StableAudio3.HOST, StableAudio3.ENGINE, StableAudio3.request(mode, prompt, seconds, best), "infer")
                    }
                    val client = GradioClient(host, token)
                    val out = client.predict(api, data) { st -> viewModelScope.launch { aiStatus = st } }
                    val url = GradioClient.firstFileUrl(out) ?: throw IllegalStateException("The AI server returned no audio. Try again.")
                    withContext(Dispatchers.Main) { aiStatus = "Downloading…" }
                    val ext = if (url.endsWith(".mp3")) "mp3" else if (url.endsWith(".flac")) "flac" else "wav"
                    val file = File(aiDir, "$id.$ext")
                    GradioClient.download(url, file, token)
                    val info = MediaProbe.probe(ctx, Uri.fromFile(file))
                    AiSound(
                        id = id, title = title.ifBlank { prompt.take(40) }, prompt = prompt, mode = mode.name, engine = engine,
                        seconds = (info?.durationMs ?: (seconds * 1000L)) / 1000f, path = file.absolutePath,
                        createdAt = System.currentTimeMillis(), lyrics = if (mode == AiMode.SONG) lyrics else "",
                    )
                }
                saveAiHistory(listOf(sound) + aiHistory)
                toggleAiPreview(sound)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                aiError = e.message ?: "Something went wrong. Please try again."
            } finally {
                aiBusy = false
                aiStatus = null
                aiJob = null
            }
        }
    }

    /** Asks ACE-Step to write lyrics (and a style caption) from a song description. */
    fun writeLyrics(description: String, language: String, onResult: (caption: String, lyrics: String) -> Unit) {
        if (lyricsBusy || description.isBlank()) return
        if (hfToken.isBlank()) {
            aiError = "Writing lyrics needs your free Hugging Face token (see below)."
            return
        }
        lyricsBusy = true
        aiError = null
        viewModelScope.launch {
            try {
                val out = withContext(Dispatchers.IO) {
                    GradioClient(AceStep.HOST, hfToken).predict("handle_create_sample_wrapper", AceStep.lyricsRequest(description, false, language)) { }
                }
                onResult(out.optString(0, description), out.optString(1, ""))
            } catch (e: Exception) {
                aiError = e.message ?: "Couldn't write lyrics right now."
            } finally {
                lyricsBusy = false
            }
        }
    }

    fun toggleAiPreview(s: AiSound) {
        if (aiPreviewing == s.id) {
            stopPreview()
            return
        }
        val p = previewer()
        pause()
        previewingId = -1L
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(s.path))))
        p.prepare()
        p.play()
        aiPreviewing = s.id
    }

    fun addAiToTimeline(s: AiSound) {
        stopPreview()
        val kind = when (s.mode) {
            AiMode.SFX.name -> AudioClip.KIND_SFX
            AiMode.SONG.name -> AudioClip.KIND_MUSIC
            else -> AudioClip.KIND_MUSIC
        }
        addAudioLayer(Uri.fromFile(File(s.path)).toString(), s.title, kind, (s.seconds * 1000).toLong().coerceAtLeast(200L), positionMs)
        message = "Added “${s.title}” at the playhead."
    }

    fun deleteAi(s: AiSound) {
        if (aiPreviewing == s.id) stopPreview()
        val inUse = project?.audio?.any { it.uri.endsWith(File(s.path).name) } == true
        if (!inUse) runCatching { File(s.path).delete() }
        saveAiHistory(aiHistory.filterNot { it.id == s.id })
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    fun addSound(s: SoundResult) {
        if (downloadingId >= 0) return
        stopPreview()
        val filmId = project?.id
        viewModelScope.launch {
            downloadingId = s.id
            try {
                val f = withContext(Dispatchers.IO) { SoundLibrary.download(File(ctx.filesDir, "sounds"), s) }
                val kind = if (s.durationSec > 45) AudioClip.KIND_MUSIC else AudioClip.KIND_SFX
                val ms = (s.durationSec * 1000).toLong().coerceAtLeast(200L)
                if (still(filmId) == null) return@launch
                addAudioLayer(Uri.fromFile(f).toString(), s.name, kind, ms, positionMs)
                message = "Added “${s.name}” at the playhead." +
                    if (s.license != "CC0") " License ${s.license}: credit ${s.author}." else ""
            } catch (e: Exception) {
                message = "Download failed: ${e.message}"
            } finally {
                downloadingId = -1L
            }
        }
    }

    // ---------------------------------------------------------------- export

    fun clearMessage() {
        message = null
    }

    fun clearSaved() {
        savedUri = null
    }

    val hdrIsMixed: Boolean get() = project?.let { com.cineforge.app.engine.HdrMix.mixed(it) } == true
    val anyHdr: Boolean get() = project?.clips?.any { it.isHdr } == true

    private fun filmed() = project?.clips?.filter { !it.isImage }.orEmpty()

    /** Short side of the exported picture. */
    fun outShort(): Int = if (!exportAuto) exportShortSide else {
        // (4K memories around a Full HD shot: the film is 4K too, or they'd lose what they have.)
        val s = maxOf(filmed().maxOfOrNull { minOf(it.width, it.height) } ?: 2160, project?.clips?.flatMap { it.memories?.items.orEmpty() }?.maxOfOrNull { minOf(it.w, it.h) } ?: 0)
        if (s >= 1900) 2160 else if (s >= 1500) 1520 else if (s >= 1300) 1440 else 1080
    }

    fun exportSize(): Pair<Int, Int> =
        CompositionFactory.canvasSize(project?.aspect ?: Project.ASPECT_16_9, outShort())

    /** Frame rate of the footage (the fastest clip's), as the usual number. */
    fun filmedFps(): Float = filmed().maxOfOrNull { it.fps }?.let { com.cineforge.app.engine.FrameRate.usual(it) }?.coerceIn(23.976f, 120f) ?: 30f

    fun exportFps(): Float = if (project?.cine24 == true) 24f else if (!exportAuto && exportFpsChoice > 0) exportFpsChoice.toFloat() else filmedFps()

    /** Some clip has another frame rate than the export: frames must be made (or repeated and skipped). */
    fun fpsChanges(): Boolean = filmed().any { com.cineforge.app.engine.FrameRate.needsNew(it.fps, exportFps()) }

    /** More than phones and cameras record with (about 50 for 4K at 30), because this is the second time it is packed: no loss the eye can see. */
    fun recommendedMbps(): Float {
        val (w, h) = exportSize()
        val m = 80.0 * Math.pow(w.toDouble() * h / (3840 * 2160), 0.75) * Math.pow(exportFps() / 30.0, 0.6) * (if (exportH264) 1.35 else 1.0)
        return Math.round(m).toFloat().coerceIn(6f, MAX_MBPS)
    }

    fun mbps(): Float = if (exportAuto || exportMbps <= 0f) recommendedMbps() else exportMbps.coerceIn(1f, MAX_MBPS)

    fun estimatedBitrate(): Int = (mbps() * 1_000_000f).toInt()

    fun estimatedMb(): Float = (((if (exportAudioOnly) 0.0 else estimatedBitrate().toDouble()) + 320_000.0) / 8.0 * durationMs / 1000.0 / 1_000_000.0).toFloat()

    fun saveExportChoices() {
        prefs.edit().putBoolean("ex_auto", exportAuto).putInt("ex_size", exportShortSide).putInt("ex_fps", exportFpsChoice)
            .putBoolean("ex_h264", exportH264).putBoolean("ex_smooth", exportSmooth).apply()
    }

    /** Starts the export, or queues it behind the one running (each uses a snapshot of the project now). */
    fun export() {
        val p = project ?: return
        if (p.clips.isEmpty()) return
        player.pause()
        saveExportChoices()
        // The film is only saved with all its memories in it.
        if (!exportAudioOnly && memoriesMissing(playable(p)).isNotEmpty()) { exportWaits = true; ensureMemories(playable(p)); return }
        if (exportAudioOnly) {
            val sound = { CompositionFactory.buildSound(playable(p)) }
            val comp = sound() ?: run { message = "This film has no sound to export."; return }
            start(p) { runExport(p, comp, 0, false, null, sound, audio = true) }
            return
        }
        val snapshot = holder.snapshot()
        val h264 = exportH264
        val hdr = keepHdr && !h264
        val rate = exportFps()
        val fill = exportSmooth && !exportAuto
        val hdrMode = CompositionFactory.hdrMode(playable(p), hdr, mix = mixHdr)
        // Beta: when the phone refuses the mix, the film is still saved, as standard video.
        val mixing = hdrMode == Composition.HDR_MODE_KEEP_HDR && com.cineforge.app.engine.HdrMix.mixed(playable(p))
        val shortSide = outShort()
        // 16-bit float processing up to 4K (SDR too): smooth skies and shadows through heavy grades.
        // 8K stays 8-bit + dither (16-bit 8K frames are too big for the GPU memory).
        val deep = shortSide <= 2160
        fun film(mode: Int = hdrMode, fine: Boolean = deep) = CompositionFactory.build(playable(p), snapshot, shortSide, mode, deep = fine, rate = rate, fill = fill)
        val comp = film() ?: run { message = "There is nothing to export: the files of this film are no longer on your phone."; return }
        val fallback: (() -> Composition?)? = if (mixing) ({ message = "This phone couldn't mix HDR with the standard clips. Saving as standard video instead."; film(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL) }) else if (deep) ({ film(fine = false) }) else null
        val bitrate = estimatedBitrate()
        start(p) { runExport(p, comp, bitrate, h264, fallback, { film() }, fps = rate) }
    }

    private fun start(p: Project, job: () -> Unit) {
        if (exporting) {
            pendingExports.addLast(job)
            exportQueue = exportQueue + p.name
            message = "Added to the export queue (${exportQueue.size} waiting). Keep editing — it starts when the current export finishes."
            return
        }
        releasePreview()
        job()
    }

    /**
     * Exports (and the time-lapse bake) release the preview player first: phones have a limited
     * number of video decoders, and an export competing with a prepared preview for them can stall.
     * The preview comes back when the work is done.
     */
    private var previewReleased = false
    private fun releasePreview() {
        if (previewReleased) return
        runCatching { player.pause(); player.stop() }
        compositionSet = false
        previewReleased = true
    }
    private fun restorePreview() {
        if (!previewReleased) return
        previewReleased = false
        rebuild(positionMs)
    }

    private var exportFile: File? = null

    private fun nextExport() {
        val j = pendingExports.removeFirstOrNull() ?: run { restorePreview(); return }
        exportQueue = exportQueue.drop(1)
        j()
    }

    private fun runExport(p: Project, comp: Composition, bitrate: Int, h264: Boolean, fallback: (() -> Composition?)? = null, again: (() -> Composition?)? = null, tries: Int = 0, fps: Float = 0f, audio: Boolean = false) {
        val out = File(ctx.cacheDir, "amarudu_${System.currentTimeMillis()}.${if (audio) "m4a" else "mp4"}")
        exportFile = out
        val encoderFactory = DefaultEncoderFactory.Builder(ctx)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().apply { if (bitrate > 0) setBitrate(bitrate) }.build())
            // The encoder's default is 128 kb/s; music and effects need more.
            .setRequestedAudioEncoderSettings(androidx.media3.transformer.AudioEncoderSettings.Builder().setBitrate(320_000).build())
            .setEnableFallback(true)
            .build()
        val t = Transformer.Builder(ctx)
            .setVideoMimeType(if (h264) MimeTypes.VIDEO_H264 else MimeTypes.VIDEO_H265)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setAudioMixerFactory(com.cineforge.app.engine.SafeAudioMixer.Factory())
            .setEncoderFactory(com.cineforge.app.engine.RatedEncoders(encoderFactory, fps))
            // Heavy effects (AI depth, first shader build) can take a while per frame: don't abort the export.
            .setMaxDelayBetweenMuxerSamplesMs(180_000L)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    transformer = null
                    viewModelScope.launch {
                        val saved = withContext(Dispatchers.IO) { saveToGallery(out, p.name) }
                        savedAudio = out.name.endsWith(".m4a")
                        exporting = false
                        exportProgress = 100
                        savedUri = saved
                        ExportService.stop(ctx, saved != null)
                        if (saved == null) message = if (noSpace()) NO_SPACE else "Export finished, but saving to your gallery failed."
                        nextExport()
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    transformer = null
                    exporting = false
                    out.delete()
                    // 16-bit didn't work on this phone / project: export again the classic 8-bit way.
                    val fb = fallback?.invoke()
                    if (fb != null) {
                        CrashLog.log("export", "16-bit export failed, retrying 8-bit: ${exportException.errorCodeName}")
                        runExport(p, fb, bitrate, h264, null, fallback, tries, fps, audio)
                        return
                    }
                    // Something still holds the phone's video decoders (another app, or the preview a moment ago): once more after a breath.
                    if (exportException.errorCode == ExportException.ERROR_CODE_DECODER_INIT_FAILED && tries < 2 && again != null) {
                        CrashLog.log("export", "the decoder didn't start, trying again (${tries + 1})"); exporting = true
                        viewModelScope.launch {
                            delay(1_500); if (!exporting || transformer != null) return@launch
                            val next = again(); if (next != null) runExport(p, next, bitrate, h264, fallback, again, tries + 1, fps, audio)
                            else { exporting = false; ExportService.stop(ctx, false); message = "Export failed: ${exportException.errorCodeName}"; nextExport() }
                        }
                        return
                    }
                    ExportService.stop(ctx, false)
                    CrashLog.log("export", exportException)
                    message = if (noSpace()) NO_SPACE else "Export failed: ${exportException.errorCodeName}\n${exportException.message ?: ""}"
                    nextExport()
                }
            })
            .build()
        transformer = t
        exporting = true
        exportProgress = 0
        savedUri = null
        ExportService.start(ctx)
        try { t.start(comp, out.absolutePath) } catch (e: Exception) {
            CrashLog.log("export", e); transformer = null; exporting = false; out.delete()
            ExportService.stop(ctx, false); message = "Export failed: ${e.message ?: e.javaClass.simpleName}"; nextExport(); return
        }
        viewModelScope.launch {
            val ph = ProgressHolder()
            var lastNotified = -1
            // Nothing drawn and nothing written for 60 s: some decoder went silent. Starting over gets it going again.
            var sign = -1L; var alive = System.currentTimeMillis()
            while (exporting && transformer === t) {
                val s = com.cineforge.app.engine.Pulse.count.get() * 1000L + com.cineforge.app.engine.LiveMasks.exported * 7L + exportProgress + out.length()
                if (s != sign && !(testStall && tries == 0)) { sign = s; alive = System.currentTimeMillis() }
                else if ((System.currentTimeMillis() - alive > 60_000L || testStall && tries == 0 && com.cineforge.app.engine.Pulse.count.get() > 5) && tries < 3 && again != null) {
                    CrashLog.log("export", "no progress for 60 s at $exportProgress%, starting again (${tries + 1})")
                    val next = again()
                    if (next != null) { runCatching { t.cancel() }; transformer = null; out.delete(); runExport(p, next, bitrate, h264, fallback, again, tries + 1, fps, audio); return@launch }
                }
                if (t.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    exportProgress = ph.progress
                    if (ph.progress != lastNotified) {
                        lastNotified = ph.progress
                        ExportService.update(ctx, ph.progress)
                    }
                }
                delay(300)
            }
        }
    }

    fun cancelExport() {
        val t = transformer ?: return   // (already being saved: it is finished)
        runCatching { t.cancel() }
        transformer = null
        exporting = false
        exportFile?.delete(); exportFile = null
        ExportService.stop(ctx, false)
        // The preview comes back, or the next film in the queue starts.
        nextExport()
    }

    private val NO_SPACE = "Your phone's storage is full. Free some space, then export again."
    private fun noSpace() = runCatching { ctx.cacheDir.usableSpace < 150_000_000L }.getOrDefault(false)

    private fun saveToGallery(file: File, name: String): Uri? {
        val audio = file.name.endsWith(".m4a")
        val resolver = ctx.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safe = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "Project" }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${BuildConfigInfo.APP_NAME}_${safe.replace(' ', '_')}_$stamp.${if (audio) "m4a" else "mp4"}")
            put(MediaStore.Video.Media.MIME_TYPE, if (audio) "audio/mp4" else "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/" + BuildConfigInfo.APP_NAME)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        var made: Uri? = null
        return try {
            val uri = resolver.insert(if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: return null
            made = uri
            (resolver.openOutputStream(uri) ?: error("no file")).use { output -> file.inputStream().use { it.copyTo(output, 1 shl 20) } }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            CrashLog.log("export", e); made?.let { runCatching { resolver.delete(it, null, null) } }   // no half film in the gallery
            null
        } finally {
            file.delete()
        }
    }

    override fun onCleared() {
        releasing = true
        if (isRecording) runCatching { recorder.stop() }
        saveBlocking()
        runCatching { previewPlayer?.release() }
        // A slow shutdown of the preview (Media3 "release timeout") is harmless when leaving the app.
        runCatching { player.stop(); player.release() }
        super.onCleared()
    }

    // ---------------------------------------------------------------- cinematic shots
    /** Which point a tap on the preview places: "rackA", "rackB", "vert", "ray" (null = none). */
    var pickPoint by mutableStateOf<String?>(null)

    fun placePoint(x: Float, y: Float) {
        val g = params
        when (pickPoint) {
            "rackA" -> { update(g.copy(rackAx = x, rackAy = y)); pickPoint = "rackB"; message = "Now tap what the focus pulls to (B)."; return }
            "rackB" -> update(g.copy(rackBx = x, rackBy = y))
            "vert" -> update(g.copy(vertX = x, vertY = y))
            "ray" -> update(g.copy(rayX = x, rayY = y))
            "vfx1" -> update(g.copy(vfxX = x, vfxY = y))
            "vfx2" -> update(g.copy(vfx2X = x, vfx2Y = y))
            "flare" -> update(g.copy(flareX = x, flareY = y, flareFollow = false))
            "power" -> { powerTap = floatArrayOf(x, y); powerTapNew = true; message = if (powerTarget == 2) "Object picked. Now choose a power." else "Person picked. Now choose a power." }
            "skin" -> pickSkin(x, y)
            "portal" -> portalPos = floatArrayOf(x, y)
        }
        pickPoint = null
    }

    private fun shotClip(): VideoClip? {
        val p = project ?: return null
        val c = gradeClip?.takeIf { s -> p.clips.any { it.id == s.id } } ?: p.clips.firstOrNull { playheadInside(it) }
        if (c == null) message = "Put the playhead on a clip first."
        return c
    }

    private fun setTracks(c: VideoClip, tracks: List<KeyTrack>, grade: (GradeParams) -> GradeParams) {
        val ids = tracks.map { it.id }.toSet()
        val g = grade(c.grade ?: inheritedGrade(c))
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = c.keyframes.filter { it.id !in ids } + tracks, grade = g))
        selection = Selection.Clip(c.id)
    }

    /** Rack focus: the focus pulls from A to B over [durMs], starting at the playhead. */
    fun rackFocus(durMs: Long) {
        val c = shotClip() ?: return
        if (!depthAvailable) { message = "The depth AI model isn't in this build."; return }
        val g = c.grade ?: inheritedGrade(c)
        if (g.rackAx < 0f || g.rackBx < 0f) { message = "Tap A and B on the picture first."; return }
        val p = project ?: return
        val local = (positionMs - (p.startMsOf(c.id) ?: 0L)).safeIn(0L, c.lengthMs)
        if (c.lengthMs - local < 200L) { message = "Move the playhead earlier: the pull needs room before the clip ends."; return }
        val end = (local + durMs).coerceAtMost(c.lengthMs)
        setTracks(c, listOf(KeyTrack("rackT", listOf(Keyframe(c.sourceUsAt(local), 0f, Ease.SMOOTH), Keyframe(c.sourceUsAt(end), 1f, Ease.SMOOTH))))) { it }
        message = "Focus pull added (${"%.1f".format(durMs / 1000f)}s from the playhead)."
    }

    fun clearRack() {
        val c = shotClip() ?: return
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = c.keyframes.filter { it.id != "rackT" }, grade = (c.grade ?: inheritedGrade(c)).copy(rackAx = -1f, rackBx = -1f, rackT = 0f)))
    }

    /** Vertigo dolly zoom over the whole clip: 0 → [amount] (-1 background grows .. 1 background shrinks). */
    fun vertigoMove(amount: Float) {
        val c = shotClip() ?: return
        if (!depthAvailable) { message = "The depth AI model isn't in this build."; return }
        val a = c.startMs * 1000L; val b = c.sourceUsAt(c.lengthMs)
        setTracks(c, listOf(KeyTrack("vertigo", listOf(Keyframe(a, 0f, Ease.SMOOTH), Keyframe(b, amount, Ease.SMOOTH))))) { it.copy(vertMax = amount) }
        message = "Vertigo added to the whole clip. Shape it in Keyframes → Graph."
    }

    fun clearVertigo() {
        val c = shotClip() ?: return
        lastGradeUndoAt = 0L
        commitClip(c.copy(keyframes = c.keyframes.filter { it.id != "vertigo" }, grade = (c.grade ?: inheritedGrade(c)).copy(vertigo = 0f, vertMax = 0f)))
    }

    private suspend fun sfxAt(k: com.cineforge.app.engine.TrailerSounds.Kind, at: Long, vol: Float, np: Project): Project {
        val f = withContext(Dispatchers.Default) { com.cineforge.app.engine.TrailerSounds.file(ctx, k) }
        val len = (k.sec * 1000).toLong()
        val start = at.coerceAtLeast(0L)
        return np.copy(audio = np.audio + AudioClip(uri = Uri.fromFile(f).toString(), name = k.label, kind = AudioClip.KIND_SFX,
            sourceDurationMs = len, startMs = 0L, endMs = minOf(len, np.totalMs() - start).coerceAtLeast(200L), offsetMs = start, volume = vol))
    }

    /**
     * Matrix slow motion at the playhead: the clip races in, drops to [slow]× around this moment for
     * about [holdMs] of the film, then races out (the clip keeps its length). Real in-between frames are
     * made for the slow part; a whoosh in and a boom out; [green] adds the Matrix steel-green grade.
     */
    fun matrixSlowMo(slow: Float, holdMs: Long, green: Boolean) {
        val c = shotClip() ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        val p = project ?: return
        val clipStart = p.startMsOf(c.id) ?: 0L
        val local = (positionMs - clipStart).safeIn(0L, c.lengthMs)
        // The footage moment under the playhead, as a fraction of the clip's source (right even if the clip already had a ramp).
        val srcA = c.startMs * 1000.0; val srcB = c.sourceUsAt(c.lengthMs).toDouble()
        val target = ((c.sourceUsAt(local) - srcA) / (srcB - srcA).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val n = 25
        val half = (holdMs.toDouble() / c.lengthMs.coerceAtLeast(1) / 2).coerceIn(0.04, 0.3)
        fun curve(center: Double) = List(n) { i ->
            val x = i / (n - 1.0); val d = kotlin.math.abs(x - center)
            val t = ((d - half) / 0.08).coerceIn(0.0, 1.0)
            kotlin.math.exp(kotlin.math.ln(slow.toDouble()) * (1 - t) + kotlin.math.ln(1.8) * t).toFloat()
        }
        // Where in the film the slow part must sit so that it lands on this moment of the footage.
        fun srcFrac(center: Double, u: Double): Double {
            val sl = com.cineforge.app.engine.TransitionPlanner.customCurve(curve(center))
            val k = (u * sl.size).toInt().safeIn(0, sl.size)
            return sl.take(k).sum() / sl.sum()
        }
        var lo = 0.0; var hi = 1.0
        repeat(30) { val mid = (lo + hi) / 2; if (srcFrac(mid, mid) < target) lo = mid else hi = mid }
        val center = (lo + hi) / 2
        val pts = curve(center)
        lastGradeUndoAt = 0L
        val g0 = c.grade ?: inheritedGrade(c)
        val g = if (green) g0.copy(temperature = (g0.temperature - 0.12f).coerceAtLeast(-1f), tint = (g0.tint - 0.25f).coerceAtLeast(-1f),
            saturation = (g0.saturation - 0.2f).coerceAtLeast(-1f), contrast = (g0.contrast + 0.15f).coerceAtMost(1f)) else g0
        val nc = c.copy(rampCurve = pts, rampPreset = 0, smoothSlowMo = true, grade = if (green || c.grade != null) g else c.grade)
        val filmId = project?.id
        viewModelScope.launch {
            var np = (still(filmId) ?: return@launch).mapClip(c.id) { nc }
            val slowStart = clipStart + ((center - half) * c.lengthMs).toLong()
            val slowEnd = clipStart + ((center + half) * c.lengthMs).toLong()
            np = sfxAt(com.cineforge.app.engine.TrailerSounds.Kind.WHOOSH, slowStart - 500, 0.7f, np)
            np = sfxAt(com.cineforge.app.engine.TrailerSounds.Kind.BOOM, slowEnd - 100, 0.6f, np)
            commit(np)
            selection = Selection.Clip(c.id)
            positionMs = clipStart + (center * c.lengthMs).toLong()
            message = "Matrix slow motion added. Shape the speed in Speed → Graph."
        }
    }

    // ---------------------------------------------------------------- storm, golden hour, cinemagraph, twins
    /** Thunder for every lightning strike in the clip being graded (or the whole film): close strikes loud and soon, far ones later. */
    fun addThunder() {
        val p = project ?: return
        val c = gradeClip?.takeIf { s -> p.clips.any { it.id == s.id } }
        val g = c?.let { it.grade ?: inheritedGrade(it) } ?: p.grade
        if (g.lightning <= 0.001f) { message = "Turn up Lightning first."; return }
        val from = c?.let { p.startMsOf(it.id) } ?: 0L
        val to = c?.let { from + it.lengthMs } ?: p.totalMs()
        val filmId = project?.id
        viewModelScope.launch {
            var np = still(filmId) ?: return@launch
            np = np.copy(audio = np.audio.filterNot { it.name == "Thunder" && it.offsetMs in from until to })
            var k = (from / 1000f / com.cineforge.app.engine.Lightning.period(g.lightning)).toInt() - 1
            var added = 0
            while (added < 30) {
                val t = com.cineforge.app.engine.Lightning.strikeAt(k, g.lightning, g.stormSeed)
                k++
                if (t * 1000 < from) continue
                if (t * 1000 >= to) break
                val power = com.cineforge.app.engine.Lightning.flash(t + 0.001f, g.lightning, g.stormSeed).power
                val delay = ((1f - power) * 2.2f + 0.15f) * 1000
                np = sfxAt(com.cineforge.app.engine.TrailerSounds.Kind.THUNDER, (t * 1000 + delay).toLong(), 0.45f + 0.5f * power, np)
                added++
            }
            commit(np)
            message = if (added == 0) "No strikes in this clip: raise Lightning or use a longer clip." else "Thunder added for $added strikes."
        }
    }

    /** Golden hour: a low warm sun from the side (AI relight + rim), warm highlights / cool shadows, glow, optional golden sky. 0 = off. */
    fun goldenHour(level: Int, sky: Boolean) {
        val g = params
        val d = GradeParams()
        val k = if (level == 2) 1f else 0.6f
        val ng = if (level == 0) g.copy(relight = d.relight, rimLight = d.rimLight, relightEl = d.relightEl, relightWarm = d.relightWarm, relightAz = d.relightAz,
            temperature = 0f, highAmt = 0f, shadowAmt = 0f, bloom = 0f, halation = 0f, rays = 0f, skyType = if (g.skyType == 1) 0 else g.skyType)
        else g.copy(
            relight = 0.55f * k, relightAz = 160f, relightEl = 0.15f, relightWarm = 1f, rimLight = 0.5f * k,
            temperature = 0.32f * k, highHue = 0.09f, highAmt = 0.35f * k, shadowHue = 0.55f, shadowAmt = 0.18f * k,
            bloom = 0.14f * k, halation = 0.1f * k, rays = if (g.rays > 0f) g.rays else 0.25f * k, rayWarm = 0.9f,
            skyType = if (sky) 1 else g.skyType,
        )
        lastGradeUndoAt = 0L
        update(ng)
        if (level > 0 && !depthAvailable) message = "Warm grade added (the AI relight needs the depth model, which isn't in this build)."
    }

    var shotBusy by mutableStateOf<String?>(null)
        private set

    /** Painted strokes (removeStrokes) → a feathered mask, in the picture of a w×h source fitted in the frame. */
    private fun strokeMask(w: Int, h: Int, fa: Float, strokes: List<FloatArray>, featherFrac: Double): ByteArray {
        val sa = w.toFloat() / h
        val dispW: Float; val dispH: Float
        if (sa > fa) { dispW = 1f; dispH = fa / sa } else { dispH = 1f; dispW = sa / fa }
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(mask)
        val pt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        for (st in strokes) cv.drawCircle(((st[0] - (1f - dispW) / 2f) / dispW) * w, ((st[1] - (1f - dispH) / 2f) / dispH) * h, st[2] / dispH * h, pt)
        val mi = IntArray(w * h); mask.getPixels(mi, 0, w, 0, 0, w, h); mask.recycle()
        check(org.opencv.android.OpenCVLoader.initLocal())
        val m = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1); m.put(0, 0, ByteArray(w * h) { (mi[it] ushr 24).toByte() })
        val soft = org.opencv.core.Mat()
        org.opencv.imgproc.Imgproc.GaussianBlur(m, soft, org.opencv.core.Size(0.0, 0.0), h * featherFrac)
        val out = ByteArray(w * h); soft.get(0, 0, out); m.release(); soft.release()
        return out
    }

    private fun plainTransform(c: VideoClip): Boolean {
        val t = c.transform
        return kotlin.math.abs(t.scale - 1f) <= 0.01f && t.x == 0f && t.y == 0f && t.rotation == 0f && t.cropX0 == 0f && t.cropY0 == 0f && t.cropX1 == 1f && t.cropY1 == 1f
    }

    /**
     * Cinemagraph: the frame at the playhead held for the whole clip, except where you painted: there the
     * footage keeps moving (hair, water, smoke, a flame). Tripod shots. A graded still on the overlay track.
     */
    fun cinemagraph() {
        val p = project ?: return
        val i = p.clipIndexAt(positionMs)
        val c = p.clips.getOrNull(i) ?: return
        if (c.isImage) { message = "Put the playhead on a video clip."; return }
        if (removeStrokes.isEmpty()) { message = "Paint what should keep moving first."; return }
        if (!plainTransform(c)) { message = "Cinemagraphs need the clip without zoom, move or crop (reset Transform first)."; return }
        if (player.playWhenReady) player.pause()
        val strokes = removeStrokes.toList()
        val fa = frameAspect(p)
        val clipStart = p.clipStartMs(i)
        val local = (positionMs - clipStart).safeIn(0L, c.lengthMs)
        shotBusy = "Making the cinemagraph…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val (f, w, h) = withContext(Dispatchers.Default) {
                    val r = com.cineforge.app.engine.SafeRetriever()
                    try {
                        r.setDataSource(ctx, Uri.parse(c.uri))
                        val sw = if (c.width > 0) c.width else 1920; val sh = if (c.height > 0) c.height else 1080
                        val k = minOf(1f, 3840f / maxOf(sw, sh))
                        val b = r.getScaledFrameAtTime(c.sourceUsAt(local), android.media.MediaMetadataRetriever.OPTION_CLOSEST,
                            (sw * k).toInt().coerceAtLeast(16), (sh * k).toInt().coerceAtLeast(16)) ?: error("no frame")
                        val w = b.width; val h = b.height
                        val m = strokeMask(w, h, fa, strokes, 0.012)
                        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                        for (q in px.indices) px[q] = ((255 - (m[q].toInt() and 255)) shl 24) or (px[q] and 0xFFFFFF)
                        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
                        val file = java.io.File(java.io.File(ctx.filesDir, "patches").also { it.mkdirs() }, "cinemagraph_${System.currentTimeMillis()}.png")
                        file.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        out.recycle()
                        Triple(file, w, h)
                    } finally { runCatching { r.release() } }
                }
                val cur = still(filmId) ?: return@launch
                val layer = TimelineOps.freeLayer(cur, clipStart, c.lengthMs)
                val still = VideoClip(uri = Uri.fromFile(f).toString(), name = "Cinemagraph", sourceDurationMs = com.cineforge.app.model.MediaProbe.IMAGE_MAX_MS,
                    startMs = 0L, endMs = c.lengthMs, width = w, height = h, isImage = true, hasAudio = false, transform = c.transform)
                commit(cur.copy(overlays = cur.overlays + OverlayClip(clip = still, offsetMs = clipStart, layer = layer, gradeLike = c.id)))
                removeStrokes.clear()
                message = "Cinemagraph made: only the painted part moves. Loop it by duplicating the clip."
            } catch (e: Throwable) {
                CrashLog.error("cinemagraph", e); message = "Couldn't make it: ${e.message ?: e.javaClass.simpleName}"
            } finally { shotBusy = null }
        }
    }

    /**
     * Clone / twins: the clip at the playhead (take 1) and the next clip (take 2, same tripod spot) play
     * together; take 2 shows where you painted, or on one half ([side] -1 left, 1 right, 0 = painted).
     */
    fun twins(side: Int) {
        val p = project ?: return
        val i = p.clipIndexAt(positionMs)
        val a = p.clips.getOrNull(i) ?: return
        val b = p.clips.getOrNull(i + 1)
        if (b == null || a.isImage || b.isImage) { message = "Put take 1 at the playhead and take 2 right after it (both videos)."; return }
        if (side == 0 && removeStrokes.isEmpty()) { message = "Paint where your second self stands first (or pick a half)."; return }
        if (!plainTransform(a) || !plainTransform(b)) { message = "Twins need both clips without zoom, move or crop."; return }
        if (player.playWhenReady) player.pause()
        val strokes = removeStrokes.toList()
        val fa = frameAspect(p)
        val clipStart = p.clipStartMs(i)
        shotBusy = "Making the twin shot…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val f = withContext(Dispatchers.Default) {
                    val sw = if (b.width > 0) b.width else 1920; val sh = if (b.height > 0) b.height else 1080
                    val k = 1024f / maxOf(sw, sh)
                    val w = (sw * k).toInt().coerceAtLeast(16); val h = (sh * k).toInt().coerceAtLeast(16)
                    val m: ByteArray = if (side == 0) strokeMask(w, h, fa, strokes, 0.02) else {
                        val feather = w * 0.04f
                        ByteArray(w * h) { q ->
                            val x = q % w
                            val t = ((x - w / 2f) / feather + 0.5f).coerceIn(0f, 1f)
                            ((if (side > 0) t else 1f - t) * 255).toInt().toByte()
                        }
                    }
                    val px = IntArray(w * h) { q -> val v = m[q].toInt() and 255; (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
                    val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
                    val file = java.io.File(java.io.File(ctx.filesDir, "patches").also { it.mkdirs() }, "twin_${System.currentTimeMillis()}.png")
                    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle(); file
                }
                val cur = still(filmId) ?: return@launch
                val len = minOf(a.lengthMs, b.lengthMs)
                val layer = TimelineOps.freeLayer(cur, clipStart, len)
                val take2 = b.copy(endMs = b.startMs + (len * b.speed).toLong(), volume = 0f)
                val ov = OverlayClip(clip = take2, offsetMs = clipStart, layer = layer, gradeLike = a.id, mask = f.absolutePath)
                commit(cur.copy(clips = cur.clips.filterNot { it.id == b.id }, overlays = cur.overlays + ov))
                removeStrokes.clear()
                message = "Twin shot made: take 2 now plays over take 1 (on the overlay track)."
            } catch (e: Throwable) {
                CrashLog.error("twins", e); message = "Couldn't make it: ${e.message ?: e.javaClass.simpleName}"
            } finally { shotBusy = null }
        }
    }

    // ---------------------------------------------------------------- shake, film burn, bars slide, desqueeze
    /** Keys on [channel] at the playhead: (ms after the playhead, value) pairs; replaces that channel's keys in the window. */
    private fun keyPulse(channel: String, pts: List<Pair<Long, Float>>, grade: (GradeParams) -> GradeParams, done: String, ease: Int = Ease.SMOOTH) {
        val c = shotClip() ?: return
        val p = project ?: return
        val local = (positionMs - (p.startMsOf(c.id) ?: 0L)).safeIn(0L, c.lengthMs)
        val keys = pts.map { (dt, v) -> Keyframe(c.sourceUsAt((local + dt).safeIn(0L, c.lengthMs)), v, ease) }.distinctBy { it.tUs }
        if (keys.size < 2) { message = "Move the playhead earlier: there's no room left in this clip."; return }
        val lo = keys.minOf { it.tUs }; val hi = keys.maxOf { it.tUs }
        val old = c.keyframes.firstOrNull { it.id == channel }?.keys?.filter { it.tUs < lo || it.tUs > hi } ?: emptyList()
        val tracks = listOf(KeyTrack(channel, (old + keys).sortedBy { it.tUs }))
        setTracks(c, tracks, grade)
        message = done
    }

    fun shakeImpact() = keyPulse("shake", listOf(-40L to 0f, 0L to 1.2f, 250L to 0.5f, 900L to 0f), { it.copy(shakeType = 2) },
        "Impact shake added at the playhead.")

    fun filmBurnAt() = keyPulse("filmBurn", listOf(0L to 0f, 450L to 1f, 1100L to 0f), { it }, "Film burn added at the playhead.")

    fun barsSlide(slideIn: Boolean) = keyPulse("barsAmt", if (slideIn) listOf(0L to 0f, 1200L to 1f) else listOf(0L to 1f, 1200L to 0f),
        { if (it.bars == 0f) it.copy(bars = 2.39f) else it }, if (slideIn) "Bars slide in from the playhead." else "Bars slide away from the playhead.")

    /** Anamorphic desqueeze for the selected clip, or every clip. */
    fun setSqueeze(f: Float) {
        val p = project ?: return
        val sel = selectedClip?.takeIf { s -> p.clips.any { it.id == s.id } }
        lastGradeUndoAt = 0L
        commit(p.copy(clips = p.clips.map { c -> if (c.isImage || (sel != null && c.id != sel.id)) c else c.copy(transform = c.transform.copy(squeeze = f)) }))
        message = if (sel != null) "Desqueeze ${"%.2f".format(f)}× on this clip." else "Desqueeze ${"%.2f".format(f)}× on all clips."
    }

    // ---------------------------------------------------------------- Hollywood sound
    var soundBusy by mutableStateOf<String?>(null)
        private set

    /** "uri|start|end|duration" of a layer's untouched original. */
    private fun origTag(a: AudioClip) = a.original ?: "${a.uri}|${a.startMs}|${a.endMs}|${a.sourceDurationMs}"
    private fun origParts(tag: String): AudioClip? = tag.split('|').takeIf { it.size == 4 }?.let {
        AudioClip(uri = it[0], startMs = it[1].toLong(), endMs = it[2].toLong(), sourceDurationMs = it[3].toLong())
    }

    private fun soundFile(tag: String) = java.io.File(java.io.File(ctx.filesDir, "sound").also { it.mkdirs() }, "${tag}_${System.currentTimeMillis()}.wav")

    /** The audio layer to work on: the selected one, else the first of [kind]. */
    private fun targetAudio(kind: String?): AudioClip? {
        val p = project ?: return null
        return selectedAudio ?: p.audio.firstOrNull { kind == null || it.kind == kind }
    }

    /**
     * Dialogue cleanup. A selected sound layer is replaced by a cleaned copy; otherwise the sound of the
     * clip at the playhead is cleaned onto a voice layer in its place (the clip's own sound is muted).
     */
    fun cleanDialogue(amount: Float, wind: Boolean) {
        val p = project ?: return
        val a = selectedAudio
        val clip = if (a == null) p.clips.getOrNull(p.clipIndexAt(positionMs))?.takeIf { !it.isImage && it.hasAudio } else null
        if (a == null && clip == null) { message = "Select a voice layer, or put the playhead on a clip with sound."; return }
        if (clip != null && (kotlin.math.abs(clip.speed - 1f) > 0.01f || clip.hasRamp)) { message = "Clean the sound of clips at normal speed (or extract it to a layer first)."; return }
        soundBusy = "Learning the noise…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.Default) {
                    val src = a?.uri ?: clip!!.uri
                    val from = (a?.startMs ?: clip!!.startMs) * 1000L
                    val to = (a?.endMs ?: clip!!.endMs) * 1000L
                    val x = com.cineforge.app.engine.AudioLab.decode(ctx, src, from, to) ?: error("couldn't read the sound")
                    val y = com.cineforge.app.engine.AudioLab.cleanDialogue(x, amount, wind) { soundBusy = "Cleaning… ${(it * 100).toInt()}%" }
                    val f = soundFile("clean"); com.cineforge.app.engine.AudioLab.write(f, y); f to (y.size * 1000L / com.cineforge.app.engine.AudioLab.RATE)
                }
                val (f, len) = res
                val cur = still(filmId) ?: return@launch
                val uri = Uri.fromFile(f).toString()
                val np = if (a != null) cur.copy(audio = cur.audio.map { if (it.id == a.id) it.copy(uri = uri, original = origTag(it), startMs = 0L, endMs = len, sourceDurationMs = len) else it })
                else {
                    val at = cur.startMsOf(clip!!.id) ?: 0L
                    cur.mapClip(clip.id) { it.copy(volume = 0f) }.copy(audio = cur.audio + AudioClip(uri = uri, name = "Clean dialogue", kind = AudioClip.KIND_VOICE,
                        sourceDurationMs = len, startMs = 0L, endMs = len, offsetMs = at, volume = clip.volume.coerceAtLeast(0.01f)))
                }
                commit(np)
                message = if (a != null) "Dialogue cleaned." else "Dialogue cleaned onto a voice layer (the clip's own sound is muted). If you move the clip, move the layer too."
            } catch (e: Throwable) { CrashLog.error("clean", e); message = "Couldn't clean it: ${e.message ?: e.javaClass.simpleName}" }
            finally { soundBusy = null }
        }
    }

    /** Puts a voice layer into a space (room, hall, street, car, phone…). [amount] 0 = original. */
    fun roomSpace(space: com.cineforge.app.engine.AudioLab.Space, amount: Float) {
        val a = targetAudio(AudioClip.KIND_VOICE) ?: run { message = "Select a voice-over / dialogue layer first."; return }
        soundBusy = "Building the ${space.label.lowercase()}…"
        viewModelScope.launch {
            try {
                val (f, len) = withContext(Dispatchers.Default) {
                    // What the layer plays now (already-cleaned sound stays cleaned).
                    val x = com.cineforge.app.engine.AudioLab.decode(ctx, a.uri, a.startMs * 1000L, a.endMs * 1000L) ?: error("couldn't read the sound")
                    val y = com.cineforge.app.engine.AudioLab.space(x, space, amount)
                    val f = soundFile("space"); com.cineforge.app.engine.AudioLab.write(f, y); f to (y.size * 1000L / com.cineforge.app.engine.AudioLab.RATE)
                }
                updateAudio(a.id) { it.copy(uri = Uri.fromFile(f).toString(), original = origTag(it), startMs = 0L, endMs = len, sourceDurationMs = len) }
                message = "${space.label} added. Undo, or Restore original, to take it off."
            } catch (e: Throwable) { CrashLog.error("space", e); message = "Couldn't do it: ${e.message ?: e.javaClass.simpleName}" }
            finally { soundBusy = null }
        }
    }

    /** Back to the untouched sound of a processed layer. */
    fun restoreOriginalSound() {
        val a = selectedAudio ?: return
        if (a.name == "Clean dialogue" && a.original == null) { message = "Delete this layer and turn the clip's sound back up to undo the cleanup (or use Undo)."; return }
        val o = a.original?.let { origParts(it) } ?: run { message = "This layer is already the original."; return }
        updateAudio(a.id) { it.copy(uri = o.uri, original = null, startMs = o.startMs, endMs = o.endMs, sourceDurationMs = o.sourceDurationMs) }
        message = "Original restored."
    }

    /** Re-cuts the music layer on its beats so it ends exactly with the film, keeping its real ending. */
    fun musicFit() {
        val p = project ?: return
        val a = targetAudio(AudioClip.KIND_MUSIC) ?: run { message = "Add or select a music layer first."; return }
        val target = (p.totalMs() - a.offsetMs) / 1000.0
        if (target < 10) { message = "The film after the music's start is too short to fit a song to."; return }
        soundBusy = "Finding the beats…"
        viewModelScope.launch {
            try {
                val (f, len) = withContext(Dispatchers.Default) {
                    // Always from the untouched song, from where the layer starts to the song's real end.
                    val o = a.original?.let { origParts(it) } ?: a
                    val src = o.uri
                    val x = com.cineforge.app.engine.AudioLab.decode(ctx, src, o.startMs * 1000L) ?: error("couldn't read the song")
                    val beats = com.cineforge.app.engine.SoundDesign.beats(ctx, src) ?: error("couldn't find the beat")
                    soundBusy = "Re-cutting on the beat…"
                    val shifted = beats.timesSec.map { it - o.startMs / 1000.0 }.filter { it >= 0 }.toDoubleArray()
                    val y = com.cineforge.app.engine.AudioLab.fitMusic(x, shifted, target) ?: error("no good place to cut this song (${beats.timesSec.size} beats, song ${"%.1f".format(x.size.toDouble() / com.cineforge.app.engine.AudioLab.RATE)}s, film ${"%.1f".format(target)}s)")
                    val f = soundFile("fit"); com.cineforge.app.engine.AudioLab.write(f, y); f to (y.size * 1000L / com.cineforge.app.engine.AudioLab.RATE)
                }
                updateAudio(a.id) { it.copy(uri = Uri.fromFile(f).toString(), original = origTag(it), startMs = 0L, endMs = len, sourceDurationMs = len, fadeOutMs = 0L) }
                message = "Music re-cut to ${"%.1f".format(len / 1000.0)}s: it now ends with the film, on its real ending."
            } catch (e: Throwable) { CrashLog.error("musicfit", e); message = "Couldn't fit it: ${e.message ?: e.javaClass.simpleName}" }
            finally { soundBusy = null }
        }
    }

    /** Measures the film's loudness (all sound mixed as it will be) and masters it to [targetLufs]. */
    fun master(targetLufs: Float, dialogueEq: Boolean) {
        val p = project ?: return
        soundBusy = "Measuring the mix…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val lufs = withContext(Dispatchers.Default) {
                    val rate = 11025
                    val total = (p.totalMs() * rate / 1000).toInt().coerceAtLeast(1)
                    val mix = FloatArray(total)
                    // Decode each file once (the same take is often on the timeline many times).
                    val need = HashMap<String, Long>()
                    p.clips.forEach { c -> need[c.uri] = maxOf(need[c.uri] ?: 0L, c.endMs) }
                    p.audio.forEach { a -> need[a.uri] = maxOf(need[a.uri] ?: 0L, a.endMs) }
                    p.overlays.forEach { o -> need[o.clip.uri] = maxOf(need[o.clip.uri] ?: 0L, o.clip.endMs) }
                    val cache = HashMap<String, Pair<FloatArray, Int>?>()
                    fun add(uri: String, fromMs: Long, toMs: Long, at: Long, vol: Float, speed: Float) {
                        val (x, r) = cache.getOrPut(uri) { com.cineforge.app.engine.SoundDesign.decodeMono(ctx, uri, (((need[uri] ?: toMs) / 1000) + 2).toInt()) } ?: return
                        val s0 = (fromMs * r / 1000).toInt(); val n = ((toMs - fromMs) / speed * rate / 1000).toInt()
                        val o = (at * rate / 1000).toInt()
                        for (i in 0 until n) { val k = s0 + (i * speed).toInt(); val j = o + i; if (k in x.indices && j in mix.indices) mix[j] += x[k] * vol }
                    }
                    p.clips.forEachIndexed { i, c -> if (!c.isImage && c.hasAudio && c.volume > 0.001f) add(c.uri, c.startMs, c.endMs, p.clipStartMs(i), c.volume, c.speed) }
                    p.audio.forEach { a -> add(a.uri, a.startMs, a.endMs, a.offsetMs, a.volume, 1f) }
                    p.overlays.filter { !it.clip.isImage && it.clip.hasAudio && it.clip.volume > 0.001f }.forEach { o -> add(o.clip.uri, o.clip.startMs, o.clip.endMs, o.offsetMs, o.clip.volume, o.clip.speed) }
                    com.cineforge.app.engine.AudioLab.lufs(mix, rate)
                }
                if (lufs < -60) { message = "There's no sound to master."; return@launch }
                val gain = (targetLufs - lufs.toFloat()).coerceIn(-15f, 15f)
                commit((still(filmId) ?: return@launch).copy(master = com.cineforge.app.model.MasterSettings(true, targetLufs, gain, -1f, dialogueEq, lufs.toFloat())))
                message = "Mix measured at ${"%.1f".format(lufs)} LUFS → mastered to ${"%.0f".format(targetLufs)} LUFS (${if (gain >= 0) "+" else ""}${"%.1f".format(gain)} dB), peaks held under -1 dB."
            } catch (e: Throwable) { CrashLog.error("master", e); message = "Couldn't measure: ${e.message ?: e.javaClass.simpleName}" }
            finally { soundBusy = null }
        }
    }

    fun masterOff() { val p = project ?: return; commit(p.copy(master = p.master?.copy(on = false))); message = "Mastering off." }

    // ---------------------------------------------------------------- VFX elements, flares
    fun muzzleFlash(slot: Int) = keyPulse(if (slot == 2) "vfx2Amt" else "vfxAmt", listOf(-40L to 0f, 0L to 1f, 45L to 0.6f, 90L to 0f),
        { if (slot == 2) it.copy(vfx2Type = 4) else it.copy(vfxType = 4) }, "Muzzle flash at the playhead (add Trailer sounds → Impact for the shot).")

    // ---------------------------------------------------------------- hyperlapse
    var lapseBusy by mutableStateOf<String?>(null)
        private set

    /** Bakes the clip at the playhead into a [speed]× time-lapse (blended frames, deflickered) and swaps it in. */
    fun hyperlapse(speed: Float, blend: Int, deflicker: Boolean) {
        val p = project ?: return
        val c = p.clips.getOrNull(p.clipIndexAt(positionMs))?.takeIf { !it.isImage } ?: run { message = "Put the playhead on a video clip."; return }
        releasePreview()
        lapseBusy = "Making the time-lapse…"
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val f = com.cineforge.app.engine.Timelapse.bake(ctx, c, speed, blend, deflicker) { lapseBusy = "Making the time-lapse… $it%" } ?: error("export failed")
                val info = withContext(Dispatchers.IO) { com.cineforge.app.model.MediaProbe.probe(ctx, Uri.fromFile(f)) }
                val dur = info?.durationMs ?: ((c.endMs - c.startMs) / speed).toLong()
                val cur = still(filmId) ?: return@launch
                val nc = c.copy(uri = Uri.fromFile(f).toString(), name = "${c.name} ${speed.toInt()}×", sourceDurationMs = dur, startMs = 0L, endMs = dur,
                    speed = 1f, hasAudio = false, fps = 30f, rampCurve = null, rampPreset = 0, stab = null, keyframes = emptyList(), maskTracks = emptyList())
                commit(cur.mapClip(c.id) { nc })
                message = "Time-lapse made (${"%.1f".format(dur / 1000.0)}s). For a walking hyperlapse, run Stabilize on it now."
            } catch (e: Throwable) { CrashLog.error("hyperlapse", e); message = "Couldn't make it: ${e.message ?: e.javaClass.simpleName}" }
            finally { lapseBusy = null; restorePreview() }
        }
    }

    // ---------------------------------------------------------------- tracked 3D titles
    var trackBusy by mutableStateOf<String?>(null)
        private set
    @Volatile private var trackCancel = false
    fun cancelTrack() { trackCancel = true }

    /** Adds a title at the playhead for [durMs] (no push-in, so it can stick to the scene). */
    fun addTrackedTitle(style: com.cineforge.app.engine.Titles.Style, l1: String, l2: String, durMs: Long) {
        val p = project ?: return
        if (p.clips.isEmpty()) { message = "Add a clip first."; return }
        if (l1.isBlank() && l2.isBlank()) { message = "Type the title text first."; return }
        titleBusy = true
        viewModelScope.launch {
            try {
                val f = withContext(Dispatchers.Default) { com.cineforge.app.engine.Titles.render(ctx, style, l1.trim(), l2.trim(), frameAspect(p)) }
                placeTitle(f, style.label, durMs, push = false, scaleTo = 1f, crawlH = 0f)
                message = "Title added. Move / size it where it should sit (Transform), then tap Stick to the scene."
            } finally { titleBusy = false }
        }
    }

    /**
     * Sticks the selected overlay (a title) to the scene: the surface under it (or the whole frame) is
     * tracked through the overlay's time and the title follows it with real perspective.
     */
    fun stickToScene(wholeFrame: Boolean) {
        val p = project ?: return
        val o = selectedOverlay ?: run { message = "Select the title on the timeline first."; return }
        val i = p.clipIndexAt(o.offsetMs)
        val c = p.clips.getOrNull(i)?.takeIf { !it.isImage } ?: run { message = "The title must sit over a video clip."; return }
        if (!plainTransform(c) || c.hasRamp) { message = "Tracking needs the clip under it without zoom, move, crop or speed ramp."; return }
        val clipStart = p.clipStartMs(i)
        val fromLocal = (o.offsetMs - clipStart).safeIn(0L, c.lengthMs)
        val toLocal = (o.endMs - clipStart).safeIn(0L, c.lengthMs)
        // Where to look: the title's box in the frame (as placed), grown, or the whole frame.
        val region = if (wholeFrame) floatArrayOf(0.03f, 0.03f, 0.97f, 0.97f) else {
            val m = holder.mappingAt(o.id, (o.offsetMs + 10) * 1000L)
            val pts = if (m == null) null else {
                val inv = com.cineforge.app.engine.Geometry.inv(m.h)
                val (sw, sh) = sourceSize(o.clip)
                listOf(0.0 to 0.0, sw.toDouble() to 0.0, sw.toDouble() to sh.toDouble(), 0.0 to sh.toDouble()).map { (x, y) -> com.cineforge.app.engine.Geometry.apply(inv, x, y) }
            }
            val (cw, ch) = com.cineforge.app.engine.CompositionFactory.canvasSize(p.aspect, 1080)
            if (pts == null) floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f) else {
                val xs = pts.map { it[0] / cw }; val ys = pts.map { it[1] / ch }
                val gx = (xs.max() - xs.min()) * 0.4; val gy = (ys.max() - ys.min()) * 0.6
                floatArrayOf((xs.min() - gx).toFloat().coerceIn(0f, 1f), (ys.min() - gy).toFloat().coerceIn(0f, 1f), (xs.max() + gx).toFloat().coerceIn(0f, 1f), (ys.max() + gy).toFloat().coerceIn(0f, 1f))
            }
        }
        if (player.playWhenReady) player.pause()
        trackCancel = false
        trackBusy = "Tracking the scene…"
        val fa = frameAspect(p)
        val filmId = project?.id
        viewModelScope.launch {
            try {
                val pl = withContext(Dispatchers.Default) {
                    // Video picture → frame (the video may be letterboxed inside the frame).
                    val va = (if (c.width > 0 && c.height > 0) c.width.toFloat() / c.height else fa)
                    val fw = if (va > fa) 1f else va / fa; val fh = if (va > fa) fa / va else 1f
                    val vRegion = floatArrayOf((region[0] - (1 - fw) / 2) / fw, (region[1] - (1 - fh) / 2) / fh, (region[2] - (1 - fw) / 2) / fw, (region[3] - (1 - fh) / 2) / fh).map { it.coerceIn(0f, 1f) }.toFloatArray()
                    val t = com.cineforge.app.engine.PlaneTracker.track(ctx, Uri.parse(c.uri), c.sourceUsAt(fromLocal), c.sourceUsAt(toLocal), vRegion,
                        { src -> (clipStart * 1000L) + ((src - c.startMs * 1000L) / c.speed).toLong() },
                        { trackBusy = "Tracking the scene… ${(it * 100).toInt()}%" }, { trackCancel })
                    // Express in frame coordinates: F · Hv · F⁻¹, F = video-normalised → frame-normalised.
                    val fm = doubleArrayOf(fw.toDouble(), 0.0, (1 - fw) / 2.0, 0.0, fh.toDouble(), (1 - fh) / 2.0, 0.0, 0.0, 1.0)
                    val fi = com.cineforge.app.engine.Geometry.inv(fm)
                    val n = t.times.size
                    com.cineforge.app.model.PlaneTrack(t.times, (0 until n).flatMap { k ->
                        val hv = DoubleArray(9) { t.h[k * 9 + it].toDouble() }
                        val hf = com.cineforge.app.engine.Geometry.mul(fm, com.cineforge.app.engine.Geometry.mul(hv, fi))
                        hf.map { (it / hf[8]).toFloat() }
                    })
                }
                if (pl.times.size < 3) error("not enough of the scene to follow")
                val cur = still(filmId) ?: return@launch
                commit(cur.copy(overlays = cur.overlays.map { if (it.id == o.id) it.copy(plane = pl) else it }))
                message = "The title now sticks to the scene. If you move the clip or the title later, stick it again."
            } catch (e: com.cineforge.app.engine.PlaneTracker.Cancelled) { message = "Tracking cancelled." }
            catch (e: Throwable) { CrashLog.error("planetrack", e); message = "Couldn't track: ${e.message ?: e.javaClass.simpleName}" }
            finally { trackBusy = null }
        }
    }

    fun unstick() {
        val p = project ?: return
        val o = selectedOverlay ?: return
        commit(p.copy(overlays = p.overlays.map { if (it.id == o.id) it.copy(plane = null) else it }))
    }

    // ---------------------------------------------------------------- effects self-test
    /** Set when the automatic check after an update found effects that don't work on this phone. */
    var selfTestProblem by mutableStateOf<String?>(null)

    /** Once per app version, quietly in the background: the self-test; a problem is offered as a report. */
    fun autoSelfTest() {
        val prefs = ctx.getSharedPreferences("selftest", android.content.Context.MODE_PRIVATE)
        val ver = BuildConfigInfo.VERSION
        if (prefs.getString("ver", null) == ver || selfTestBusy) return
        selfTestBusy = true
        viewModelScope.launch {
            try {
                val r = com.cineforge.app.engine.PhotoRenderer.selfTest(ctx, ai = false)
                prefs.edit().putString("ver", ver).putString("last", r).apply()
                selfTestResult = r + "\n--- app ---\n" + CrashLog.snapshot()
                if (r.contains("FAIL") || r.contains("ERR") || r.contains("could not start")) selfTestProblem = selfTestResult
            } catch (e: Throwable) { CrashLog.error("selftest", e) }
            finally { selfTestBusy = false }
        }
    }

    var selfTestResult by mutableStateOf<String?>(null)
    var selfTestBusy by mutableStateOf(false)
        private set
    fun runSelfTest() {
        if (selfTestBusy) return
        selfTestBusy = true
        viewModelScope.launch {
            try {
                val r = com.cineforge.app.engine.PhotoRenderer.selfTest(ctx)
                selfTestResult = r + "\n--- app ---\n" + CrashLog.snapshot()
            } finally { selfTestBusy = false }
        }
    }

    // ---------------------------------------------------------------- explosions & gunfire
    private suspend fun sfxNow(k: com.cineforge.app.engine.TrailerSounds.Kind, at: Long, vol: Float) {
        val p = project ?: return
        commit(sfxAt(k, at, vol, p))
    }

    /** Explosion at the playhead: fireball, shockwave, debris and light (VFX element 2), a violent shake, and the blast sound. */
    fun explosionAt(x: Float, y: Float, size: Float) {
        val at = positionMs
        keyPulse("vfx2Amt", listOf(-40L to 0f, 0L to 0.01f, 2600L to 1f), { it.copy(vfx2Type = 5, vfx2X = x, vfx2Y = y, vfx2Size = size) }, "Explosion added.", Ease.LINEAR)
        keyPulse("shake", listOf(-40L to 0f, 30L to 1.5f, 400L to 0.6f, 1400L to 0f), { it.copy(shakeType = 2) }, "Explosion added at the playhead.")
        viewModelScope.launch { sfxNow(com.cineforge.app.engine.TrailerSounds.Kind.EXPLOSION, at, 0.9f) }
    }

    /** One shot at the playhead: muzzle flash (VFX element 1), a short recoil jolt, the gunshot sound. */
    fun gunshotAt(x: Float, y: Float, size: Float) {
        val at = positionMs
        keyPulse("vfxAmt", listOf(-40L to 0f, 0L to 1f, 45L to 0.6f, 90L to 0f), { it.copy(vfxType = 4, vfxX = x, vfxY = y, vfxSize = size) }, "Shot added.")
        keyPulse("shake", listOf(-20L to 0f, 15L to 0.45f, 160L to 0f), { it.copy(shakeType = 2) }, "Shot added at the playhead.")
        viewModelScope.launch { sfxNow(com.cineforge.app.engine.TrailerSounds.Kind.GUNSHOT, at, 0.85f) }
    }

    // ================================================================ pro timeline

    /** Black picture that fills empty space on the main track. */
    private var gapFile = ""
    /** What the timeline shows while a finger drags an edge; the film itself changes when it lifts. */
    var draft by mutableStateOf<Project?>(null)
    /** Timeline scale (1 = 64 dp per second). */
    var tlZoom by androidx.compose.runtime.mutableFloatStateOf(1f)
    /** What dragging a clip's edge (or the clip) does: 0 ripple, 1 roll, 2 slip, 3 slide. */
    var trimMode by androidx.compose.runtime.mutableIntStateOf(0)
    /** Pieces ticked for an edit together. */
    var picked by mutableStateOf<Set<String>>(emptySet())
    var picking by mutableStateOf(false)
    val gapUri: String get() = gapFile


    fun pick(id: String) { picked = if (id in picked) picked - id else picked + id }
    fun startPicking() { picked = setOfNotNull((selection as? Selection.Clip)?.id ?: (selection as? Selection.Audio)?.id); selection = Selection.None; picking = true }
    fun stopPicking() { picking = false; picked = emptySet() }
    fun pickAll() { project?.let { p -> picked = (p.clips.filterNot { it.gap }.map { it.id } + p.overlays.map { it.id } + p.audio.map { it.id }).toSet() } }
    /** Everything from the playhead on. */
    fun pickFromHere() { project?.let { p -> val t = positionMs
        picked = (p.clips.filterIndexed { i, c -> !c.gap && p.clipStartMs(i) + c.lengthMs > t } .map { it.id } + p.overlays.filter { it.offsetMs >= t }.map { it.id } + p.audio.filter { it.offsetMs >= t }.map { it.id }).toSet() } }

    /** One timeline edit: saved, undoable, and the preview stands at [at]. */
    fun applyEdit(next: Project, at: Long? = null) {
        val old = project ?: return
        draft = null
        if (next == old) return
        commit(next, rebuild = false)
        rebuild(at ?: positionMs)
    }

    /** A short line over the preview that goes away by itself. */
    var tip by mutableStateOf<String?>(null)
        private set
    private var tipJob: Job? = null
    fun note(text: String) { tip = text; tipJob?.cancel(); tipJob = viewModelScope.launch { delay(2200L + text.length * 45L); tip = null } }

    /** Set by the timeline: the scale at which the whole film is on screen around the playhead. */
    var tlFit: (() -> Float)? = null
    /** Whole film on screen; again: back to normal size. */
    fun fitTimeline() { val f = tlFit?.invoke() ?: return; tlZoom = if (abs(tlZoom / f - 1f) < 0.02f) 1f else f }

    private fun lockedNote() { note("This track is locked. Tap its icon on the left (hold the speaker for the film itself) to unlock it.") }

    private fun deleteIds(ids: Set<String>): Boolean {
        val p = project ?: return false
        val next = TimelineOps.delete(p, ids, gapUri)
        if (next == p) { lockedNote(); return false }
        commit(next); return true
    }

    fun deletePicked() { if (picked.isNotEmpty() && deleteIds(picked)) stopPicking() }

    private var clipboard by mutableStateOf<TimelineOps.Clip?>(null)
    val canPaste: Boolean get() = clipboard != null

    fun copyPieces() {
        val p = project ?: return
        val ids = picked.ifEmpty { setOfNotNull((selection as? Selection.Clip)?.id ?: (selection as? Selection.Audio)?.id) }
        clipboard = TimelineOps.copyOf(p, ids) ?: return
        note("Copied ${ids.size} piece${if (ids.size == 1) "" else "s"}. Move the playhead and tap Paste.")
        if (picking) stopPicking()
    }

    fun pastePieces() {
        val p = project ?: return
        val (next, ids) = TimelineOps.paste(p, clipboard ?: return, positionMs)
        commit(next)
        picked = ids; picking = ids.size > 1
        selection = if (ids.size == 1) ids.first().let { id -> if (next.findClip(id) != null) Selection.Clip(id) else Selection.Audio(id) } else Selection.None
    }

    /** The first ticked clip's look on all the others. */
    fun matchPicked() {
        val p = project ?: return
        val first = p.clips.firstOrNull { it.id in picked } ?: p.overlays.firstOrNull { it.id in picked }?.clip ?: return
        val g = first.grade ?: inheritedGrade(first)
        applyEdit(p.copy(clips = p.clips.map { if (it.id in picked) it.copy(grade = g) else it },
            overlays = p.overlays.map { if (it.id in picked) it.copy(clip = it.clip.copy(grade = g)) else it }))
        note("The look of the first one is now on all of them.")
    }

    // ---- tracks

    fun toggleTrackOff(key: String) { val p = project ?: return; applyEdit(p.copy(trackOff = if (key in p.trackOff) p.trackOff - key else p.trackOff + key)) }
    fun toggleTrackLock(key: String) { val p = project ?: return; commit(p.copy(trackLock = if (key in p.trackLock) p.trackLock - key else p.trackLock + key), rebuild = false) }
    fun toggleTrackSolo(key: String) { val p = project ?: return
        applyEdit(p.copy(trackSolo = if (key in p.trackSolo) p.trackSolo - key else p.trackSolo + key))
        note(if (key in p.trackSolo) "Solo off." else if (key.startsWith("o")) "Solo: only this overlay track is shown." else "Solo: only this track is heard.") }

    fun setMagnetic(on: Boolean) {
        val p = project ?: return
        applyEdit(if (on) TimelineOps.closeGaps(p).copy(magnetic = true) else p.copy(magnetic = false))
        note(if (on) "Magnet on: the main track closes up by itself." else "Magnet off: clips stay where you put them, with empty space between.")
    }

    /** Sets a marker at the playhead, or takes the one there away. */
    fun toggleMarker() {
        val p = project ?: return
        val near = p.markers.firstOrNull { abs(it - positionMs) < 1000f / TimelineOps.fps(p) }
        commit(p.copy(markers = if (near != null) p.markers - near else (p.markers + TimelineOps.onFrame(p, positionMs)).sorted()), rebuild = false)
    }

    // ---- transport

    fun stepFrame(d: Int) {
        val p = project ?: return
        pause()
        seek(TimelineOps.seekMs(p, (TimelineOps.frameAt(p, positionMs) + d).coerceAtLeast(0L)))
    }

    /** Plays from [ms] (to see an animation that was just chosen). */
    fun playFrom(ms: Long) { seek(ms); if (compositionSet && !player.isPlaying) player.play() }

    /** To the cut before the playhead (or the start). */
    fun toNextCut() {
        val p = project ?: return
        pause()
        seek(p.clips.indices.map { p.clipStartMs(it) }.firstOrNull { it > positionMs + 40 } ?: (p.totalMs() - 1).coerceAtLeast(0L))
    }

    fun toPreviousCut() {
        val p = project ?: return
        pause()
        seek(p.clips.indices.map { p.clipStartMs(it) }.lastOrNull { it < positionMs - 40 } ?: 0L)
    }

    // ---- exact pictures while trimming

    class TrimView(val a: ImageBitmap?, val b: ImageBitmap?, val aName: String, val bName: String, val aTime: String, val bTime: String)
    /** A clip and a source time in it (ms). */
    class Shot(val clip: VideoClip, val ms: Long)

    var trimView by mutableStateOf<TrimView?>(null)
        private set
    private val frameReader by lazy { com.cineforge.app.engine.Bake.FrameReader(ctx) }
    private var trimWant: (() -> TrimView)? = null
    private var trimJob: Job? = null

    /** Shows the frames [a] and [b] side by side in the preview; only the newest request is decoded. */
    fun showTrim(a: Shot?, b: Shot?, aName: String, bName: String) {
        fun pic(s: Shot?): ImageBitmap? = s?.takeIf { !it.clip.gap }?.let { q ->
            val copy = com.cineforge.app.engine.Proxies.ready(ctx, q.clip)
            frameReader.at(copy?.let { Uri.fromFile(it).toString() } ?: q.clip.uri, q.clip.isImage, q.ms, 720)?.asImageBitmap()
        }
        fun time(s: Shot?) = s?.takeIf { !it.clip.isImage }?.let { q -> "%02d:%02d.%03d".format(q.ms / 60000, q.ms / 1000 % 60, q.ms % 1000) } ?: ""
        trimWant = { TrimView(pic(a), pic(b), aName, bName, time(a), time(b)) }
        if (trimJob?.isActive == true) return
        trimJob = viewModelScope.launch {
            while (true) {
                val w = trimWant ?: break
                trimWant = null
                val v = withContext(Dispatchers.IO) { w() }
                if (draft == null && trimWant == null) break
                trimView = v
            }
        }
    }

    fun endTrim() { trimWant = null; trimView = null }

    // ---- adjustment layers, detached sound

    /** An adjustment layer over the shot at the playhead: its grade changes everything below it. */
    fun addAdjustLayer() {
        val p = project ?: return
        val i = p.clipIndexAt(positionMs); if (i < 0) { message = "Add a clip first."; return }
        val at = p.clipStartMs(i); val len = p.clips[i].lengthMs
        val c = VideoClip(uri = gapUri, name = "Adjustment", sourceDurationMs = MediaProbe.IMAGE_MAX_MS, endMs = len, isImage = true, hasAudio = false, volume = 0f, grade = GradeParams())
        commit(p.copy(overlays = p.overlays + OverlayClip(clip = c, offsetMs = at, layer = TimelineOps.freeLayer(p, at, len), adjust = true)))
        selection = Selection.Clip(c.id)
        note("Adjustment layer added over this shot. Anything you change under Colour or Look now affects everything below it. Drag its edges to cover more.")
    }

    /** The clip's own sound on a track of its own. It stays in sync until you move it. */
    fun detachSound() {
        val p = project ?: return
        val c = (selection as? Selection.Clip)?.let { s -> p.clips.firstOrNull { it.id == s.id } } ?: return
        if (c.isImage || !c.hasAudio) { note("This clip has no sound."); return }
        if (c.volume <= 0.001f) { note("This clip's sound is already off or detached."); return }
        if (abs(c.speed - 1f) > 0.001f || c.hasRamp) { message = "Detach the sound before changing the speed: sound on its own track plays at normal speed."; return }
        p.audio.firstOrNull { it.link == c.id }?.let { selection = Selection.Audio(it.id); return }
        val (next, a) = TimelineOps.detached(p, c, split = false) ?: return
        commit(next)
        loadWave(a)
        selection = Selection.Audio(a.id)
    }

    /** A point on the selected sound's volume line at the playhead (drag it on the timeline). */
    fun addVolumePoint() {
        val p = project ?: return; val a = selectedAudio ?: return
        val t = positionMs - a.offsetMs + a.startMs
        if (t < a.startMs || t > a.endMs) { note("Put the playhead over this sound first."); return }
        if (a.env.any { abs(it.t - t) < 30 }) { note("There's a point here already. Drag it up or down on the timeline."); return }
        applyEdit(p.copy(audio = p.audio.map { if (it.id == a.id) it.copy(env = (it.env + com.cineforge.app.model.VolPoint(t, a.dbAt(t))).sortedBy { q -> q.t }) else it }))
    }
    fun clearVolumeLine() { val p = project ?: return; val a = selectedAudio ?: return; applyEdit(p.copy(audio = p.audio.map { if (it.id == a.id) it.copy(env = emptyList()) else it })) }

    /** Sound of the cut before [clipId]: 0 straight, 1 J cut (the next shot is heard first), 2 L cut (the last one runs on), by [ms]. */
    fun setCutSound(clipId: String, mode: Int, ms: Long, preview: Boolean = true) {
        val p = project ?: return
        val i = p.clips.indexOfFirst { it.id == clipId }; if (i < 1) return
        val next = TimelineOps.setCutSound(p, clipId, mode, ms)
        if (next == null) {
            val c = if (mode == 1) p.clips[i] else p.clips[i - 1]
            message = if (!c.hasAudio || c.isImage) "That shot has no sound." else if (abs(c.speed - 1f) > 0.001f || c.hasRamp) "Works on shots at normal speed."
                else if (mode == 1) "The next shot has nothing before its first frame. Trim its start a little, then there's sound to bring in early."
                else "The shot before has nothing after its last frame. Trim its end a little, then there's sound to run on."
            return
        }
        commit(next); next.audio.forEach { loadWave(it) }
        selection = Selection.Cut(clipId)
        if (preview) playFrom((p.clipStartMs(i) - 1800L).coerceAtLeast(0L))
    }

    /** Waveform under a main clip. */
    private fun loadClipWave(c: VideoClip) { if (!c.isImage && c.hasAudio && c.sourceDurationMs < 30 * 60_000L) loadWave(AudioClip(uri = c.uri, sourceDurationMs = c.sourceDurationMs)) }

    // ---- compound clips and reverse (rendered in the background)

    /** "Making the compound clip… 40%" while something is rendered; the editor waits. */
    var bakeBusy by mutableStateOf<String?>(null)
        private set
    private var bakeJob: Job? = null
    fun cancelBake() { bakeJob?.cancel() }
    /** Tests: short side of rendered pieces (0 = as good as the originals). */
    var testBakeShort = 0

    private fun bake(what: String, block: suspend () -> Unit) {
        if (bakeJob?.isActive == true || exporting) { message = "Wait until the current render is finished."; return }
        pause(); bakeBusy = "$what…"
        bakeJob = viewModelScope.launch {
            try { releasePreview(); block() }
            catch (e: kotlinx.coroutines.CancellationException) { note("Stopped."); throw e }
            catch (e: Throwable) { CrashLog.error("bake", e); message = "$what didn't work: ${e.message ?: e.javaClass.simpleName}" }
            finally { bakeBusy = null; restorePreview() }
        }
    }

    /** Renders what's inside a compound clip (once per version of it) and returns the file. */
    private suspend fun bakeCompound(inner: Project, what: String): File {
        val out = com.cineforge.app.engine.Bake.compoundFile(ctx, inner)
        if (out.exists() && out.length() > 1024) return out
        val real = TimelineOps.effective(inner)
        // Its trackers and stabilisation may still be loading.
        syncHolder(real)
        for (i in 0 until 60) { if (trackLoading.isEmpty() && stabPending.isEmpty()) break; delay(100) }
        makeMemories({ real }) { bakeBusy = it }
        syncHolder(real)
        val snap = holder.snapshot()
        project?.let { syncHolder(it) }
        snap.hdrWhite = com.cineforge.app.engine.HdrColor.white(real.clips.firstOrNull { it.isHdr }?.colorTransfer)
        val short = if (testBakeShort > 0) testBakeShort else real.clips.filterNot { it.gap }.maxOfOrNull { minOf(it.width, it.height) }?.coerceIn(1080, 2160)?.let { it / 2 * 2 } ?: 1080
        val mode = CompositionFactory.hdrMode(real, keepHdr = true)
        suspend fun go(deep: Boolean) {
            val comp = CompositionFactory.build(real, snap, short, mode, deep = deep) ?: error("nothing in it")
            com.cineforge.app.engine.Bake.render(ctx, comp, out, com.cineforge.app.engine.Bake.bitrate(short), intra = false) { bakeBusy = "$what… $it%" }
        }
        try { go(true) } catch (e: ExportException) { CrashLog.error("bake", e); go(false) }
        return out
    }

    private suspend fun compoundClip(inner: Project, f: File): VideoClip {
        val u = Uri.fromFile(f)
        val i = withContext(Dispatchers.IO) { MediaProbe.probe(ctx, u) } ?: error("the rendered file can't be read")
        return VideoClip(uri = u.toString(), name = inner.name, sourceDurationMs = i.durationMs, endMs = minOf(i.durationMs, inner.totalMs()), width = i.width, height = i.height,
            colorTransfer = i.colorTransfer, fps = i.fps, hasAudio = i.hasAudio, grade = GradeParams(), nest = inner.id)
    }

    /** The ticked clips (or the selected one) with everything standing over them become one clip. */
    fun makeCompound() {
        val p = project ?: return
        val ids = picked.ifEmpty { setOfNotNull((selection as? Selection.Clip)?.id) }
        val (inner, at, taken) = TimelineOps.compound(p, ids, "Compound ${p.nested.size + 1}") ?: run { note("Tick at least one clip of the main track."); return }
        bake("Making the compound clip") {
            val c = compoundClip(inner, bakeCompound(inner, "Making the compound clip"))
            val cur = project ?: return@bake
            stopPicking()
            commit(TimelineOps.insertCompound(cur, inner, at, taken, c))
            selection = Selection.Clip(c.id)
            loadThumbs(c); loadClipWave(c)
            note("Compound clip made. “Open” edits what's inside; “Break apart” puts the pieces back.")
        }
    }

    fun breakApart() {
        val p = project ?: return
        val c = selectedClip ?: return
        commit(TimelineOps.uncompound(p, c.id) ?: return)
        selection = Selection.None
    }

    private class Level(val p: Project, val undo: List<Project>, val redo: List<Project>, val at: Long)
    private var outer by mutableStateOf<List<Level>>(emptyList())
    /** Name of the film around the compound clip being edited, else null. */
    val insideOf: String? get() = outer.lastOrNull()?.p?.name

    /** The whole film as saved: the compound clip being edited put back into it. */
    private fun rooted(p: Project): Project {
        var q = p
        for (l in outer.reversed()) q = l.p.copy(nested = l.p.nested.map { if (it.id == q.id) q else it }, updatedAt = System.currentTimeMillis())
        return q
    }

    /** Edits what's inside the selected compound clip. */
    fun openCompound() {
        val p = project ?: return
        val inner = p.nested.firstOrNull { it.id == selectedClip?.nest } ?: return
        saveBlocking(); pause()
        val at = positionMs
        outer = outer + Level(p, undoStack.toList(), redoStack.toList(), at)
        viewModelScope.launch { open(inner, inside = true) }
    }

    private fun leaveCompound() {
        val inner = project ?: return
        saveBlocking(); pause()
        val l = outer.last()
        outer = outer.dropLast(1)
        val before = l.p.nested.firstOrNull { it.id == inner.id }
        val changed = before != null && com.cineforge.app.engine.Bake.compoundFile(ctx, before) != com.cineforge.app.engine.Bake.compoundFile(ctx, inner)
        // Emptied out: the compound clip goes too.
        val back = if (inner.clips.isEmpty()) l.p.copy(clips = l.p.clips.filterNot { it.nest == inner.id }, nested = l.p.nested.filterNot { it.id == inner.id })
            else l.p.copy(nested = l.p.nested.map { if (it.id == inner.id) inner else it })
        viewModelScope.launch {
            open(back, inside = outer.isNotEmpty())
            undoStack.addAll(if (changed) l.undo + l.p else l.undo)
            if (!changed) redoStack.addAll(l.redo)
            updateUndoFlags()
            if (compositionSet) seek(l.at) else positionMs = l.at
        }
    }

    /** Compound clips whose insides changed (or whose file is gone) are rendered again. */
    private fun refreshCompounds() {
        val p = project ?: return
        fun stale(c: VideoClip): Project? = p.nested.firstOrNull { it.id == c.nest }?.takeIf { inner ->
            val f = com.cineforge.app.engine.Bake.compoundFile(ctx, inner)
            c.uri != Uri.fromFile(f).toString() || !f.exists()
        }
        val todo = (p.clips + p.overlays.map { it.clip }).mapNotNull { stale(it) }.distinctBy { it.id }
        if (todo.isEmpty()) return
        bake("Updating compound clips") {
            for (inner in todo) {
                val n = compoundClip(inner, bakeCompound(inner, "Updating ${inner.name}"))
                fun fresh(c: VideoClip) = if (c.nest != inner.id) c else c.copy(uri = n.uri, name = n.name, sourceDurationMs = n.sourceDurationMs, width = n.width, height = n.height, colorTransfer = n.colorTransfer, fps = n.fps, hasAudio = n.hasAudio,
                    startMs = c.startMs.coerceAtMost(maxOf(0L, n.endMs - TimelineOps.MIN_MS)), endMs = if (c.endMs >= c.sourceDurationMs - 60) n.endMs else c.endMs.coerceAtMost(n.endMs))
                val cur = project ?: return@bake
                missingUris = missingUris - n.uri
                commit(cur.copy(clips = cur.clips.map(::fresh), overlays = cur.overlays.map { it.copy(clip = fresh(it.clip)) }), undoable = false)
                loadThumbs(n); loadClipWave(n)
            }
        }
    }

    /** [t] played from its end at [endUs]: the easing out of a key becomes, mirrored, the easing out of the one after it. */
    private fun backwards(t: com.cineforge.app.engine.KeyTrack, endUs: Long): com.cineforge.app.engine.KeyTrack {
        val E = com.cineforge.app.engine.Ease
        val n = t.keys.size
        return t.copy(keys = List(n) { j ->
            val k = t.keys[n - 1 - j]; val from = t.keys[(n - 2 - j).coerceAtLeast(0)]
            k.copy(tUs = (endUs - k.tUs).coerceAtLeast(0L), ease = when (from.ease) { E.IN -> E.OUT; E.OUT -> E.IN; else -> from.ease },
                x1 = 1f - from.x2, y1 = 1f - from.y2, x2 = 1f - from.x1, y2 = 1f - from.y1)
        }.distinctBy { it.tUs })
    }

    /** Plays the selected clip backwards (picture; its sound goes off). */
    fun reverseSelected() {
        val c = selectedClip ?: return
        if (c.isImage) { note("A photo looks the same backwards."); return }
        bake("Reversing the clip") {
            val out = File(com.cineforge.app.engine.Bake.dir(ctx), "r_${newId()}.mp4")
            com.cineforge.app.engine.Bake.reverse(ctx, c, out) { bakeBusy = "Reversing the clip… $it%" }
            val u = Uri.fromFile(out)
            val i = withContext(Dispatchers.IO) { MediaProbe.probe(ctx, u) } ?: error("the reversed file can't be read")
            val cur = project ?: return@bake
            // Keyframes run backwards with the picture; things tracked on the old frames start fresh.
            val lost = c.stab?.active == true || c.maskTracks.isNotEmpty() || c.powers != null || c.grade?.masks?.any { it.track != null } == true
            commit(cur.mapClip(c.id) { cl -> cl.copy(uri = u.toString(), name = cl.name.removeSuffix(" (reversed)") + " (reversed)", startMs = 0L, endMs = i.durationMs, sourceDurationMs = i.durationMs,
                width = i.width, height = i.height, colorTransfer = i.colorTransfer, fps = i.fps, hasAudio = false, volume = 0f, nest = null, stab = null, maskTracks = emptyList(), powers = null,
                grade = cl.grade?.let { g -> g.copy(masks = g.masks.map { it.copy(track = null) }) },
                keyframes = cl.keyframes.map { backwards(it, cl.endMs * 1000L) }) })
            project?.findClip(c.id)?.let { loadThumbs(it) }
            note("The clip now plays backwards, without sound." + if (lost) " Stabilizing, tracking and powers need to be set again on it." else "")
        }
    }

    // ---------------------------------------------------------------- test hooks (instrumented tests)
    fun testSetPosition(ms: Long) { positionMs = ms }
    fun testHolder() = holder.snapshot()
    fun testClearMessage() { message = null }
    fun testReleasePreview() = releasePreview()
    fun testRestorePreview() = restorePreview()
    /** The export composition of the current project, as Export builds it (SDR, [shortSide]). */
    fun testComposition(shortSide: Int = 360, deep: Boolean = false): Composition? {
        val p = project ?: return null
        return CompositionFactory.build(playable(p), holder.snapshot(), shortSide, CompositionFactory.hdrMode(playable(p), false), deep = deep)
    }

    @Volatile private var releasing = false
    @Volatile private var settingComposition = false
    @Volatile private var errorDuringRebuild = false
}
