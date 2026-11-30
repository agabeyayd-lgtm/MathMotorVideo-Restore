package com.mathmotor.video

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.MultipleInputVideoGraph
import androidx.media3.effect.Presentation
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.inspector.frame.FrameExtractor
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

@OptIn(UnstableApi::class)
class VideoEditorActivity : Activity() {
    /** Shared hit-testing policy for every editor interaction surface. */
    private object TouchPriority {
        const val PASSIVE_PREVIEW_DP = 4
        const val ACTIVE_CANVAS_GESTURE_DP = 16
        const val SELECTION_CHROME_DP = 20
        const val TIMELINE_EDGE_HANDLE_DP = 12
        const val TIMELINE_EDGE_TARGET_DP = 48
    }

    private data class Clip(
        val uri: Uri,
        val title: String,
        val durationMs: Long,
        var startMs: Long = 0L,
        var endMs: Long = durationMs,
        var timelineStartMs: Long = 0L,
        var transformScale: Float = 1f,
        var transformRotationDegrees: Float = 0f,
        var transformTranslateX: Float = 0f,
        var transformTranslateY: Float = 0f,
        var frameRate: Double? = null,
        var coverTimeMs: Long? = null,
        var coverImagePath: String? = null,
        var speed: Float = 1f
    )

    private data class OverlayClip(
        val id: Long,
        val uri: Uri,
        val title: String,
        val isImage: Boolean,
        val sourceDurationMs: Long,
        var sourceStartMs: Long = 0L,
        var timelineStartMs: Long = 0L,
        var durationMs: Long = sourceDurationMs,
        var scale: Float = 0.35f,
        var xFraction: Float = 0.78f,
        var yFraction: Float = 0.22f,
        var rotationDegrees: Float = 0f,
        var opacity: Float = 1f,
        var aspectRatio: Float = 1f,
        val keyframes: MutableList<OverlayTransformKeyframe> = mutableListOf()
    )

    private data class ProjectEditSnapshot(
        val clips: List<Clip>,
        val overlays: List<OverlayClip>,
        val textLayers: List<TextLayer>,
        val selectedClipIndex: Int,
        val selectedOverlayId: Long?,
        val selectedTextLayerId: Long?,
        val clipHandlesVisible: Boolean,
        val timelinePlayheadMs: Long,
        val timelinePxPerSec: Float,
        val previewSingleClip: Boolean,
        val canvasPreset: VideoCanvasPreset,
        val timelineLaneOrder: List<String>,
        val nextOverlayId: Long,
        val nextTextLayerId: Long,
        val musicUri: Uri?,
        val musicTitle: String?,
        val musicSourceDurationMs: Long,
        val musicSourceStartMs: Long,
        val musicSourceEndMs: Long,
        val musicStartMs: Long,
        val musicDurationMs: Long,
        val soundUri: Uri?,
        val soundTitle: String?,
        val soundSourceDurationMs: Long,
        val soundSourceStartMs: Long,
        val soundDurationMs: Long,
        val soundStartMs: Long,
        val sourceAudioVolume: Int,
        val musicVolume: Int,
        val soundVolume: Int,
        val keepSourceAudio: Boolean,
        val videoFilterPreset: VideoFilterPreset,
        val filterBrightness: Int,
        val filterContrast: Int,
        val filterSaturation: Int,
        val filterHue: Int
    )

    private val clips = mutableListOf<Clip>()
    private val overlayClips = mutableListOf<OverlayClip>()
    private var nextOverlayId = 1L
    private var selectedOverlayId: Long? = null
    private var overlayCompositionRefreshGeneration = 0L
    private var lastOverlayCompositionRefreshUptimeMs = 0L
    private var draftId: String? = null
    private val undoProjectHistory = mutableListOf<ProjectEditSnapshot>()
    private val redoProjectHistory = mutableListOf<ProjectEditSnapshot>()
    private var activeProjectHistorySnapshot: ProjectEditSnapshot? = null
    private var activeTextHistorySnapshot: ProjectEditSnapshot? = null
    private var undoProjectButton: Button? = null
    private var redoProjectButton: Button? = null
    private var selectedClipIndex = -1
    // Timeline trim chrome is shown only after an explicit clip selection tap.
    private var clipHandlesVisible = false
    private var musicUri: Uri? = null
    private var musicTitle: String? = null
    private var musicSourceDurationMs: Long = 0L
    private var musicSourceStartMs: Long = 0L
    private var musicSourceEndMs: Long = 0L
    private lateinit var musicSourceRangeLabel: TextView
    private lateinit var musicSourceStartSeek: SeekBar
    private lateinit var musicSourceEndSeek: SeekBar
    private var musicStartMs: Long = 0L
    private var musicDurationMs: Long = 0L
    private var soundUri: Uri? = null
    private var soundTitle: String? = null
    private var soundSourceDurationMs: Long = 0L
    private var soundSourceStartMs: Long = 0L
    private var soundDurationMs: Long = 0L
    private var soundStartMs: Long = 0L
    private var textStartMs: Long = 0L
    private var textEndMs: Long = 0L
    private var textTimingCustomized = false
    private var sourceAudioVolume = 100
    private var musicVolume = 45
    private var soundVolume = 100
    private var textPosition = TextPosition.BOTTOM
    private var textSizeSp = 24
    private var textColorPreset = TextColorPreset.WHITE
    private var textBold = true
    private var textFontPreset = TextFontPreset.SYSTEM
    private var textBackgroundEnabled = false
    private var textAnimationPreset = TextAnimationPreset.NONE
    private var textAnimationDurationMs = 350L
    private lateinit var textAnimationGroup: android.widget.RadioGroup
    private lateinit var textAnimationDurationLabel: TextView
    private lateinit var textAnimationDurationSeek: SeekBar
    private lateinit var textColorGroup: android.widget.RadioGroup
    private lateinit var textBoldCheck: CheckBox
    private lateinit var textFontGroup: android.widget.RadioGroup
    private lateinit var textBackgroundCheck: CheckBox
    private lateinit var textOverlayEditToggle: Button
    private enum class TextPosition { TOP, CENTER, BOTTOM }
    private enum class TextLayerKind { TEXT, STICKER }
    private fun defaultTextYFraction(position: TextPosition): Float = when (position) {
        TextPosition.TOP -> 0.16f
        TextPosition.CENTER -> 0.50f
        TextPosition.BOTTOM -> 0.84f
    }
    private enum class TextColorPreset(val colorInt: Int) {
        WHITE(Color.WHITE),
        YELLOW(Color.rgb(255, 221, 74)),
        CYAN(Color.rgb(65, 224, 255)),
        RED(Color.rgb(255, 90, 105)),
        GREEN(Color.rgb(103, 245, 154))
    }
    private enum class TextFontPreset(val familyName: String, val title: String) {
        SYSTEM("sans-serif", "Sistem"),
        SERIF("serif", "Serif"),
        MONOSPACE("monospace", "Daktilo")
    }

    private data class TextLayer(
        val id: Long,
        var text: String,
        var startMs: Long,
        var endMs: Long,
        var timingCustomized: Boolean,
        var position: TextPosition,
        var sizeSp: Int,
        var colorPreset: TextColorPreset,
        var isBold: Boolean,
        var xFraction: Float = 0.5f,
        var yFraction: Float = 0.84f,
        var rotationDegrees: Float = 0f,
        var kind: TextLayerKind = TextLayerKind.TEXT,
        var animationPreset: TextAnimationPreset = TextAnimationPreset.NONE,
        var animationDurationMs: Long = 350L,
        var fontPreset: TextFontPreset = TextFontPreset.SYSTEM,
        var backgroundEnabled: Boolean = false
    )

    private val textLayers = mutableListOf<TextLayer>()
    private var selectedTextLayerId: Long? = null
    private var nextTextLayerId = 1L
    private var loadingTextLayerControls = false
    private var activePreviewTextLayers: List<TextLayer> = emptyList()
    private val previewTextOverlays = mutableListOf<TextView>()
    private lateinit var textLayerList: LinearLayout
    private var player: ExoPlayer? = null
    private var timelineCompositionPlayer: CompositionPlayer? = null
    // A freshly prepared CompositionPlayer has no seekable periods until STATE_READY.
    private var pendingTimelineCompositionSeekMs: Long? = null
    private var pendingTimelineCompositionResumeAfterSeek = false
    private var musicPreviewPlayer: ExoPlayer? = null
    private var soundPreviewPlayer: ExoPlayer? = null
    private var musicPreviewUri: Uri? = null
    private var soundPreviewUri: Uri? = null
    private lateinit var playerView: PlayerView
    private lateinit var previewFrame: FrameLayout
    // The inner frame is the actual project canvas; the outer previewFrame is only the dark work stage.
    private lateinit var previewCanvas: FrameLayout
    private lateinit var previewCanvasOutline: View
    private var lastPreviewCanvasMetrics: String? = null
    // Keep the actual project canvas at its normal measured size while tools
    // and the IME are open. Only surrounding controls may collapse or scroll.
    private var referencePreviewCanvasWidth = 0
    private var referencePreviewCanvasHeight = 0
    private var referencePreviewStageHeightPx = 0
    private lateinit var previewFrameOverlay: ImageView
    // Paused editing uses decoded stills for the base clip and each active overlay.
    // CompositionPlayer remains the playback/export renderer.
    private lateinit var pausedOverlayPreviewContainer: FrameLayout
    private val pausedOverlayPreviewViews = linkedMapOf<Long, ImageView>()
    private val pausedOverlayPreviewBitmaps = mutableMapOf<Long, Bitmap>()
    private val pausedOverlayPreviewBitmapKeys = mutableMapOf<Long, String>()
    private val pausedOverlayPreviewPendingKeys = mutableMapOf<Long, String>()
    // Keep only the newest queued still for each overlay; obsolete overlay decodes
    // must not occupy the filmstrip workers or accumulate during a long scrub.
    private val pausedOverlayPreviewTasks = mutableMapOf<Long, TimelineThumbnailTask>()
    private val previewFrameRequestGeneration = java.util.concurrent.atomic.AtomicLong()
    private var pendingPreviewFrameTask: TimelineThumbnailTask? = null
    // Coalesce rapid paused-playhead updates before entering the non-interruptible
    // MediaMetadataRetriever call. The newest scrub position wins the short window.
    private var pendingPreviewFrameDispatch: Runnable? = null
    private val previewScrubDebounceMs = 48L
    private var previewFrameBitmap: Bitmap? = null
    private var previewFrameCacheKey: String? = null
    // The first still decode for each URI pays MediaMetadataRetriever's cold-open cost.
    // Track it separately from warmed interactive seeks; the prepared video surface
    // remains visible while this one-time bootstrap frame is decoded.
    private val previewDecoderBootstrapSources = mutableSetOf<String>()
    // A newly prepared CompositionPlayer must reach READY before its first still
    // decode. Otherwise layout callbacks can start multiple cold MMR opens that
    // are immediately superseded but cannot be interrupted.
    private var awaitingInitialPreviewBootstrap = false
    private lateinit var previewFocusButton: Button
    private lateinit var playbackLeft: LinearLayout
    private lateinit var timelineRulerHeader: LinearLayout
    private lateinit var centeredPlaybackRow: FrameLayout
    private lateinit var fullscreenPlaybackOverlay: FrameLayout
    private var previewStageHeightDp = 340
    private var previewDefaultStageHeightDp = 340
    private var previewHeightAutoSized = false
    private var compactEditorLayout = false
    private var previewFocusMode = false
    private val previewFocusOriginalVisibility = linkedMapOf<View, Int>()
    private lateinit var previewTextOverlay: TextView
    private lateinit var textSelectionFrame: FrameLayout
    private lateinit var clipTransformTouchOverlay: View
    private lateinit var clipSelectionFrame: View
    private lateinit var overlayTransformTouchOverlay: View
    private lateinit var overlaySelectionFrame: FrameLayout
    private val overlaySelectionHandles = mutableListOf<View>()
    private lateinit var previewEmptyState: LinearLayout
    private lateinit var timelineTracks: LinearLayout
    private lateinit var timelineTracksFrame: FrameLayout
    private lateinit var timelineSharedScrollView: android.widget.HorizontalScrollView
    private lateinit var timelinePlayheadLine: View
    private val timelineScrollViews = mutableListOf<android.widget.HorizontalScrollView>()
    // Order of the independently movable timeline strips, persisted with the project.
    private val timelineLaneOrder = mutableListOf<String>()
    private var syncingTimelineScroll = false
    private var autoScrollingTimeline = false
    // Playback scroll is sampled exactly at the player clock and visually followed per display frame.
    private var timelinePlaybackFrameSyncRunning = false
    private var timelineHorizontalScrollX = 0
    private var pendingTimelineScrollX: Int? = null
    // Capture the complete finger trajectory at Activity dispatch level. The
    // filmstrip child receives DOWN first and the HorizontalScrollView only
    // takes ownership after touch slop, so its own velocity tracker can miss
    // the beginning of the gesture and release with zero fling velocity.
    private var timelineFlingVelocityTracker: android.view.VelocityTracker? = null
    private var timelineFlingGestureStartScrollX = 0
    private var timelineFlingGestureIntercepted = false
    // Keep a short raw-coordinate window as a fallback when VelocityTracker
    // returns zero for a fast intercepted child-to-parent gesture.
    private val timelineFlingRawSamples = mutableListOf<Pair<Long, Float>>()
    // Single authoritative timeline scale in physical pixels per second.
    private var timelinePxPerSec = 0f
    private var timelineScaleGestureActive = false
    // Once a second finger starts a pinch inside the timeline, cancel the
    // one-finger child gesture and keep the Activity as the sole touch target.
    private var timelinePinchGestureCaptured = false
    private var timelineScaleAnchorTimeMs = 0L
    private var timelineScaleAnchorViewportX = 0f
    private var timelinePinchStartViewportX = 0f
    private var timelinePinchStartContentX = 0f
    private var timelinePinchBasePxPerSecond = 0f
    private var timelinePinchPreviewRatio = 1f
    // Keep one Activity-level detector so a second finger can cancel an active
    // clip/trim child gesture before taking ownership of the complete pinch.
    private val timelineScaleGestureDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                val lane = timelineScrollViews.firstOrNull() ?: return false
                if (lane.width <= 0 || !isWindowPointInsideTimeline(detector.focusX, detector.focusY)) return false
                // Freeze playback before the lane is visually transformed; otherwise
                // periodic player sync could scroll against the active pinch.
                pauseActivePreview()
                val location = IntArray(2)
                lane.getLocationInWindow(location)
                timelineScaleAnchorViewportX = detector.focusX - location[0]
                timelineScaleAnchorTimeMs = TimelineScaleMath.timeAtViewportX(
                    lane.scrollX,
                    timelineScaleAnchorViewportX,
                    timelineOriginSpacerWidth(lane).toFloat(),
                    timelinePixelsPerSecond()
                ).coerceIn(0L, totalOutputDurationMs())
                timelinePinchStartViewportX = timelineScaleAnchorViewportX
                timelinePinchStartContentX = lane.scrollX + timelinePinchStartViewportX
                timelinePinchBasePxPerSecond = timelinePixelsPerSecond()
                timelinePinchPreviewRatio = 1f
                timelineGridMotionGeneration.incrementAndGet()
                timelineGridExactTasksToCancel()
                timelineHandler.removeCallbacks(timelineGridIdleExactPass)
                timelineScaleGestureActive = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!timelineScaleGestureActive) return false
                val lane = timelineScrollViews.firstOrNull() ?: return false
                val location = IntArray(2)
                lane.getLocationInWindow(location)
                timelineScaleAnchorViewportX = detector.focusX - location[0]

                val nextPxPerSecond = (
                    timelinePinchBasePxPerSecond *
                        timelinePinchPreviewRatio *
                        detector.scaleFactor
                    ).coerceIn(dp(11).toFloat(), dp(720).toFloat())
                timelinePinchPreviewRatio =
                    (nextPxPerSecond / timelinePinchBasePxPerSecond.coerceAtLeast(1f))
                        .coerceIn(
                            dp(11).toFloat() / timelinePinchBasePxPerSecond.coerceAtLeast(1f),
                            dp(720).toFloat() / timelinePinchBasePxPerSecond.coerceAtLeast(1f)
                        )

                // Preview the zoom with a view transform instead of rebuilding every
                // lane on every MotionEvent. The focal timestamp stays under the
                // moving two-finger midpoint; the actual pixel scale is committed once.
                val translationX = timelineScaleAnchorViewportX - timelinePinchStartViewportX
                timelineScrollViews.toList().forEach { laneScroll ->
                    val content = laneScroll.getChildAt(0) ?: return@forEach
                    content.pivotX = timelinePinchStartContentX
                    content.pivotY = content.height / 2f
                    content.scaleX = timelinePinchPreviewRatio
                    content.translationX = translationX
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                finishTimelinePinch()
            }
        })
    }
    private var deferTimelineRefresh = false
    private val timelineThumbnailCache = object : android.util.LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private data class TimelineGridTarget(
        val uri: Uri,
        val sourceGeneration: Long,
        val timestampMs: Long,
        val priorityDistanceMs: Long,
        val cellStartMs: Long,
        val cellEndMs: Long,
        val target: WeakReference<ImageView>,
        val requestedAtUptimeMs: Long,
        @Volatile var paintedTimestampMs: Long? = null,
        @Volatile var diskLookupFinished: Boolean = false,
        @Volatile var gridReady: Boolean = false,
        @Volatile var exactRequested: Boolean = false
    )

    private data class TimelineGridGenerationState(
        val uri: Uri,
        val sourceKey: String,
        val sourceGeneration: Long,
        val durationMs: Long,
        val frames: List<TimelineFrameGridPlanner.FrameRequest>,
        val decodeWidthPx: Int,
        val decodeHeightPx: Int,
        val startedAtUptimeMs: Long,
        @Volatile var diskSourceKey: String? = null,
        var nextIndex: Int = 0,
        var persistedFrames: Int = 0,
        var failedFrames: Int = 0
    )

    private val timelineFrameGridStates =
        java.util.concurrent.ConcurrentHashMap<String, TimelineGridGenerationState>()
    private val completedTimelineFrameGridSources =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingTimelineGridTargets =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<TimelineGridTarget>>()
    private val pendingTimelineGridExactTasks =
        java.util.concurrent.ConcurrentHashMap.newKeySet<TimelineThumbnailTask>()
    private val timelineGridMotionGeneration = java.util.concurrent.atomic.AtomicLong()
    private val timelineGridIdleExactPass = Runnable { runTimelineGridIdleExactPass() }

    // Keep low-resolution filmstrip frames on disk across Activity recreation and
    // app restarts. The in-memory LruCache remains the fastest first-level cache.
    private val timelineThumbnailDiskCache by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TimelineThumbnailDiskCache(java.io.File(filesDir, "timeline-thumbnails"))
    }
    // JPEG persistence must never sit on the critical path between frame decode
    // and painting a visible filmstrip cell. Copy the tiny fitted bitmap and let
    // a background writer persist it after the UI callback has been posted.
    private val timelineThumbnailDiskWriter =
        java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "timeline-thumbnail-cache-writer")
        }
    // Provider-generated poster appears only in the first cell while its exact frame is decoding.
    private val timelinePosterCache = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    // The left cover tile is an independent still-image surface. Keep its cache
    // separate from the scrolling filmstrip so tile rebuilds never re-request strip cells.
    private val coverThumbnailCache = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val pendingCoverThumbnailTargets = mutableMapOf<String, MutableList<WeakReference<ImageView>>>()
    private var coverThumbnailRequestSequence = 0L
    // Every non-interactive still decode shares the single background-priority
    // filmstrip worker. Keeping cover, poster, overlay, and timeline thumbnails
    // in one queue prevents multiple MediaMetadataRetriever instances from
    // competing with the reserved exact playhead decoder for codec/CPU time.
    // The playhead remains on previewFrameExecutor with normal thread priority.
    private val coverThumbnailExecutor: java.util.concurrent.ThreadPoolExecutor
        get() = timelineThumbnailExecutor
    private val audioWaveformCache = object : android.util.LruCache<String, FloatArray>(256 * 1024) {
        override fun sizeOf(key: String, value: FloatArray): Int = value.size * 4
    }
    private val pendingAudioWaveforms = mutableMapOf<String, MutableList<WeakReference<AudioWaveformView>>>()
    private val audioWaveformExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "audio-waveform-decoder")
    }
    private val pendingTimelinePosterTargets = mutableMapOf<String, MutableList<WeakReference<ImageView>>>()
    private val pendingTimelinePosterLoads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingTimelinePosterTasks =
        java.util.concurrent.ConcurrentHashMap<String, TimelineThumbnailTask>()
    private val pendingTimelineThumbnails = mutableMapOf<String, MutableList<WeakReference<ImageView>>>()
    private val pendingTimelineThumbnailGenerations = mutableMapOf<String, Long>()
    // Keep both queued and currently-running filmstrip tasks addressable by source.
    // Removing a clip must not leave its obsolete decoders occupying the shared pool.
    private val timelineThumbnailTasksBySource =
        java.util.concurrent.ConcurrentHashMap<String, MutableSet<TimelineThumbnailTask>>()
    private val timelineThumbnailSourceGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Stable across process restarts, but changes when the same URI's backing file changes.
    private val timelineThumbnailDiskSourceKeys = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pendingTimelinePosterGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Learned from the actual decoded frame, so imported and restored clips share
    // the same aspect-ratio-aware filmstrip path without blocking the UI for metadata.
    private val timelineVideoAspectRatios = java.util.concurrent.ConcurrentHashMap<String, Float>()
    // Metadata is immutable for a content URI during an editor session. Cache both
    // successful reads and failures so concurrent filmstrip workers never open/read
    // the same source metadata repeatedly before the first frame reaches the UI.
    // A non-positive value is the cached "unavailable" sentinel.
    private val timelineVideoAspectRatioMetadataCache = java.util.concurrent.ConcurrentHashMap<String, Float>()
    // Original display dimensions let the preview decoder avoid upscaling small
    // gallery clips to a fixed 1440px square just to draw them in a much smaller canvas.
    private val timelineVideoFrameDimensions = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()
    private fun timelineVideoAspectRatio(uri: Uri): Float =
        timelineVideoAspectRatios[uri.toString()] ?: TimelineThumbnailMath.DEFAULT_SOURCE_ASPECT_RATIO

    private fun timelineThumbnailSourceGeneration(uri: Uri): Long =
        timelineThumbnailSourceGenerations[uri.toString()] ?: 0L

    /**
     * Disk cache keys include source metadata so a file replaced in place cannot
     * accidentally reuse frames from its previous contents. The URI alone remains
     * the fallback for providers that expose no version metadata.
     */
    private fun timelineThumbnailDiskSourceKey(uri: Uri): String =
        timelineThumbnailDiskSourceKeys.computeIfAbsent(uri.toString()) {
            val fingerprint = when (uri.scheme) {
                "file" -> uri.path?.let(::File)?.takeIf { it.isFile }?.let { file ->
                    "size=${file.length()}|modified=${file.lastModified()}"
                }
                "content" -> runCatching {
                    contentResolver.query(
                        uri,
                        arrayOf(
                            android.provider.OpenableColumns.SIZE,
                            MediaStore.MediaColumns.DATE_MODIFIED
                        ),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        val modifiedIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        val size = sizeIndex.takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { cursor.getLong(it) }
                        val modified = modifiedIndex.takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { cursor.getLong(it) }
                        if (size == null && modified == null) null
                        else "size=${size ?: "na"}|modified=${modified ?: "na"}"
                    }
                }.getOrNull()
                else -> null
            }
            val durationMs = clips.firstOrNull { it.uri == uri }?.durationMs ?: 0L
            val versionParts = listOfNotNull(fingerprint?.takeIf { it.isNotBlank() }, "duration=" + durationMs)
            "$uri|source-version=" + versionParts.joinToString("|")
        }

    private fun trackTimelineThumbnailTask(sourceKey: String, task: TimelineThumbnailTask) {
        timelineThumbnailTasksBySource.computeIfAbsent(sourceKey) {
            java.util.concurrent.ConcurrentHashMap.newKeySet<TimelineThumbnailTask>()
        }.add(task)
    }

    private fun untrackTimelineThumbnailTask(sourceKey: String, task: TimelineThumbnailTask) {
        val tasks = timelineThumbnailTasksBySource[sourceKey] ?: return
        tasks.remove(task)
        if (tasks.isEmpty()) timelineThumbnailTasksBySource.remove(sourceKey, tasks)
    }

    /**
     * Invalidate every asynchronous frame request for a video that has left the
     * timeline. A worker may already be decoding, so generation checks also guard
     * its UI callback; clearing only the queue would not stop an active decoder
     * from repainting a detached/reused filmstrip target.
     */
    private fun invalidateTimelineThumbnailSource(uri: Uri, reason: String) {
        val sourceKey = uri.toString()
        val nextGeneration = timelineThumbnailSourceGeneration(uri) + 1L
        timelineThumbnailSourceGenerations[sourceKey] = nextGeneration
        // Signal active sequential sessions without releasing MediaCodec from the UI thread.
        timelineSequentialFilmstripDecoders.values
            .filter { it.first == uri }
            .forEach { it.second.markInvalidated() }
        timelineSequentialFilmstripFailures.entries
            .filter { it.value == uri }
            .forEach { timelineSequentialFilmstripFailures.remove(it.key, uri) }
        // Recompute mutable source metadata if this URI is imported again later.
        val obsoleteDiskSourceKey = timelineThumbnailDiskSourceKeys.remove(sourceKey)
        if (obsoleteDiskSourceKey != null) {
            runCatching {
                timelineThumbnailDiskWriter.execute {
                    timelineThumbnailDiskCache.deleteSource(obsoleteDiskSourceKey)
                    timelineThumbnailDiskCache.deleteSource(obsoleteDiskSourceKey + "|grid-v1")
                }
            }
        }
        completedTimelineFrameGridSources.remove(sourceKey)
        timelineFrameGridStates.remove(sourceKey)
        pendingTimelineGridTargets.remove(sourceKey)
        pendingTimelineGridExactTasks.toList().forEach { task ->
            if (task.sourceUriKey == sourceKey) {
                timelineThumbnailExecutor.remove(task)
                task.cancelForSourceInvalidation()
            }
        }
        // queue.removeIf() alone only removes work that has not started. The API-35
        // failure showed three decoders still running for a clip after it was removed;
        // a newly imported clip then waited behind frames that could never be displayed.
        val obsoleteTasks = timelineThumbnailTasksBySource.remove(sourceKey).orEmpty().toList()
        pendingTimelineGridExactTasks.toList().forEach { task ->
            if (task.sourceUriKey == sourceKey) {
                timelineThumbnailExecutor.remove(task)
                task.cancelForSourceInvalidation()
            }
        }
        obsoleteTasks.forEach { task ->
            timelineThumbnailExecutor.remove(task)
            task.cancelForSourceInvalidation()
        }
        timelineThumbnailExecutor.queue.removeIf { task ->
            (task as? TimelineThumbnailTask)?.sourceUriKey == sourceKey
        }
        timelineFrameDecoderExecutor.queue.removeIf { runnable ->
            val decodeTask = runnable as? TimelineThumbnailDecodeTask
            if (decodeTask?.sourceUriKey == sourceKey) {
                decodeTask.cancel(true)
                true
            } else {
                false
            }
        }
        // The provisional first-cell poster is also a decode task. Cancel it
        // with the rest of this URI so removed media cannot hold the secondary
        // still decoder while a newly imported source is waiting.
        pendingTimelinePosterTasks.remove(sourceKey)?.let { posterTask ->
            coverThumbnailExecutor.remove(posterTask)
            posterTask.cancelForSourceInvalidation()
        }
        if (obsoleteTasks.isNotEmpty() && (timelineSyncTestEnabled || timelineLifecycleDiagnosticsEnabled)) {
            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_SOURCE_TASKS_INVALIDATED uri=$sourceKey generation=$nextGeneration " +
                    "cancelled=${obsoleteTasks.size} activeWorkers=${timelineThumbnailExecutor.activeCount} " +
                    "queuedTasks=${timelineThumbnailExecutor.queue.size}"
            )
        }
        val prefix = "$sourceKey#"
        pendingTimelineThumbnails.keys.filter { it.startsWith(prefix) }.forEach { key ->
            pendingTimelineThumbnails.remove(key)
            pendingTimelineThumbnailGenerations.remove(key)
        }
        timelineThumbnailCache.snapshot().keys
            .filter { it.startsWith(prefix) }
            .forEach { timelineThumbnailCache.remove(it) }
        timelinePosterCache.remove(sourceKey)
        pendingTimelinePosterTargets.remove(sourceKey)
        pendingTimelinePosterLoads.remove(sourceKey)
        pendingTimelinePosterGenerations.remove(sourceKey)
        timelineVideoAspectRatios.remove(sourceKey)
        timelineVideoAspectRatioMetadataCache.remove(sourceKey)
        timelineVideoFrameDimensions.remove(sourceKey)
        timelineThumbnailSyncFrameFingerprints.remove(sourceKey)
        if (timelineSyncTestEnabled || timelineLifecycleDiagnosticsEnabled) {
            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_SOURCE_INVALIDATED uri=$sourceKey generation=$nextGeneration reason=$reason"
            )
        }
    }

    private class TimelineThumbnailTask(
        private val distanceFromPlayheadMs: Long,
        private val sequence: Long,
        val sourceUriKey: String? = null,
        val sourceGeneration: Long? = null,
        private val onFinished: (() -> Unit)? = null,
        private val onEnqueued: (() -> Unit)? = null,
        val taskPriority: Int = 1,
        private val afterRun: (() -> Unit)? = null,
        private val work: () -> Unit
    ) : Runnable, Comparable<TimelineThumbnailTask> {
        private val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        private val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile private var runningThread: Thread? = null

        override fun compareTo(other: TimelineThumbnailTask): Int {
            val classPriority = taskPriority.compareTo(other.taskPriority)
            if (classPriority != 0) return classPriority
            val distancePriority = distanceFromPlayheadMs.compareTo(other.distanceFromPlayheadMs)
            return if (distancePriority != 0) distancePriority else sequence.compareTo(other.sequence)
        }

        fun markEnqueued() {
            onEnqueued?.invoke()
        }

        fun isRunning(): Boolean = runningThread != null

        fun cancelForSupersededRequest() {
            cancelled.set(true)
            runningThread?.interrupt()
            finishOnce()
        }

        fun cancelForSourceInvalidation() = cancelForSupersededRequest()

        fun isCancelled(): Boolean = cancelled.get()

        private fun finishOnce() {
            if (finished.compareAndSet(false, true)) onFinished?.invoke()
        }

        override fun run() {
            if (cancelled.get()) {
                finishOnce()
                return
            }
            runningThread = Thread.currentThread()
            try {
                if (!cancelled.get()) work()
            } finally {
                runningThread = null
                // Do not let cancellation's interrupt flag poison the next pooled task.
                if (cancelled.get()) Thread.interrupted()
                finishOnce()
                afterRun?.invoke()
            }
        }
    }
    private class TimelineThumbnailDecodeTask(
        val requestedTimeMs: Long,
        val priorityDistanceMs: Long,
        val sequence: Long,
        val sourceUriKey: String,
        work: () -> Bitmap?
    ) : java.util.concurrent.FutureTask<Bitmap?>(
        java.util.concurrent.Callable<Bitmap?> { work() }
    ), Comparable<TimelineThumbnailDecodeTask> {
        override fun compareTo(other: TimelineThumbnailDecodeTask): Int {
            // Preserve the outer filmstrip's playhead-distance priority after
            // requests enter the decoder queue. Timestamp sorting here used to
            // put the left edge ahead of the cell directly under the playhead.
            // A retained decoder advances through presentation timestamps. Keeping
            // requests chronological avoids repeatedly seeking backwards between cells.
            val timeOrder = requestedTimeMs.compareTo(other.requestedTimeMs)
            return if (timeOrder != 0) timeOrder else sequence.compareTo(other.sequence)
        }
    }

    private val timelineThumbnailTaskSequence = java.util.concurrent.atomic.AtomicLong()
    // Exact playhead requests share this priority-ordered decoder pool and
    // always outrank visible thumbnails. Three persistent platform MMR-first
    // workers reduce the first-viewport queue; Media3 remains a compatibility
    // fallback for unsupported sources. Each worker retains its own decoder.
    private val timelineThumbnailWorkerSequence = java.util.concurrent.atomic.AtomicLong()
    private val previewFrameWorkerSequence = java.util.concurrent.atomic.AtomicLong()
    private val timelineThumbnailRetrievers =
        java.util.concurrent.ConcurrentHashMap<Long, Pair<Uri, MediaMetadataRetriever>>()
    // MediaMetadataRetriever can retain decoder seek state per worker. Track the
    // last successful filmstrip timestamp so a large jump does not force the
    // reused decoder to walk forward through an entire intervening GOP range.
    private val timelineThumbnailLastFrameTimesMs =
        java.util.concurrent.ConcurrentHashMap<Long, Long>()
    // Each decoder thread retains one sequential MediaCodec session for its current
    // source. Sessions are only created/used/released on that decoder thread.
    private val timelineSequentialFilmstripDecoders =
        java.util.concurrent.ConcurrentHashMap<Long, Pair<Uri, SequentialFilmstripFrameDecoder>>()
    private val timelineSequentialFilmstripFailures =
        java.util.concurrent.ConcurrentHashMap<Long, Uri>()
    // Store compact fingerprints of sync-seek results per source. If multiple
    // nearby cells resolve to the same keyframe image, only those collisions
    // pay for an exact timestamp seek instead of repeating the same thumbnail.
    private val timelineThumbnailSyncFrameFingerprints =
        java.util.concurrent.ConcurrentHashMap<String, MutableMap<Long, Long>>()
    private val timelineThumbnailExtractors =
        java.util.concurrent.ConcurrentHashMap<Long, Pair<Uri, FrameExtractor>>()
    // A single exact-seek extractor is retained by the reserved preview worker.
    // Rebuilding ExoPlayer/codec state for every paused frame adds avoidable latency.
    private val previewFrameExtractors =
        java.util.concurrent.ConcurrentHashMap<Long, Triple<Uri, Int, FrameExtractor>>()

    // Three persistent decoder lanes are the middle ground between the measured
    // two-lane backlog and four-lane API-35 contention. Keep each retriever warm,
    // and let the nearest-to-playhead cells enter the decoder queue first.
    private val timelineFrameDecoderExecutor = java.util.concurrent.ThreadPoolExecutor(
        2,
        2,
        0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.PriorityBlockingQueue<Runnable>(
            8,
            java.util.Comparator { first, second ->
                (first as TimelineThumbnailDecodeTask).compareTo(second as TimelineThumbnailDecodeTask)
            }
        ),
        java.util.concurrent.ThreadFactory { worker ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
                try {
                    worker.run()
                } finally {
                    releaseTimelineSequentialFilmstripDecoder()
                    releaseTimelineThumbnailRetriever()
                    releaseTimelineThumbnailExtractor()
                }
            }, "timeline-thumbnail-decoder-${timelineThumbnailWorkerSequence.incrementAndGet()}")
        }
    ).apply {
        // Start both consumers before the first viewport batch is submitted so
        // PriorityBlockingQueue, not task arrival order, chooses their first work.
        prestartAllCoreThreads()
    }

    // Four workers are the current lower-contention candidate for API 35 H.264.
    // The earlier four-worker trace measured 1,960ms max decode and 3,022ms strip
    // fill; the exact-head five-worker rerun improved queue max to 1,785ms but
    // regressed decode max to 2,763ms and strip fill to 3,540ms. Re-measure four
    // workers with the retained 4s per-worker reset guard; keep every strict gate.
    // Do not relax the 1,500ms decode, 2,000ms queue or 2,500ms strip-fill limits.
    private val timelineThumbnailExecutor = java.util.concurrent.ThreadPoolExecutor(
        2,
        2,
        0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.PriorityBlockingQueue<Runnable>(
            11,
            java.util.Comparator { first, second ->
                (first as TimelineThumbnailTask).compareTo(second as TimelineThumbnailTask)
            }
        ),
        java.util.concurrent.ThreadFactory { worker ->
            Thread({
                // Keep background still decoding below the UI and preview lanes.
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
                try {
                    worker.run()
                } finally {
                    releaseTimelineThumbnailRetriever()
                    releaseTimelineThumbnailExtractor()
                    releasePreviewFrameExtractor()
                }
            }, "timeline-thumbnail-${timelineThumbnailWorkerSequence.incrementAndGet()}")
        }
    )

    // Exact playhead frames must never queue behind visible filmstrip decoding.
    // Keep one dedicated foreground-priority decoder thread for paused scrubs
    // and playback-frame refreshes; superseded requests are removed from this
    // small queue before the newest requested timestamp is submitted.
    private val previewFrameExecutor = java.util.concurrent.ThreadPoolExecutor(
        1,
        1,
        0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.PriorityBlockingQueue<Runnable>(
            3,
            java.util.Comparator { first, second ->
                (first as TimelineThumbnailTask).compareTo(second as TimelineThumbnailTask)
            }
        ),
        java.util.concurrent.ThreadFactory { worker ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_FOREGROUND)
                try {
                    worker.run()
                } finally {
                    releaseTimelineThumbnailRetriever()
                    releaseTimelineThumbnailExtractor()
                    releasePreviewFrameExtractor()
                }
            }, "timeline-preview-${previewFrameWorkerSequence.incrementAndGet()}")
        }
    )

    private fun enqueueSecondaryThumbnailTask(task: TimelineThumbnailTask) {
        task.markEnqueued()
        timelineThumbnailExecutor.execute(task)
    }

    private lateinit var timelinePlayheadLabel: TextView
    private lateinit var timelinePlayButton: Button
    private var timelinePlayheadMs = 0L
    // Enabled only by the debug emulator test bridge; no telemetry is emitted in normal app use.
    private var timelineSyncTestEnabled = false
    private var lastTimelineAlignmentSnapshotUptimeMs = 0L
    private var timelineTestReplacementAfterOverlayUri: Uri? = null
    private var timelineTestExpectedReplacementUri: Uri? = null
    // Local diagnostics are enabled only in debuggable builds; nothing is uploaded.
    private var timelineLifecycleDiagnosticsEnabled = false
    private var timelineLifecycleState = "not-created"
    private var timelinePreviewLoaded = false
    private var previewSingleClip = false
    private enum class TimelinePlaybackState { PAUSED, PLAYING, ERROR }
    private var timelinePlaybackState = TimelinePlaybackState.PAUSED
    private var timelinePreviewError: String? = null
    private val timelineHandler = Handler(Looper.getMainLooper())
    private var pendingTimelineScrubPreviewTargetMs: Long? = null
    private var lastTimelineScrubPreviewSeekUptimeMs = 0L
    private val timelineScrubPreviewSeekTask = object : Runnable {
        override fun run() {
            val targetMs = pendingTimelineScrubPreviewTargetMs ?: return
            pendingTimelineScrubPreviewTargetMs = null
            lastTimelineScrubPreviewSeekUptimeMs = SystemClock.uptimeMillis()
            // A finger scrub can request frames faster than the decoder can return.
            // Keep the last valid frame visible until the newest requested frame is ready.
            seekTimelinePreview(targetMs, preservePreviewWhileScrubbing = true)
        }
    }
    private val textTimelineRefreshTask = object : Runnable {
        override fun run() { refreshTimelineTracks() }
    }
    private val timelineSyncTask = object : Runnable {
        override fun run() {
            // A paused preview must not overwrite the position currently being scrubbed.
            // While playing, the composition player remains the source of truth.
            val composition = timelineCompositionPlayer
            val compositionActive = composition?.isPlaying == true ||
                composition?.playWhenReady == true
            val singleClipActive = previewSingleClip && player?.isPlaying == true
            if (timelinePreviewLoaded && compositionActive) {
                syncTimelinePlayheadFromPlayer()
                // Paused overlay assets are independent preview layers. Keep their
                // transforms and moving-video frames synchronized to the playback clock.
                updatePausedOverlayPreviewLayers(timelinePlayheadMs)
            } else if (singleClipActive) {
                syncSingleClipPlayheadFromPlayer()
                updatePausedOverlayPreviewLayers(timelinePlayheadMs)
            }
            // Audio is reconciled once on entry/exit as well as during active playback.
            // Do not keep a 50ms idle loop running while the editor is paused: repeatedly
            // assigning the same TextView values causes requestLayout churn and prevents
            // Android 15/API 35 UIAutomator from reaching a stable accessibility snapshot.
            syncPreviewAudio()
            updateTimelinePlayButtonState()
            if (timelineSyncTestEnabled) logTimelineSyncTestSample()
            if (compositionActive || singleClipActive) {
                // Keep the visible playhead close to the decoder clock while playing.
                timelineHandler.postDelayed(this, 50L)
            }
        }
    }
    private val timelinePlaybackFrameSyncTask = object : Runnable {
        override fun run() {
            val lane = timelineScrollViews.firstOrNull()
            if (!timelinePlaybackFrameSyncRunning || lane == null || lane.width <= 0) {
                timelinePlaybackFrameSyncRunning = false
                return
            }
            val composition = timelineCompositionPlayer
            val currentTimeMs = when {
                composition != null && (composition.isPlaying || composition.playWhenReady) ->
                    composition.currentPosition.coerceIn(0L, totalOutputDurationMs())
                previewSingleClip && player?.isPlaying == true -> {
                    val clip = clips.getOrNull(selectedClipIndex)
                    val currentPlayer = player
                    if (clip != null && currentPlayer != null) {
                        (clip.timelineStartMs + currentPlayer.currentPosition.coerceAtLeast(0L))
                            .coerceIn(0L, totalOutputDurationMs())
                    } else null
                }
                else -> null
            }
            if (currentTimeMs == null) {
                timelinePlaybackFrameSyncRunning = false
                return
            }
            // Read the actual player clock on every display frame between the
            // 50ms UI sync samples. This keeps the filmstrip flowing smoothly
            // without allowing an animation started by the previous sample to
            // remain behind when the next sample is measured.
            val frameScrollX = TimelineScaleMath.pixelsForTime(
                currentTimeMs, timelinePixelsPerSecond()
            ).coerceAtLeast(0)
            scrollTimelineProgrammatically(frameScrollX)
            lane.postOnAnimation(this)
        }
    }

    private fun startTimelinePlaybackFrameSync() {
        if (timelinePlaybackFrameSyncRunning) return
        val lane = timelineScrollViews.firstOrNull() ?: return
        if (lane.width <= 0) return
        timelinePlaybackFrameSyncRunning = true
        lane.postOnAnimation(timelinePlaybackFrameSyncTask)
    }

    private fun stopTimelinePlaybackFrameSync() {
        timelinePlaybackFrameSyncRunning = false
        timelineScrollViews.forEach { it.removeCallbacks(timelinePlaybackFrameSyncTask) }
    }

    private val pausedTimelineSyncSampleTask = Runnable {
        if (timelineSyncTestEnabled &&
            timelineCompositionPlayer?.isPlaying != true &&
            timelineCompositionPlayer?.playWhenReady != true &&
            player?.isPlaying != true
        ) {
            logTimelineSyncTestSample()
        }
    }

    private fun requestTimelineSync() {
        timelineHandler.removeCallbacks(timelineSyncTask)
        timelineHandler.post(timelineSyncTask)
    }

    private fun schedulePausedTimelineSyncSample() {
        if (!timelineSyncTestEnabled ||
            timelineCompositionPlayer?.isPlaying == true ||
            timelineCompositionPlayer?.playWhenReady == true ||
            player?.isPlaying == true
        ) return
        timelineHandler.removeCallbacks(pausedTimelineSyncSampleTask)
        timelineHandler.postDelayed(pausedTimelineSyncSampleTask, 160L)
    }
    private val editorPanels = linkedMapOf<String, LinearLayout>()
    private lateinit var editorPanelScroll: ScrollView
    private lateinit var editorPanelReturnButton: Button
    private lateinit var editorBottomSheet: View
    private lateinit var editorTimelineCard: View
    private lateinit var editorDock: LinearLayout
    private lateinit var editorDockScroll: android.widget.HorizontalScrollView
    private lateinit var clipVolumeLabel: TextView
    private lateinit var clipVolumeSeek: SeekBar
    private val editorTabButtons = linkedMapOf<String, Button>()
    private var activeEditorPanel: String? = null
    private var clipToolsMode = false
    private var textToolsDockActive = false
    private var activeClipTool: String? = null
    private var textOverlayEditingEnabled: Boolean = false
    private var selectedVideoFilter = VideoFilterPreset.ORIGINAL
    private var filterBrightness = 0
    private var filterContrast = 0
    private var filterSaturation = 0
    private var filterHue = 0
    private var updatingVideoFilterControls = false
    private var restoringProjectHistory = false
    // Keep restored project models authoritative while the editor controls are rebound.
    private var restoringProjectEditSnapshot = false
    private val videoFilterButtons = linkedMapOf<VideoFilterPreset, Button>()
    private lateinit var videoFilterSummary: TextView
    private lateinit var filterBrightnessLabel: TextView
    private lateinit var filterContrastLabel: TextView
    private lateinit var filterSaturationLabel: TextView
    private lateinit var filterHueLabel: TextView
    private lateinit var filterBrightnessSeek: SeekBar
    private lateinit var filterContrastSeek: SeekBar
    private lateinit var filterSaturationSeek: SeekBar
    private lateinit var filterHueSeek: SeekBar
    private lateinit var selectedClipLabel: TextView
    private lateinit var overlayTitleLabel: TextView
    private lateinit var overlayStartLabel: TextView
    private lateinit var overlayDurationLabel: TextView
    private lateinit var overlayScaleLabel: TextView
    private lateinit var overlayPositionLabel: TextView
    private lateinit var overlayRotationLabel: TextView
    private lateinit var overlayOpacityLabel: TextView
    private lateinit var overlayKeyframeLabel: TextView
    private lateinit var overlayStartSeek: SeekBar
    private lateinit var overlayDurationSeek: SeekBar
    private lateinit var overlayScaleSeek: SeekBar
    private lateinit var overlayXSeek: SeekBar
    private lateinit var overlayYSeek: SeekBar
    private lateinit var overlayRotationSeek: SeekBar
    private lateinit var overlayOpacitySeek: SeekBar
    private var updatingOverlayControls = false
    private var clipCoverButton: TextView? = null
    private var clipCoverThumbnailView: ImageView? = null
    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var clipSpeedLabel: TextView
    private lateinit var clipSpeedSeek: SeekBar
    private var projectSpeedHistorySnapshot: ProjectEditSnapshot? = null
    private var updatingClipSpeedControl = false
    private lateinit var startSeek: SeekBar
    private lateinit var endSeek: SeekBar
    private lateinit var musicLabel: TextView
    private lateinit var soundLabel: TextView
    private lateinit var soundStartLabel: TextView
    private lateinit var soundStartSeek: SeekBar
    private lateinit var soundVolumeLabel: TextView
    private lateinit var soundVolumeSeek: SeekBar
    private lateinit var musicVolumeLabel: TextView
    private lateinit var musicVolumeSeek: SeekBar
    private lateinit var sourceVolumeLabel: TextView
    private lateinit var sourceVolumeSeek: SeekBar
    private lateinit var textStartLabel: TextView
    private lateinit var textEndLabel: TextView
    private lateinit var textStartSeek: SeekBar
    private lateinit var textEndSeek: SeekBar
    private lateinit var textPositionGroup: android.widget.RadioGroup
    private lateinit var textSizeLabel: TextView
    private lateinit var textSizeSeek: SeekBar
    private lateinit var textInput: EditText
    private lateinit var keepSourceAudio: CheckBox
    private var lastKeepSourceAudioValue = true
    private var suppressHistoryMutationCallbacks = false
    private lateinit var status: TextView
    private lateinit var exportButton: Button
    private lateinit var exportNameInput: EditText
    private lateinit var exportResolutionGroup: android.widget.RadioGroup
    private var exportResolutionShortSide = 0
    private var exportCanvasPreset = VideoCanvasPreset.SOURCE
    private lateinit var exportCanvasGroup: android.widget.RadioGroup
    private var exporting = false
    private var keyboardLayoutActive = false
    private var maxEditorViewportHeightPx = 0
    private var applyingResponsiveLayout = false

    companion object {
        private const val REQUEST_MAIN_VIDEO = 5101
        private const val REQUEST_ADD_VIDEO = 5102
        private const val REQUEST_MUSIC = 5103
        private const val REQUEST_SOUND = 5104
        private const val REQUEST_SAVE_PROJECT = 5105
        private const val REQUEST_OPEN_PROJECT = 5106
        private const val REQUEST_LEGACY_STORAGE = 5107
        private const val REQUEST_OVERLAY_ASSET = 5108
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        timelineLifecycleDiagnosticsEnabled =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        timelineSyncTestEnabled =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                intent.getBooleanExtra("timeline_sync_test", false)
        if (timelineSyncTestEnabled) {
            timelineTestReplacementAfterOverlayUri =
                intent.getStringExtra("replacement_video_uri")?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        }
        timelineLifecycleState = "created"
        logTimelineLifecycle(
            "onCreate",
            "savedStatePresent=${savedInstanceState != null} incomingVideo=${!intent.getStringExtra("video_uri").isNullOrBlank()}"
        )
        if (timelineSyncTestEnabled) {
            android.util.Log.i("TimelineSyncTest", "TIMELINE_SYNC_TEST_ENABLED")
            // Expose the device's real pixel threshold so the emulator gesture test
            // compensates for Android's density-scaled HorizontalScrollView touch slop.
            android.util.Log.i(
                "TimelineSyncTest",
                "TIMELINE_TOUCH_SLOP_PX=${android.view.ViewConfiguration.get(this).scaledTouchSlop}"
            )
        }
        window.statusBarColor = Color.rgb(15, 31, 45)
        window.navigationBarColor = Color.rgb(15, 31, 45)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val requestedDraftId = intent.getStringExtra("draft_id")
            ?.takeIf { VideoProjectDraftStore.isValidId(it) }
        draftId = requestedDraftId ?: VideoProjectDraftStore.newId()
        buildUi()
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            val testScaleDp = intent.getFloatExtra("timeline_test_px_per_sec_dp", 0f)
            if (testScaleDp.isFinite() && testScaleDp > 0f) {
                timelinePxPerSec = dp(testScaleDp.toInt().coerceIn(11, 176)).toFloat()
            }
        }
        player = ExoPlayer.Builder(this).build().also { exo ->
            exo.volume = if (keepSourceAudio.isChecked) sourceAudioVolume / 100f else 0f
            playerView.player = exo
            exo.addListener(object : androidx.media3.common.Player.Listener {
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    playerView.post { updatePreviewCanvasSize() }
                }
            })
        }
        timelineHandler.post(timelineSyncTask)
        val incoming = intent.getStringExtra("video_uri")
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            android.util.Log.i("EditorSmokeTest", "EDITOR_SMOKE_EDITOR_STARTED uri=$incoming")
        }
        val savedDraft = requestedDraftId?.let { VideoProjectDraftStore.load(this, it) }
        if (savedDraft != null) {
            runCatching { applyProjectJson(savedDraft) }
                .onSuccess {
                    if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                        val restoredOverlayCount = savedDraft.optJSONArray("overlays")?.length() ?: 0
                        android.util.Log.i("EditorSmokeTest", "EDITOR_SMOKE_DRAFT_RESTORED id=$draftId overlays=$restoredOverlayCount")
                        val restoredClipRanges = clips.joinToString(",") { clip ->
                            val timelineDuration = ClipSpeedMath.timelineDurationMs(
                                (clip.endMs - clip.startMs).coerceAtLeast(0L), clip.speed
                            )
                            "${clip.timelineStartMs}:${clip.timelineStartMs + timelineDuration}"
                        }
                        android.util.Log.i(
                            "EditorSmokeTest",
                            "EDITOR_SMOKE_DRAFT_VIDEO_RESTORED id=$draftId clips=${clips.size} ranges=$restoredClipRanges"
                        )
                    }
                }
                .onFailure {
                    status.text = "Taslak açılamadı: ${it.message ?: "proje verisi okunamadı"}"
                    if (!incoming.isNullOrBlank()) addClip(Uri.parse(incoming), false)
                }
        } else if (!incoming.isNullOrBlank()) {
            addClip(Uri.parse(incoming), false)
        } else if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            android.util.Log.e("EditorSmokeTest", "EDITOR_SMOKE_MISSING_VIDEO_URI")
        }
        val initialOverlay=intent.getStringExtra("initial_overlay_uri")
        if(!initialOverlay.isNullOrBlank()) {
            // Home-screen photo editing starts with a full-frame editable image layer.
            runCatching { addOverlayAsset(Uri.parse(initialOverlay), initialPhoto = true) }
                .onFailure { status.text="Fotoğraf açılamadı: ${it.message}" }
            intent.removeExtra("initial_overlay_uri")
        }
        // CI's debug-only entry activity supplies local audio fixtures through the
        // exact same metadata/import path as the document picker. This keeps audio
        // timeline gestures covered without adding any release UI or test surface.
        if (timelineSyncTestEnabled) {
            intent.getStringExtra("test_music_uri")
                ?.takeIf { it.isNotBlank() }
                ?.let { loadAudioTrack(Uri.parse(it), forMusic = true) }
            intent.getStringExtra("test_sound_uri")
                ?.takeIf { it.isNotBlank() }
                ?.let { loadAudioTrack(Uri.parse(it), forMusic = false) }
        }
        logTimelineLifecycle("onCreateComplete", "draftId=$draftId clips=${clips.size}")
    }

    private fun logTimelineLifecycle(event: String, details: String = "") {
        if (!timelineLifecycleDiagnosticsEnabled) return
        val waitingTargets = pendingTimelineThumbnails.values.fold(0) { total, refs -> total + refs.size }
        val detailsSuffix = if (details.isBlank()) "" else " $details"
        android.util.Log.i(
            "TimelineLifecycle",
            "TIMELINE_LIFECYCLE event=$event pid=${android.os.Process.myPid()} " +
                "instance=${System.identityHashCode(this).toString(16)} state=$timelineLifecycleState " +
                "finishing=$isFinishing changingConfig=$isChangingConfigurations destroyed=$isDestroyed " +
                "thumbCacheBytes=${timelineThumbnailCache.size()} thumbCacheMaxBytes=${timelineThumbnailCache.maxSize()} " +
                "thumbCacheHits=${timelineThumbnailCache.hitCount()} thumbCacheMisses=${timelineThumbnailCache.missCount()} " +
                "thumbCacheEvictions=${timelineThumbnailCache.evictionCount()} posterCacheBytes=${timelinePosterCache.size()} " +
                "pendingKeys=${pendingTimelineThumbnails.size} pendingTargets=$waitingTargets " +
                "queuedTasks=${timelineThumbnailExecutor.queue.size} activeWorkers=${timelineThumbnailExecutor.activeCount}" +
                detailsSuffix
        )
    }

    override fun onRestart() {
        super.onRestart()
        timelineLifecycleState = "restarted"
        logTimelineLifecycle("onRestart")
    }

    override fun onStart() {
        super.onStart()
        timelineLifecycleState = "started"
        logTimelineLifecycle("onStart")
    }

    override fun onResume() {
        super.onResume()
        timelineLifecycleState = "resumed"
        logTimelineLifecycle("onResume")
        if (timelineSyncTestEnabled) scheduleTimelineAlignmentSnapshot()
    }

    override fun onPause() {
        timelineLifecycleState = "paused"
        logTimelineLifecycle("onPause")
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        logTimelineLifecycle("onSaveInstanceState")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        logTimelineLifecycle("onTrimMemory", "level=$level")
    }

    // CapCut-reference workspace: preview, fixed centered playback, live centered time readout, scrolling shared timeline, pinned dock.
    private fun buildUi() {
        editorPanels.clear()
        editorTabButtons.clear()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(Color.rgb(12, 18, 28))
        }

        fun miniButton(title: String, onClick: () -> Unit): Button = Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            minHeight = dp(44)
            setPadding(dp(8), 0, dp(8), 0)
            val buttonShape = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(27, 43, 59))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.rgb(47, 66, 84))
            }
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.rgb(71, 111, 132)),
                buttonShape,
                null
            )
            isHapticFeedbackEnabled = true
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(miniButton("×") { finish() }.apply {
            textSize = 27f
            contentDescription = "Düzenleyiciyi kapat"
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }, LinearLayout.LayoutParams(dp(42), dp(44)))
        topBar.addView(miniButton("⌕") { chooseVideo(true) }.apply {
            textSize = 25f
            contentDescription = "Galeriden video ara"
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }, LinearLayout.LayoutParams(dp(42), dp(44)))
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(miniButton("YZ UHD ▾") { showEditorPanel("export") }.apply {
            contentDescription = "Çıkış çözünürlüğünü seç"
        }, LinearLayout.LayoutParams(dp(96), dp(42)).apply { rightMargin = dp(7) })
        topBar.addView(miniButton("Dışa Aktar") { showEditorPanel("export") }.apply {
            setTextColor(Color.rgb(4, 27, 31))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(42, 211, 218))
                cornerRadius = dp(9).toFloat()
            }
            contentDescription = "Dışa aktarma ayarlarını aç"
        }, LinearLayout.LayoutParams(dp(108), dp(42)))
        root.addView(topBar, matchWrap())
        root.addView(gap(6))

        // CompositionPlayer requires Surface output; the XML selects SurfaceView.
        // The paused playhead-frame layer remains a sibling overlay above the player.
        playerView = layoutInflater.inflate(R.layout.editor_preview_player, null) as PlayerView
        previewFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(5, 9, 15))
            clipChildren = true
            clipToPadding = true
        }
        previewCanvas = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
            contentDescription = "Proje tuvali"
        }
        previewFrame.addView(
            previewCanvas,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        previewCanvas.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                if (::previewTextOverlay.isInitialized) updatePreviewTextOverlay()
                if (::clipSelectionFrame.isInitialized) updateClipSelectionChrome()
                if (::overlaySelectionFrame.isInitialized) updateOverlaySelectionChrome()
            }
        }
        // A workspace-only outline makes the exact export canvas visible without
        // becoming part of the rendered video or intercepting any layer gesture.
        previewCanvasOutline = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Color.rgb(57, 220, 190))
            }
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            contentDescription = null
            elevation = dp(3).toFloat()
        }
        // Keep the canvas edge in the canvas drawing stack. Its low elevation
        // stays above the video surface but below text, gestures and selection
        // chrome, so the boundary cannot paint over a selected layer's frame.
        previewCanvas.addView(
            previewCanvasOutline,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // The preview must use the full editor width; a fixed 180dp player
        // makes the central canvas look like a narrow phone-within-a-phone.
        previewCanvas.addView(
            playerView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        previewFrameOverlay = ImageView(this).apply {
            // The paused raw source frame must fill the same project canvas as
            // the live composition when a non-source output aspect is selected.
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            contentDescription = "Oynatma noktasındaki tam video karesi"
            isClickable = false
            isFocusable = false
        }
        previewCanvas.addView(
            previewFrameOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // A paused composition can remain BUFFERING before it emits its first frame.
        // Keep editable still-image layers above the decoded base frame until playback.
        pausedOverlayPreviewContainer = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            elevation = dp(2).toFloat()
        }
        previewCanvas.addView(
            pausedOverlayPreviewContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // Transparent gesture surface sits above the video but below editable text overlays.
        clipTransformTouchOverlay = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            visibility = View.GONE
            isClickable = true
            elevation = dp(TouchPriority.ACTIVE_CANVAS_GESTURE_DP).toFloat()
            contentDescription = "Seçili video klibini sürükle, iki parmakla büyüt ve döndür"
        }
        previewCanvas.addView(
            clipTransformTouchOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        installClipTransformTouch()
        clipSelectionFrame = View(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(1).toFloat()
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dp(TouchPriority.SELECTION_CHROME_DP).toFloat()
            contentDescription = "Seçili video klibi sınırı"
        }
        previewCanvas.addView(
            clipSelectionFrame,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        previewTextOverlay = TextView(this).apply {
            textSize = textSizeSp.toFloat()
            gravity = Gravity.CENTER
            maxLines = 2
            maxWidth = dp(170)
            setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            // Text is transparent by default; an optional backplate is applied
            // only when the selected layer's backgroundEnabled style is true.
            setPadding(0, 0, 0, 0)
            setShadowLayer(2f, 1f, 1f, Color.BLACK)
            background = null
            visibility = View.GONE
        }
        previewCanvas.addView(
            previewTextOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                leftMargin = dp(8)
                rightMargin = dp(8)
                bottomMargin = dp(8)
            }
        )
        previewTextOverlays.add(previewTextOverlay)
        installPreviewTextTouch(previewTextOverlay)
        textSelectionFrame = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(2).toFloat()
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dp(TouchPriority.SELECTION_CHROME_DP).toFloat()
            contentDescription = "Seçili metin katmanı sınırı"
        }
        fun addTextResizeHandle(gravity: Int, description: String) {
            val handle = View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.rgb(14, 22, 32))
                    setStroke(dp(2), Color.WHITE)
                }
                isClickable = true
                isFocusable = true
                contentDescription = description
            }
            var startDistance = 0.0
            var startSizeSp = 24
            var startCenterX = 0f
            var startCenterY = 0f
            handle.setOnTouchListener { _, event ->
                val layer = selectedTextLayer() ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        // Freeze the selection-frame center for the whole gesture.
                        // updatePreviewTextOverlay() changes the frame bounds as text
                        // scales; recalculating its center on MOVE causes a moving
                        // reference point and makes corner dragging nonlinear.
                        val frameLocation = IntArray(2)
                        textSelectionFrame.getLocationOnScreen(frameLocation)
                        startCenterX = frameLocation[0] + textSelectionFrame.width / 2f
                        startCenterY = frameLocation[1] + textSelectionFrame.height / 2f
                        val handleLocation = IntArray(2)
                        handle.getLocationOnScreen(handleLocation)
                        val pointerScreenX = handleLocation[0] + event.x
                        val pointerScreenY = handleLocation[1] + event.y
                        startDistance = kotlin.math.hypot(
                            (pointerScreenX - startCenterX).toDouble(),
                            (pointerScreenY - startCenterY).toDouble()
                        ).coerceAtLeast(1.0)
                        startSizeSp = layer.sizeSp
                        beginTextHistoryEdit()
                        pauseActivePreview()
                        textSelectionFrame.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val handleLocation = IntArray(2)
                        handle.getLocationOnScreen(handleLocation)
                        val pointerScreenX = handleLocation[0] + event.x
                        val pointerScreenY = handleLocation[1] + event.y
                        val currentDistance = kotlin.math.hypot(
                            (pointerScreenX - startCenterX).toDouble(),
                            (pointerScreenY - startCenterY).toDouble()
                        )
                        layer.sizeSp = (startSizeSp * currentDistance / startDistance)
                            .toInt().coerceIn(12, 96)
                        textSizeSp = layer.sizeSp
                        if (::textSizeLabel.isInitialized && ::textSizeSeek.isInitialized) {
                            loadingTextLayerControls = true
                            try {
                                textSizeLabel.text = "Yazı boyutu: ${layer.sizeSp} sp"
                                textSizeSeek.progress = layer.sizeSp - 12
                            } finally {
                                loadingTextLayerControls = false
                            }
                        }
                        updatePreviewTextOverlay()
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "PreviewCanvasTest",
                            "TEXT_CANVAS_RESIZE sizeSp=${layer.sizeSp} layerId=${layer.id}"
                        )
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        textSelectionFrame.parent?.requestDisallowInterceptTouchEvent(false)
                        finishTextHistoryEdit()
                        refreshTextLayerList()
                        status.text = "Yazı boyutu: ${layer.sizeSp} sp."
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        layer.sizeSp = startSizeSp
                        textSizeSp = startSizeSp
                        updatePreviewTextOverlay()
                        textSelectionFrame.parent?.requestDisallowInterceptTouchEvent(false)
                        finishTextHistoryEdit()
                        true
                    }
                    else -> true
                }
            }
            textSelectionFrame.addView(
                handle,
                FrameLayout.LayoutParams(dp(18), dp(18), gravity)
            )
        }
        addTextResizeHandle(Gravity.TOP or Gravity.LEFT, "Yazıyı sol üst köşeden boyutlandır")
        addTextResizeHandle(Gravity.TOP or Gravity.RIGHT, "Yazıyı sağ üst köşeden boyutlandır")
        addTextResizeHandle(Gravity.BOTTOM or Gravity.LEFT, "Yazıyı sol alt köşeden boyutlandır")
        addTextResizeHandle(Gravity.BOTTOM or Gravity.RIGHT, "Yazıyı sağ alt köşeden boyutlandır")
        previewCanvas.addView(
            textSelectionFrame,
            FrameLayout.LayoutParams(dp(1), dp(1), Gravity.CENTER)
        )
        // CapCut-style selection chrome stays visible on the paused preview.
        overlaySelectionFrame = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            elevation = dp(TouchPriority.SELECTION_CHROME_DP).toFloat()
        }
        overlaySelectionFrame.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(1).toFloat()
                setStroke(dp(1), Color.WHITE)
            }
            isClickable = false
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        fun addOverlaySelectionHandle(gravity: Int) {
            val handle = View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.rgb(14, 22, 32))
                    setStroke(dp(1), Color.WHITE)
                }
                isClickable = false
            }
            overlaySelectionHandles.add(handle)
            overlaySelectionFrame.addView(handle, FrameLayout.LayoutParams(dp(10), dp(10), gravity))
        }
        addOverlaySelectionHandle(Gravity.TOP or Gravity.LEFT)
        addOverlaySelectionHandle(Gravity.TOP or Gravity.RIGHT)
        addOverlaySelectionHandle(Gravity.BOTTOM or Gravity.LEFT)
        addOverlaySelectionHandle(Gravity.BOTTOM or Gravity.RIGHT)
        previewCanvas.addView(
            overlaySelectionFrame,
            FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER)
        )
        overlayTransformTouchOverlay = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            visibility = View.GONE
            isClickable = true
            // Match the active clip/text gesture surface. Selection chrome is
            // non-interactive and stays above every active hit target.
            elevation = dp(TouchPriority.ACTIVE_CANVAS_GESTURE_DP).toFloat()
            contentDescription = "Bindirmeyi önizlemede tek parmakla taşı, iki parmakla büyüt ve döndür"
        }
        previewCanvas.addView(
            overlayTransformTouchOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        installOverlayTransformTouch()
        previewEmptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(17, 28, 41))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(53, 87, 102))
            }
            isClickable = true
            isFocusable = true
            contentDescription = "Galeriden video ekle"
            setOnClickListener { chooseVideo(true) }
            addView(TextView(this@VideoEditorActivity).apply {
                text = "＋"
                textSize = 31f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(57, 220, 190))
            }, LinearLayout.LayoutParams(dp(62), dp(52)))
            addView(TextView(this@VideoEditorActivity).apply {
                text = "Videonu ekle"
                textSize = 15f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
            addView(TextView(this@VideoEditorActivity).apply {
                text = "Başlamak için dokun"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(154, 174, 195))
                setPadding(0, dp(3), 0, 0)
            })
        }
        previewFrame.addView(
            previewEmptyState,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        // Keep the preview clean: only the expand/focus affordance remains over the video.
        previewFocusButton = miniButton("⛶") { togglePreviewFocusMode() }.apply {
            contentDescription = "Videoyu geniş ekranda aç"
            elevation = dp(12).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(205, 8, 15, 22))
                cornerRadius = dp(9).toFloat()
            }
        }
        // The preview flexes into the space left between contextual settings,
        // the content-sized timeline and the fixed bottom tool dock.
        root.addView(previewFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { bottomMargin = dp(8) })
        previewFrame.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            updatePreviewCanvasSize()
            updateOverlaySelectionChrome()
        }

        val timelineCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(3), 0, dp(3))
            setBackgroundColor(Color.rgb(8, 12, 18))
        }
        editorTimelineCard = timelineCard
        // One playback control, fixed to the phone's horizontal center axis.
        centeredPlaybackRow = FrameLayout(this)
        timelinePlayButton = miniButton("▶") {
            if (clips.isEmpty()) {
                chooseVideo(true)
            } else {
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineSyncTest",
                    "TIMELINE_PLAY_TAP playheadMs=$timelinePlayheadMs loaded=$timelinePreviewLoaded hasPlayer=${timelineCompositionPlayer != null}"
                )
                ensureTimelinePreviewLoaded()
                val currentPlayer = timelineCompositionPlayer
                if (currentPlayer == null) {
                    timelinePlaybackState = TimelinePlaybackState.ERROR
                    timelinePreviewError = "Önizleme oynatıcısı hazırlanamadı."
                    status.text = timelinePreviewError
                } else {
                    // A composition can be rebuilt by editing an overlay or changing
                    // the source audio. If the replacement player is still IDLE when
                    // the user presses Play, a playWhenReady request alone does not
                    // prepare Media3; it can leave the pause glyph visible forever
                    // while its decoder clock never advances. Re-prepare this exact
                    // composition before toggling playback, and discard a stale
                    // playWhenReady bit left on an IDLE player.
                    if (currentPlayer.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                        if (timelineSyncTestEnabled) android.util.Log.w(
                            "TimelineSyncTest",
                            "TIMELINE_PLAY_RECOVER_IDLE positionMs=${timelinePlayheadMs} " +
                                "timelineEmpty=${currentPlayer.currentTimeline.isEmpty} " +
                                "windowCount=${currentPlayer.currentTimeline.windowCount}"
                        )
                        currentPlayer.playWhenReady = false
                        currentPlayer.prepare()
                    }
                    if (currentPlayer.isPlaying || currentPlayer.playWhenReady) {
                    // Freeze the decoder first, then copy its actual clock into the
                    // timeline. The periodic UI sync is intentionally not the source
                    // of truth for a pause tap (it can be up to one tick behind).
                    currentPlayer.pause()
                    currentPlayer.playWhenReady = false
                    timelineHandler.removeCallbacks(timelineScrubPreviewSeekTask)
        timelineHandler.removeCallbacks(timelineGridIdleExactPass)
        timelineGridExactTasksToCancel()
        timelineFrameGridStates.keys.toList().forEach { sourceKey ->
            timelineThumbnailTasksBySource[sourceKey]?.toList()?.forEach { task ->
                timelineThumbnailExecutor.remove(task)
                task.cancelForSourceInvalidation()
            }
        }
        timelineFrameGridStates.clear()
        pendingTimelineGridTargets.clear()
        completedTimelineFrameGridSources.clear()
                    pendingTimelineScrubPreviewTargetMs = null
                    val pausedAtMs = currentPlayer.currentPosition
                        .coerceIn(0L, totalOutputDurationMs())
                    timelinePlayheadMs = pausedAtMs
                    timelinePlaybackState = TimelinePlaybackState.PAUSED
                    scrollTimelineToPlayhead()
                    updateTimelinePlayheadLabel()
                    requestPreviewFrameAt(pausedAtMs, keepPreviousFrame = true)
                    status.text = "Önizleme duraklatıldı."
                } else {
                    timelinePreviewError = null
                    timelineHandler.removeCallbacks(timelineScrubPreviewSeekTask)
                    pendingTimelineScrubPreviewTargetMs = null
                    timelinePlaybackState = TimelinePlaybackState.PLAYING
                    // Pause already captured the player's authoritative clock. Avoid
                    // flushing/repositioning Media3 when that clock still matches the
                    // frozen playhead; a real timeline move while paused still seeks.
                    val resumeTargetMs = timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs())
                    val resumePositionMs = currentPlayer.currentPosition.coerceAtLeast(0L)
                    val resumeNeedsSeek = currentPlayer.playbackState ==
                        androidx.media3.common.Player.STATE_ENDED ||
                        TimelineScaleMath.shouldSeekOnPlaybackResume(resumePositionMs, resumeTargetMs)
                    if (resumeNeedsSeek) currentPlayer.seekTo(resumeTargetMs)
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineSyncTest",
                        "TIMELINE_PLAY_RESUME currentMs=$resumePositionMs targetMs=$resumeTargetMs " +
                            "seek=$resumeNeedsSeek state=${currentPlayer.playbackState}"
                    )
                    hidePreviewFrameOverlay()
                    currentPlayer.playWhenReady = true
                    status.text = "Proje önizlemesi oynatılıyor."
                    }
                }
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineSyncTest",
                    "TIMELINE_PLAY_STATE isPlaying=${currentPlayer?.isPlaying} playWhenReady=${currentPlayer?.playWhenReady} state=${currentPlayer?.playbackState} previewLoaded=$timelinePreviewLoaded"
                )
                updateTimelinePlayButtonState()
                requestTimelineSync()
            }
        }.apply {
            minWidth = dp(46)
            minimumWidth = dp(46)
            textSize = 17f
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            elevation = 0f
            contentDescription = "Önizlemeyi oynat veya duraklat"
        }
        centeredPlaybackRow.addView(
            timelinePlayButton,
            FrameLayout.LayoutParams(dp(46), dp(38), Gravity.CENTER)
        )
        centeredPlaybackRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTimelinePlayheadLine()
        }
        root.addView(centeredPlaybackRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
        ))

        // Compact playback time and fullscreen control share the left side of
        // the playback row; the play action stays on the phone's center axis.
        timelinePlayheadLabel = label("00:00.0 / 00:00.0", 10f, Color.rgb(225, 233, 237), true).apply {
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(6), 0)
            contentDescription = "Oynatma zamanı ve toplam video süresi"
        }
        // The live playback time belongs in the timeline ruler's left header gutter,
        // not in a separate row that pushes the timeline away from the preview.
        playbackLeft = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewFocusButton.apply {
            textSize = 22f
            minWidth = dp(38)
            minimumWidth = dp(38)
            contentDescription = "Önizlemeyi geniş ekranda aç"
        }
        playbackLeft.addView(previewFocusButton, LinearLayout.LayoutParams(dp(38), dp(36)))
        centeredPlaybackRow.addView(
            playbackLeft,
            FrameLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                leftMargin = dp(3)
            }
        )

        val undoPlaybackButton = miniButton("↶") { undoProjectEdit() }.apply {
            isEnabled = false
            textSize = 18f
            minWidth = dp(30)
            minimumWidth = dp(30)
            contentDescription = "Proje işlemini geri al"
            setPadding(0, 0, 0, 0)
        }
        val redoPlaybackButton = miniButton("↷") { redoProjectEdit() }.apply {
            isEnabled = false
            textSize = 18f
            minWidth = dp(30)
            minimumWidth = dp(30)
            contentDescription = "Proje işlemini yinele"
            setPadding(0, 0, 0, 0)
        }
        undoProjectButton = undoPlaybackButton
        redoProjectButton = redoPlaybackButton
        val fitTimelineButton = miniButton("Sığdır") { fitTimelineToProject() }.apply {
            textSize = 9f
            minWidth = dp(48)
            minimumWidth = dp(48)
            contentDescription = "Zaman çizelgesini projeye sığdır"
            setPadding(dp(2), 0, dp(2), 0)
        }
        val playbackRight = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(undoPlaybackButton, LinearLayout.LayoutParams(dp(30), dp(36)))
            addView(redoPlaybackButton, LinearLayout.LayoutParams(dp(30), dp(36)).apply { leftMargin = dp(2) })
            addView(fitTimelineButton, LinearLayout.LayoutParams(dp(48), dp(36)).apply { leftMargin = dp(3) })
        }
        centeredPlaybackRow.addView(
            playbackRight,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = dp(3)
            }
        )
        timelineTracksFrame = FrameLayout(this)
        timelineTracks = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        // One native horizontal scroller owns the entire vertical timeline stack.
        timelineSharedScrollView = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = false
            clipChildren = true
            clipToPadding = true
            isClickable = true
            setOnClickListener { clearTimelineClipSelection() }
        }
        timelineSharedScrollView.addView(
            timelineTracks,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        timelineScrollViews.clear()
        timelineScrollViews.add(timelineSharedScrollView)
        timelineSharedScrollView.setOnScrollChangeListener { view, scrollX, _, _, _ ->
            if (!syncingTimelineScroll) {
                if (!autoScrollingTimeline) stopTimelinePlaybackFrameSync()
                syncingTimelineScroll = true
                try {
                    timelineHorizontalScrollX = scrollX
                    timelineScrollViews.forEach { other ->
                        if (other !== view && other.scrollX != scrollX) other.scrollTo(scrollX, 0)
                    }
                } finally {
                    syncingTimelineScroll = false
                }
                if (!autoScrollingTimeline && view.width > 0) {
                    val originPx = timelineOriginSpacerWidth(view).toFloat()
                    val rawPlayheadMs = TimelineScaleMath.timeAtViewportX(
                        scrollX, originPx, originPx, timelinePixelsPerSecond()
                    ).coerceIn(0L, totalOutputDurationMs())
                    val underPlayheadMs = snapTimelineTimeToSourceFrame(rawPlayheadMs)
                    if (underPlayheadMs != timelinePlayheadMs) {
                        timelineCompositionPlayer?.let { composition ->
                            if (composition.isPlaying || composition.playWhenReady) {
                                composition.pause()
                                composition.playWhenReady = false
                            }
                        }
                        timelinePlayheadMs = underPlayheadMs
                        showPreviewFramePending(keepPreviousFrame = true)
                        updateTimelinePlayheadLabel()
                        scheduleTimelineScrubPreviewSeek(underPlayheadMs)
                        if (timelineSyncTestEnabled) logTimelineSyncTestSample()
                    }
                }
                updateTimelinePlayheadLine()
                if (!autoScrollingTimeline) onTimelineGridMotion()
                if (timelineSyncTestEnabled) scheduleTimelineAlignmentSnapshot()
            }
        }
        timelineSharedScrollView.setOnTouchListener { view, event ->
            if (timelineSyncTestEnabled) {
                val actionName = when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> "down"
                    MotionEvent.ACTION_MOVE -> "move"
                    MotionEvent.ACTION_UP -> "up"
                    MotionEvent.ACTION_CANCEL -> "cancel"
                    else -> "other"
                }
                if (event.actionMasked == MotionEvent.ACTION_DOWN ||
                    event.actionMasked == MotionEvent.ACTION_MOVE ||
                    event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) {
                    android.util.Log.i(
                        "TimelineSyncTest",
                        "TIMELINE_SCROLL_TOUCH lane=shared action=$actionName " +
                            "x=${event.x} rawX=${event.rawX} y=${event.y} " +
                            "scrollX=${view.scrollX} pointerCount=${event.pointerCount}"
                    )
                }
                if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1) {
                    // This listener is reached only after the shared scroller
                    // has become the touch target (the normal one-finger pan).
                    // Long-press clip drags disallow parent interception and
                    // therefore never opt into the inertial release below.
                    timelineFlingGestureIntercepted = true
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val scrollAtRelease = view.scrollX
                    listOf(64L, 128L, 240L).forEach { sampleDelayMs ->
                        view.postDelayed({
                            android.util.Log.i(
                                "TimelineSyncTest",
                                "TIMELINE_NATIVE_SCROLL_RELEASE lane=shared " +
                                    "sampleDelayMs=$sampleDelayMs startScrollX=$scrollAtRelease " +
                                    "scrollX=${view.scrollX}"
                            )
                        }, sampleDelayMs)
                    }
                }
            }
            false
        }
        timelineSharedScrollView.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateTimelineContentSpacers()
        }
        timelineTracksFrame.addView(
            timelineSharedScrollView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        timelinePlayheadLine = FrameLayout(this).apply {
            // Visual-only fixed centre guide. Touches pass through to the scrolling
            // timeline strip beneath it, so one-finger swipes scrub the shared timeline.
            isClickable = false
            isFocusable = false
            elevation = dp(4).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(
                View(this@VideoEditorActivity).apply {
                    setBackgroundColor(Color.WHITE)
                },
                FrameLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            )
        }
        timelineTracksFrame.addView(
            timelinePlayheadLine,
            FrameLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.START).apply {
                topMargin = dp(28)
            }
        )
        timelineTracksFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTimelinePlayheadLine()
        }
        val timelineTracksScroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        timelineTracksScroll.addView(
            timelineTracksFrame,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // The card owns a bounded track viewport. Extra layers scroll vertically
        // instead of pushing the preview or bottom tool dock off-screen.
        timelineCard.addView(timelineTracksScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        // Keep the shared timeline compact and content-focused instead of stretching
        // its empty background to consume every remaining pixel on short phones.
        // The track rows scroll horizontally; the editor shell keeps its own height.
        root.addView(timelineCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(190)
        ))
        root.addView(gap(8))

        val clipPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // The first-level tools live in the bottom dock. This panel is only the
        // second-level content that grows upward after the user chooses Kırp.
        selectedClipLabel = label("Önce bir video seç.", 12f, Color.WHITE, true)
        clipPanel.addView(selectedClipLabel)
        val clipActions1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // CapCut keeps Kapak as a quiet text action in the lane gutter,
        // not a raised/boxed mini-button that competes with the clip strip.
        val coverButton = TextView(this).apply {
            text = "Kapak"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(205, 215, 224))
            isClickable = true
            isFocusable = true
            contentDescription = "Seçili klibin kapak karesini seç"
            setOnClickListener { showClipCoverPicker() }
        }
        clipCoverButton = coverButton
        clipActions1.addView(coverButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        clipActions1.addView(miniButton("Önizle") { previewSelectedClip() },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(3) })
        clipActions1.addView(miniButton("Kopyala") {
            if (selectedClipIndex in clips.indices) {
                duplicateClipAt(selectedClipIndex)
            } else {
                status.text = "Kopyalamak için önce zaman çizelgesinden bir klip seç."
            }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(4) })
        clipActions1.addView(miniButton("Klibi kaldır") { removeSelectedClip() },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(4) })
        clipPanel.addView(clipActions1)
        val clipActions2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        clipActions2.addView(miniButton("Böl ✂") { splitSelectedClipAtPlayhead() },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        clipActions2.addView(miniButton("← Öne al") { moveSelectedClip(-1) },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        clipActions2.addView(miniButton("Sona al →") { moveSelectedClip(1) },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        clipPanel.addView(clipActions2)
        startLabel = label("Başlangıç: 00:00", 12f, Color.rgb(225, 233, 237), true)
        clipPanel.addView(startLabel)
        startSeek = SeekBar(this)
        clipPanel.addView(startSeek, matchWrap())
        endLabel = label("Bitiş: 00:00", 12f, Color.rgb(225, 233, 237), true)
        clipPanel.addView(endLabel)
        endSeek = SeekBar(this)
        clipPanel.addView(endSeek, matchWrap())
        installTrimListeners()
        clipSpeedLabel = label("Hız: 1.00×", 12f, Color.WHITE, true)
        clipPanel.addView(clipSpeedLabel)
        val clipSpeedPresets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(0.1f, 0.25f, 0.5f, 1f, 2f, 4f, 10f, 100f).forEach { preset ->
            clipSpeedPresets.addView(miniButton("${preset}×") { setSelectedClipSpeed(preset) },
                LinearLayout.LayoutParams(dp(58), dp(40)).apply {
                    if (preset != 0.1f) leftMargin = dp(4)
                })
        }
        val clipSpeedPresetScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(clipSpeedPresets)
        }
        clipPanel.addView(clipSpeedPresetScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ))
        clipSpeedSeek = SeekBar(this).apply {
            max = 100
            progress = 33
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingClipSpeedControl) return
                    selectedClip()?.let { clip ->
                        clip.speed = Math.pow(10.0, progress / 100.0 * 3.0 - 1.0).toFloat()
                        clipSpeedLabel.text = "Hız: ${"%.2f".format(Locale.US, clip.speed)}×"
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    pauseActivePreview()
                    projectSpeedHistorySnapshot = beginProjectHistoryGesture()
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    finishClipSpeedEdit()
                }
            })
        }
        clipPanel.addView(clipSpeedSeek, matchWrap())

        val clipVolumePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clipVolumeLabel = label("Orijinal video sesi: 100%", 13f, Color.WHITE, true)
        clipVolumePanel.addView(clipVolumeLabel)
        clipVolumeSeek = SeekBar(this).apply {
            max = 100
            progress = sourceAudioVolume
            contentDescription = "Orijinal video ses seviyesi"
            setOnSeekBarChangeListener(volumeListener { value ->
                sourceAudioVolume = value
                clipVolumeLabel.text = "Orijinal video sesi: " + value + "%"
                if (::sourceVolumeLabel.isInitialized) {
                    sourceVolumeLabel.text = "Orijinal video sesi: " + value + "%"
                }
                if (::sourceVolumeSeek.isInitialized) sourceVolumeSeek.progress = value
                player?.volume = if (::keepSourceAudio.isInitialized && keepSourceAudio.isChecked) {
                    value / 100f
                } else 0f
                if (::keepSourceAudio.isInitialized) refreshTimelineSourceAudio()
            })
        }
        clipVolumePanel.addView(clipVolumeSeek, matchWrap())
        clipVolumePanel.addView(label(
            "Ses ayarı seçili video klibine uygulanır.",
            11f, Color.rgb(154, 171, 190), false
        ))

        val textPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(2), dp(8), dp(4)) }
        textPanel.addView(label("METİN", 13f, Color.rgb(121, 202, 218), true))
        textInput = EditText(this).apply {
            hint = "Metin girin"; setTextColor(Color.WHITE); setHintTextColor(Color.rgb(154, 171, 190))
            setSingleLine(false); minLines = 1; maxLines = 2
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(39, 43, 49)); cornerRadius = dp(10).toFloat(); setStroke(dp(1), Color.rgb(64, 69, 77))
            }
        }
        val textInputRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        textInputRow.addView(textInput, LinearLayout.LayoutParams(0, dp(48), 1f))
        // Keep the primary add action in the first visible row beside the text
        // field. A separate row below the tab content was outside the drawer's
        // initial viewport on the 1080x1920 emulator.
        textInputRow.addView(miniButton("＋ Yeni") {
            addTextLayer()
        }, LinearLayout.LayoutParams(dp(66), dp(48)).apply { leftMargin = dp(4) })
        textInputRow.addView(miniButton("✓") {
            finishTextHistoryEdit()
            status.text = "Metin güncellendi."
            if (clipToolsMode && activeEditorPanel == "text") {
                closeVisualLayerPanel("text")
            } else {
                val ime = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                ime?.hideSoftInputFromWindow(textInput.windowToken, 0)
                textInput.clearFocus()
            }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(6) })
        textPanel.addView(textInputRow, matchWrap())

        textOverlayEditToggle = miniButton("Önizlemede yazıyı taşı: KAPALI") {
            textOverlayEditingEnabled = !textOverlayEditingEnabled; updateTextOverlayEditToggle()
            status.text = if (textOverlayEditingEnabled) "Yazıyı önizlemede sürükleyebilir, iki parmakla boyutlandırıp döndürebilirsin." else "Önizlemede doğrudan yazı taşıma kapalı."
        }.apply {
            contentDescription = "Önizleme üzerindeki yazıyı taşıma ve boyutlandırmayı aç veya kapat"; minHeight = dp(34)
        }
        textPanel.addView(textOverlayEditToggle, matchWrap()); updateTextOverlayEditToggle()

        val textActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        textActions.addView(miniButton("Kopyala") { duplicateSelectedTextLayer() }, LinearLayout.LayoutParams(0, dp(38), 1f))
        textActions.addView(miniButton("Sil") { removeSelectedTextLayer() }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { leftMargin = dp(4) })
        textPanel.addView(textActions)
        val textLayerScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        textLayerList = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(2)) }
        textLayerScroll.addView(textLayerList)
        textPanel.addView(textLayerScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)))

        val tabNames = listOf("Şablonlar", "Yazı tipleri", "Stiller", "Efektler", "Animasyonlar")
        val tabButtons = linkedMapOf<String, Button>()
        val tabPanels = linkedMapOf<String, LinearLayout>()
        val tabScrolls = linkedMapOf<String, ScrollView>()
        val tabFrame = FrameLayout(this)
        tabNames.forEach { name ->
            val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(2), dp(4), dp(2), dp(8)) }
            val scroll = ScrollView(this).apply {
                isFillViewport = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
                addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                visibility = View.GONE
            }
            tabPanels[name] = content; tabScrolls[name] = scroll
            tabFrame.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabNames.forEach { name ->
            val tab = miniButton(name) {
                tabScrolls.forEach { (key, view) -> view.visibility = if (key == name) View.VISIBLE else View.GONE }
                tabButtons.forEach { (key, button) ->
                    val selected = key == name
                    button.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (selected) Color.rgb(35, 53, 67) else Color.TRANSPARENT)
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(if (selected) 1 else 0), if (selected) Color.rgb(57, 220, 190) else Color.TRANSPARENT)
                    }
                    button.setTextColor(if (selected) Color.rgb(86, 231, 200) else Color.WHITE)
                }
            }.apply { textSize = 11f; minHeight = dp(38); setPadding(dp(9), 0, dp(9), 0); contentDescription = "Metin düzenleme sekmesi: $name" }
            tabButtons[name] = tab
            tabRow.addView(tab, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { rightMargin = dp(4) })
        }
        val tabScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(tabRow) }
        textPanel.addView(tabScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)))
        textPanel.addView(tabFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)))

        // Keep direct preview editing immediately below the text-entry row.
        // The category strip remains directly after it, while the gesture
        // control stays above the nested tab ScrollViews and is always reachable.
        // Placing the toggle after tabFrame made vertical swipes scroll the
        // nested tab content instead of revealing the outer composer control.
        textPanel.removeView(textOverlayEditToggle)
        textPanel.removeView(tabScroll)
        textPanel.removeView(tabFrame)
        textPanel.getChildAt(0)?.visibility = View.GONE // legacy METİN heading
        textPanel.addView(textOverlayEditToggle, 2)
        textPanel.addView(tabScroll, 3)
        textPanel.addView(tabFrame, 4)

        tabScrolls["Stiller"]?.visibility = View.VISIBLE
        tabButtons["Stiller"]?.apply {
            setTextColor(Color.rgb(86, 231, 200))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.rgb(35, 53, 67)); cornerRadius = dp(8).toFloat(); setStroke(dp(1), Color.rgb(57, 220, 190)) }
        }

        val templates = tabPanels.getValue("Şablonlar")
        templates.addView(label("Hızlı metin stilleri", 12f, Color.WHITE, true))
        fun applyTextTemplate(color: TextColorPreset, bold: Boolean, font: TextFontPreset, size: Int) {
            recordProjectEdit(); textColorPreset = color; textBold = bold; textFontPreset = font; textSizeSp = size
            selectedTextLayer()?.apply { colorPreset = color; isBold = bold; fontPreset = font; sizeSp = size }
            selectedTextLayer()?.let { loadTextLayerIntoControls(it) }
            updatePreviewTextOverlay(); refreshTimelineTracks()
        }
        val presets = listOf(
            Triple("Klasik", TextColorPreset.WHITE, TextFontPreset.SYSTEM) to Pair(false, 28),
            Triple("Sarı kalın", TextColorPreset.YELLOW, TextFontPreset.SYSTEM) to Pair(true, 30),
            Triple("Serif", TextColorPreset.WHITE, TextFontPreset.SERIF) to Pair(false, 30),
            Triple("Daktilo", TextColorPreset.CYAN, TextFontPreset.MONOSPACE) to Pair(true, 26)
        )
        presets.chunked(2).forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            group.forEachIndexed { index, item ->
                val style = item.first; val options = item.second
                row.addView(miniButton(style.first) { applyTextTemplate(style.second, options.first, style.third, options.second) },
                    LinearLayout.LayoutParams(0, dp(42), 1f).apply { if (index > 0) leftMargin = dp(5) })
            }
            templates.addView(row, matchWrap()); templates.addView(gap(4))
        }

        val fonts = tabPanels.getValue("Yazı tipleri")
        fonts.addView(label("Yazı ailesi", 12f, Color.WHITE, true))
        textFontGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.VERTICAL
            TextFontPreset.values().forEachIndexed { index, preset ->
                addView(android.widget.RadioButton(this@VideoEditorActivity).apply {
                    id = 51 + index; text = preset.title; textSize = 12f; setTextColor(Color.WHITE)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190)); minHeight = dp(34)
                })
            }
            check(51)
            setOnCheckedChangeListener { _, checkedId ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit(); textFontPreset = TextFontPreset.values().getOrNull(checkedId - 51) ?: TextFontPreset.SYSTEM
                syncSelectedTextLayerFromControls(); updatePreviewTextOverlay()
            }
        }
        fonts.addView(textFontGroup, matchWrap())

        val styles = tabPanels.getValue("Stiller")
        styles.addView(label("Yazı rengi", 11f, Color.rgb(154, 171, 190), false))
        textColorGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            TextColorPreset.values().forEachIndexed { index, preset ->
                addView(android.widget.RadioButton(this@VideoEditorActivity).apply {
                    id = 11 + index
                    text = when (preset) {
                        TextColorPreset.WHITE -> "Beyaz"
                        TextColorPreset.YELLOW -> "Sarı"
                        TextColorPreset.CYAN -> "Camgöbeği"
                        TextColorPreset.RED -> "Kırmızı"
                        TextColorPreset.GREEN -> "Yeşil"
                    }
                    textSize = 10f; setTextColor(preset.colorInt); buttonTintList = android.content.res.ColorStateList.valueOf(preset.colorInt)
                    minHeight = dp(38); setPadding(dp(2), 0, dp(4), 0)
                })
            }
            check(11)
            setOnCheckedChangeListener { _, checkedId ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit(); textColorPreset = TextColorPreset.values().getOrNull(checkedId - 11) ?: TextColorPreset.WHITE
                syncSelectedTextLayerFromControls(); updatePreviewTextOverlay()
            }
        }
        val colorScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(textColorGroup) }
        styles.addView(colorScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        textBoldCheck = CheckBox(this).apply {
            text = "Kalın yazı"; textSize = 12f; setTextColor(Color.WHITE)
            buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190)); isChecked = true
            setOnCheckedChangeListener { _, checked ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit(); textBold = checked; syncSelectedTextLayerFromControls(); updatePreviewTextOverlay()
            }
        }
        styles.addView(textBoldCheck, matchWrap())
        textSizeLabel = label("Yazı boyutu: $textSizeSp", 12f, Color.WHITE, true)
        val sizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(textSizeLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(miniButton("A−") { adjustSelectedTextSize(-4) }, LinearLayout.LayoutParams(dp(48), dp(38)))
            addView(miniButton("A+") { adjustSelectedTextSize(4) }, LinearLayout.LayoutParams(dp(48), dp(38)).apply { leftMargin = dp(4) })
        }
        styles.addView(sizeRow, matchWrap())
        textSizeSeek = SeekBar(this).apply { max = 84; progress = textSizeSp - 12; contentDescription = "Yazı boyutu" }
        textSizeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                textSizeSp = (progress + 12).coerceIn(12, 96); textSizeLabel.text = "Yazı boyutu: $textSizeSp sp"
                if (!loadingTextLayerControls) { syncSelectedTextLayerFromControls(); selectedTextLayer()?.sizeSp = textSizeSp }
                updatePreviewTextOverlay(); refreshTextLayerList()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) { if (!loadingTextLayerControls) activeProjectHistorySnapshot = beginProjectHistoryGesture() }
            override fun onStopTrackingTouch(seekBar: SeekBar?) { finishProjectHistoryGesture() }
        })
        styles.addView(textSizeSeek, matchWrap())
        styles.addView(label("Yazı konumu", 11f, Color.rgb(154, 171, 190), false))
        textPositionGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            addView(android.widget.RadioButton(this@VideoEditorActivity).apply { id = 1; text = "Üst"; setTextColor(Color.WHITE) })
            addView(android.widget.RadioButton(this@VideoEditorActivity).apply { id = 2; text = "Orta"; setTextColor(Color.WHITE) })
            addView(android.widget.RadioButton(this@VideoEditorActivity).apply { id = 3; text = "Alt"; setTextColor(Color.WHITE) })
            check(3)
            setOnCheckedChangeListener { _, checkedId ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit()
                textPosition = when (checkedId) { 1 -> TextPosition.TOP; 2 -> TextPosition.CENTER; else -> TextPosition.BOTTOM }
                selectedTextLayer()?.let { it.yFraction = defaultTextYFraction(textPosition) }
                syncSelectedTextLayerFromControls(); updatePreviewTextOverlay(); refreshTimelineTracks()
            }
        }
        styles.addView(textPositionGroup, matchWrap())
        styles.addView(label("Yazının görünme aralığı", 11f, Color.rgb(154, 171, 190), false))
        textStartLabel = label("Yazı başlangıcı: 00:00", 12f, Color.WHITE, true); styles.addView(textStartLabel)
        textStartSeek = SeekBar(this).apply { max = 0; isEnabled = false }; styles.addView(textStartSeek, matchWrap())
        textEndLabel = label("Yazı bitişi: 00:00", 12f, Color.WHITE, true); styles.addView(textEndLabel)
        textEndSeek = SeekBar(this).apply { max = 0; isEnabled = false }; styles.addView(textEndSeek, matchWrap())
        installTextTimeListeners()

        val effects = tabPanels.getValue("Efektler")
        effects.addView(label("Metin arka planı varsayılan olarak kapalıdır; istersen arkasına kutu ekleyebilirsin.", 11f, Color.rgb(180, 194, 208), false))
        textBackgroundCheck = CheckBox(this).apply {
            text = "Metin arka planı"; contentDescription = "Metin arka planını aç veya kapat"
            textSize = 12f; setTextColor(Color.WHITE); buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190)); isChecked = false
            setOnCheckedChangeListener { _, checked ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit(); textBackgroundEnabled = checked; selectedTextLayer()?.backgroundEnabled = checked
                updatePreviewTextOverlay()
            }
        }
        effects.addView(textBackgroundCheck, matchWrap())

        val animations = tabPanels.getValue("Animasyonlar")
        animations.addView(label("Giriş / çıkış animasyonu", 11f, Color.rgb(154, 171, 190), false))
        textAnimationGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            TextAnimationPreset.values().forEachIndexed { index, preset ->
                addView(android.widget.RadioButton(this@VideoEditorActivity).apply {
                    id = 31 + index; text = preset.title; textSize = 10f; setTextColor(Color.WHITE)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190))
                    minHeight = dp(38); setPadding(dp(2), 0, dp(4), 0)
                })
            }
            check(31)
            setOnCheckedChangeListener { _, checkedId ->
                if (loadingTextLayerControls) return@setOnCheckedChangeListener
                recordProjectEdit(); textAnimationPreset = TextAnimationPreset.values().getOrNull(checkedId - 31) ?: TextAnimationPreset.NONE
                selectedTextLayer()?.animationPreset = textAnimationPreset; updatePreviewTextOverlay(); refreshTimelineTracks()
            }
        }
        val animationScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(textAnimationGroup) }
        animations.addView(animationScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        textAnimationDurationLabel = label("Animasyon süresi: 350 ms", 11f, Color.rgb(205, 218, 231), false); animations.addView(textAnimationDurationLabel)
        textAnimationDurationSeek = SeekBar(this).apply {
            max = 1_400; progress = 250
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || loadingTextLayerControls) return
                    textAnimationDurationMs = (progress + 100L).coerceIn(100L, 1_500L)
                    textAnimationDurationLabel.text = "Animasyon süresi: $textAnimationDurationMs ms"
                    selectedTextLayer()?.animationDurationMs = textAnimationDurationMs; updatePreviewTextOverlay()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) { activeProjectHistorySnapshot = beginProjectHistoryGesture() }
                override fun onStopTrackingTouch(seekBar: SeekBar?) { finishProjectHistoryGesture(); refreshTimelineTracks() }
            })
        }
        animations.addView(textAnimationDurationSeek, matchWrap())

        textInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!loadingTextLayerControls && !restoringProjectEditSnapshot) beginTextHistoryEdit()
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (loadingTextLayerControls || restoringProjectEditSnapshot) return
                if (selectedTextLayer() == null && !s.isNullOrBlank()) {
                    val total = totalOutputDurationMs()
                    val layer = TextLayer(
                        id = nextTextLayerId++, text = "", startMs = 0L, endMs = total, timingCustomized = false,
                        position = textPosition, sizeSp = textSizeSp, colorPreset = textColorPreset, isBold = textBold,
                        xFraction = 0.5f, yFraction = defaultTextYFraction(textPosition),
                        fontPreset = textFontPreset, backgroundEnabled = textBackgroundEnabled
                    )
                    textLayers.add(layer); selectedTextLayerId = layer.id
                }
                syncSelectedTextLayerFromControls(); refreshTextLayerList(); updatePreviewTextOverlay()
                timelineHandler.removeCallbacks(textTimelineRefreshTask); timelineHandler.postDelayed(textTimelineRefreshTask, 120L)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        refreshTextLayerList()

        val stickersPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stickersPanel.addView(label("ÇIKARTMALAR", 13f, Color.rgb(121, 202, 218), true))
        stickersPanel.addView(label("Seçtiğin çıkartma, zaman çizelgesinde bağımsız katman olur; videonun üzerinde taşıyıp boyutlandırabilirsin.", 11f, Color.rgb(154, 171, 190), false))
        listOf("❤️", "🔥", "😂", "⭐", "✨", "🎉", "✅", "👑", "⚡", "💯", "🎵", "🎯", "🌈", "☀️", "🌙", "🚀")
            .chunked(4).forEach { group ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                group.forEach { glyph ->
                    row.addView(miniButton(glyph) { addSticker(glyph) },
                        LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                            if (group.first() != glyph) leftMargin = dp(4)
                        })
                }
                stickersPanel.addView(row, matchWrap())
                stickersPanel.addView(gap(4))
            }

        val audioPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        audioPanel.addView(label("SES KATMANLARI", 13f, Color.rgb(121, 202, 218), true))
        musicLabel = label("Müzik seçilmedi.", 12f, Color.WHITE, false)
        audioPanel.addView(musicLabel)
        val musicActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        musicActions.addView(miniButton("Müzik ekle") { chooseAudio(true) },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        musicActions.addView(miniButton("Müziği kaldır") {
            if (musicUri != null) recordProjectEdit()
            musicUri = null
            musicTitle = null
            musicSourceDurationMs = 0L
            musicSourceStartMs = 0L
            musicSourceEndMs = 0L
            musicStartMs = 0L
            musicDurationMs = 0L
            if (::musicSourceRangeLabel.isInitialized) musicSourceRangeLabel.text = "Müzik seçilmedi."
            if (::musicSourceStartSeek.isInitialized) musicSourceStartSeek.progress = 0
            if (::musicSourceEndSeek.isInitialized) musicSourceEndSeek.progress = 1000
            musicLabel.text = "Müzik seçilmedi."
            refreshTimelineTracks()
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(5) })
        audioPanel.addView(musicActions)
        musicVolumeLabel = label("Müzik sesi: 45%", 12f, Color.WHITE, true)
        audioPanel.addView(musicVolumeLabel)
        musicVolumeSeek = SeekBar(this).apply {
            max = 100
            progress = musicVolume
            contentDescription = "Müzik ses seviyesi"
        }
        musicVolumeSeek.setOnSeekBarChangeListener(volumeListener { value ->
            musicVolume = value
            musicVolumeLabel.text = "Müzik sesi: " + value + "%"
            musicPreviewPlayer?.volume = value / 100f
        })
        musicVolumeSeek.minimumHeight = dp(48)
        musicVolumeSeek.minHeight = dp(48)
        musicVolumeSeek.setPadding(
            musicVolumeSeek.paddingLeft, dp(10),
            musicVolumeSeek.paddingRight, dp(10)
        )
        audioPanel.addView(
            musicVolumeSeek,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        )

        musicSourceRangeLabel = label("Müzik kaynak aralığı: tüm dosya", 12f, Color.WHITE, true)
        audioPanel.addView(musicSourceRangeLabel)
        musicSourceStartSeek = SeekBar(this).apply { max = 1000; progress = 0; contentDescription = "Müzik dosyası başlangıç noktası" }
        musicSourceEndSeek = SeekBar(this).apply { max = 1000; progress = 1000; contentDescription = "Müzik dosyası bitiş noktası" }
        val sourceRangeListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || musicSourceDurationMs <= 0L) return
                val requested = progress.toLong() * musicSourceDurationMs / 1000L
                val current = MusicSourceRange(musicSourceStartMs, musicSourceEndMs)
                val updated = if (seekBar === musicSourceStartSeek)
                    MusicSourceRangeMath.start(current, requested, musicSourceDurationMs)
                else MusicSourceRangeMath.end(current, requested, musicSourceDurationMs)
                musicSourceStartMs = updated.startMs
                musicSourceEndMs = updated.endMs
                musicSourceRangeLabel.text = "Dosya içi: ${formatTimelineMs(updated.startMs)} – ${formatTimelineMs(updated.endMs)}"
                musicPreviewPlayer?.pause()
                refreshTimelineTracks()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                player?.playWhenReady = false
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                finishProjectHistoryGesture()
            }
        }
        musicSourceStartSeek.setOnSeekBarChangeListener(sourceRangeListener)
        musicSourceEndSeek.setOnSeekBarChangeListener(sourceRangeListener)
        audioPanel.addView(label("Dosya içi başlangıç", 11f, Color.LTGRAY, false))
        audioPanel.addView(musicSourceStartSeek, matchWrap())
        audioPanel.addView(label("Dosya içi bitiş", 11f, Color.LTGRAY, false))
        audioPanel.addView(musicSourceEndSeek, matchWrap())

        audioPanel.addView(gap(4))
        soundLabel = label("Ses efekti seçilmedi.", 12f, Color.WHITE, false)
        audioPanel.addView(soundLabel)
        val soundActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        soundActions.addView(miniButton("Efekt ekle") { chooseAudio(false) },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        soundActions.addView(miniButton("Efekti kaldır") {
            if (soundUri != null) recordProjectEdit()
            soundUri = null
            soundTitle = null
            soundSourceDurationMs = 0L
            soundSourceStartMs = 0L
            soundDurationMs = 0L
            soundStartMs = 0L
            soundLabel.text = "Ses efekti seçilmedi."
            updateSoundControls()
            refreshTimelineTracks()
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(5) })
        audioPanel.addView(soundActions)
        soundStartLabel = label("Efekt başlangıcı: 00:00", 12f, Color.WHITE, true)
        audioPanel.addView(soundStartLabel)
        soundStartSeek = SeekBar(this).apply { max = 0; isEnabled = false }
        soundStartSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val total = totalOutputDurationMs()
                val latestStart = (total - soundDurationMs).coerceAtLeast(0L)
                soundStartMs = TimelineTrimMath.timeForProgress(progress, latestStart)
                updateSoundControls()
                if (!deferTimelineRefresh) refreshTimelineTracks()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = true
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = false
                finishProjectHistoryGesture()
                refreshTimelineTracks()
            }
        })
        audioPanel.addView(soundStartSeek, matchWrap())
        soundVolumeLabel = label("Efekt sesi: 100%", 12f, Color.WHITE, true)
        audioPanel.addView(soundVolumeLabel)
        soundVolumeSeek = SeekBar(this).apply {
            max = 100
            progress = soundVolume
            contentDescription = "Ses efekti ses seviyesi"
        }
        soundVolumeSeek.setOnSeekBarChangeListener(volumeListener { value ->
            soundVolume = value
            soundVolumeLabel.text = "Efekt sesi: " + value + "%"
            soundPreviewPlayer?.volume = value / 100f
        })
        // The platform's wrap-content SeekBar was only ~16dp high in the
        // emulator, making its thumb hard to acquire reliably. Use a CapCut-like
        // full-height touch target while keeping the visual track centered.
        soundVolumeSeek.minimumHeight = dp(48)
        soundVolumeSeek.minHeight = dp(48)
        soundVolumeSeek.setPadding(
            soundVolumeSeek.paddingLeft,
            dp(10),
            soundVolumeSeek.paddingRight,
            dp(10)
        )
        audioPanel.addView(
            soundVolumeSeek,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        )
        keepSourceAudio = CheckBox(this).apply {
            text = "Videonun kendi sesini koru"
            isChecked = true
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                if (suppressHistoryMutationCallbacks) {
                    lastKeepSourceAudioValue = checked
                    return@setOnCheckedChangeListener
                }
                finishTextHistoryEdit()
                finishProjectHistoryGesture()
                val before = captureProjectEditSnapshot().copy(
                    keepSourceAudio = lastKeepSourceAudioValue
                )
                pushProjectUndoSnapshot(before)
                lastKeepSourceAudioValue = checked
                player?.volume = if (checked) sourceAudioVolume / 100f else 0f
                refreshTimelineSourceAudio()
            }
        }
        audioPanel.addView(keepSourceAudio)
        sourceVolumeLabel = label("Orijinal video sesi: 100%", 12f, Color.WHITE, true)
        audioPanel.addView(sourceVolumeLabel)
        sourceVolumeSeek = SeekBar(this).apply {
            max = 100
            progress = sourceAudioVolume
            contentDescription = "Orijinal video ses seviyesi"
        }
        sourceVolumeSeek.setOnSeekBarChangeListener(volumeListener { value ->
            sourceAudioVolume = value
            sourceVolumeLabel.text = "Orijinal video sesi: " + value + "%"
            player?.volume = if (keepSourceAudio.isChecked) value / 100f else 0f
            refreshTimelineSourceAudio()
        })
        audioPanel.addView(sourceVolumeSeek, matchWrap())

        val effectsPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        effectsPanel.addView(label("FİLTRELER VE RENK AYARI", 13f, Color.rgb(121, 202, 218), true))
        effectsPanel.addView(label("Seçtiğin görünüm önizlemeye ve MP4 çıktısına birlikte uygulanır.", 11f, Color.rgb(154, 171, 190), false))
        videoFilterSummary = label("Görünüm: Orijinal", 12f, Color.WHITE, true)
        effectsPanel.addView(videoFilterSummary)

        val filterPresets = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        VideoFilterPreset.values().toList().chunked(3).forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            group.forEach { preset ->
                val button = miniButton(preset.title) { applyVideoFilterPreset(preset) }
                videoFilterButtons[preset] = button
                row.addView(button, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                    if (group.first() != preset) leftMargin = dp(4)
                })
            }
            filterPresets.addView(row, matchWrap())
            filterPresets.addView(gap(4))
        }
        effectsPanel.addView(filterPresets)

        filterBrightnessLabel = label("Parlaklık: 0", 11f, Color.rgb(205, 218, 231), false)
        filterBrightnessSeek = SeekBar(this).apply { max = 200; progress = 100; contentDescription = "Parlaklık filtresi" }
        effectsPanel.addView(filterBrightnessLabel)
        effectsPanel.addView(filterBrightnessSeek, matchWrap())

        filterContrastLabel = label("Kontrast: 0", 11f, Color.rgb(205, 218, 231), false)
        filterContrastSeek = SeekBar(this).apply { max = 200; progress = 100; contentDescription = "Kontrast filtresi" }
        effectsPanel.addView(filterContrastLabel)
        effectsPanel.addView(filterContrastSeek, matchWrap())

        filterSaturationLabel = label("Doygunluk: 0", 11f, Color.rgb(205, 218, 231), false)
        filterSaturationSeek = SeekBar(this).apply { max = 200; progress = 100; contentDescription = "Doygunluk filtresi" }
        effectsPanel.addView(filterSaturationLabel)
        effectsPanel.addView(filterSaturationSeek, matchWrap())

        filterHueLabel = label("Renk tonu: 0°", 11f, Color.rgb(205, 218, 231), false)
        filterHueSeek = SeekBar(this).apply { max = 360; progress = 180; contentDescription = "Renk tonu filtresi" }
        effectsPanel.addView(filterHueLabel)
        effectsPanel.addView(filterHueSeek, matchWrap())
        effectsPanel.addView(actionButton("Renk ayarlarını sıfırla") {
            applyVideoFilterPreset(VideoFilterPreset.ORIGINAL)
        })

        val overlayPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        overlayPanel.addView(label("GÖRSEL / VİDEO BİNDİRME", 13f, Color.rgb(121, 202, 218), true))
        overlayPanel.addView(label("Logo seçtiğinde tüm video boyunca sağ üstte başlar. Önizlemede sürükleyebilir, iki parmakla boyutunu değiştirebilirsin.", 11f, Color.rgb(154, 171, 190), false))
        val overlayActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        overlayActions.addView(miniButton("＋ Logo / Fotoğraf") { chooseOverlayAsset(imagesOnly = true) },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        overlayActions.addView(miniButton("＋ Video") { chooseOverlayAsset(imagesOnly = false) },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        overlayActions.addView(miniButton("Kaldır") { removeSelectedOverlay() },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        overlayPanel.addView(overlayActions)
        overlayTitleLabel = label("Henüz bindirme eklenmedi.", 12f, Color.WHITE, true)
        overlayPanel.addView(overlayTitleLabel)
        overlayStartLabel = label("Başlangıç", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayStartLabel)
        overlayStartSeek = SeekBar(this)
        overlayPanel.addView(overlayStartSeek, matchWrap())
        overlayDurationLabel = label("Katman süresi", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayDurationLabel)
        overlayDurationSeek = SeekBar(this)
        overlayPanel.addView(overlayDurationSeek, matchWrap())
        overlayScaleLabel = label("Boyut", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayScaleLabel)
        overlayScaleSeek = SeekBar(this).apply { max = 1000 }
        overlayPanel.addView(overlayScaleSeek, matchWrap())
        overlayPositionLabel = label("Konum • yatay / dikey", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayPositionLabel)
        val overlayPositionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        overlayXSeek = SeekBar(this).apply { max = 1000 }
        overlayYSeek = SeekBar(this).apply { max = 1000 }
        overlayPositionRow.addView(overlayXSeek, LinearLayout.LayoutParams(0, dp(38), 1f))
        overlayPositionRow.addView(overlayYSeek, LinearLayout.LayoutParams(0, dp(38), 1f).apply { leftMargin = dp(5) })
        overlayPanel.addView(overlayPositionRow)
        overlayRotationLabel = label("Döndürme", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayRotationLabel)
        overlayRotationSeek = SeekBar(this).apply { max = 3600; progress = 1800 }
        overlayPanel.addView(overlayRotationSeek, matchWrap())
        overlayOpacityLabel = label("Saydamlık", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayOpacityLabel)
        overlayOpacitySeek = SeekBar(this).apply { max = 1000; progress = 1000 }
        overlayPanel.addView(overlayOpacitySeek, matchWrap())
        overlayKeyframeLabel = label("Anahtar kare: 0", 11f, Color.rgb(205, 218, 231), false)
        overlayPanel.addView(overlayKeyframeLabel)
        val overlayKeyframeActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        overlayKeyframeActions.addView(miniButton("◆ Kare ekle") { addOverlayKeyframeAtPlayhead() },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        overlayKeyframeActions.addView(miniButton("Kareyi sil") { removeOverlayKeyframeAtPlayhead() },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        overlayPanel.addView(overlayKeyframeActions)
        installOverlayControlListeners()
        installVideoFilterListeners()
        loadVideoFilterControls()

        val exportPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        exportPanel.addView(label("PROJE / DIŞA AKTARMA", 13f, Color.rgb(121, 202, 218), true))
        // Keep the primary action at the top of the short export drawer so it is
        // immediately visible and never depends on scrolling past secondary options.
        exportButton = actionButton("MP4 DIŞA AKTAR") { exportEditedVideo() }.apply {
            contentDescription = "MP4 olarak dışa aktar"
            minHeight = dp(52)
            isClickable = true
            isFocusable = true
        }
        exportPanel.addView(exportButton)
        exportPanel.addView(label("Dosya adı", 11f, Color.rgb(154, 171, 190), false))
        exportNameInput = EditText(this).apply {
            setText("MathMotor_Edit")
            hint = "Örn. Tatil_videosu"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(154, 171, 190))
            setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(27, 39, 54))
        }
        exportPanel.addView(exportNameInput, matchWrap())
        exportPanel.addView(label("Çıkış çözünürlüğü", 11f, Color.rgb(154, 171, 190), false))
        exportResolutionGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            listOf(301 to "Kaynak", 302 to "720p", 303 to "1080p").forEach { (optionId, title) ->
                addView(android.widget.RadioButton(this@VideoEditorActivity).apply {
                    id = optionId
                    text = title
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190))
                    minHeight = dp(42)
                    setPadding(dp(4), 0, dp(9), 0)
                }, android.widget.RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            check(301)
            setOnCheckedChangeListener { _, checkedId ->
                exportResolutionShortSide = when (checkedId) {
                    302 -> 720
                    303 -> 1080
                    else -> 0
                }
                status.text = when (exportResolutionShortSide) {
                    720 -> "Dışa aktarma çözünürlüğü 720p olarak seçildi."
                    1080 -> "Dışa aktarma çözünürlüğü 1080p olarak seçildi."
                    else -> "Kaynak video çözünürlüğü korunacak."
                }
            }
        }
        exportPanel.addView(exportResolutionGroup, matchWrap())
        exportPanel.addView(label("Video oranı / kadraj", 11f, Color.rgb(154, 171, 190), false))
        exportCanvasGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            VideoCanvasPreset.values().forEachIndexed { index, preset ->
                val optionId = 340 + index
                addView(android.widget.RadioButton(this@VideoEditorActivity).apply {
                    id = optionId
                    text = preset.title
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(57, 220, 190))
                    minHeight = dp(40)
                    setPadding(dp(3), 0, dp(7), 0)
                }, android.widget.RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            check(340)
            setOnCheckedChangeListener { _, checkedId ->
                val nextPreset = VideoCanvasPreset.values().getOrNull(checkedId - 340)
                    ?: VideoCanvasPreset.SOURCE
                if (restoringProjectHistory) {
                    exportCanvasPreset = nextPreset
                    return@setOnCheckedChangeListener
                }
                if (nextPreset == exportCanvasPreset) return@setOnCheckedChangeListener
                recordProjectEdit()
                exportCanvasPreset = nextPreset
                refreshColorGradePreview()
                updatePreviewCanvasSize()
                status.text = when (exportCanvasPreset) {
                    VideoCanvasPreset.SOURCE -> "Kaynak video oranı korunacak."
                    else -> "Kadraj ${exportCanvasPreset.title} olarak ayarlandı. Önizleme ve MP4 çıktısı aynı kadrajı kullanacak."
                }
            }
        }
        val canvasScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(exportCanvasGroup)
        }
        exportPanel.addView(canvasScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ))
        exportPanel.addView(label("Kadraj değiştirirken kenarlardan kırpılır; kaynak: orijinal oran.", 10f, Color.rgb(132, 153, 173), false))
        exportPanel.addView(actionButton("Projeyi farklı kaydet (.JSON)") { requestSaveProject() })
        exportPanel.addView(actionButton("Kayıtlı projeyi aç") { requestOpenProject() })

        editorPanels["clip"] = clipPanel
        editorPanels["clipVolume"] = clipVolumePanel
        editorPanels["overlay"] = overlayPanel
        editorPanels["effects"] = effectsPanel
        editorPanels["stickers"] = stickersPanel
        editorPanels["text"] = textPanel
        editorPanels["audio"] = audioPanel
        editorPanels["export"] = exportPanel

        editorPanelScroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToOutline = true
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(220, 12, 19, 28))
                cornerRadii = floatArrayOf(
                    dp(14).toFloat(), dp(14).toFloat(),
                    dp(14).toFloat(), dp(14).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setStroke(dp(1), Color.rgb(37, 53, 69))
            }
        }
        // Keep the text-panel exit action outside the scrolling settings content.
        // Focusing the EditText can scroll the settings list; a sticky header must
        // remain reachable after the IME opens, closes, or requests its text field.
        editorPanelReturnButton = miniButton("‹ Araçlara dön") {
            activeEditorPanel?.let { closeVisualLayerPanel(it) }
        }.apply {
            contentDescription = "Araçlara dön"
            minHeight = dp(38)
            minimumHeight = dp(38)
            textSize = 12f
            elevation = dp(36).toFloat()
            visibility = View.GONE
        }

        val panelHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        editorPanels.values.forEachIndexed { index, panel ->
            panel.visibility = View.GONE
            panelHolder.addView(panel, matchWrap())
        }
        editorPanelScroll.addView(panelHolder)
        textInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                textInput.post {
                    textInput.requestRectangleOnScreen(
                        android.graphics.Rect(0, 0, textInput.width, textInput.height), true
                    )
                }
            } else {
                finishTextHistoryEdit()
            }
        }
        editorPanelScroll.visibility = View.GONE

        status = TextView(this).apply {
            text = "Hazır. Zaman çizelgesine video ekleyebilirsin."
            setTextColor(Color.rgb(205, 218, 231))
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setBackgroundColor(Color.rgb(23, 32, 45))
        }
        // Keep status as an internal diagnostic/message sink only. The old
        // persistent strip above the dock is intentionally not part of the editor UI.

        val dockScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            // The viewport is full width even when contextual tools have only
            // two or three buttons; keep the dock surface painted edge to edge.
            setBackgroundColor(Color.rgb(8, 12, 18))
            elevation = dp(8).toFloat()
        }
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        editorDock = dock
        editorDockScroll = dockScroll
        listOf(
            Triple("clip", "Düzenle", "✂"),
            Triple("audio", "Ses", "♫"),
            Triple("text", "Metin", "T"),
            Triple("effects", "Efektler", "✦"),
            Triple("stickers", "Çıkartma", "☺"),
            Triple("overlay", "Bindirme", "▧"),
            Triple("captions", "Altyazı", "Aa"),
            Triple("export", "Proje", "⋯")
        ).forEach { (key, title, symbol) ->
            val tab = miniButton("$symbol\n$title") {
                if (key == "clip") {
                    if (clipToolsMode) exitClipTools() else enterClipTools()
                } else if (key == "text") {
                    if (clipToolsMode) exitClipTools()
                    enterTextTools()
                } else if (key == "captions") {
                    if (clipToolsMode) exitClipTools()
                    toggleEditorPanel("text")
                } else if (key == "overlay") {
                    if (clipToolsMode) exitClipTools()
                    selectedClipIndex = -1
                    clipHandlesVisible = false
                    selectedOverlayId = overlayClips.lastOrNull()?.id
                    enterOverlayTools()
                    if (selectedOverlay() == null) chooseAnyOverlayAsset()
                } else if (key in editorPanels) {
                    if (clipToolsMode) exitClipTools()
                    toggleEditorPanel(key)
                } else {
                    android.widget.Toast.makeText(this, "Bu araç bu sürümde etkin değil.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }.apply {
                val dockLabel = android.text.SpannableString("$symbol\n$title")
                dockLabel.setSpan(
                    android.text.style.RelativeSizeSpan(1.8f),
                    0,
                    symbol.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                dockLabel.setSpan(
                    android.text.style.StyleSpan(Typeface.BOLD),
                    0,
                    symbol.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                dockLabel.setSpan(
                    android.text.style.RelativeSizeSpan(0.9f),
                    symbol.length + 1,
                    dockLabel.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                text = dockLabel
                textSize = 10f
                gravity = Gravity.CENTER
                minWidth = dp(60)
                minimumWidth = dp(60)
                minHeight = dp(62)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                maxLines = 2
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.rgb(39, 57, 73)),
                    android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.TRANSPARENT)
                        cornerRadius = dp(9).toFloat()
                    },
                    null
                )
                setTextColor(Color.rgb(205, 216, 228))
            }
            editorTabButtons[key] = tab
            dock.addView(tab, LinearLayout.LayoutParams(dp(60), dp(62)).apply {
                if (key != "clip") leftMargin = dp(2)
            })
        }
        dockScroll.addView(dock, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // The dock and contextual tools are a real final row in the editor's
        // vertical layout. Opening a panel therefore takes its own measured space
        // instead of covering the timeline or stealing its touch targets.
        val bottomSheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        editorBottomSheet = bottomSheet
        bottomSheet.addView(editorPanelReturnButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
        ))
        bottomSheet.addView(editorPanelScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(196)
        ))
        bottomSheet.addView(dockScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(66)
        ))
        root.addView(bottomSheet, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val editorWorkspace = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(Color.rgb(12, 18, 28))
            addView(root, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        setContentView(editorWorkspace)
        refreshTextLayerList()
        refreshTimelineTracks()
        installResponsiveEditorLayout(
            root = root,
            previewFrame = previewFrame,
            timelineCard = timelineCard,
            panelScroll = editorPanelScroll,
            statusView = status,
            bottomDock = dockScroll,
            bottomSheet = bottomSheet,
            topBar = topBar,
            rulerAwareTimelineRefresh = { refreshTimelineTracks() }
        )
        previewFrame.post { logEditorPanelGeometry("closed-initial") }
    }

    /**
     * Keep a useful preview visible while a second-level tool panel is open.
     * The timeline remains present and vertically scrollable, but gives back
     * enough height for the project canvas instead of starving it to a sliver.
     */
    /**
     * Emits the actual laid-out project-canvas bounds after a contextual panel
     * finishes closing. The emulator test must not depend on UIAutomator dumps,
     * which intermittently time out on the editor's large accessibility tree.
     */
    private fun logPreviewCanvasTestSnapshot(reason: String) {
        if (!timelineSyncTestEnabled || !::previewCanvas.isInitialized) return
        // The preview canvas can be temporarily detached/reparented while the
        // contextual sheet finishes its exit animation. Post to the main
        // thread instead of either view, then read the canvas after layout.
        Handler(Looper.getMainLooper()).post {
            if (!::previewCanvas.isInitialized) {
                android.util.Log.w("PreviewCanvasTest", "PREVIEW_CANVAS_SNAPSHOT_MISSING reason=$reason canvas=uninitialized")
                return@post
            }
            if (previewCanvas.width <= 0 || previewCanvas.height <= 0 || !previewCanvas.isLaidOut) {
                android.util.Log.w(
                    "PreviewCanvasTest",
                    "PREVIEW_CANVAS_SNAPSHOT_MISSING reason=$reason " +
                        "canvas=${previewCanvas.width}x${previewCanvas.height} laidOut=${previewCanvas.isLaidOut}"
                )
                return@post
            }
            val location = IntArray(2)
            previewCanvas.getLocationOnScreen(location)
            android.util.Log.i(
                "PreviewCanvasTest",
                "PREVIEW_CANVAS_SNAPSHOT reason=$reason canvas=${previewCanvas.width}x${previewCanvas.height} " +
                    "origin=${location[0]},${location[1]}"
            )
        }
    }

    private fun applyPreviewStageSizing() {
        if (!::previewFrame.isInitialized) return
        val params = previewFrame.layoutParams as? LinearLayout.LayoutParams ?: return
        val fixed = keyboardLayoutActive
        if (fixed) {
            // Only keyboard entry preserves the measured project canvas height.
            // Detail panels share the remaining workspace with the transport row
            // and timeline, so the preview stage must stay flexible in that mode.
            val fixedStageHeight = referencePreviewCanvasHeight
                .takeIf { it > 0 }
                ?: referencePreviewStageHeightPx.takeIf { it > 0 }
                ?: dp(previewStageHeightDp)
            if (params.height != fixedStageHeight || params.weight != 0f) {
                params.height = fixedStageHeight
                params.weight = 0f
                previewFrame.layoutParams = params
            }
        } else if (params.height != 0 || params.weight != 1f) {
            params.height = 0
            params.weight = 1f
            previewFrame.layoutParams = params
        }
    }

    private fun setTimelinePanelMode(panelOpen: Boolean) {
        if (!::editorTimelineCard.isInitialized) return
        val params = editorTimelineCard.layoutParams as? LinearLayout.LayoutParams ?: return
        val targetHeight = dp(
            when {
                keyboardLayoutActive -> 88
                panelOpen -> 112
                else -> 220
            }
        )
        if (params.height != targetHeight) {
            params.height = targetHeight
            editorTimelineCard.layoutParams = params
            editorTimelineCard.requestLayout()
            (editorTimelineCard.parent as? View)?.requestLayout()
        }
    }

    private fun logEditorPanelGeometry(state: String) {
        if (!timelineSyncTestEnabled ||
            !::previewFrame.isInitialized ||
            !::editorTimelineCard.isInitialized
        ) return
        val canvasLocation = IntArray(2)
        val timelineLocation = IntArray(2)
        val panelLocation = IntArray(2)
        val rootLocation = IntArray(2)
        previewCanvas.getLocationOnScreen(canvasLocation)
        editorTimelineCard.getLocationOnScreen(timelineLocation)
        editorPanelScroll.getLocationOnScreen(panelLocation)
        val root = editorTimelineCard.parent as? View
        root?.getLocationOnScreen(rootLocation)
        android.util.Log.i(
            "EditorPanelLayoutTest",
            "EDITOR_PANEL_GEOMETRY state=" + state +
                " canvas=" + previewCanvas.width + "x" + previewCanvas.height + "@" +
                canvasLocation[0] + "," + canvasLocation[1] +
                " timeline=" + editorTimelineCard.width + "x" + editorTimelineCard.height + "@" +
                timelineLocation[0] + "," + timelineLocation[1] +
                " panel=" + editorPanelScroll.width + "x" + editorPanelScroll.height + "@" +
                panelLocation[0] + "," + panelLocation[1] +
                " root=" + (root?.width ?: 0) + "x" + (root?.height ?: 0) + "@" +
                rootLocation[0] + "," + rootLocation[1]
        )
    }

    /**
     * A hidden panel changes the height of the root's wrap-content bottom sheet.
     * Wait for the next completed layout pass before recording geometry; reading
     * bounds inside the animation end callback can capture the previous frame.
     */
    private fun logEditorPanelGeometryAfterLayout(
        state: String,
        previewSnapshotReason: String? = null
    ) {
        if (!timelineSyncTestEnabled ||
            !::previewFrame.isInitialized ||
            !::editorTimelineCard.isInitialized
        ) return
        val observer = previewFrame.viewTreeObserver
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (previewFrame.viewTreeObserver.isAlive) {
                    previewFrame.viewTreeObserver.removeOnPreDrawListener(this)
                }
                previewFrame.post {
                    logEditorPanelGeometry(state)
                    previewSnapshotReason?.let { logPreviewCanvasTestSnapshot(it) }
                }
                return true
            }
        }
        observer.addOnPreDrawListener(listener)
        previewFrame.requestLayout()
        (previewFrame.parent as? View)?.requestLayout()
    }

    /** Log the actual post-IME location of the sticky text-panel return button for emulator taps. */
    private fun logTextPanelReturnBoundsAfterLayout() {
        if (!timelineSyncTestEnabled || !::editorPanelReturnButton.isInitialized) return
        val target = editorPanelReturnButton
        val observer = target.viewTreeObserver
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (target.viewTreeObserver.isAlive) {
                    target.viewTreeObserver.removeOnPreDrawListener(this)
                }
                val location = IntArray(2)
                target.getLocationOnScreen(location)
                val visible = target.isShown && target.width > 0 && target.height > 0
                android.util.Log.i(
                    "EditorTouchTest",
                    "TEXT_PANEL_RETURN_BOUNDS visible=$visible x=${location[0]} y=${location[1]} " +
                        "width=${target.width} height=${target.height}"
                )
                return true
            }
        }
        // applyKeyboardMode() has already requested the root layout. The next
        // pre-draw will contain the post-IME bounds; requesting another layout on
        // this full-width button only adds avoidable hierarchy churn.
        observer.addOnPreDrawListener(listener)
    }

    private fun installResponsiveEditorLayout(
        root: LinearLayout,
        previewFrame: FrameLayout,
        timelineCard: LinearLayout,
        panelScroll: ScrollView,
        statusView: TextView,
        bottomDock: View,
        bottomSheet: View,
        topBar: LinearLayout,
        rulerAwareTimelineRefresh: () -> Unit
    ) {
        var insetLeft = 0
        var insetTop = 0
        var insetRight = 0
        var insetBottom = 0
        var imeInsetBottom = 0

        fun applySafeRootPadding(imeVisible: Boolean, viewportHeight: Int) {
            // On some devices adjustResize already excludes the IME. On edge-to-edge
            // devices that keep the full viewport, reserve the keyboard inset ourselves.
            val resizedForIme = imeVisible &&
                maxEditorViewportHeightPx - viewportHeight > dp(150)
            val keyboardBottom = if (imeVisible && !resizedForIme) imeInsetBottom else 0
            root.setPadding(
                dp(if (imeVisible) 4 else 8) + insetLeft,
                dp(if (imeVisible) 2 else 4) + insetTop,
                dp(if (imeVisible) 4 else 8) + insetRight,
                dp(if (imeVisible) 2 else 4) + maxOf(insetBottom, keyboardBottom)
            )
            // bottomSheet is a child of the vertical root, not a FrameLayout
            // overlay. Root padding is therefore the single source of safe insets.
        }

        fun applyKeyboardMode(imeVisible: Boolean, viewportHeight: Int) {
            if (imeVisible == keyboardLayoutActive) {
                applySafeRootPadding(imeVisible, viewportHeight)
                return
            }
            val availableHeight = viewportHeight.takeIf { it > 0 } ?: maxEditorViewportHeightPx
            keyboardLayoutActive = imeVisible
            applyingResponsiveLayout = true
            try {
                // Keep the measured project preview fixed during keyboard mode
                // and while any detail tool panel is open.
                applyPreviewStageSizing()

                if (::editorPanelScroll.isInitialized &&
                    editorPanelScroll.visibility == View.VISIBLE &&
                    activeEditorPanel != null
                ) {
                    val panelParams = editorPanelScroll.layoutParams as? LinearLayout.LayoutParams
                    if (panelParams != null) {
                        val basePanelHeight = when {
                            activeEditorPanel == "clipVolume" -> if (imeVisible) 112 else 150
                            activeEditorPanel == "text" && imeVisible -> 68
                            else -> if (imeVisible) 124 else 196
                        }
                        val stickyHeaderHeight = if (!imeVisible && activeEditorPanel != null &&
                            ::editorPanelReturnButton.isInitialized &&
                            editorPanelReturnButton.visibility == View.VISIBLE
                        ) 40 else 0
                        panelParams.height = dp((basePanelHeight - stickyHeaderHeight).coerceAtLeast(64))
                        editorPanelScroll.layoutParams = panelParams
                    }
                }

                // The keyboard is a temporary text-entry mode. Collapse every
                // nonessential row around the project canvas; keeping the playback
                // controls and sticky panel header visible here cuts the actual 9:16
                // canvas almost in half on a short viewport.
                timelineCard.visibility = if (imeVisible) View.GONE else View.VISIBLE
                setTimelinePanelMode(panelOpen = activeEditorPanel != null)
                // Keep the transport control available while editing a layer or
                // using a contextual panel. Only the keyboard may temporarily hide it.
                centeredPlaybackRow.visibility =
                    if (imeVisible) View.GONE else View.VISIBLE
                if (::editorPanelReturnButton.isInitialized) {
                    editorPanelReturnButton.visibility =
                        if (!imeVisible && activeEditorPanel != null &&
                            editorPanelScroll.visibility == View.VISIBLE
                        ) View.VISIBLE else View.GONE
                }
                if (::textLayerList.isInitialized) {
                    (textLayerList.parent as? View)?.visibility =
                        if (imeVisible && activeEditorPanel == "text") View.GONE else View.VISIBLE
                }

                // Hide the global dock while a detail panel owns the controls.
                bottomDock.visibility =
                    if (imeVisible || activeEditorPanel != null) View.GONE else View.VISIBLE
                statusView.visibility = if (imeVisible) View.GONE else View.VISIBLE
                if (topBar.childCount > 4) {
                    val topAction = topBar.getChildAt(4) as? Button
                    if (topAction != null) {
                        topAction.visibility = View.VISIBLE
                        if (imeVisible) {
                            topAction.text = "Bitti ✓"
                            topAction.contentDescription = "Metin girişini tamamla"
                            topAction.setOnClickListener {
                                if (clipToolsMode && activeEditorPanel == "text") {
                                    // Finish must dismiss the IME as well as close the
                                    // composer. Otherwise returnToClipToolStrip sees the
                                    // stale keyboard mode and keeps the text dock hidden.
                                    val focusedView = currentFocus
                                    val token = focusedView?.windowToken ?: root.windowToken
                                    val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                        as? android.view.inputmethod.InputMethodManager
                                    keyboard?.hideSoftInputFromWindow(token, 0)
                                    focusedView?.clearFocus()
                                    applyKeyboardMode(false, root.height)
                                    finishTextHistoryEdit()
                                    closeVisualLayerPanel("text")
                                } else {
                                    val focusedView = currentFocus
                                    val token = focusedView?.windowToken ?: root.windowToken
                                    val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                        as? android.view.inputmethod.InputMethodManager
                                    keyboard?.hideSoftInputFromWindow(token, 0)
                                    focusedView?.clearFocus()
                                }
                            }
                        } else {
                            topAction.text = "Dışa aktar ›"
                            topAction.contentDescription = "Dışa aktarma ayarlarını aç"
                            topAction.setOnClickListener { showEditorPanel("export") }
                        }
                    }
                }

                applySafeRootPadding(imeVisible, availableHeight)
                if (imeVisible) {
                    timelineCard.setPadding(dp(5), dp(2), dp(5), dp(2))
                } else {
                    timelineCard.setPadding(dp(8), dp(5), dp(8), dp(5))
                }
                rulerAwareTimelineRefresh()
                panelScroll.requestLayout()
                root.requestLayout()
                if (!imeVisible && activeEditorPanel == "text" &&
                    editorPanelScroll.visibility == View.VISIBLE
                ) {
                    // Keyboard dismissal moves this sibling control. Capture its
                    // measured post-layout bounds for the smoke test without dumping
                    // the large timeline accessibility hierarchy a second time.
                    logTextPanelReturnBoundsAfterLayout()
                }
            } finally {
                applyingResponsiveLayout = false
            }
        }

        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (applyingResponsiveLayout) return@addOnLayoutChangeListener
            val viewportHeight = view.height
            if (viewportHeight <= 0) return@addOnLayoutChangeListener
            if (!previewHeightAutoSized && !keyboardLayoutActive) {
                val density = resources.displayMetrics.density.coerceAtLeast(1f)
                val viewportDp = (viewportHeight / density).toInt()
                compactEditorLayout = viewportDp < 820
                // The preview receives whatever height remains after the real
                // timeline rows, status strip and pinned bottom dock are measured.
                previewDefaultStageHeightDp = (viewportDp * 0.42f).toInt().coerceIn(190, 390)
                previewStageHeightDp = previewDefaultStageHeightDp
                val previewParams = previewFrame.layoutParams as? LinearLayout.LayoutParams
                if (previewParams != null) {
                    previewParams.height = 0
                    previewParams.weight = 1f
                    previewFrame.layoutParams = previewParams
                }
                previewHeightAutoSized = true

                // Reserve room for real tools and the multi-track timeline on shorter phones.
                if (compactEditorLayout) {
                    view.setPadding(dp(4), dp(2), dp(4), dp(2))
                }
                timelineCard.setPadding(
                    dp(if (compactEditorLayout) 5 else 8),
                    dp(if (compactEditorLayout) 2 else 5),
                    dp(if (compactEditorLayout) 5 else 8),
                    dp(if (compactEditorLayout) 2 else 5)
                )
                rulerAwareTimelineRefresh()
            }
            if (!keyboardLayoutActive && viewportHeight > maxEditorViewportHeightPx) {
                maxEditorViewportHeightPx = viewportHeight
            }
            if (maxEditorViewportHeightPx == 0) maxEditorViewportHeightPx = viewportHeight

            val rootInsets = view.rootWindowInsets
            val imeVisible = if (Build.VERSION.SDK_INT >= 30 && rootInsets != null) {
                rootInsets.isVisible(WindowInsets.Type.ime())
            } else {
                maxEditorViewportHeightPx - viewportHeight > dp(150)
            }
            if (imeVisible != keyboardLayoutActive) {
                applyKeyboardMode(imeVisible, viewportHeight)
            } else if (!imeVisible && !previewFocusMode && activeEditorPanel == null) {
                val params = previewFrame.layoutParams as? LinearLayout.LayoutParams
                if (params != null && (params.height != 0 || params.weight != 1f)) {
                    applyingResponsiveLayout = true
                    params.height = 0
                    params.weight = 1f
                    previewFrame.layoutParams = params
                    applyingResponsiveLayout = false
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                insetLeft = bars.left
                insetTop = bars.top
                insetRight = bars.right
                insetBottom = bars.bottom
                imeInsetBottom = ime.bottom
                val imeVisible = insets.isVisible(WindowInsets.Type.ime())
                view.post {
                    if (imeVisible != keyboardLayoutActive) {
                        applyKeyboardMode(imeVisible, view.height)
                    }
                    applySafeRootPadding(imeVisible, view.height)
                }
                insets
            }
            root.requestApplyInsets()
        }
    }

    /**
     * The outer previewFrame is a dark work stage. previewCanvas is the exact
     * project frame: video, paused stills, text, image overlays and touch layers
     * all share its bounds, so letterbox/workspace pixels can never be edited
     * or exported as part of the composition.
     */
    private fun updatePreviewCanvasSize() {
        if (!::previewFrame.isInitialized || !::previewCanvas.isInitialized || !::playerView.isInitialized) return
        val stageWidth = previewFrame.width
        val stageHeight = previewFrame.height
        if (stageWidth <= 0 || stageHeight <= 0) return

        // Keep one fixed project aspect ratio across the entire timeline.
        // Explicit output framing wins; SOURCE uses the first main-video clip.
        val aspect = exportCanvasPreset.aspectRatio
            ?: clips.firstOrNull()?.let { timelineVideoAspectRatio(it.uri) }
                ?.takeIf { it.isFinite() && it > 0f }
            ?: TimelineThumbnailMath.DEFAULT_SOURCE_ASPECT_RATIO
        val fittedCanvasBounds = PreviewCanvasMath.fit(stageWidth, stageHeight, aspect) ?: return
        val captureReferenceCanvas = !keyboardLayoutActive && !previewFocusMode &&
            activeEditorPanel == null
        if (captureReferenceCanvas) {
            // Record the actual settled project canvas before any panel or keyboard opens.
            referencePreviewCanvasWidth = fittedCanvasBounds.width
            referencePreviewCanvasHeight = fittedCanvasBounds.height
            referencePreviewStageHeightPx = stageHeight
        }
        // Keep the project itself pixel-identical while tools are open. The dark
        // surrounding work stage may reflow, but the editable/exportable canvas may not.
        val preserveProjectCanvas = !captureReferenceCanvas &&
            !previewFocusMode &&
            keyboardLayoutActive &&
            referencePreviewCanvasWidth > 0 &&
            referencePreviewCanvasHeight > 0
        val canvasWidth = if (preserveProjectCanvas) {
            referencePreviewCanvasWidth
        } else {
            fittedCanvasBounds.width
        }
        val canvasHeight = if (preserveProjectCanvas) {
            referencePreviewCanvasHeight
        } else {
            fittedCanvasBounds.height
        }
        val canvasBounds = PreviewCanvasMath.fit(stageWidth, stageHeight, aspect) ?: return
        val stageScreenLocation = IntArray(2)
        previewFrame.getLocationOnScreen(stageScreenLocation)
        val metrics = "stage=${stageWidth}x${stageHeight} canvas=${canvasWidth}x${canvasHeight} " +
            "offset=${canvasBounds.left},${canvasBounds.top} origin=${stageScreenLocation[0]},${stageScreenLocation[1]} aspect=$aspect"
        if (metrics != lastPreviewCanvasMetrics) {
            lastPreviewCanvasMetrics = metrics
            if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                android.util.Log.i("PreviewCanvasTest", "PREVIEW_CANVAS_BOUNDS $metrics")
            }
        }

        val canvasParams = previewCanvas.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(canvasWidth, canvasHeight, Gravity.CENTER)
        if (canvasParams.width != canvasWidth || canvasParams.height != canvasHeight ||
            canvasParams.gravity != Gravity.CENTER
        ) {
            canvasParams.width = canvasWidth
            canvasParams.height = canvasHeight
            canvasParams.gravity = Gravity.CENTER
            previewCanvas.layoutParams = canvasParams
        }

        val playerParams = playerView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (playerParams.width != ViewGroup.LayoutParams.MATCH_PARENT ||
            playerParams.height != ViewGroup.LayoutParams.MATCH_PARENT
        ) {
            playerParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            playerParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            playerParams.gravity = Gravity.CENTER
            playerView.layoutParams = playerParams
        }
        if (::previewTextOverlay.isInitialized) {
            previewTextOverlays.forEach { overlay ->
                overlay.maxWidth = (canvasWidth - dp(16)).coerceAtLeast(dp(80))
            }
            updatePreviewTextOverlay()
        }
        updateClipSelectionChrome()
        updateOverlaySelectionChrome()
    }

    private fun setPreviewStageHeight(heightDp: Int) {
        previewStageHeightDp = heightDp.coerceIn(150, 460)
        if (!::previewFrame.isInitialized) return
        if (!keyboardLayoutActive && !previewFocusMode) {
            val params = previewFrame.layoutParams as? LinearLayout.LayoutParams
            if (params != null && (params.height != dp(previewStageHeightDp) || params.weight != 0f)) {
                params.height = dp(previewStageHeightDp)
                params.weight = 0f
                previewFrame.layoutParams = params
            }
        }
        updatePreviewCanvasSize()
        if (::status.isInitialized) status.text = "Video önizleme alanı: ${previewStageHeightDp} dp."
    }

    private fun adjustPreviewStageHeight(deltaDp: Int) {
        setPreviewStageHeight(previewStageHeightDp + deltaDp)
    }

    private fun togglePreviewFocusMode() {
        val root = previewFrame.parent as? LinearLayout ?: return
        previewFocusMode = !previewFocusMode
        if (previewFocusMode) {
            previewFocusOriginalVisibility.clear()
            // Keep the fullscreen exit affordance near the top safe area and move
            // the same play/time controls onto the preview, as in CapCut.
            (previewFocusButton.parent as? ViewGroup)?.removeView(previewFocusButton)
            (timelinePlayheadLabel.parent as? ViewGroup)?.removeView(timelinePlayheadLabel)
            (timelinePlayButton.parent as? ViewGroup)?.removeView(timelinePlayButton)
            fullscreenPlaybackOverlay = FrameLayout(this).apply {
                setBackgroundColor(Color.argb(150, 0, 0, 0))
                addView(
                    timelinePlayheadLabel,
                    FrameLayout.LayoutParams(dp(142), dp(40), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                        leftMargin = dp(12)
                    }
                )
                addView(
                    timelinePlayButton,
                    FrameLayout.LayoutParams(dp(48), dp(44), Gravity.CENTER)
                )
            }
            previewFrame.addView(
                fullscreenPlaybackOverlay,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM)
            )
            previewFrame.addView(
                previewFocusButton,
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(12)
                    rightMargin = dp(12)
                }
            )
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index)
                if (child !== previewFrame) {
                    previewFocusOriginalVisibility[child] = child.visibility
                    child.visibility = View.GONE
                }
            }
            root.setPadding(dp(4), dp(4), dp(4), dp(4))
            val params = previewFrame.layoutParams as LinearLayout.LayoutParams
            params.height = 0
            params.weight = 1f
            previewFrame.layoutParams = params
            previewFocusButton.text = "↙"
            previewFocusButton.contentDescription = "Düzenleme ekranına dön"
        } else {
            // Return the same controls and click handlers to their normal rows.
            (previewFocusButton.parent as? ViewGroup)?.removeView(previewFocusButton)
            (fullscreenPlaybackOverlay.parent as? ViewGroup)?.removeView(fullscreenPlaybackOverlay)
            playbackLeft.addView(
                previewFocusButton,
                0,
                LinearLayout.LayoutParams(dp(38), dp(36))
            )
            // Restore the time readout to the current ruler row after leaving
            // fullscreen; the ruler may have been rebuilt while focus mode was active.
            attachTimelinePlayheadLabelToRulerHeader()
            centeredPlaybackRow.addView(
                timelinePlayButton,
                FrameLayout.LayoutParams(dp(46), dp(38), Gravity.CENTER)
            )
            previewFocusOriginalVisibility.forEach { (view, visibility) -> view.visibility = visibility }
            previewFocusOriginalVisibility.clear()
            root.setPadding(dp(8), dp(4), dp(8), dp(4))
            val params = previewFrame.layoutParams as LinearLayout.LayoutParams
            params.height = 0
            params.weight = 1f
            previewFrame.layoutParams = params
            previewFocusButton.text = "⛶"
            previewFocusButton.contentDescription = "Videoyu geniş ekranda aç"
        }
        previewFrame.requestLayout()
        updatePreviewCanvasSize()
    }

    private fun makeClipDockTool(
        symbol: String,
        title: String,
        description: String = title,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        text = "$symbol\n$title"
        contentDescription = description
        isAllCaps = false
        textSize = 10f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(205, 216, 228))
        minWidth = dp(58)
        minimumWidth = dp(58)
        minHeight = dp(58)
        setPadding(dp(2), dp(2), dp(2), dp(2))
        maxLines = 2
        background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        isHapticFeedbackEnabled = true
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    /** Stage one: replace the global dock with one compact horizontal clip-tool strip. */
    private fun enterClipTools() {
        if (!::editorDock.isInitialized || !::editorPanelScroll.isInitialized) return
        finishTextHistoryEdit()
        logEditorPanelGeometry("before-open:clip-tools")
        clipToolsMode = true
        textToolsDockActive = false
        activeClipTool = null
        activeEditorPanel = null
        selectedTextLayerId = null
        selectedOverlayId = null
        updatePreviewTextOverlay()
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        updateTextOverlayEditToggle()
        editorPanels.values.forEach { it.visibility = View.GONE }
        editorPanelScroll.animate().cancel()
        editorPanelScroll.visibility = View.GONE
        editorPanelScroll.translationY = 0f
        editorPanelScroll.alpha = 1f

        editorDock.removeAllViews()
        val tools = listOf(
            Triple("‹", "Geri", "Ana araçlara dön"),
            Triple("⌁", "Kırp", "Kırpma ayarlarını aç"),
            Triple("♫", "Ses düzeyi", "Orijinal video sesini ayarla"),
            Triple("✂", "Böl", "Seçili klibi oynatma çizgisinde böl"),
            Triple("▧", "Kapak", "Seçili klibin kapak karesini seç"),
            Triple("▤", "Sil", "Seçili klibi sil")
        )
        tools.forEach { (symbol, title, description) ->
            val action: () -> Unit = when (title) {
                "Geri" -> ({ exitClipTools() })
                "Kırp" -> ({
                    activeClipTool = "trim"
                    selectedClipLabel.text = if (selectedClipIndex in clips.indices) {
                        clips[selectedClipIndex].title
                    } else "Önce zaman çizelgesinden bir video seç."
                    showEditorPanel("clip")
                })
                "Ses düzeyi" -> ({
                    activeClipTool = "volume"
                    clipVolumeSeek.progress = sourceAudioVolume
                    clipVolumeLabel.text = "Orijinal video sesi: $sourceAudioVolume%"
                    showEditorPanel("clipVolume")
                })
                "Böl" -> ({ splitSelectedClipAtPlayhead() })
                "Kapak" -> ({ showClipCoverPicker() })
                "Sil" -> ({ removeSelectedClip() })
                else -> ({})
            }
            editorDock.addView(
                makeClipDockTool(symbol, title, description, action),
                LinearLayout.LayoutParams(dp(60), dp(58))
            )
        }
        editorDockScroll.scrollTo(0, 0)
        editorDockScroll.translationY = dp(24).toFloat()
        editorDockScroll.animate()
            .translationY(0f)
            .setDuration(180L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        logEditorPanelGeometry("clip-tools")
    }

    /** Stage two: return from the expanded tool content to the single tool strip. */
    private fun closeVisualLayerPanel(panelName: String) {
        if (timelineSyncTestEnabled && panelName == "text") {
            android.util.Log.i(
                "EditorTouchTest",
                "TEXT_PANEL_RETURN_TAPPED activePanel=$activeEditorPanel clipToolsMode=$clipToolsMode"
            )
        }
        if (clipToolsMode) {
            returnToClipToolStrip()
        } else if (activeEditorPanel == panelName) {
            toggleEditorPanel(panelName)
        }
    }

    private fun returnToClipToolStrip() {
        if (!clipToolsMode) return
        if (::editorPanelReturnButton.isInitialized) editorPanelReturnButton.visibility = View.GONE
        activeEditorPanel = null
        activeClipTool = null
        applyPreviewStageSizing()
        setTimelinePanelMode(panelOpen = false)
        if (::centeredPlaybackRow.isInitialized) {
            centeredPlaybackRow.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        if (::editorDockScroll.isInitialized) {
            editorDockScroll.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        editorPanels.values.forEach { it.visibility = View.GONE }
        if (editorPanelScroll.visibility == View.VISIBLE) {
            editorPanelScroll.animate().cancel()
            val distance = editorPanelScroll.height.takeIf { it > 0 } ?: dp(160)
            editorPanelScroll.animate()
                .translationY(distance.toFloat())
                .alpha(0f)
                .setDuration(160L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    if (clipToolsMode && activeEditorPanel == null) {
                        editorPanelScroll.visibility = View.GONE
                        editorPanelScroll.translationY = 0f
                        editorPanelScroll.alpha = 1f
                        editorPanelScroll.requestLayout()
                        (editorPanelScroll.parent as? View)?.requestLayout()
                        logEditorPanelGeometryAfterLayout("clip-tool-strip")
                    }
                }
                .start()
        } else {
            editorPanelScroll.visibility = View.GONE
            editorPanelScroll.requestLayout()
            (editorPanelScroll.parent as? View)?.requestLayout()
            logEditorPanelGeometryAfterLayout("clip-tool-strip")
        }
        val focused = currentFocus
        val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        focused?.windowToken?.let { keyboard?.hideSoftInputFromWindow(it, 0) }
        focused?.clearFocus()
        editorPanelScroll.scrollTo(0, 0)
    }

    /** Leave the contextual clip tools and restore the global editor dock. */
    private fun exitClipTools() {
        if (!clipToolsMode) return
        val returningFromTextTools = textToolsDockActive
        clipToolsMode = false
        textToolsDockActive = false
        activeClipTool = null
        activeEditorPanel = null
        applyPreviewStageSizing()
        setTimelinePanelMode(panelOpen = false)
        if (::centeredPlaybackRow.isInitialized) {
            centeredPlaybackRow.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        if (::editorDockScroll.isInitialized) {
            editorDockScroll.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        updateTextOverlayEditToggle()
        editorPanels.values.forEach { it.visibility = View.GONE }
        editorPanelScroll.animate().cancel()
        editorPanelScroll.visibility = View.GONE
        editorPanelScroll.translationY = 0f
        editorPanelScroll.alpha = 1f
        editorDock.removeAllViews()
        editorTabButtons.forEach { (key, button) ->
            editorDock.addView(button, LinearLayout.LayoutParams(dp(52), dp(58)).apply {
                if (key != "clip") leftMargin = dp(2)
            })
            button.background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            button.setTextColor(Color.rgb(205, 216, 228))
        }
        editorDockScroll.scrollTo(0, 0)
        logEditorPanelGeometryAfterLayout(
            state = "closed",
            previewSnapshotReason = if (returningFromTextTools) "text-panel-close" else null
        )
    }

    private fun showEditorPanel(name: String) {
        if (activeEditorPanel != name) finishTextHistoryEdit()
        // Capture the real pre-panel geometry before panel mode changes timeline
        // sizing. Logging after setTimelinePanelMode(true) records the resized
        // layout as the baseline and makes the emulator compare the wrong state.
        val panelWasVisible = ::editorPanelScroll.isInitialized &&
            editorPanelScroll.visibility == View.VISIBLE
        if (!panelWasVisible) logEditorPanelGeometry("before-open:" + name)

        // Keep the selected track's contextual dock alive while its detail sheet
        // is open. Closing the sheet returns to the same track tools; it must not
        // silently replace them with the global editor tabs.
        activeEditorPanel = name
        applyPreviewStageSizing()
        setTimelinePanelMode(panelOpen = true)
        // Detail controls may replace the global dock, but the playback row
        // remains pinned above the timeline. Only the software keyboard hides it.
        if (::centeredPlaybackRow.isInitialized) {
            centeredPlaybackRow.visibility =
                if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        if (::editorDockScroll.isInitialized) editorDockScroll.visibility = View.GONE
        if (::editorPanelReturnButton.isInitialized) {
            // Every contextual panel needs a visible, reachable way back to
            // the editor dock. The global dock is intentionally hidden while a
            // panel owns the workspace, so export and audio must not trap users.
            editorPanelReturnButton.visibility =
                if (!keyboardLayoutActive) View.VISIBLE else View.GONE
        }
        if (name == "overlay") loadOverlayControls()
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        if (::editorPanelScroll.isInitialized) {
            val wasVisible = editorPanelScroll.visibility == View.VISIBLE
            val params = editorPanelScroll.layoutParams as? LinearLayout.LayoutParams
            if (params != null) {
                val basePanelHeight = when (name) {
                    "clipVolume" -> if (keyboardLayoutActive) 112 else 150
                    // Keep the text composer within the same measured bottom-sheet
                    // budget as the other editor panels. Its contents scroll vertically;
                    // the input row and category tabs remain at the top and stay reachable.
                    "text" -> if (keyboardLayoutActive) 68 else 196
                    else -> if (keyboardLayoutActive) 124 else 196
                }
                // The return button is a sibling above the scroll view only when the
                // keyboard is hidden. Do not reserve its height while it is GONE.
                val stickyHeaderHeight = if (!keyboardLayoutActive &&
                    ::editorPanelReturnButton.isInitialized &&
                    editorPanelReturnButton.visibility == View.VISIBLE
                ) 40 else 0
                params.height = dp((basePanelHeight - stickyHeaderHeight).coerceAtLeast(72))
                editorPanelScroll.layoutParams = params
            }
            editorPanelScroll.visibility = View.VISIBLE
            editorPanelScroll.animate().cancel()
            if (wasVisible) {
                // Switching tools reuses the same sheet without replaying its entrance.
                editorPanelScroll.translationY = 0f
                editorPanelScroll.alpha = 1f
                editorPanelScroll.post { logEditorPanelGeometry("switch:" + name) }
            } else {
                // The details panel rises from the dock inside the measured
                // workspace. Its height is reserved before the timeline is drawn,
                // so neither the timeline nor its touch targets are covered.
                editorPanelScroll.alpha = 0f
                editorPanelScroll.translationY = editorPanelScroll.layoutParams.height.toFloat()
                editorPanelScroll.post {
                    if (activeEditorPanel != null &&
                        editorPanelScroll.visibility == View.VISIBLE
                    ) {
                        editorPanelScroll.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(220L)
                            .setInterpolator(android.view.animation.DecelerateInterpolator())
                            .withEndAction { logEditorPanelGeometry("open:" + name) }
                            .start()
                    }
                }
            }
        }
        textOverlayEditingEnabled = name == "text"
        updateTextOverlayEditToggle()
        if (::editorPanelScroll.isInitialized) editorPanelScroll.scrollTo(0, 0)
        editorPanels.forEach { (key, panel) ->
            panel.visibility = if (key == name) View.VISIBLE else View.GONE
        }
        editorTabButtons.forEach { (key, button) ->
            val selected = key == name
            button.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (selected) Color.rgb(34, 48, 61) else Color.TRANSPARENT)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(if (selected) 1 else 0),
                    if (selected) Color.rgb(57, 220, 190) else Color.TRANSPARENT)
            }
            button.setTextColor(if (selected) Color.rgb(86, 231, 200) else Color.rgb(205, 216, 228))
        }
        if (name == "export") status.text = "Projeyi kaydedebilir veya MP4 olarak dışa aktarabilirsin."
    }

    private fun updateTextOverlayEditToggle() {
        if (!::textOverlayEditToggle.isInitialized) return
        val enabled = textOverlayEditingEnabled && activeEditorPanel == "text"
        textOverlayEditToggle.text = if (enabled) {
            "Önizlemede yazı düzenleme: AÇIK  ·  kapat"
        } else {
            "Önizlemede yazı düzenleme: KAPALI  ·  aç"
        }
        textOverlayEditToggle.setTextColor(if (enabled) Color.rgb(5, 25, 29) else Color.WHITE)
        textOverlayEditToggle.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (enabled) Color.rgb(57, 220, 190) else Color.rgb(27, 39, 54))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), if (enabled) Color.rgb(100, 245, 218) else Color.rgb(42, 59, 77))
        }
        textOverlayEditToggle.contentDescription = if (enabled) {
            "Önizleme üzerindeki yazıyı sürükleme, iki parmakla boyutlandırma ve döndürme açık. Kapatmak için dokun."
        } else {
            "Önizleme üzerindeki yazıyı sürükleme, iki parmakla boyutlandırma ve döndürme kapalı. Açmak için dokun."
        }
        applyPreviewTouchPriority()
    }

    /** Tapping the currently selected tool a second time closes its panel. */
    private fun toggleEditorPanel(name: String) {
        if (activeEditorPanel != name) {
            showEditorPanel(name)
            return
        }
        if (::editorPanelReturnButton.isInitialized) editorPanelReturnButton.visibility = View.GONE
        activeEditorPanel = null
        applyPreviewStageSizing()
        setTimelinePanelMode(panelOpen = false)
        if (::centeredPlaybackRow.isInitialized) {
            centeredPlaybackRow.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        if (::editorDockScroll.isInitialized) {
            editorDockScroll.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        if (::editorPanelScroll.isInitialized && editorPanelScroll.visibility == View.VISIBLE) {
            editorPanelScroll.animate().cancel()
            val exitDistance = editorPanelScroll.height
                .takeIf { it > 0 } ?: dp(if (keyboardLayoutActive) 124 else 196)
            editorPanelScroll.animate()
                .translationY(exitDistance.toFloat())
                .alpha(0f)
                .setDuration(180L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    if (activeEditorPanel == null) {
                        editorPanels.values.forEach { it.visibility = View.GONE }
                        editorPanelScroll.visibility = View.GONE
                        editorPanelScroll.translationY = 0f
                        editorPanelScroll.alpha = 1f
                        Handler(Looper.getMainLooper()).post {
                            logEditorPanelGeometry("closed")
                            if (timelineSyncTestEnabled && name == "text") {
                                logPreviewCanvasTestSnapshot("text-panel-close")
                            }
                        }
                    }
                }
                .start()
        } else {
            editorPanels.values.forEach { it.visibility = View.GONE }
        }
        updateTextOverlayEditToggle()
        editorTabButtons.values.forEach { button ->
            button.background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            button.setTextColor(Color.rgb(205, 216, 228))
        }
        val focused = currentFocus
        val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        focused?.windowToken?.let { keyboard?.hideSoftInputFromWindow(it, 0) }
        focused?.clearFocus()
        if (::editorPanelScroll.isInitialized) editorPanelScroll.scrollTo(0, 0)
        if (timelineSyncTestEnabled && name == "text") {
            android.util.Log.i(
                "EditorTouchTest",
                "TEXT_PANEL_CLOSED activePanel=${activeEditorPanel ?: "none"} keyboardLayoutActive=$keyboardLayoutActive"
            )
        }
    }

    override fun onBackPressed() {
        // Android Back dismisses the IME before it navigates away from an editor
        // panel. Read the live WindowInsets as well as our layout flag: the IME
        // animation can make the cached flag briefly lag behind the real window,
        // and some IMEs temporarily leave currentFocus null while still visible.
        val rootInsets = window.decorView.rootWindowInsets
        val imeVisible = keyboardLayoutActive || (
            Build.VERSION.SDK_INT >= 30 &&
                rootInsets?.isVisible(WindowInsets.Type.ime()) == true
            )
        if (imeVisible) {
            val focusedView = currentFocus
            val token = focusedView?.windowToken ?: window.decorView.windowToken
            val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            if (token != null) keyboard?.hideSoftInputFromWindow(token, 0)
            focusedView?.clearFocus()
            // Consume this Back even if currentFocus was temporarily null. The
            // text/detail panel must remain open until the next Back press.
            return
        }
        val panel = activeEditorPanel
        if (panel != null) {
            toggleEditorPanel(panel)
            return
        }
        if (clipToolsMode) {
            exitClipTools()
            return
        }
        super.onBackPressed()
    }

    private fun refreshTimelineTracks() {
        if (!::timelineTracks.isInitialized) return
        normalizeMainVideoLaneOverlaps()
        if (timelineLifecycleDiagnosticsEnabled) {
            val caller = Throwable().stackTrace.getOrNull(2)?.let {
                "${it.className.substringAfterLast('.')}.${it.methodName}"
            } ?: "unknown"
            logTimelineLifecycle(
                "timelineRefresh",
                "caller=$caller rowsBefore=${timelineTracks.childCount}"
            )
        }
        // The scroll listener keeps this value current. Reading a freshly rebuilt
        // child view here can return zero before its posted scroll restoration runs.
        val preservedScrollX = pendingTimelineScrollX ?: timelineHorizontalScrollX
        pendingTimelineScrollX = null
        timelineHorizontalScrollX = preservedScrollX
        timelineTracks.removeAllViews()
        timelineScrollViews.clear()
        timelineScrollViews.add(timelineSharedScrollView)
        if (::timelinePlayheadLabel.isInitialized) updateTimelinePlayheadDisplay()

        if (!loadingTextLayerControls) syncSelectedTextLayerFromControls()
        val totalMs = totalOutputDurationMs()
        textLayers.forEach { layer ->
            val requestedEnd = if (layer.timingCustomized) {
                layer.endMs.coerceAtMost(totalMs)
            } else {
                totalMs
            }
            val interval = TextTimingMath.normalize(layer.startMs, requestedEnd, totalMs)
            layer.startMs = interval.startMs
            layer.endMs = interval.endMs
        }
        // Rebind the selected layer's time controls after clip edits, project loads,
        // or duration changes. This avoids stale labels from the previous video.
        if (::textStartSeek.isInitialized && ::textEndSeek.isInitialized && !loadingTextLayerControls) {
            selectedTextLayer()?.let { layer ->
                textStartMs = layer.startMs
                textEndMs = layer.endMs
                textTimingCustomized = layer.timingCustomized
            }
            updateTextControls(refreshTimeline = false)
        }
        val pxPerSecond = timelinePixelsPerSecond()

        fun widthBetween(startMs: Long, endMs: Long): Int =
            TimelineScaleMath.widthBetween(startMs, endMs, pxPerSecond)

        fun makeLane(
            tag: String,
            heightDp: Int = 30,
            laneKey: String = tag,
            reorderable: Boolean = true
        ): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Text trim tabs intentionally straddle their exact time boundary.
                // Let only the narrow edge tabs draw into the timeline's side gutter.
                if (tag.startsWith("Metin")) {
                    clipChildren = false
                    clipToPadding = false
                }
                setPadding(0, dp(1), 0, dp(1))
                this.tag = if (reorderable) laneKey else "__ruler__"
                isClickable = true
                setOnClickListener { clearTimelineClipSelection() }
            }
            val leadingPadding = View(this).apply {
                this.tag = "timeline-leading-padding"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val grip = TextView(this).apply {
                // Keep the existing drag handle while giving the video/audio/text
                // lanes their compact CapCut-style left-side affordance.
                text = when {
                    tag == "Video" -> if (keepSourceAudio.isChecked) "🔊\nKlip\nsesini" else "🔇\nKlip\nsesini"
                    tag == "Müzik" || tag == "Ses" -> "♫"
                    tag.startsWith("Metin") -> "T"
                    reorderable -> "⠿"
                    else -> tag
                }
                textSize = when {
                    tag == "Video" -> 9f
                    tag == "Müzik" || tag == "Ses" || tag.startsWith("Metin") -> 17f
                    else -> if (reorderable) 18f else 9f
                }
                setTextColor(Color.rgb(166, 184, 201))
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                contentDescription = if (reorderable) {
                    "$tag şeridi. Tutup yukarı veya aşağı sürükleyerek yerini değiştir."
                } else tag
            }
            if (reorderable) {
                row.addView(grip, LinearLayout.LayoutParams(timelineGripWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT))
                val sideAction: View = if (tag == "Video") {
                    val coverAction = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        isClickable = true
                        isFocusable = true
                        contentDescription = "Kapak görselini düzenle"
                        setOnClickListener {
                            if (clips.isNotEmpty()) showClipCoverPicker() else chooseVideo(true)
                        }
                    }
                    val tile = FrameLayout(this).apply {
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.rgb(37, 45, 55))
                            cornerRadius = dp(5).toFloat()
                            setStroke(dp(1), Color.rgb(78, 91, 105))
                        }
                        clipToOutline = true
                    }
                    val thumbnail = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        contentDescription = "Seçili klibin kapak karesi"
                    }
                    clipCoverThumbnailView = thumbnail
                    tile.addView(thumbnail, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ))
                    val editMark = TextView(this).apply {
                        text = "✎"
                        textSize = 13f
                        gravity = Gravity.CENTER
                        setTextColor(Color.WHITE)
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0x99000000.toInt())
                            cornerRadius = dp(10).toFloat()
                        }
                    }
                    tile.addView(editMark, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
                    coverAction.addView(tile, LinearLayout.LayoutParams(dp(36), dp(36)))
                    coverAction.addView(TextView(this).apply {
                        text = "Kapak"
                        textSize = 9f
                        gravity = Gravity.CENTER
                        setTextColor(Color.rgb(166, 184, 201))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)))
                    coverAction
                } else {
                    TextView(this).apply {
                        text = when {
                            tag == "Müzik" || tag == "Ses" -> "Ses\nekle"
                            tag == "Metin" || tag == "Metin 1" -> "Metin\nekle"
                            else -> ""
                        }
                        textSize = 9f
                        gravity = Gravity.CENTER
                        setTextColor(Color.rgb(166, 184, 201))
                        isClickable = text.isNotBlank()
                        isFocusable = text.isNotBlank()
                        contentDescription = text.toString().replace("\n", " ")
                        setOnClickListener {
                            when (tag) {
                                "Müzik", "Ses" -> showEditorPanel("audio")
                                "Metin", "Metin 1" -> showEditorPanel("text")
                            }
                        }
                    }
                }
                row.addView(sideAction, LinearLayout.LayoutParams(timelineSideActionWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT))
                // The header is the first horizontally scrolling item. The
                // zero-time spacer follows it so the clip still begins beneath
                // the fixed centre playhead, but the header itself scrolls away
                // instead of remaining as a left-side gutter over later times.
                row.addView(
                    leadingPadding,
                    LinearLayout.LayoutParams(
                        timelineLeadingPaddingWidth(resources.displayMetrics.widthPixels),
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            if (reorderable && tag == "Video") {
                grip.contentDescription = if (keepSourceAudio.isChecked) {
                    "Klip sesini kapat"
                } else "Klip sesini aç"
                grip.setOnClickListener {
                    keepSourceAudio.isChecked = !keepSourceAudio.isChecked
                    player?.volume = if (keepSourceAudio.isChecked) sourceAudioVolume / 100f else 0f
                    grip.text = if (keepSourceAudio.isChecked) "🔊\nKlip\nsesini" else "🔇\nKlip\nsesini"
                    grip.contentDescription = if (keepSourceAudio.isChecked) {
                        "Klip sesini kapat"
                    } else "Klip sesini aç"
                }
            }
            } else {
                // The ruler's left header is the CapCut-style home for the
                // current/total playback time. Keep its width identical to the
                // media-lane control gutter so every timeline zero edge stays aligned.
                timelineRulerHeader = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), 0, dp(2), 0)
                    contentDescription = "Zaman çizelgesi cetvel satırı"
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                }
                attachTimelinePlayheadLabelToRulerHeader()
                // The ruler keeps its time readout adjacent to the zero-time
                // spacer; only media/action headers move ahead of that spacer.
                row.addView(
                    leadingPadding,
                    LinearLayout.LayoutParams(
                        timelineLeadingPaddingWidth(resources.displayMetrics.widthPixels),
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                row.addView(timelineRulerHeader, LinearLayout.LayoutParams(timelineHeaderGutterWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT))
            }

            if (reorderable) {
                var downRawY = 0f
                var moved = false
                grip.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            activeProjectHistorySnapshot = beginProjectHistoryGesture()
                            downRawY = event.rawY
                            moved = false
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val deltaY = event.rawY - downRawY
                            if (kotlin.math.abs(deltaY) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                                moved = true
                                val location = IntArray(2)
                                timelineTracks.getLocationOnScreen(location)
                                val localY = (event.rawY - location[1]).toInt()
                                val currentIndex = timelineTracks.indexOfChild(row)
                                var targetIndex = timelineTracks.childCount
                                for (index in 0 until timelineTracks.childCount) {
                                    val candidate = timelineTracks.getChildAt(index)
                                    if (candidate === row || candidate.tag == "__ruler__") continue
                                    if (localY < candidate.top + candidate.height / 2) {
                                        targetIndex = index
                                        break
                                    }
                                }
                                if (currentIndex >= 0 && targetIndex != currentIndex) {
                                    timelineTracks.removeView(row)
                                    if (targetIndex > currentIndex) targetIndex--
                                    timelineTracks.addView(row, targetIndex.coerceIn(0, timelineTracks.childCount))
                                    timelineTracks.requestLayout()
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            if (moved) {
                                timelineLaneOrder.clear()
                                for (index in 0 until timelineTracks.childCount) {
                                    val key = timelineTracks.getChildAt(index).tag as? String
                                    if (!key.isNullOrBlank() && key != "__ruler__") timelineLaneOrder.add(key)
                                }
                                status.text = "Şeridin sırası değiştirildi."
                            } else {
                                view.performClick()
                            }
                            finishProjectHistoryGesture()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            activeProjectHistorySnapshot = null
                            if (moved) refreshTimelineTracks()
                            true
                        }
                        else -> false
                    }
                }
            }

            val track = LinearLayout(this).apply {
                this.tag = "timeline-track-content"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Trim targets can straddle a clip edge into adjacent spacer pixels.
                clipChildren = false
                clipToPadding = false
                setPadding(0, dp(1), 0, dp(1))
                // Empty portions of a lane are valid tap targets for clearing
                // clip selection; non-clickable spacers naturally bubble here.
                isClickable = true
                setOnClickListener { clearTimelineClipSelection() }
            }
            val responsiveLaneHeightPx = if (reorderable && tag == "Video") {
                dp(TimelineThumbnailMath.THUMBNAIL_STRIP_HEIGHT_DP)
            } else {
                val responsiveLaneHeightDp = when {
                    keyboardLayoutActive -> minOf(heightDp, 28)
                    !reorderable -> heightDp
                    tag == "Müzik" || tag == "Ses" || tag.startsWith("Metin") -> heightDp
                    compactEditorLayout -> maxOf(heightDp, 52)
                    else -> heightDp
                }
                dp(responsiveLaneHeightDp)
            }
            row.addView(
                track,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, responsiveLaneHeightPx)
            )
            if (tag.startsWith("Metin") || tag == "Video") {
                // Text and video trim tabs are centred on their strip boundaries.
                // The leading video tab needs the same left-gutter drawing path as
                // text tabs; otherwise the viewport/row clips half of the white tab.
                row.post {
                    val contentRoot = findViewById<ViewGroup>(android.R.id.content)
                    var ancestor: android.view.ViewParent? = row
                    while (ancestor is ViewGroup) {
                        ancestor.clipChildren = false
                        ancestor.clipToPadding = false
                        if (ancestor === contentRoot) break
                        ancestor = ancestor.parent
                    }
                }
            }

            if (!reorderable) {
                timelineTracks.addView(
                    row, 0,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            } else {
                val savedIndex = timelineLaneOrder.indexOf(laneKey)
                if (savedIndex < 0) {
                    timelineLaneOrder.add(laneKey)
                    timelineTracks.addView(
                        row,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    )
                } else {
                    val rulerOffset = if (timelineTracks.childCount > 0 &&
                        timelineTracks.getChildAt(0).tag == "__ruler__") 1 else 0
                    timelineTracks.addView(
                        row,
                        (savedIndex + rulerOffset).coerceIn(0, timelineTracks.childCount),
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    )
                }
            }
            return track
        }

        fun addBlock(
            track: LinearLayout,
            title: String,
            durationMs: Long,
            fill: Int,
            selected: Boolean = false,
            onClick: (() -> Unit)? = null,
            minimumWidthDp: Int = 0,
            startMs: Long = 0L,
            onMove: ((Long) -> Unit)? = null,
            onTrimStart: ((Long) -> Unit)? = null,
            onTrimEnd: ((Long) -> Unit)? = null,
            keyframeTimesMs: List<Long> = emptyList()
        ) {
            val safeStart = startMs.coerceAtLeast(0L)
            val safeDuration = durationMs.coerceAtLeast(1L)
            val width = maxOf(dp(minimumWidthDp), widthBetween(safeStart, safeStart + safeDuration).coerceAtLeast(1))
            val blockHeight = dp(if (keyboardLayoutActive) 26 else 32)
            val frame = FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            val body = TextView(this).apply {
                text = title
                textSize = 9f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(7), 0, dp(7), 0)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(fill)
                    cornerRadius = dp(5).toFloat()
                    setStroke(dp(if (selected) 2 else 1),
                        if (selected) Color.rgb(117, 240, 221) else Color.rgb(61, 79, 99))
                }
                isClickable = true
                isFocusable = true
            }
            frame.addView(body, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            keyframeTimesMs.forEach { keyframeTimeMs ->
                val marker = TextView(this).apply {
                    text = "◆"
                    textSize = 9f
                    setTextColor(Color.rgb(255, 226, 112))
                    gravity = Gravity.CENTER
                    isClickable = false
                    isFocusable = false
                    contentDescription = "Anahtar kare: ${formatTimelineMs(keyframeTimeMs)}"
                }
                val markerX = TimelineScaleMath.pixelsForTime(
                    keyframeTimeMs.coerceIn(0L, safeDuration), timelinePixelsPerSecond()
                ).toInt().coerceIn(0, (width - dp(10)).coerceAtLeast(0))
                frame.addView(marker, FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP or Gravity.LEFT).apply {
                    leftMargin = markerX
                })
            }
            if (onMove != null) {
                var downX = 0f
                var active = false
                var longPressed = false
                var moved = false
                val hold = Runnable {
                    if (active && !moved) {
                        longPressed = true
                        body.parent?.requestDisallowInterceptTouchEvent(true)
                        frame.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100L).start()
                    }
                }
                body.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX
                            activeProjectHistorySnapshot = beginProjectHistoryGesture()
                            active = true
                            moved = false
                            longPressed = false
                            pauseActivePreview()
                            timelineHandler.postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - downX
                            if (kotlin.math.abs(dx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                                timelineHandler.removeCallbacks(hold)
                                if (longPressed) {
                                    moved = true
                                    view.parent?.requestDisallowInterceptTouchEvent(true)
                                    val pps = timelinePixelsPerSecond()
                                    frame.translationX = dx.coerceIn(
                                        -safeStart / 1000f * pps,
                                        (totalMs - safeStart - safeDuration).coerceAtLeast(0L) / 1000f * pps
                                    )
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            timelineHandler.removeCallbacks(hold)
                            active = false
                            frame.translationX = 0f
                            frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            if (longPressed && moved) {
                                onMove(TimelineScaleMath.millisecondsForPixels(event.rawX - downX, timelinePixelsPerSecond()))
                                finishProjectHistoryGesture()
                                refreshTimelineTracks()
                            } else {
                                activeProjectHistorySnapshot = null
                                if (!moved) onClick?.invoke()
                            }
                            view.performClick()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            timelineHandler.removeCallbacks(hold)
                            active = false
                            activeProjectHistorySnapshot = null
                            frame.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> true
                    }
                }
            } else if (onClick != null) body.setOnClickListener { onClick() }

            fun addEdge(isStart: Boolean, callback: ((Long) -> Unit)?) {
                if (callback == null) return
                // Bindirme uses the same transparent edge hit target as text,
                // music and sound effects. Keep the visible grip narrow so the
                // larger target improves touch accuracy without adding clutter.
                val edgeWidth = timelineEdgeTouchWidth(width)
                val edge = FrameLayout(this).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    elevation = dp(TouchPriority.TIMELINE_EDGE_HANDLE_DP).toFloat()
                    contentDescription = if (isStart) "Katman başlangıcını kırp" else "Katman bitişini kırp"
                    isClickable = true
                    isFocusable = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    // CapCut-style visible trim tab is a child of the
                    // same broad touch target, so it can never lag behind the
                    // finger or become detached from the active hit region.
                    val visibleGrip = FrameLayout(this@VideoEditorActivity).apply {
                        setBackgroundColor(Color.WHITE)
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    visibleGrip.addView(View(this@VideoEditorActivity).apply {
                        setBackgroundColor(Color.rgb(145, 145, 145))
                        isClickable = false
                        isFocusable = false
                    }, FrameLayout.LayoutParams(dp(2), dp(14), Gravity.CENTER))
                    addView(visibleGrip, FrameLayout.LayoutParams(
                        dp(10), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER
                    ))
                    setOnClickListener { /* The transparent edge target is primarily a drag control. */ }
                }
                var downX = 0f
                var moved = false
                edge.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX
                            moved = false
                            activeProjectHistorySnapshot = beginProjectHistoryGesture()
                            pauseActivePreview()
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - downX
                            if (kotlin.math.abs(dx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) moved = true
                            val bound = if (isStart) safeDuration - minOf(500L, safeDuration) else totalMs - safeStart - safeDuration
                            view.translationX = dx.coerceIn(
                                (if (isStart) -safeStart else -safeDuration + minOf(500L, safeDuration)) / 1000f * timelinePixelsPerSecond(),
                                bound.coerceAtLeast(0L) / 1000f * timelinePixelsPerSecond()
                            )
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val delta = TimelineScaleMath.millisecondsForPixels(event.rawX - downX, timelinePixelsPerSecond())
                            view.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            callback(if (moved) delta else 0L)
                            if (moved) finishProjectHistoryGesture() else activeProjectHistorySnapshot = null
                            view.performClick()
                            refreshTimelineTracks()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            activeProjectHistorySnapshot = null
                            view.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> true
                    }
                }
                frame.addView(
                    edge,
                    timelineEdgeHandleLayoutParams(edgeWidth, width, isStart)
                )
                edge.post {
                    // The trailing trim handle can sit against the physical right
                    // edge of the display when the clip end is scrolled into view.
                    // Android's gesture-navigation back edge otherwise steals a
                    // leftward drag before it reaches this view. Exclude only this
                    // narrow interactive handle from system gestures; keep the
                    // rest of the editor available to normal system navigation.
                    if (!isStart && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        edge.systemGestureExclusionRects = listOf(
                            android.graphics.Rect(0, 0, edge.width, edge.height)
                        )
                    }
                    if (timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "EditorTouchTest",
                            "OVERLAY_EDGE_TARGET edge=${if (isStart) "start" else "end"} width=${edge.width} left=${edge.left} right=${edge.right} parentWidth=${frame.width} shown=${edge.isShown} accessibility=${edge.importantForAccessibility} gestureExclusion=${!isStart && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q}"
                        )
                    }
                }
            }
            addEdge(true, onTrimStart)
            addEdge(false, onTrimEnd)
            track.addView(frame, LinearLayout.LayoutParams(width, blockHeight))
        }

        fun addSpacer(track: LinearLayout, startMs: Long, endMs: Long) {
            val width = widthBetween(startMs, endMs)
            if (width <= 0) return
            track.addView(View(this), LinearLayout.LayoutParams(width, dp(if (keyboardLayoutActive || compactEditorLayout) 20 else 24)))
        }

        fun addTextLayerBlock(track: LinearLayout, layer: TextLayer, layerIndex: Int) {
            val startMs = layer.startMs.coerceIn(0L, totalMs)
            val endMs = layer.endMs.coerceIn(startMs, totalMs)
            if (startMs > 0L) addSpacer(track, 0L, startMs)

            val blockWidth = widthBetween(startMs, endMs).coerceAtLeast(1)
            val blockHeight = dp(when {
                keyboardLayoutActive -> 26
                compactEditorLayout -> 42
                else -> 32
            })
            val frame = FrameLayout(this).apply {
                // CapCut-style text strip: solid orange body with white edge tabs.
                // Keep child drawing outside the frame so each visible tab is
                // centred on the exact start/end boundary.
                clipChildren = false
                clipToPadding = false
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(245, 137, 0))
                    cornerRadius = dp(2).toFloat()
                }
                clipToOutline = false
                contentDescription = "Yazı katmanı ${layerIndex + 1}: ortasından sürükleyerek taşı, kenarlarından sürükleyerek süresini değiştir"
            }
            val body = TextView(this).apply {
                text = layer.text.trim().ifBlank { "Yazı ${layerIndex + 1}" }
                textSize = 9f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(7), 0, dp(7), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { selectTextLayer(layer.id) }
            }
            frame.addView(body, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))

            // Dragging the middle of a text clip moves its whole time range.
            var bodyDownRawX = 0f
            var bodyInitialStartMs = startMs
            var bodyInitialEndMs = endMs
            var bodyMoved = false
            var bodyTouchActive = false
            var bodyLongPressed = false
            val bodyLongPressAction = Runnable {
                if (bodyTouchActive && !bodyMoved) {
                    bodyLongPressed = true
                    body.parent?.requestDisallowInterceptTouchEvent(true)
                    frame.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100L).start()
                }
            }
            body.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        bodyDownRawX = event.rawX
                        bodyInitialStartMs = layer.startMs
                        bodyInitialEndMs = layer.endMs
                        activeProjectHistorySnapshot = beginProjectHistoryGesture()
                        bodyMoved = false
                        bodyTouchActive = true
                        bodyLongPressed = false
                        player?.playWhenReady = false
                        // A normal horizontal swipe belongs to the shared timeline.
                        // Only a hold-then-drag moves this text strip.
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        timelineHandler.postDelayed(
                            bodyLongPressAction,
                            android.view.ViewConfiguration.getLongPressTimeout().toLong()
                        )
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaPx = event.rawX - bodyDownRawX
                        if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                            timelineHandler.removeCallbacks(bodyLongPressAction)
                            if (bodyLongPressed) {
                                bodyMoved = true
                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                val pps = timelinePixelsPerSecond()
                                val leftLimitPx = bodyInitialStartMs / 1000f * pps
                                val rightLimitPx = (totalMs - bodyInitialEndMs).coerceAtLeast(0L) / 1000f * pps
                                frame.translationX = deltaPx.coerceIn(-leftLimitPx, rightLimitPx)
                            } else {
                                view.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        timelineHandler.removeCallbacks(bodyLongPressAction)
                        bodyTouchActive = false
                        frame.translationX = 0f
                        frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (bodyLongPressed && bodyMoved) {
                            val deltaPx = event.rawX - bodyDownRawX
                            val deltaMs = TimelineScaleMath.millisecondsForPixels(
                                deltaPx, timelinePixelsPerSecond()
                            )
                            val spanMs = (bodyInitialEndMs - bodyInitialStartMs).coerceAtLeast(0L)
                            val newStart = (bodyInitialStartMs + deltaMs).coerceIn(
                                0L, (totalMs - spanMs).coerceAtLeast(0L)
                            )
                            layer.startMs = newStart
                            layer.endMs = newStart + spanMs
                            layer.timingCustomized = true
                            selectedTextLayerId = layer.id
                            loadTextLayerIntoControls(layer)
                            finishProjectHistoryGesture()
                            status.text = "Yazı katmanı zaman çizelgesinde taşındı."
                            refreshTimelineTracks()
                            enterTextTools()
                        } else if (!bodyMoved) {
                            activeProjectHistorySnapshot = null
                            view.performClick()
                            refreshTimelineTracks()
                        } else {
                            activeProjectHistorySnapshot = null
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        timelineHandler.removeCallbacks(bodyLongPressAction)
                        bodyTouchActive = false
                        activeProjectHistorySnapshot = null
                        frame.translationX = 0f
                        frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> true
                }
            }

            val textTrimVisibleGrips = mutableMapOf<Boolean, View>()
            fun addTextTrimHandle(isStart: Boolean) {
                if (totalMs <= 0L) return
                val handleWidth = timelineEdgeTouchWidth(blockWidth)
                val handle = FrameLayout(this).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    elevation = dp(TouchPriority.TIMELINE_EDGE_HANDLE_DP).toFloat()
                    contentDescription = if (isStart) "Yazı başlangıcını sürükle" else "Yazı bitişini sürükle"
                    isClickable = true
                    isFocusable = true
                    addView(View(this@VideoEditorActivity).apply {
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.rgb(0, 164, 146))
                            cornerRadius = dp(3).toFloat()
                        }
                        isClickable = false
                        isFocusable = false
                    }, FrameLayout.LayoutParams(dp(5), dp(24), Gravity.CENTER))
                    setOnClickListener { /* The transparent edge target is primarily a drag control. */ }
                }
                var downRawX = 0f
                var initialStartMs = startMs
                var initialEndMs = endMs
                var moved = false
                handle.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downRawX = event.rawX
                            initialStartMs = layer.startMs
                            initialEndMs = layer.endMs
                            // The trim changes the model only on ACTION_UP. Capture
                            // the history snapshot immediately before that atomic
                            // model change rather than keeping a gesture-wide slot
                            // that can be reset by a view/layout refresh.
                            moved = false
                            player?.playWhenReady = false
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val deltaPx = event.rawX - downRawX
                            if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) moved = true
                            val pps = timelinePixelsPerSecond()
                            val minimumSpanMs = minOf(500L, totalMs)
                            val maximumShiftPx = ((initialEndMs - initialStartMs - minimumSpanMs)
                                .coerceAtLeast(0L) / 1000f * pps)
                            val sourceBeforePx = initialStartMs / 1000f * pps
                            val sourceAfterPx = (totalMs - initialEndMs).coerceAtLeast(0L) / 1000f * pps
                            view.translationX = if (isStart) {
                                deltaPx.coerceIn(-sourceBeforePx, maximumShiftPx)
                            } else {
                                deltaPx.coerceIn(-maximumShiftPx, sourceAfterPx)
                            }
                            // The visible white tab is a separate sibling for
                            // accurate boundary rendering; keep it physically
                            // attached to the broad transparent touch target.
                            textTrimVisibleGrips[isStart]?.translationX = view.translationX
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val deltaPx = event.rawX - downRawX
                            view.translationX = 0f
                            textTrimVisibleGrips[isStart]?.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            if (moved) {
                                recordProjectEdit()
                                val beforeTextRange = "${initialStartMs}:${initialEndMs}"
                                val deltaMs = TimelineScaleMath.millisecondsForPixels(
                                    deltaPx, timelinePixelsPerSecond()
                                )
                                val minimumSpanMs = minOf(500L, totalMs)
                                if (isStart) {
                                    layer.startMs = (initialStartMs + deltaMs).coerceIn(
                                        0L, (initialEndMs - minimumSpanMs).coerceAtLeast(0L)
                                    )
                                } else {
                                    layer.endMs = (initialEndMs + deltaMs).coerceIn(
                                        (initialStartMs + minimumSpanMs).coerceAtMost(totalMs),
                                        totalMs
                                    )
                                }
                                if (timelineSyncTestEnabled) {
                                    android.util.Log.i(
                                        "EditorTouchTest",
                                        "TEXT_EDGE_TRIM_COMMIT edge=${if (isStart) "start" else "end"} " +
                                            "layerId=${layer.id} beforeStartMs=$initialStartMs " +
                                            "beforeEndMs=$initialEndMs afterStartMs=${layer.startMs} " +
                                            "afterEndMs=${layer.endMs} deltaPx=$deltaPx deltaMs=$deltaMs"
                                    )
                                }
                                layer.timingCustomized = true
                                selectedTextLayerId = layer.id
                                loadTextLayerIntoControls(layer)
                                if (timelineSyncTestEnabled) {
                                    android.util.Log.i(
                                        "ProjectHistoryTest",
                                        "PROJECT_HISTORY_TEXT_EDGE_COMMITTED edge=${if (isStart) "start" else "end"} " +
                                            "beforeTextRange=$beforeTextRange afterTextRange=${layer.startMs}:${layer.endMs} " +
                                            "undoCountAfter=${undoProjectHistory.size}"
                                    )
                                }
                                status.text = if (isStart) {
                                    "Yazı başlangıcı: ${formatTimelineMs(layer.startMs)}"
                                } else {
                                    "Yazı bitişi: ${formatTimelineMs(layer.endMs)}"
                                }
                                enterTextTools()
                            } else {
                                selectTextLayer(layer.id)
                            }
                            refreshTimelineTracks()
                            view.performClick()
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            view.translationX = 0f
                            textTrimVisibleGrips[isStart]?.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> true
                    }
                }
                frame.addView(
                    handle,
                    timelineEdgeHandleLayoutParams(handleWidth, blockWidth, isStart)
                )
                applyTrailingTimelineGestureExclusion(handle, isStart)
            }

            addTextTrimHandle(isStart = true)
            addTextTrimHandle(isStart = false)

            // Visible CapCut grips are separate from the transparent drag targets:
            // white rounded tabs span the full text-strip height and sit exactly
            // on the cut boundaries. The underlying touch targets and trim math
            // remain unchanged.
            val visibleGripWidth = dp(10).coerceAtLeast(1)
            val visibleGripMarkWidth = dp(2).coerceAtLeast(1)
            val visibleGripMarkHeight = dp(14).coerceAtLeast(1)
            fun addVisibleTextTrimGrip(isStart: Boolean) {
                val grip = FrameLayout(this).apply {
                    // Match the square-cornered CapCut trim tab.
                    setBackgroundColor(Color.WHITE)
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    elevation = dp(14).toFloat()
                }
                grip.addView(View(this).apply {
                    setBackgroundColor(Color.rgb(150, 150, 150))
                    isClickable = false
                    isFocusable = false
                }, FrameLayout.LayoutParams(
                    visibleGripMarkWidth, visibleGripMarkHeight, Gravity.CENTER
                ))
                frame.addView(grip, FrameLayout.LayoutParams(
                    visibleGripWidth, blockHeight
                ).apply {
                    leftMargin = if (isStart) -visibleGripWidth / 2
                    else blockWidth - visibleGripWidth / 2
                    topMargin = 0
                    gravity = Gravity.TOP or Gravity.LEFT
                })
                textTrimVisibleGrips[isStart] = grip
                grip.post {
                    if (!timelineSyncTestEnabled || grip.width <= 0) return@post
                    val frameLocation = IntArray(2)
                    val gripLocation = IntArray(2)
                    frame.getLocationOnScreen(frameLocation)
                    grip.getLocationOnScreen(gripLocation)
                    val boundaryPx = frameLocation[0] + if (isStart) 0 else frame.width
                    val gripCenterPx = gripLocation[0] + grip.width / 2
                    android.util.Log.i(
                        "EditorTouchTest",
                        "TEXT_EDGE_GRIP_LAYOUT edge=${if (isStart) "start" else "end"} " +
                            "layerId=${layer.id} boundaryPx=$boundaryPx centerPx=$gripCenterPx " +
                            "offsetPx=${gripCenterPx - boundaryPx} gripWidthPx=${grip.width} " +
                            "gripHeightPx=${grip.height} stripHeightPx=${frame.height} " +
                            "startMs=${layer.startMs} endMs=${layer.endMs}"
                    )
                }
            }
            addVisibleTextTrimGrip(isStart = true)
            addVisibleTextTrimGrip(isStart = false)
            track.addView(frame, LinearLayout.LayoutParams(blockWidth, blockHeight))
            if (endMs < totalMs) addSpacer(track, endMs, totalMs)
        }

        // Keep the ruler present even while the keyboard is open. makeLane()
        // already reduces row height for IME mode; hiding this row makes the time
        // axis disappear exactly when text controls are being edited.
        val ruler = makeLane("", 26, "__ruler__", reorderable = false)
        // One shared ruler progresses from seconds to subsecond divisions and,
        // at close zoom, exact frame units from the source clip's real frame rate.
        val rulerFrameRate = clips.firstOrNull { it.frameRate != null }?.frameRate
        val rulerGrid = TimelineScaleMath.rulerGrid(
            pxPerSecond, dp(48).toFloat(), rulerFrameRate
        )
        fun addRulerInterval(startMs: Long, endMs: Long, label: String, minorDivisions: Int) {
            val startPositionPx = TimelineScaleMath.pixelsForTime(startMs, pxPerSecond)
            val nextPositionPx = TimelineScaleMath.pixelsForTime(endMs, pxPerSecond)
            val intervalWidth = (nextPositionPx - startPositionPx).coerceAtLeast(1)
            val tickCell = FrameLayout(this)
            val tick = TextView(this).apply {
                // Use the label selected for this exact absolute timestamp.
                // The former hard-coded 5-second condition hid every other
                // adaptive ruler label, including the frame labels at close zoom.
                text = label
                textSize = 9f
                setTextColor(Color.rgb(166, 184, 201))
                gravity = Gravity.TOP or Gravity.START
                setPadding(dp(2), 0, 0, 0)
                maxLines = 1
            }
            tickCell.addView(tick, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(15), Gravity.TOP or Gravity.START
            ))
            (if (minorDivisions > 0) TimelineScaleMath.rulerMinorTickOffsetsPx(
                intervalWidth, minorDivisions.coerceAtLeast(2)
            ) else emptyList()).forEach { x ->
                tickCell.addView(View(this).apply {
                    setBackgroundColor(Color.rgb(91, 111, 130))
                }, FrameLayout.LayoutParams(dp(1), dp(6)).apply {
                    leftMargin = x
                    topMargin = dp(15)
                })
            }
            tickCell.addView(View(this).apply {
                setBackgroundColor(Color.rgb(133, 153, 171))
            }, FrameLayout.LayoutParams(dp(1), dp(8)).apply {
                leftMargin = 0
                topMargin = dp(14)
            })
            ruler.addView(tickCell, LinearLayout.LayoutParams(intervalWidth, dp(22)))
        }

        if (rulerGrid.frameStep != null && rulerGrid.frameRate != null) {
            val fps = rulerGrid.frameRate
            val frameStep = rulerGrid.frameStep
            val lastFrame = kotlin.math.ceil(totalMs.toDouble() * fps / 1_000.0)
                .toLong().coerceAtLeast(1L)
            var frameIndex = 0L
            while (frameIndex < lastFrame) {
                val nextFrameIndex = frameIndex + frameStep
                val startMs = TimelineScaleMath.frameTimeMs(frameIndex, fps)
                val endMs = TimelineScaleMath.frameTimeMs(nextFrameIndex, fps)
                addRulerInterval(
                    startMs,
                    endMs,
                    TimelineScaleMath.formatRulerTickLabel(startMs, frameIndex, fps),
                    if (frameStep <= 1L) 0 else minOf(frameStep, 5L).toInt()
                )
                frameIndex = nextFrameIndex
            }
        } else {
            val rulerStepMs = rulerGrid.intervalMs
            val rulerEndMs = (((totalMs + rulerStepMs - 1L) / rulerStepMs).coerceAtLeast(1L)) * rulerStepMs
            var rulerTimeMs = 0L
            while (rulerTimeMs < rulerEndMs) {
                val nextTimeMs = rulerTimeMs + rulerStepMs
                addRulerInterval(
                    rulerTimeMs,
                    nextTimeMs,
                    TimelineScaleMath.formatRulerTickLabel(rulerTimeMs, 0L, null),
                    5
                )
                rulerTimeMs = nextTimeMs
            }
        }

        if (clips.isEmpty()) {
            // Keep the empty-state add action in the video lane as a floating,
            // transparent plus. Do not create a fake 5-second timeline block.
            val lane = makeLane(
                "Video",
                dp(TimelineThumbnailMath.THUMBNAIL_STRIP_HEIGHT_DP),
                "video"
            )
            val addVideoButton = TextView(this).apply {
                text = "＋"
                textSize = 22f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(57, 220, 190))
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                minWidth = dp(28)
                minHeight = dp(28)
                contentDescription = "Videoya klip ekle"
                isClickable = true
                isFocusable = true
                setOnClickListener { chooseVideo(true) }
            }
            lane.addView(addVideoButton, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            // CapCut-style main video strip: one VIDEO lane, one shared time axis.
            // The refresh path packs clips contiguously from zero; this renderer only
            // paints those normalized ranges and never creates empty clip placeholders.
            val placements = TimelineVideoMath.singleTrackPlacements(videoTimelineSegments())
            val stripHeight = dp(TimelineThumbnailMath.THUMBNAIL_STRIP_HEIGHT_DP)
            val furthestClipEndPx = placements.maxOfOrNull {
                widthBetween(0L, it.timelineEndMs)
            } ?: 0
            // Reserve room for the floating add button immediately after the
            // last video clip. The button is visual only: it has no timeline
            // timestamp, does not create a placeholder clip, and never shifts
            // the shared ruler/playhead coordinate mapping.
            val addButtonLeft = furthestClipEndPx + dp(8)
            val addButtonRight = addButtonLeft + dp(28)
            val stripWidth = maxOf(widthBetween(0L, totalMs), furthestClipEndPx, addButtonRight)
                .coerceAtLeast(dp(115))
            val strip = FrameLayout(this).apply {
                setBackgroundColor(Color.rgb(16, 25, 36))
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                // Let the selected edge grips extend half their width beyond the
                // first/last clip boundary; the containing lane/viewport still clips
                // at its own bounds, not at this inner filmstrip surface.
                clipChildren = false
                clipToPadding = false
                isClickable = true
                setOnClickListener { clearTimelineClipSelection() }
            }

            // Placement order is layer order: later clips draw above earlier ones,
            // matching activeSegmentIndexAt() and the flattened preview/export.
            placements.forEach { placement ->
                val index = placement.clipIndex
                val clip = clips.getOrNull(index) ?: return@forEach
                val left = widthBetween(0L, placement.timelineStartMs)
                val width = widthBetween(placement.timelineStartMs, placement.timelineEndMs)
                    .coerceAtLeast(dp(1))
                val clipView = buildVideoClipFilmstrip(
                    clip, index, width, stripHeight, index == selectedClipIndex && clipHandlesVisible
                )
                strip.addView(clipView, FrameLayout.LayoutParams(width, stripHeight).apply {
                    leftMargin = left
                    gravity = Gravity.TOP or Gravity.LEFT
                })
            }
            val addVideoButton = TextView(this).apply {
                text = "＋"
                textSize = 22f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(57, 220, 190))
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                minWidth = dp(28)
                minHeight = dp(28)
                contentDescription = "Zaman çizelgesine video klibi ekle"
                isClickable = true
                isFocusable = true
                elevation = dp(2).toFloat()
                setOnClickListener { chooseVideo(true) }
            }
            strip.addView(addVideoButton, FrameLayout.LayoutParams(
                dp(28), ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                leftMargin = addButtonLeft
                gravity = Gravity.TOP or Gravity.LEFT
            })
            val videoTrack = makeLane(
                "Video",
                dp(TimelineThumbnailMath.THUMBNAIL_STRIP_HEIGHT_DP),
                "video"
            )
            videoTrack.addView(strip, LinearLayout.LayoutParams(stripWidth, stripHeight))
        }

        val overlayTrack = makeLane("Bindirme", 30, "overlay")
        overlayClips.forEach { overlay ->
            val endMs = overlay.timelineStartMs + overlay.durationMs
            addSpacer(overlayTrack, 0L, overlay.timelineStartMs)
            addBlock(
                track = overlayTrack,
                title = (if (overlay.isImage) "▧ " else "▣ ") + overlay.title,
                durationMs = overlay.durationMs,
                fill = Color.rgb(41, 113, 154),
                selected = overlay.id == selectedOverlayId,
                onClick = { selectOverlay(overlay.id) },
                minimumWidthDp = 48,
                startMs = overlay.timelineStartMs,
                keyframeTimesMs = overlay.keyframes.map { it.timeMs },
                onMove = { deltaMs ->
                    val movableDuration = overlay.durationMs.coerceAtLeast(1L)
                    overlay.timelineStartMs = (overlay.timelineStartMs + deltaMs).coerceIn(
                        0L, (totalMs - movableDuration).coerceAtLeast(0L)
                    )
                    selectedOverlayId = overlay.id
                    timelinePlayheadMs = overlay.timelineStartMs
                    enterOverlayTools()
                    rebuildTimelinePreviewForOverlayEdit()
                    status.text = "Bindirme zaman çizelgesinde taşındı."
                },
                onTrimStart = { deltaMs ->
                    val oldStart = overlay.timelineStartMs
                    val oldDuration = overlay.durationMs
                    val minimum = minOf(500L, oldDuration)
                    val lower = -minOf(oldStart, if (overlay.isImage) oldStart else overlay.sourceStartMs)
                    val shift = deltaMs.coerceIn(lower, (oldDuration - minimum).coerceAtLeast(0L))
                    val newStartState = overlayStateAtTime(overlay, oldStart + shift)
                    overlay.timelineStartMs = oldStart + shift
                    overlay.durationMs = oldDuration - shift
                    if (!overlay.isImage) overlay.sourceStartMs = (overlay.sourceStartMs + shift).coerceAtLeast(0L)
                    if (overlay.keyframes.isNotEmpty()) {
                        val rebased = OverlayKeyframeMath.rebaseAfterStartTrim(
                            overlay.keyframes, shift, overlay.durationMs, newStartState
                        )
                        overlay.keyframes.clear()
                        overlay.keyframes.addAll(rebased)
                    }
                    if (timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "EditorTouchTest",
                            "OVERLAY_EDGE_TRIM kind=${if (overlay.isImage) "image" else "video"} edge=start beforeStartMs=$oldStart beforeDurationMs=$oldDuration afterStartMs=${overlay.timelineStartMs} afterDurationMs=${overlay.durationMs} deltaMs=$shift"
                        )
                    }
                    selectedOverlayId = overlay.id
                    timelinePlayheadMs = overlay.timelineStartMs
                    enterOverlayTools()
                    rebuildTimelinePreviewForOverlayEdit()
                    status.text = "Bindirme başlangıcı kırpıldı."
                },
                onTrimEnd = { deltaMs ->
                    val oldDuration = overlay.durationMs
                    val sourceRemaining = if (overlay.isImage) Long.MAX_VALUE else
                        (overlay.sourceDurationMs - overlay.sourceStartMs).coerceAtLeast(1L)
                    val timelineRemaining = (totalMs - overlay.timelineStartMs).coerceAtLeast(1L)
                    val maximum = minOf(sourceRemaining, timelineRemaining)
                    val minimum = minOf(500L, maximum)
                    overlay.durationMs = (oldDuration + deltaMs).coerceIn(minimum, maximum)
                    if (timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "EditorTouchTest",
                            "OVERLAY_EDGE_TRIM kind=${if (overlay.isImage) "image" else "video"} edge=end beforeStartMs=${overlay.timelineStartMs} beforeDurationMs=$oldDuration afterStartMs=${overlay.timelineStartMs} afterDurationMs=${overlay.durationMs} deltaMs=$deltaMs"
                        )
                    }
                    selectedOverlayId = overlay.id
                    timelinePlayheadMs = overlay.timelineStartMs
                    enterOverlayTools()
                    rebuildTimelinePreviewForOverlayEdit()
                    status.text = "Bindirme bitişi kırpıldı."
                }
            )
            addSpacer(overlayTrack, endMs, totalMs)
        }

        if (textLayers.isEmpty()) {
            makeLane("Metin", 30, "text")
        } else {
            textLayers.forEachIndexed { index, layer ->
                val laneTitle = if (layer.kind == TextLayerKind.STICKER) "Çıkartma ${index + 1}" else "Metin ${index + 1}"
                val laneKey = if (layer.kind == TextLayerKind.STICKER) "sticker:${layer.id}" else "text:${layer.id}"
                val textTrack = makeLane(laneTitle, 30, laneKey)
                addTextLayerBlock(textTrack, layer, index)
            }
        }

        val musicTrack = makeLane("Müzik", 28, "music")
        if (musicUri != null && totalMs > 0L) {
            val musicRange = TimelineRangeMath.normalize(
                TimelineRange(musicStartMs, musicDurationMs),
                totalMs
            )
            musicStartMs = musicRange.startMs
            musicDurationMs = musicRange.durationMs
            addSpacer(musicTrack, 0L, musicRange.startMs)
            addMusicTimelineBlock(musicTrack, totalMs)
            addSpacer(musicTrack, musicRange.startMs + musicRange.durationMs, totalMs)
        }

        if (soundUri != null && totalMs > 0L) {
            val effectTrack = makeLane("Ses", 28, "sound")
            val segment = TimelineAudioMath.normalize(
                TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs),
                soundSourceDurationMs,
                totalMs
            )
            soundStartMs = segment.timelineStartMs
            soundSourceStartMs = segment.sourceStartMs
            soundDurationMs = segment.durationMs
            val endMs = segment.timelineStartMs + segment.durationMs
            addSpacer(effectTrack, 0L, segment.timelineStartMs)
            addSoundEffectTimelineBlock(effectTrack, totalMs)
            addSpacer(effectTrack, endMs, totalMs)
        }
        // All rows share the same horizontal content origin: the right edge of
        // their 84dp header sits beneath the fixed centre playhead.
        for (rowIndex in 0 until timelineTracks.childCount) {
            val row = timelineTracks.getChildAt(rowIndex) as? LinearLayout ?: continue
            val laneTrack = row.findViewWithTag<LinearLayout>("timeline-track-content") ?: continue
            if (laneTrack.childCount == 0 && totalMs > 0L) {
                val durationWidth = widthBetween(0L, totalMs).coerceAtLeast(dp(1))
                laneTrack.addView(
                    View(this).apply {
                        tag = "timeline-empty-duration-spacer"
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(durationWidth, dp(24))
                )
            }
            if (laneTrack.getChildAt(laneTrack.childCount - 1)?.tag != "timeline-end-spacer") {
                laneTrack.addView(
                    View(this).apply { tag = "timeline-end-spacer" },
                    LinearLayout.LayoutParams(timelineEndSpacerWidth(timelineSharedScrollView.width), dp(24))
                )
            }
        }
        updateTimelineContentSpacers()
        if (clips.isNotEmpty()) {
            val dragTailBufferPx = timelineSharedScrollView.width
                .takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            for (rowIndex in 0 until timelineTracks.childCount) {
                val row = timelineTracks.getChildAt(rowIndex) as? LinearLayout ?: continue
                val content = row.findViewWithTag<LinearLayout>("timeline-track-content") ?: continue
                val runway = View(this).apply {
                    tag = "timeline-drag-tail-runway"
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val endSpacerIndex = (0 until content.childCount).lastOrNull { index ->
                    content.getChildAt(index)?.tag == "timeline-end-spacer"
                } ?: content.childCount
                content.addView(
                    runway,
                    endSpacerIndex,
                    LinearLayout.LayoutParams(dragTailBufferPx.coerceAtLeast(dp(160)), 1)
                )
            }
        }
        // The matching end spacer lets the final frame reach the center playhead too.
        // A MATCH_PARENT playhead inside a WRAP_CONTENT FrameLayout would let
        // the frame expand to the full available screen height and push the tool dock
        // off-screen. Size the frame from the actual timeline lanes instead.
        // Rows have a variable number of gutter children: video rows include a
        // cover action, while text/audio rows include an add action. Child index 2
        // is therefore not consistently the timeline lane (and often reports
        // MATCH_PARENT). Resolve the actual tagged lane so the vertical scroller's
        // content height includes every row, including the final sound-effect lane.
        val laneContentHeight = (0 until timelineTracks.childCount).sumOf { index ->
            val row = timelineTracks.getChildAt(index) as? LinearLayout ?: return@sumOf 0
            val lane = row.findViewWithTag<LinearLayout>("timeline-track-content")
            val laneHeight = lane?.layoutParams?.height?.takeIf { it > 0 }
                ?: lane?.measuredHeight?.takeIf { it > 0 }
                ?: dp(24)
            laneHeight + row.paddingTop + row.paddingBottom
        }.coerceAtLeast(if (keyboardLayoutActive) dp(24) else dp(188))
        (timelineTracksFrame.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            if (params.height != laneContentHeight) {
                params.height = laneContentHeight
                timelineTracksFrame.layoutParams = params
            }
        }
        // Keep the timeline workspace height stable as tracks are added.
        // Every video/text/audio layer gets its own row inside the track viewport;
        // the viewport scrolls instead of pushing the preview or moving the dock.
        // Second-level tools and the keyboard use the same compact heights as the
        // editor's panel-mode controller.
        (timelineTracksFrame.parent?.parent as? LinearLayout)?.let { card ->
            val desiredHeight = dp(
                when {
                    keyboardLayoutActive -> 88
                    else -> 220
                }
            )
            val cardParams = card.layoutParams as? LinearLayout.LayoutParams
            if (cardParams != null && cardParams.height != desiredHeight) {
                cardParams.height = desiredHeight
                card.layoutParams = cardParams
            }
        }

        val restoreScrollX = timelineHorizontalScrollX
        val firstLane = timelineScrollViews.firstOrNull()
        if (firstLane != null) {
            firstLane.post {
                scrollTimelineProgrammatically(restoreScrollX)
                if (timelineSyncTestEnabled) scheduleTimelineAlignmentSnapshot()
            }
        } else if (timelineSyncTestEnabled) {
            scheduleTimelineAlignmentSnapshot()
        }
        updateTimelinePlayheadLine()
        // refreshTimelineTracks() replaces the gutter ImageView on every rebuild.
        // Rebind the independent cover surface here so no caller can leave it blank.
        // Project cover is a fixed still from the first clip, not the clip under the playhead.
        refreshClipCoverThumbnail(clips.firstOrNull())
        scheduleTimelineFrameGridsForCurrentClips()
    }



    private fun ensureMusicSourceDuration(uri: Uri) {
        if (musicSourceDurationMs > 0L) return
        Thread {
            val duration = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(0L)
            runOnUiThread {
                if (musicUri == uri && duration > 0L) {
                    musicSourceDurationMs = duration
                    if (musicSourceEndMs <= 0L) musicSourceEndMs = duration
                    musicSourceStartMs = musicSourceStartMs.coerceIn(0L, duration)
                    musicSourceEndMs = musicSourceEndMs.coerceIn(musicSourceStartMs, duration)
                    updateMusicSourceRangeControls()
                    if (musicDurationMs <= 0L) musicDurationMs = totalOutputDurationMs()
                    updateMusicTimingLabel()
                    refreshTimelineTracks()
                }
            }
        }.start()
    }

    private fun updateMusicSourceRangeControls() {
        if (!::musicSourceRangeLabel.isInitialized) return
        val duration = musicSourceDurationMs
        if (musicUri == null || duration <= 0L) {
            musicSourceStartMs = 0L
            musicSourceEndMs = 0L
            musicSourceRangeLabel.text = "Müzik seçilmedi."
            musicSourceStartSeek.progress = 0
            musicSourceEndSeek.progress = 1000
            musicSourceStartSeek.isEnabled = false
            musicSourceEndSeek.isEnabled = false
            return
        }
        val range = MusicSourceRangeMath.normalize(
            MusicSourceRange(musicSourceStartMs, musicSourceEndMs.takeIf { it > 0L } ?: duration),
            duration
        )
        musicSourceStartMs = range.startMs
        musicSourceEndMs = range.endMs
        musicSourceRangeLabel.text =
            "Dosya içi: ${formatTimelineMs(range.startMs)} – ${formatTimelineMs(range.endMs)}"
        musicSourceStartSeek.isEnabled = true
        musicSourceEndSeek.isEnabled = true
        musicSourceStartSeek.progress = (range.startMs * 1000L / duration).toInt().coerceIn(0, 1000)
        musicSourceEndSeek.progress = (range.endMs * 1000L / duration).toInt().coerceIn(0, 1000)
    }

    private fun updateMusicTimingLabel() {
        if (!::musicLabel.isInitialized) return
        val title = musicTitle
        if (musicUri == null || title == null) {
            musicLabel.text = "Müzik seçilmedi."
            return
        }
        val endMs = musicStartMs + musicDurationMs
        musicLabel.text = "Müzik: " + title + " • " +
            formatTimelineMs(musicStartMs) + " – " + formatTimelineMs(endMs) + " • döngü"
    }

    /** Lightweight visual waveform drawn inside an audio clip without changing audio timing. */
    private inner class AudioWaveformView(
        private val kind: String,
        private val barColor: Int
    ) : View(this@VideoEditorActivity) {
        private val waveformPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = barColor
            style = android.graphics.Paint.Style.FILL
        }
        private var amplitudes: FloatArray = FloatArray(0)
        private var loggedFirstVisibleDraw = false

        fun setWaveform(values: FloatArray) {
            amplitudes = values
            // A decoded waveform can finish while a timeline rebuild is still
            // assembling its new FrameLayout. invalidate() on a detached View
            // is not enough to guarantee a draw after the View is attached.
            if (isAttachedToWindow) {
                postInvalidateOnAnimation()
            } else {
                invalidate()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            // Re-paint cached samples that may have arrived before attachment.
            postInvalidateOnAnimation()
        }

        override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            if (amplitudes.isNotEmpty() && width > 0 && height > 0) {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val values = amplitudes
            if (values.isEmpty() || width <= 0 || height <= 0) return
            val horizontalStep = dp(3).toFloat()
            val barCount = minOf(values.size, (width / horizontalStep).toInt().coerceAtLeast(1))
            if (barCount <= 0) return
            if (timelineSyncTestEnabled && !loggedFirstVisibleDraw) {
                loggedFirstVisibleDraw = true
                android.util.Log.i(
                    "AudioWaveform",
                    "AUDIO_WAVEFORM_DRAWN kind=$kind width=$width height=$height bars=$barCount attached=$isAttachedToWindow"
                )
            }
            val cellWidth = width.toFloat() / barCount
            val barWidth = minOf(dp(3).toFloat(), cellWidth * 0.84f).coerceAtLeast(1f)
            // Keep the title in the upper half and the waveform in a distinct
            // lower band, matching compact editor lanes without crossing the label.
            val centerY = height * 0.82f
            val maximumHalfHeight = height * 0.14f
            for (index in 0 until barCount) {
                val sampleIndex = (index.toLong() * values.size / barCount).toInt().coerceIn(0, values.lastIndex)
                val amplitude = values[sampleIndex].coerceIn(0.035f, 1f)
                val halfHeight = (maximumHalfHeight * amplitude).coerceAtLeast(dp(1).toFloat())
                val left = index * cellWidth + (cellWidth - barWidth) / 2f
                canvas.drawRoundRect(
                    left,
                    centerY - halfHeight,
                    left + barWidth,
                    centerY + halfHeight,
                    barWidth / 2f,
                    barWidth / 2f,
                    waveformPaint
                )
            }
        }
    }

    private fun requestAudioWaveform(
        uri: Uri,
        sourceStartMs: Long,
        sourceDurationMs: Long,
        target: AudioWaveformView,
        kind: String
    ) {
        if (sourceDurationMs <= 0L) return
        val key = "${uri}#${sourceStartMs}#${sourceDurationMs}#120"
        target.tag = key
        val cached = audioWaveformCache.get(key)
        if (cached != null) {
            target.setWaveform(cached)
            if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                "AudioWaveform",
                "AUDIO_WAVEFORM_READY kind=$kind source=cache bars=${cached.size}"
            )
            return
        }
        val waiting = pendingAudioWaveforms[key]
        if (waiting != null) {
            if (waiting.none { it.get() === target }) waiting.add(WeakReference(target))
            return
        }
        pendingAudioWaveforms[key] = mutableListOf(WeakReference(target))
        val task = Runnable {
            val startedAt = SystemClock.uptimeMillis()
            val decoded = decodeAudioWaveform(uri, sourceStartMs, sourceDurationMs, 120)
            runOnUiThread {
                val targets = pendingAudioWaveforms.remove(key).orEmpty()
                if (decoded != null && !isFinishing && !isDestroyed) {
                    audioWaveformCache.put(key, decoded)
                    var applied = 0
                    targets.forEach { reference ->
                        val view = reference.get() ?: return@forEach
                        if (view.tag == key) {
                            view.setWaveform(decoded)
                            applied++
                        }
                    }
                    if (timelineLifecycleDiagnosticsEnabled || timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "AudioWaveform",
                            "AUDIO_WAVEFORM_READY kind=$kind source=decode bars=${decoded.size} " +
                                "nonZero=${decoded.count { it > 0.08f }} elapsedMs=${SystemClock.uptimeMillis() - startedAt} targets=$applied"
                        )
                    }
                } else if (timelineLifecycleDiagnosticsEnabled || timelineSyncTestEnabled) {
                    android.util.Log.w(
                        "AudioWaveform",
                        "AUDIO_WAVEFORM_FAILED kind=$kind elapsedMs=${SystemClock.uptimeMillis() - startedAt}"
                    )
                }
            }
        }
        try {
            audioWaveformExecutor.execute(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pendingAudioWaveforms.remove(key)
        }
    }

    /**
     * Decode PCM samples off the UI thread and reduce them to 120 peak buckets.
     * PCM WAV tracks are read directly; compressed audio tracks use MediaCodec.
     */
    private fun decodeAudioWaveform(
        uri: Uri,
        sourceStartMs: Long,
        sourceDurationMs: Long,
        bucketCount: Int
    ): FloatArray? {
        val startUs = sourceStartMs.coerceAtLeast(0L) * 1_000L
        val durationUs = sourceDurationMs.coerceAtLeast(1L) * 1_000L
        val endUs = startUs + durationUs
        val peaks = FloatArray(bucketCount.coerceAtLeast(1))
        var decodedSamples = 0
        var extractor: android.media.MediaExtractor? = null
        var decoder: android.media.MediaCodec? = null

        fun accumulatePcm(
            buffer: java.nio.ByteBuffer,
            byteCount: Int,
            presentationTimeUs: Long,
            sampleRate: Int,
            channels: Int,
            encoding: Int,
            byteOffset: Int = 0
        ) {
            val safeRate = sampleRate.coerceAtLeast(1)
            val safeChannels = channels.coerceIn(1, 8)
            val bytesPerSample = when (encoding) {
                android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
                android.media.AudioFormat.ENCODING_PCM_8BIT -> 1
                else -> 2
            }
            val frameBytes = bytesPerSample * safeChannels
            if (frameBytes <= 0 || byteCount < frameBytes) return
            val view = buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                position(byteOffset.coerceAtLeast(0))
                limit((byteOffset + byteCount).coerceAtMost(buffer.capacity()))
            }.slice().order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val frames = minOf(view.remaining() / frameBytes, 500_000)
            for (frame in 0 until frames) {
                var peak = 0f
                repeat(safeChannels) {
                    val sample = when (encoding) {
                        android.media.AudioFormat.ENCODING_PCM_FLOAT -> view.float
                        android.media.AudioFormat.ENCODING_PCM_8BIT ->
                            ((view.get().toInt() and 0xff) - 128) / 128f
                        else -> view.short / 32768f
                    }
                    peak = maxOf(peak, kotlin.math.abs(sample))
                }
                val frameTimeUs = presentationTimeUs + frame.toLong() * 1_000_000L / safeRate
                if (frameTimeUs >= startUs && frameTimeUs < endUs) {
                    val bucket = (((frameTimeUs - startUs) * peaks.size) / durationUs)
                        .toInt().coerceIn(0, peaks.lastIndex)
                    peaks[bucket] = maxOf(peaks[bucket], peak.coerceIn(0f, 1f))
                    decodedSamples++
                }
            }
        }

        try {
            extractor = android.media.MediaExtractor().apply {
                setDataSource(this@VideoEditorActivity, uri, null)
            }
            var audioTrack = -1
            var audioFormat: android.media.MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = index
                    audioFormat = format
                    break
                }
            }
            val inputFormat = audioFormat ?: return null
            val mime = inputFormat.getString(android.media.MediaFormat.KEY_MIME) ?: return null
            val sourceSampleRate = if (inputFormat.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE))
                inputFormat.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) else 48_000
            val sourceChannels = if (inputFormat.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT))
                inputFormat.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) else 2
            val sourceEncoding = if (inputFormat.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING))
                inputFormat.getInteger(android.media.MediaFormat.KEY_PCM_ENCODING)
            else android.media.AudioFormat.ENCODING_PCM_16BIT

            extractor.selectTrack(audioTrack)
            extractor.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            if (mime == "audio/raw") {
                val maxInputSize = if (inputFormat.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE))
                    inputFormat.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 4 * 1024 * 1024)
                else 256 * 1024
                val buffer = java.nio.ByteBuffer.allocateDirect(maxInputSize)
                var safety = 0
                while (safety++ < 100_000) {
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs < 0L || sampleTimeUs >= endUs) break
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size <= 0) break
                    accumulatePcm(buffer, size, sampleTimeUs, sourceSampleRate, sourceChannels, sourceEncoding)
                    extractor.advance()
                }
            } else {
                val codec = android.media.MediaCodec.createDecoderByType(mime).apply {
                    configure(inputFormat, null, null, 0)
                    start()
                }
                decoder = codec
                val info = android.media.MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var outputFormat: android.media.MediaFormat? = null
                val deadline = SystemClock.uptimeMillis() + 15_000L
                while (!outputDone && SystemClock.uptimeMillis() < deadline) {
                    if (!inputDone) {
                        val inputIndex = codec.dequeueInputBuffer(10_000L)
                        if (inputIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputIndex)
                            if (inputBuffer == null) {
                                codec.queueInputBuffer(inputIndex, 0, 0, endUs, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inputBuffer.clear()
                                val sampleTimeUs = extractor.sampleTime
                                if (sampleTimeUs < 0L || sampleTimeUs >= endUs) {
                                    codec.queueInputBuffer(
                                        inputIndex, 0, 0, endUs, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val size = extractor.readSampleData(inputBuffer, 0)
                                    if (size <= 0) {
                                        codec.queueInputBuffer(
                                            inputIndex, 0, 0, endUs, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                        )
                                        inputDone = true
                                    } else {
                                        codec.queueInputBuffer(inputIndex, 0, size, sampleTimeUs, 0)
                                        extractor.advance()
                                    }
                                }
                            }
                        }
                    }

                    when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                        android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                            outputFormat = codec.outputFormat
                        android.media.MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED,
                        android.media.MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        else -> if (outputIndex >= 0) {
                            val decodedFormat = outputFormat ?: codec.outputFormat
                            if (info.size > 0) {
                                val sampleRate = if (decodedFormat.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE))
                                    decodedFormat.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) else sourceSampleRate
                                val channels = if (decodedFormat.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT))
                                    decodedFormat.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) else sourceChannels
                                val encoding = if (decodedFormat.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING))
                                    decodedFormat.getInteger(android.media.MediaFormat.KEY_PCM_ENCODING)
                                else android.media.AudioFormat.ENCODING_PCM_16BIT
                                codec.getOutputBuffer(outputIndex)?.let { output ->
                                    accumulatePcm(output, info.size, info.presentationTimeUs, sampleRate, channels, encoding, info.offset)
                                }
                            }
                            if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }

            if (decodedSamples == 0) return null
            val maximum = peaks.maxOrNull()?.coerceAtLeast(0.001f) ?: return null
            return FloatArray(peaks.size) { index ->
                (peaks[index] / maximum).coerceIn(0f, 1f).let { normalized ->
                    kotlin.math.sqrt(normalized).coerceAtLeast(0.035f)
                }
            }
        } catch (error: Exception) {
            android.util.Log.w("AudioWaveform", "Audio waveform decode failed for $uri", error)
            return null
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor?.release() }
        }
    }

    private fun addMusicTimelineBlock(track: LinearLayout, totalMs: Long) {
        val normalized = TimelineRangeMath.normalize(
            TimelineRange(musicStartMs, musicDurationMs),
            totalMs
        )
        musicStartMs = normalized.startMs
        musicDurationMs = normalized.durationMs
        if (normalized.durationMs <= 0L) return

        val pixelsPerSecond = timelinePixelsPerSecond()
        val blockWidth = maxOf(
            dp(38),
            TimelineScaleMath.widthBetween(
                normalized.startMs,
                normalized.startMs + normalized.durationMs,
                pixelsPerSecond
            ).coerceAtLeast(1)
        )
        val frame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(46, 125, 85))
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1), Color.rgb(93, 190, 127))
            }
            // Keep the rounded background, but do not clip the extended edge hit zones.
            clipToOutline = false
            contentDescription = "Müzik: ortasından taşı, kenarlarından süreyi ayarla"
        }
        val musicWaveform = AudioWaveformView("music", Color.rgb(151, 226, 181)).apply {
            contentDescription = "Müzik ses dalga biçimi"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Draw above the full-size transparent title TextView, not behind its surface.
            elevation = dp(1).toFloat()
        }
        frame.addView(musicWaveform, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        musicUri?.let { source ->
            val sourceDuration = (musicSourceEndMs - musicSourceStartMs).takeIf { it > 0L }
                ?: musicSourceDurationMs
            requestAudioWaveform(source, musicSourceStartMs, sourceDuration, musicWaveform, "music")
        }

        val body = TextView(this).apply {
            text = "♫ " + (musicTitle ?: "Müzik")
            textSize = 9f
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(7), 0, dp(7), 0)
        }
        frame.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // TextView is added after the waveform so it can receive gestures, but
        // its transparent surface must not paint over the waveform bars. Raise
        // the non-interactive visual child after all content layers are attached.
        musicWaveform.isClickable = false
        musicWaveform.isFocusable = false
        musicWaveform.bringToFront()

        var bodyDownX = 0f
        var bodyMoved = false
        var bodyTouchActive = false
        var bodyLongPressed = false
        var bodyInitial = normalized
        val bodyLongPressAction = Runnable {
            if (bodyTouchActive && !bodyMoved) {
                bodyLongPressed = true
                body.parent?.requestDisallowInterceptTouchEvent(true)
                frame.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100L).start()
            }
        }
        body.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    bodyDownX = event.rawX
                    bodyInitial = TimelineRange(musicStartMs, musicDurationMs)
                    activeProjectHistorySnapshot = beginProjectHistoryGesture()
                    bodyMoved = false
                    bodyTouchActive = true
                    bodyLongPressed = false
                    player?.playWhenReady = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    timelineHandler.postDelayed(
                        bodyLongPressAction,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong()
                    )
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val deltaPx = event.rawX - bodyDownX
                    if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                        timelineHandler.removeCallbacks(bodyLongPressAction)
                        if (bodyLongPressed) {
                            bodyMoved = true
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            val minPx = -bodyInitial.startMs / 1000f * pixelsPerSecond
                            val maxPx = (totalMs - bodyInitial.startMs - bodyInitial.durationMs)
                                .coerceAtLeast(0L) / 1000f * pixelsPerSecond
                            frame.translationX = deltaPx.coerceIn(minPx, maxPx)
                        } else {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    timelineHandler.removeCallbacks(bodyLongPressAction)
                    bodyTouchActive = false
                    frame.translationX = 0f
                    frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (bodyLongPressed && bodyMoved) {
                        val deltaPx = event.rawX - bodyDownX
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        val moved = TimelineRangeMath.move(
                            bodyInitial,
                            bodyInitial.startMs + deltaMs,
                            totalMs
                        )
                        musicStartMs = moved.startMs
                        musicDurationMs = moved.durationMs
                        updateMusicTimingLabel()
                        status.text = "Müzik zaman çizelgesinde taşındı."
                        finishProjectHistoryGesture()
                        refreshTimelineTracks()
                        enterAudioTools()
                    } else if (!bodyMoved) {
                        activeProjectHistorySnapshot = null
                        enterAudioTools()
                        view.performClick()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    timelineHandler.removeCallbacks(bodyLongPressAction)
                    bodyTouchActive = false
                    finishProjectHistoryGesture()
                    frame.translationX = 0f
                    frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> true
            }
        }

        fun addMusicTrimHandle(isStart: Boolean) {
            val handleWidth = timelineEdgeTouchWidth(blockWidth)
            val handle = FrameLayout(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = dp(TouchPriority.TIMELINE_EDGE_HANDLE_DP).toFloat()
                contentDescription = if (isStart) "Müzik başlangıç tutamacı" else "Müzik bitiş tutamacı"
                isClickable = true
                isFocusable = true
                addView(View(this@VideoEditorActivity).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(27, 91, 57))
                        cornerRadius = dp(3).toFloat()
                    }
                    isClickable = false
                    isFocusable = false
                }, FrameLayout.LayoutParams(dp(5), dp(24), Gravity.CENTER))
                setOnClickListener { /* The transparent edge target is primarily a drag control. */ }
            }
            var downRawX = 0f
            var initial = normalized
            var moved = false
            handle.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        initial = TimelineRange(musicStartMs, musicDurationMs)
                        activeProjectHistorySnapshot = beginProjectHistoryGesture()
                        moved = false
                        player?.playWhenReady = false
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaPx = event.rawX - downRawX
                        if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                            moved = true
                        }
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        val lowerDeltaMs: Long
                        val upperDeltaMs: Long
                        if (isStart) {
                            lowerDeltaMs = -initial.startMs
                            upperDeltaMs = (initial.durationMs - TimelineRangeMath.MIN_DURATION_MS).coerceAtLeast(0L)
                        } else {
                            lowerDeltaMs = TimelineRangeMath.MIN_DURATION_MS - initial.durationMs
                            upperDeltaMs = (totalMs - initial.startMs - initial.durationMs).coerceAtLeast(0L)
                        }
                        val minPx = lowerDeltaMs / 1000f * pixelsPerSecond
                        val maxPx = upperDeltaMs / 1000f * pixelsPerSecond
                        view.translationX = deltaPx.coerceIn(minPx, maxPx)
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val deltaPx = event.rawX - downRawX
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        view.translationX = 0f
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (moved) {
                            val updated = if (isStart) {
                                TimelineRangeMath.trimStart(initial, deltaMs, totalMs)
                            } else {
                                TimelineRangeMath.trimEnd(initial, deltaMs, totalMs)
                            }
                            if (timelineSyncTestEnabled) {
                                android.util.Log.i(
                                    "EditorTouchTest",
                                    "AUDIO_EDGE_TRIM kind=music edge=${if (isStart) "start" else "end"} beforeStartMs=${initial.startMs} beforeDurationMs=${initial.durationMs} afterStartMs=${updated.startMs} afterDurationMs=${updated.durationMs} deltaPx=$deltaPx"
                                )
                            }
                            musicStartMs = updated.startMs
                            musicDurationMs = updated.durationMs
                            updateMusicTimingLabel()
                            status.text = if (isStart) "Müzik başlangıcı ayarlandı." else "Müzik bitişi ayarlandı."
                            finishProjectHistoryGesture()
                            refreshTimelineTracks()
                            enterAudioTools()
                        } else {
                            activeProjectHistorySnapshot = null
                            enterAudioTools()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        finishProjectHistoryGesture()
                        view.translationX = 0f
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> true
                }
            }
            frame.addView(
                handle,
                timelineEdgeHandleLayoutParams(handleWidth, blockWidth, isStart)
            )
            applyTrailingTimelineGestureExclusion(handle, isStart)
        }

        addMusicTrimHandle(isStart = true)
        addMusicTrimHandle(isStart = false)
        track.addView(frame, LinearLayout.LayoutParams(blockWidth, dp(24)))
    }

    private fun addSoundEffectTimelineBlock(track: LinearLayout, totalMs: Long) {
        val normalized = TimelineAudioMath.normalize(
            TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs),
            soundSourceDurationMs,
            totalMs
        )
        soundStartMs = normalized.timelineStartMs
        soundSourceStartMs = normalized.sourceStartMs
        soundDurationMs = normalized.durationMs
        if (normalized.durationMs <= 0L) return

        val pixelsPerSecond = timelinePixelsPerSecond()
        val blockWidth = maxOf(
            dp(38),
            TimelineScaleMath.widthBetween(
                normalized.timelineStartMs,
                normalized.timelineStartMs + normalized.durationMs,
                pixelsPerSecond
            ).coerceAtLeast(1)
        )
        val frame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(166, 102, 40))
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1), Color.rgb(214, 157, 84))
            }
            // Keep the rounded background, but do not clip the extended edge hit zones.
            clipToOutline = false
            contentDescription = "Ses efekti: ortasından taşı, kenarlarından kırp"
        }
        val soundWaveform = AudioWaveformView("sound", Color.rgb(255, 207, 139)).apply {
            contentDescription = "Ses efekti dalga biçimi"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Draw above the full-size transparent title TextView, not behind its surface.
            elevation = dp(1).toFloat()
        }
        frame.addView(soundWaveform, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        soundUri?.let { source ->
            requestAudioWaveform(source, soundSourceStartMs, soundDurationMs, soundWaveform, "sound")
        }

        val body = TextView(this).apply {
            text = "♪ ${soundTitle ?: "Ses efekti"}"
            textSize = 9f
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(7), 0, dp(7), 0)
        }
        frame.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // Keep the transparent title/gesture surface below the waveform.
        // Non-clickable bars let clip gestures continue to reach the body.
        soundWaveform.isClickable = false
        soundWaveform.isFocusable = false
        soundWaveform.bringToFront()

        var bodyDownX = 0f
        var bodyMoved = false
        var bodyTouchActive = false
        var bodyLongPressed = false
        var bodyInitial = normalized
        val bodyLongPressAction = Runnable {
            if (bodyTouchActive && !bodyMoved) {
                bodyLongPressed = true
                body.parent?.requestDisallowInterceptTouchEvent(true)
                frame.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100L).start()
            }
        }
        body.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    bodyDownX = event.rawX
                    bodyInitial = TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs)
                    activeProjectHistorySnapshot = beginProjectHistoryGesture()
                    bodyMoved = false
                    bodyTouchActive = true
                    bodyLongPressed = false
                    player?.playWhenReady = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    timelineHandler.postDelayed(
                        bodyLongPressAction,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong()
                    )
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val deltaPx = event.rawX - bodyDownX
                    if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                        timelineHandler.removeCallbacks(bodyLongPressAction)
                        if (bodyLongPressed) {
                            bodyMoved = true
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            val minPx = -bodyInitial.timelineStartMs / 1000f * pixelsPerSecond
                            val maxPx = (totalMs - bodyInitial.timelineStartMs - bodyInitial.durationMs)
                                .coerceAtLeast(0L) / 1000f * pixelsPerSecond
                            frame.translationX = deltaPx.coerceIn(minPx, maxPx)
                        } else {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    timelineHandler.removeCallbacks(bodyLongPressAction)
                    bodyTouchActive = false
                    frame.translationX = 0f
                    frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (bodyLongPressed && bodyMoved) {
                        val deltaPx = event.rawX - bodyDownX
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        val moved = TimelineAudioMath.move(
                            bodyInitial,
                            bodyInitial.timelineStartMs + deltaMs,
                            soundSourceDurationMs,
                            totalMs
                        )
                        soundStartMs = moved.timelineStartMs
                        soundSourceStartMs = moved.sourceStartMs
                        soundDurationMs = moved.durationMs
                        updateSoundControls()
                        status.text = "Ses efekti zaman çizelgesinde taşındı."
                        finishProjectHistoryGesture()
                        refreshTimelineTracks()
                        enterAudioTools()
                    } else if (!bodyMoved) {
                        activeProjectHistorySnapshot = null
                        enterAudioTools()
                        view.performClick()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    timelineHandler.removeCallbacks(bodyLongPressAction)
                    bodyTouchActive = false
                    finishProjectHistoryGesture()
                    frame.translationX = 0f
                    frame.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> true
            }
        }

        fun addTrimHandle(isStart: Boolean) {
            val handleWidth = timelineEdgeTouchWidth(blockWidth)
            val handle = FrameLayout(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = dp(TouchPriority.TIMELINE_EDGE_HANDLE_DP).toFloat()
                contentDescription = if (isStart) "Efekt başlangıç tutamacı" else "Efekt bitiş tutamacı"
                isClickable = true
                isFocusable = true
                addView(View(this@VideoEditorActivity).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(116, 65, 25))
                        cornerRadius = dp(3).toFloat()
                    }
                    isClickable = false
                    isFocusable = false
                }, FrameLayout.LayoutParams(dp(5), dp(24), Gravity.CENTER))
                setOnClickListener { /* The transparent edge target is primarily a drag control. */ }
            }
            var downRawX = 0f
            var initial = normalized
            var moved = false
            handle.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        initial = TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs)
                        activeProjectHistorySnapshot = beginProjectHistoryGesture()
                        moved = false
                        player?.playWhenReady = false
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaPx = event.rawX - downRawX
                        if (kotlin.math.abs(deltaPx) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
                            moved = true
                        }
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        val lowerDeltaMs: Long
                        val upperDeltaMs: Long
                        if (isStart) {
                            lowerDeltaMs = -minOf(initial.timelineStartMs, initial.sourceStartMs)
                            upperDeltaMs = (initial.durationMs - 100L).coerceAtLeast(0L)
                        } else {
                            val maximumDuration = minOf(
                                (soundSourceDurationMs - initial.sourceStartMs).coerceAtLeast(0L),
                                (totalMs - initial.timelineStartMs).coerceAtLeast(0L)
                            )
                            lowerDeltaMs = 100L - initial.durationMs
                            upperDeltaMs = (maximumDuration - initial.durationMs).coerceAtLeast(0L)
                        }
                        val minPx = lowerDeltaMs / 1000f * pixelsPerSecond
                        val maxPx = upperDeltaMs / 1000f * pixelsPerSecond
                        view.translationX = deltaPx.coerceIn(minPx, maxPx)
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val deltaPx = event.rawX - downRawX
                        val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, pixelsPerSecond)
                        view.translationX = 0f
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (moved) {
                            val updated = if (isStart) {
                                TimelineAudioMath.trimStart(
                                    initial, deltaMs, soundSourceDurationMs, totalMs
                                )
                            } else {
                                TimelineAudioMath.trimEnd(
                                    initial, deltaMs, soundSourceDurationMs, totalMs
                                )
                            }
                            if (timelineSyncTestEnabled) {
                                android.util.Log.i(
                                    "EditorTouchTest",
                                    "AUDIO_EDGE_TRIM kind=sound edge=${if (isStart) "start" else "end"} beforeStartMs=${initial.timelineStartMs} beforeDurationMs=${initial.durationMs} beforeSourceStartMs=${initial.sourceStartMs} afterStartMs=${updated.timelineStartMs} afterDurationMs=${updated.durationMs} afterSourceStartMs=${updated.sourceStartMs} deltaPx=$deltaPx"
                                )
                            }
                            soundStartMs = updated.timelineStartMs
                            soundSourceStartMs = updated.sourceStartMs
                            soundDurationMs = updated.durationMs
                            updateSoundControls()
                            status.text = if (isStart) "Ses efektinin başlangıcı kırpıldı." else "Ses efektinin bitişi kırpıldı."
                            finishProjectHistoryGesture()
                            refreshTimelineTracks()
                            enterAudioTools()
                        } else {
                            activeProjectHistorySnapshot = null
                            enterAudioTools()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        finishProjectHistoryGesture()
                        view.translationX = 0f
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> true
                }
            }
            frame.addView(
                handle,
                timelineEdgeHandleLayoutParams(handleWidth, blockWidth, isStart)
            )
            applyTrailingTimelineGestureExclusion(handle, isStart)
        }

        addTrimHandle(isStart = true)
        addTrimHandle(isStart = false)
        track.addView(frame, LinearLayout.LayoutParams(blockWidth, dp(24)))
    }

    /** The real Play control is the single horizontal anchor for the timeline zero point. */
    private fun timelinePlayheadCenterOnScreen(): Int? {
        if (::timelinePlayButton.isInitialized &&
            timelinePlayButton.isLaidOut &&
            timelinePlayButton.width > 0
        ) {
            val buttonLocation = IntArray(2)
            timelinePlayButton.getLocationOnScreen(buttonLocation)
            return buttonLocation[0] + timelinePlayButton.width / 2
        }
        if (::timelineTracksFrame.isInitialized &&
            timelineTracksFrame.isLaidOut &&
            timelineTracksFrame.width > 0
        ) {
            val frameLocation = IntArray(2)
            timelineTracksFrame.getLocationOnScreen(frameLocation)
            return frameLocation[0] + timelineTracksFrame.width / 2
        }
        return null
    }

    private fun updateTimelinePlayheadLine() {
        if (!::timelinePlayheadLine.isInitialized || !::timelineTracksFrame.isInitialized) return
        val frameLocation = IntArray(2)
        timelineTracksFrame.getLocationOnScreen(frameLocation)
        val centerOnScreen = timelinePlayheadCenterOnScreen()
        val centerX = if (centerOnScreen != null && timelineTracksFrame.isLaidOut) {
            centerOnScreen - frameLocation[0]
        } else {
            timelineTracksFrame.width / 2
        }
        timelinePlayheadLine.visibility = View.VISIBLE
        val params = timelinePlayheadLine.layoutParams as? FrameLayout.LayoutParams ?: return
        // Keep the hit target as narrow as the visible guide; derive its exact
        // placement from the actual Play button instead of a second center formula.
        params.width = dp(2).coerceAtLeast(1)
        params.leftMargin = centerX - params.width / 2
        timelinePlayheadLine.layoutParams = params
        timelinePlayheadLine.bringToFront()
    }

    private fun scrollTimelineToPlayhead() {
        val firstLane = timelineScrollViews.firstOrNull() ?: return
        if (firstLane.width <= 0 || timelineScrollViews.isEmpty()) return
        // With time zero at the viewport center, scroll distance equals elapsed time.
        val requestedScroll = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        val isPlaying = timelineCompositionPlayer?.let { it.isPlaying || it.playWhenReady } == true ||
            (previewSingleClip && player?.let { it.isPlaying || it.playWhenReady } == true)
        if (timelineScrollViews.all { it.width > 0 && it.scrollX == requestedScroll }) {
            // Even an already-correct first playback sample must start the
            // VSYNC follower; otherwise a clip beginning at the current scroll
            // position would wait for the next 50ms sample before gliding.
            if (isPlaying) startTimelinePlaybackFrameSync() else stopTimelinePlaybackFrameSync()
            return
        }
        // The 50ms player-sync callback must leave its lane geometry exact before
        // it emits a diagnostic sample or updates the time label. Do not defer this
        // authoritative position through an animator that can still be running
        // when the next sample arrives.
        scrollTimelineProgrammatically(requestedScroll)
        if (isPlaying) {
            // A separate display-frame follower reads the real player clock at
            // every VSYNC between 50ms UI sync callbacks, giving the filmstrip
            // continuous movement without accumulating interpolation lag.
            startTimelinePlaybackFrameSync()
        } else {
            stopTimelinePlaybackFrameSync()
        }
    }

    private fun scrollTimelineProgrammatically(requestedScrollX: Int) {
        val target = requestedScrollX.coerceAtLeast(0)
        val lanes = timelineScrollViews.toList()
        val wasAutoScrolling = autoScrollingTimeline
        val wasSyncing = syncingTimelineScroll
        autoScrollingTimeline = true
        syncingTimelineScroll = true
        try {
            lanes.forEach { lane ->
                if (lane.scrollX != target) lane.scrollTo(target, 0)
            }
            timelineHorizontalScrollX = lanes.firstOrNull()?.scrollX ?: target
        } finally {
            syncingTimelineScroll = wasSyncing
            autoScrollingTimeline = wasAutoScrolling
        }
        updateTimelinePlayheadLine()
    }

    private fun finishTimelinePinch() {
        if (!timelineScaleGestureActive) return

        val finalPxPerSecond = (
            timelinePinchBasePxPerSecond * timelinePinchPreviewRatio
        ).coerceIn(dp(11).toFloat(), dp(720).toFloat())

        // Remove the temporary transform before rebuilding real timeline geometry.
        timelineScrollViews.toList().forEach { laneScroll ->
            val content = laneScroll.getChildAt(0) ?: return@forEach
            content.scaleX = 1f
            content.translationX = 0f
            content.pivotX = content.width / 2f
            content.pivotY = content.height / 2f
        }

        timelineScaleGestureActive = false
        val lane = timelineScrollViews.firstOrNull() ?: return
        val scaleChanged = kotlin.math.abs(finalPxPerSecond - timelinePixelsPerSecond()) > 0.01f
        if (scaleChanged) timelinePxPerSec = finalPxPerSecond

        // A moving pinch midpoint also pans the timeline while keeping the original
        // timestamp under that midpoint; the same spacer geometry is used by every lane.
        val anchoredScrollX = TimelineScaleMath.scrollForAnchoredZoom(
            timelineScaleAnchorTimeMs,
            timelineScaleAnchorViewportX,
            timelineOriginSpacerWidth(lane).toFloat(),
            timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        val scrollChanged = anchoredScrollX != lane.scrollX
        if (scaleChanged || scrollChanged) {
            // If the pinch midpoint is not at the fixed centre playhead, moving the
            // timeline changes the time now beneath that playhead. Keep the readout,
            // seek control and preview synchronized with the visible centre frame.
            val centreX = timelineOriginSpacerWidth(lane).toFloat()
            val playheadAfterPinch = TimelineScaleMath.timeAtViewportX(
                anchoredScrollX,
                centreX,
                centreX,
                timelinePixelsPerSecond()
            ).coerceIn(0L, totalOutputDurationMs())
            val playheadChanged = playheadAfterPinch != timelinePlayheadMs
            if (playheadChanged) timelinePlayheadMs = playheadAfterPinch

            pendingTimelineScrollX = anchoredScrollX
            timelineHorizontalScrollX = anchoredScrollX
            refreshTimelineTracks()
            if (playheadChanged) {
                updateTimelinePlayheadLabel()
                scheduleTimelineScrubPreviewSeek(playheadAfterPinch)
            }
        }
        onTimelineGridMotion()
    }

    private fun isWindowPointInsideTimeline(screenX: Float, screenY: Float): Boolean {
        if (!::timelineTracksFrame.isInitialized) return false
        val location = IntArray(2)
        // Activity.dispatchTouchEvent / ScaleGestureDetector coordinates are window-local.
        // Compare them with getLocationInWindow(), not absolute screen coordinates.
        timelineTracksFrame.getLocationInWindow(location)
        return screenX >= location[0] && screenX <= location[0] + timelineTracksFrame.width &&
            screenY >= location[1] && screenY <= location[1] + timelineTracksFrame.height
    }

    private fun resetTimelineFlingGesture() {
        timelineFlingVelocityTracker?.recycle()
        timelineFlingVelocityTracker = null
        timelineFlingGestureStartScrollX = 0
        timelineFlingGestureIntercepted = false
        timelineFlingRawSamples.clear()
    }

    private fun recordTimelineFlingSample(event: MotionEvent) {
        timelineFlingRawSamples.add(event.eventTime to event.rawX)
        val cutoffMs = event.eventTime - 160L
        // Keep one sample just before the window so sparse input streams still
        // have a valid interval, while bounding memory to a tiny gesture buffer.
        while (timelineFlingRawSamples.size > 2 &&
            timelineFlingRawSamples[1].first < cutoffMs
        ) {
            timelineFlingRawSamples.removeAt(0)
        }
        while (timelineFlingRawSamples.size > 12) {
            timelineFlingRawSamples.removeAt(0)
        }
    }

    private fun estimateTimelineFlingVelocityX(): Float {
        if (timelineFlingRawSamples.size < 2) return 0f
        val last = timelineFlingRawSamples.last()
        val cutoffMs = last.first - 160L
        val recent = timelineFlingRawSamples.filter { it.first >= cutoffMs }
        val first = if (recent.size >= 2) recent.first() else timelineFlingRawSamples[timelineFlingRawSamples.lastIndex - 1]
        val elapsedMs = last.first - first.first
        if (elapsedMs <= 0L) return 0f
        return (last.second - first.second) * 1000f / elapsedMs.toFloat()
    }

    private fun isScreenPointInsideTimeline(x: Float, y: Float): Boolean {
        // Hit-test the actual horizontally scrolling viewport, not its outer
        // frame: the outer frame can include the ruler/track gutters and may
        // not share the same screen-space bounds after panel layout changes.
        if (!::timelineSharedScrollView.isInitialized || !timelineSharedScrollView.isLaidOut) return false
        val location = IntArray(2)
        timelineSharedScrollView.getLocationOnScreen(location)
        return x >= location[0] && x < location[0] + timelineSharedScrollView.width &&
            y >= location[1] && y < location[1] + timelineSharedScrollView.height
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            resetTimelineFlingGesture()
            if (event.pointerCount == 1 &&
                isScreenPointInsideTimeline(event.rawX, event.rawY)
            ) {
                timelineFlingGestureStartScrollX =
                    if (::timelineSharedScrollView.isInitialized) timelineSharedScrollView.scrollX else 0
                timelineFlingVelocityTracker = android.view.VelocityTracker.obtain().also {
                    it.addMovement(event)
                }
                recordTimelineFlingSample(event)
                if (timelineSyncTestEnabled) {
                    val location = IntArray(2)
                    timelineSharedScrollView.getLocationOnScreen(location)
                    android.util.Log.i(
                        "TimelineSyncTest",
                        "TIMELINE_FLING_CAPTURE down=true rawX=${event.rawX} rawY=${event.rawY} " +
                            "viewport=${location[0]},${location[1]},${location[0] + timelineSharedScrollView.width}," +
                            "${location[1] + timelineSharedScrollView.height} startScrollX=$timelineFlingGestureStartScrollX"
                    )
                }
            }
        } else if (event.pointerCount >= 2 ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            // Pinch zoom owns multi-touch. Never turn the end of a pinch into a fling.
            resetTimelineFlingGesture()
        } else {
            timelineFlingVelocityTracker?.let { tracker ->
                tracker.addMovement(event)
                recordTimelineFlingSample(event)
            }
        }

        val wasPinchCaptured = timelinePinchGestureCaptured
        timelineScaleGestureDetector.onTouchEvent(event)

        if (!wasPinchCaptured &&
            event.pointerCount >= 2 &&
            timelineScaleGestureActive
        ) {
            // The first finger may already have started a clip drag/trim. Cancel
            // that child gesture before the pinch owns subsequent pointer events.
            val cancel = MotionEvent.obtain(event).apply {
                action = MotionEvent.ACTION_CANCEL
            }
            try {
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
            timelinePinchGestureCaptured = true
            return true
        }

        if (timelinePinchGestureCaptured) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                timelinePinchGestureCaptured = false
                timelineScaleGestureActive = false
            }
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_UP) {
            timelineScaleGestureActive = false
        }

        val isRelease = event.actionMasked == MotionEvent.ACTION_UP
        val tracker = if (isRelease) timelineFlingVelocityTracker else null
        var trackerVelocityX = 0f
        if (tracker != null) {
            tracker.computeCurrentVelocity(
                1000,
                android.view.ViewConfiguration.get(this).scaledMaximumFlingVelocity.toFloat()
            )
            trackerVelocityX = tracker.getXVelocity(event.getPointerId(0))
        }
        val minimumVelocity = android.view.ViewConfiguration.get(this).scaledMinimumFlingVelocity
        val rawWindowVelocityX = if (isRelease) estimateTimelineFlingVelocityX() else 0f
        val useRawWindowFallback = tracker != null &&
            kotlin.math.abs(trackerVelocityX) < minimumVelocity &&
            kotlin.math.abs(rawWindowVelocityX) >= minimumVelocity
        val releaseVelocityX = if (useRawWindowFallback) rawWindowVelocityX else trackerVelocityX

        // Let Android finish dispatching ACTION_UP first, then start one fling
        // from the full down-to-up velocity. The shared ScrollView's own tracker
        // may only have seen MOVE/UP because the filmstrip child owned ACTION_DOWN.
        val handled = super.dispatchTouchEvent(event)
        if (isRelease) {
            val scrollDelta = if (::timelineSharedScrollView.isInitialized) {
                timelineSharedScrollView.scrollX - timelineFlingGestureStartScrollX
            } else 0
            if (timelineSyncTestEnabled) {
                android.util.Log.i(
                    "TimelineSyncTest",
                    "TIMELINE_FLING_RELEASE captured=${tracker != null} intercepted=$timelineFlingGestureIntercepted " +
                        "startScrollX=$timelineFlingGestureStartScrollX scrollDelta=$scrollDelta " +
                        "fingerVelocityX=${releaseVelocityX.toInt()} trackerVelocityX=${trackerVelocityX.toInt()} " +
                        "rawWindowVelocityX=${rawWindowVelocityX.toInt()} rawSamples=${timelineFlingRawSamples.size} " +
                        "velocitySource=${if (useRawWindowFallback) "raw-window" else "tracker"} minimumVelocity=$minimumVelocity"
                )
            }
            // The Activity-level tracker owns the complete DOWN-to-UP
            // trajectory even when a child filmstrip initially owns DOWN.
            // Use the observed shared-scroll delta as the proof that this was
            // a pan, rather than requiring the shared view's touch listener to
            // observe MOVE (Android may transfer ownership after interception
            // without replaying the full MOVE sequence to that listener).
            // Clip/trim drags do not change scrollX; pinch resets this tracker.
            if (scrollDelta != 0 &&
                kotlin.math.abs(releaseVelocityX) >= minimumVelocity
            ) {
                val scrollVelocity = -releaseVelocityX
                if (::timelineSharedScrollView.isInitialized) {
                    timelineSharedScrollView.fling(scrollVelocity.toInt())
                    if (timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "TimelineSyncTest",
                            "TIMELINE_CUSTOM_FLING fingerVelocityX=${releaseVelocityX.toInt()} " +
                                "scrollVelocityX=${scrollVelocity.toInt()} scrollDelta=$scrollDelta " +
                                "scrollX=${timelineSharedScrollView.scrollX}"
                        )
                    }
                }
            }
            resetTimelineFlingGesture()
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            resetTimelineFlingGesture()
        }
        return handled
    }

    private fun timelinePixelsPerSecond(): Float {
        if (!timelinePxPerSec.isFinite() || timelinePxPerSec <= 0f) {
            timelinePxPerSec = timelineDefaultPixelsPerSecond()
        }
        return timelinePxPerSec
    }

    private fun fitTimelineToProject() {
        val totalMs = totalOutputDurationMs()
        if (totalMs <= 0L) return
        val frameWidth = timelineTracksFrame.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        val availableWidth = (frameWidth - dp(3)).coerceAtLeast(dp(80))
        timelinePxPerSec = TimelineScaleMath.fitPixelsPerSecond(
            durationMs = totalMs,
            availableWidthPx = availableWidth,
            minimumPxPerSecond = dp(11).toFloat(),
            maximumPxPerSecond = dp(176).toFloat()
        )
        // Preserve the current time under the fixed center playhead after fitting.
        val fitScrollX = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs.coerceIn(0L, totalMs), timelinePixelsPerSecond()
        )
        pendingTimelineScrollX = fitScrollX
        timelineHorizontalScrollX = fitScrollX
        refreshTimelineTracks()
        updateTimelinePlayheadLabel()
    }

    /** Default zoom shows approximately 6.5 seconds across the full screen width. */
    private fun timelineDefaultPixelsPerSecond(): Float =
        TimelineScaleMath.defaultPixelsPerSecondForDuration(
            resources.displayMetrics.widthPixels, 6_500L, dp(11).toFloat(), dp(720).toFloat()
        )

    /** Use the exact child widths for both the media-row and ruler headers. */
    private fun timelineGripWidthPx(): Int = dp(44)

    private fun timelineSideActionWidthPx(): Int = dp(40)

    private fun timelineHeaderGutterWidthPx(): Int =
        TimelineScaleMath.mediaLaneHeaderWidthPx(timelineGripWidthPx(), timelineSideActionWidthPx())

    private fun timelineFrameWidth(viewportWidth: Int): Int =
        timelineTracksFrame.width.takeIf { it > 0 }
            ?: viewportWidth.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels

    private fun timelineOriginSpacerWidth(lane: View): Int {
        if (lane.width > 0 && lane.isLaidOut &&
            ::timelineTracksFrame.isInitialized && timelineTracksFrame.isLaidOut
        ) {
            val laneLocation = IntArray(2)
            lane.getLocationOnScreen(laneLocation)
            val playheadCenter = timelinePlayheadCenterOnScreen()
            if (playheadCenter != null) {
                return (playheadCenter - laneLocation[0]).coerceIn(1, lane.width)
            }
        }
        return timelineOriginSpacerWidthFallback(lane.width)
    }

    private fun timelineOriginSpacerWidthFallback(viewportWidth: Int = 0): Int =
        TimelineScaleMath.timeOriginContentXForCenteredPlayhead(timelineFrameWidth(viewportWidth))

    private fun timelineLeadingPaddingWidth(viewportWidth: Int = 0): Int =
        TimelineScaleMath.leadingContentPaddingWidthForCenteredPlayhead(
            timelineFrameWidth(viewportWidth), timelineHeaderGutterWidthPx()
        )

    private fun timelineEndSpacerWidth(viewportWidth: Int = 0): Int =
        TimelineScaleMath.trailingContentPaddingWidthForCenteredPlayhead(timelineFrameWidth(viewportWidth))

    /** Keep matching start/end padding on every row when viewport dimensions change. */
    private fun updateTimelineContentSpacers() {
        if (!::timelineTracks.isInitialized || !::timelineSharedScrollView.isInitialized) return
        val leadingWidth = timelineLeadingPaddingWidth(timelineSharedScrollView.width)
        val trailingWidth = timelineEndSpacerWidth(timelineSharedScrollView.width)
        for (index in 0 until timelineTracks.childCount) {
            val row = timelineTracks.getChildAt(index) as? LinearLayout ?: continue
            val leading = row.findViewWithTag<View>("timeline-leading-padding") ?: continue
            val leadingParams = leading.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (leadingParams.width != leadingWidth) {
                leadingParams.width = leadingWidth
                leading.layoutParams = leadingParams
            }
            val track = row.findViewWithTag<LinearLayout>("timeline-track-content") ?: continue
            val endIndex = (0 until track.childCount).lastOrNull { childIndex ->
                track.getChildAt(childIndex)?.tag == "timeline-end-spacer"
            } ?: continue
            val end = track.getChildAt(endIndex)
            val endParams = end.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (endParams.width != trailingWidth) {
                endParams.width = trailingWidth
                end.layoutParams = endParams
            }
        }
    }

    private fun ensureTrimHandlesReachable(index: Int): Boolean {
        val clip = clips.getOrNull(index) ?: return false
        val durationMs = ClipSpeedMath.timelineDurationMs(clip.endMs - clip.startMs, clip.speed)
        if (durationMs <= 0L) return false

        // Selection may scroll the clip into view, but must never change px/sec.
        // Always bring the selected clip into view, even when the current zoom already
        // provides sufficient handle width. This avoids selection on a far-right clip
        // leaving both edges outside the viewport.
        val projectOffsetMs = clip.timelineStartMs
        val clipStartPx = TimelineScaleMath.pixelsForTime(projectOffsetMs, timelinePixelsPerSecond())
        pendingTimelineScrollX = (clipStartPx - dp(8)).coerceAtLeast(0)
        timelineHorizontalScrollX = pendingTimelineScrollX ?: 0
        return pendingTimelineScrollX != null
    }

    private fun adjustTimelineZoom(factor: Float) {
        val newPxPerSec = (timelinePixelsPerSecond() * factor)
            .coerceIn(dp(11).toFloat(), dp(720).toFloat())
        if (newPxPerSec == timelinePixelsPerSecond()) return
        timelinePxPerSec = newPxPerSec
        refreshTimelineTracks()
        status.text = "Zaman çizelgesi yakınlaştırıldı."
    }

    private fun updateTimelinePlayheadDisplay() {
        if (!::timelinePlayheadLabel.isInitialized) return
        timelinePlayheadMs = timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs())
        updateTimelinePlayheadLabel()
    }

    private fun updateTimelinePlayheadLabel() {
        if (!::timelinePlayheadLabel.isInitialized) return
        val totalMs = totalOutputDurationMs()
        val projectPositionMs = timelinePlayheadMs.coerceIn(0L, totalMs)
        timelinePlayheadLabel.text =
            "${formatMs(projectPositionMs)} / ${formatMs(totalMs)}"
        updateTimelinePlayheadLine()
        updatePreviewTextOverlay()
        schedulePausedTimelineSyncSample()
    }

    /**
     * The ruler row is rebuilt during edits and zoom changes. Re-parent the same
     * time label into its latest left header without creating another timeline row.
     * Fullscreen preview owns the label temporarily and restores it on exit.
     */
    private fun attachTimelinePlayheadLabelToRulerHeader() {
        if (!::timelinePlayheadLabel.isInitialized ||
            !::timelineRulerHeader.isInitialized ||
            previewFocusMode
        ) return

        val currentParent = timelinePlayheadLabel.parent as? ViewGroup
        if (currentParent === timelineRulerHeader) return
        currentParent?.removeView(timelinePlayheadLabel)
        timelineRulerHeader.addView(
            timelinePlayheadLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun updateTimelinePlayButtonState() {
        if (!::timelinePlayButton.isInitialized) return
        val current = timelineCompositionPlayer
        val playbackState = current?.playbackState
        val playing = current?.isPlaying == true ||
            (current?.playWhenReady == true &&
                playbackState == androidx.media3.common.Player.STATE_BUFFERING)
        if (playing) timelinePlaybackState = TimelinePlaybackState.PLAYING
        else if (timelinePlaybackState != TimelinePlaybackState.ERROR) {
            timelinePlaybackState = TimelinePlaybackState.PAUSED
        }
        val nextText = when (timelinePlaybackState) {
            TimelinePlaybackState.PLAYING -> "Ⅱ"
            TimelinePlaybackState.PAUSED -> "▶"
            TimelinePlaybackState.ERROR -> "!"
        }
        if (timelinePlayButton.text.toString() != nextText) {
            timelinePlayButton.text = nextText
        }
        val nextDescription = when (timelinePlaybackState) {
            TimelinePlaybackState.PLAYING -> "Önizlemeyi duraklat"
            TimelinePlaybackState.PAUSED -> "Önizlemeyi oynat"
            TimelinePlaybackState.ERROR -> "Oynatıcı hatası: " + timelinePreviewError.orEmpty()
        }
        if (timelinePlayButton.contentDescription?.toString() != nextDescription) {
            timelinePlayButton.contentDescription = nextDescription
        }
    }

    /**
     * Waits for the rebuilt timeline and preview to have real screen geometry before
     * emitting the debug-only alignment sample. The initial editor sync can run
     * before Android's first layout pass, so relying on that one callback loses the
     * snapshot and leaves the emulator test with no measurements.
     */
    private fun scheduleTimelineAlignmentSnapshot(attempt: Int = 0) {
        if (!timelineSyncTestEnabled || !::timelineTracksFrame.isInitialized) return
        timelineTracksFrame.post {
            val lane = timelineScrollViews.firstOrNull()
            val geometryReady = lane != null &&
                lane.width > 0 &&
                timelineTracksFrame.width > 0 &&
                ::timelinePlayButton.isInitialized && timelinePlayButton.width > 0 &&
                ::timelinePlayheadLine.isInitialized && timelinePlayheadLine.width > 0 &&
                ::previewCanvas.isInitialized && previewCanvas.width > 0 && previewCanvas.height > 0
            if (!geometryReady) {
                if (attempt < 40) {
                    timelineHandler.postDelayed(
                        { scheduleTimelineAlignmentSnapshot(attempt + 1) },
                        100L
                    )
                } else {
                    android.util.Log.w(
                        "TimelineAlignmentTest",
                        "TIMELINE_ALIGNMENT_SNAPSHOT_NOT_READY laneWidth=${lane?.width ?: 0} " +
                            "tracksWidth=${timelineTracksFrame.width} preview=" +
                            "${if (::previewCanvas.isInitialized) "${previewCanvas.width}x${previewCanvas.height}" else "uninitialized"}"
                    )
                }
                return@post
            }
            logTimelineAlignmentTestSnapshotIfNeeded()
        }
    }

    /**
     * Reports actual visible timeline View bounds for emulator assertions.
     * This is debug-test-only and avoids UIAutomator's expensive full hierarchy
     * serialization when many thumbnail ImageViews are attached.
     */
    private fun logTimelineAlignmentTestSnapshotIfNeeded(force: Boolean = false) {
        if (!timelineSyncTestEnabled ||
            !::timelineTracksFrame.isInitialized ||
            !::timelinePlayButton.isInitialized ||
            !::timelinePlayheadLine.isInitialized ||
            !::previewCanvas.isInitialized
        ) return

        val now = SystemClock.uptimeMillis()
        // Keep routine snapshots rate-limited, but force a fresh geometry sample
        // alongside each sync sample so CI never pairs a settled preview frame
        // with stale pre-fling thumbnail bounds.
        if (!force && now - lastTimelineAlignmentSnapshotUptimeMs < 500L) return
        lastTimelineAlignmentSnapshotUptimeMs = now

        val playButtonLocation = IntArray(2)
        val playheadLocation = IntArray(2)
        timelinePlayButton.getLocationOnScreen(playButtonLocation)
        timelinePlayheadLine.getLocationOnScreen(playheadLocation)
        val playheadCenterPx = playButtonLocation[0] + timelinePlayButton.width / 2
        val playheadCenterYpx = playButtonLocation[1] + timelinePlayButton.height / 2
        val lineCenterPx = playheadLocation[0] + timelinePlayheadLine.width / 2

        val previewRect = android.graphics.Rect()
        if (!previewCanvas.getGlobalVisibleRect(previewRect)) return
        val previewBounds = "${previewRect.left},${previewRect.top},${previewRect.right},${previewRect.bottom}"

        var clipBounds = "none"
        val clipBoundsByIndex = linkedMapOf<Int, String>()
        val cellBounds = mutableListOf<String>()
        var cellCandidates = 0
        var visibleCellCandidates = 0
        fun visit(view: View) {
            val description = view.contentDescription?.toString().orEmpty()
            val clipIndex = Regex("^Klip (\\d+):").find(description)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (clipIndex != null && !clipBoundsByIndex.containsKey(clipIndex)) {
                val visible = android.graphics.Rect()
                if (view.getGlobalVisibleRect(visible) && visible.width() > 0 && visible.height() > 0) {
                    val bounds = "${visible.left},${visible.top},${visible.right},${visible.bottom}"
                    clipBoundsByIndex[clipIndex] = bounds
                    if (clipIndex == 1 && clipBounds == "none") clipBounds = bounds
                }
            }
            val thumbnailTimestampPrefix = when {
                description.startsWith("Klip karesi @") -> "Klip karesi @"
                description.startsWith("Klip ızgara karesi @") -> "Klip ızgara karesi @"
                else -> null
            }
            if (view is ImageView && thumbnailTimestampPrefix != null) {
                cellCandidates++
                val timestampStart = description.indexOf(thumbnailTimestampPrefix) + thumbnailTimestampPrefix.length
                val timestampEnd = description.indexOf("ms", timestampStart)
                val timestamp = if (timestampEnd > timestampStart) {
                    description.substring(timestampStart, timestampEnd).toLongOrNull()
                } else null
                if (timestamp != null && view.width > 0 && view.height > 0) {
                    val visible = android.graphics.Rect()
                    // Partially clipped edge cells are still valid filmstrip targets.
                    // Require a real visible intersection, not full dimension equality.
                    if (view.getGlobalVisibleRect(visible) && visible.width() > 0 && visible.height() > 0) {
                        visibleCellCandidates++
                        val location = IntArray(2)
                        view.getLocationOnScreen(location)
                        val actual = android.graphics.Rect(
                            location[0], location[1], location[0] + view.width, location[1] + view.height
                        )
                        cellBounds.add(
                            "$timestamp:${actual.left},${actual.top},${actual.right},${actual.bottom}"
                        )
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
        visit(timelineTracksFrame)

        android.util.Log.i(
            "TimelineAlignmentTest",
            "TIMELINE_ALIGNMENT_SNAPSHOT playheadCenterPx=$playheadCenterPx " +
                "playheadCenterYpx=$playheadCenterYpx lineCenterPx=$lineCenterPx " +
                "previewBounds=$previewBounds clipBounds=$clipBounds " +
                "clipBoundsByIndex=${clipBoundsByIndex.toSortedMap().entries.joinToString(";") { "${it.key}:${it.value}" }} " +
                "cellCandidates=$cellCandidates visibleCells=$visibleCellCandidates " +
                "cells=${cellBounds.joinToString(";")}"
        )
    }

    /** Emits real playback/timeline geometry only when the debug CI test opts in. */
    private fun logTimelineSyncTestSample() {
        val composition = timelineCompositionPlayer
        val firstLane = timelineScrollViews.firstOrNull() ?: return
        if (!::timelinePlayheadLine.isInitialized || firstLane.width <= 0) return
        logTimelineAlignmentTestSnapshotIfNeeded(force = true)

        val playingComposition = composition?.isPlaying == true
        val singleClip = clips.getOrNull(selectedClipIndex)
        val playingSingleClip = previewSingleClip && player?.isPlaying == true && singleClip != null
        val playerPositionMs = when {
            composition != null -> composition.currentPosition
            playingSingleClip -> {
                val clip = singleClip!!
                clip.timelineStartMs + player!!.currentPosition.coerceIn(0L, clip.durationMs)
            }
            else -> timelinePlayheadMs
        }
        val pixelsPerSecond = timelinePixelsPerSecond()
        val playheadLocation = IntArray(2)
        val playButtonLocation = IntArray(2)
        val frameLocation = IntArray(2)
        timelinePlayheadLine.getLocationOnScreen(playheadLocation)
        timelinePlayButton.getLocationOnScreen(playButtonLocation)
        timelineTracksFrame.getLocationOnScreen(frameLocation)
        val playheadCenterPx = playheadLocation[0] + timelinePlayheadLine.width / 2
        val playButtonCenterPx = playButtonLocation[0] + timelinePlayButton.width / 2
        // The Play control is authoritative; frameCenterPx remains a diagnostic only.
        val expectedCenterPx = playButtonCenterPx
        val frameCenterPx = frameLocation[0] + timelineTracksFrame.width / 2
        val expectedScrollPx = TimelineScaleMath.pixelsForTime(timelinePlayheadMs, pixelsPerSecond)
        val laneScrolls = timelineScrollViews.joinToString(",") { it.scrollX.toString() }
        // The time-zero point is the RIGHT edge of the scrolling ruler header, not its left edge.
        val rulerRow = timelineTracks.getChildAt(0) as? LinearLayout
        val rulerHeader = rulerRow?.getChildAt(1)
        val originRightScreenXs = if (rulerHeader == null) Int.MIN_VALUE.toString() else {
            val location = IntArray(2)
            rulerHeader.getLocationOnScreen(location)
            (location[0] + rulerHeader.width).toString()
        }
        android.util.Log.i(
            "TimelineSyncTest",
            "TIMELINE_SYNC_SAMPLE playing=${playingComposition || playingSingleClip} " +
                "playerMs=$playerPositionMs playheadMs=$timelinePlayheadMs " +
                "scrollXs=$laneScrolls originRightXs=$originRightScreenXs pxPerSecond=$pixelsPerSecond " +
                "expectedScrollPx=$expectedScrollPx playheadCenterPx=$playheadCenterPx " +
                "playButtonCenterPx=$playButtonCenterPx expectedCenterPx=$expectedCenterPx " +
                "frameCenterPx=$frameCenterPx"
        )
    }

    private fun buildFlattenedVideoSequence():EditedMediaItemSequence {
        val builder=EditedMediaItemSequence.Builder(setOf(androidx.media3.common.C.TRACK_TYPE_AUDIO,androidx.media3.common.C.TRACK_TYPE_VIDEO))
        val total=totalOutputDurationMs()
        val boundaries=(videoTimelineSegments().flatMap{listOf(it.timelineStartMs,it.timelineEndMs)}+listOf(0L,total)).distinct().sorted()
        for(i in 0 until (boundaries.size-1).coerceAtLeast(0)){
            val from=boundaries[i];val to=boundaries[i+1];val span=(to-from).coerceAtLeast(0L)
            if(span<=0L)continue
            val active=activeClipIndexAt(from)
            if(active==null)builder.addGap(span*1000L)
            else{
                val clip=clips[active]
                val localStart = ClipSpeedMath.sourceOffsetMs(
                    (from - clip.timelineStartMs).coerceAtLeast(0L), clip.speed
                )
                val localEnd = ClipSpeedMath.sourceOffsetMs(
                    (to - clip.timelineStartMs).coerceAtLeast(0L), clip.speed
                ).coerceAtMost((clip.endMs - clip.startMs).coerceAtLeast(0L))
                if (localEnd > localStart) builder.addItem(buildClipSegment(clip, localStart, localEnd))
            }
        }
        return builder.build()
    }
    private fun buildOverlayVideoSequence(
        overlay: OverlayClip,
        outputDurationMs: Long
    ): EditedMediaItemSequence {
        val safeStartMs = overlay.timelineStartMs.coerceIn(0L, outputDurationMs)
        val sourceRemainingMs = OverlaySourceRangeMath.availableDurationMs(
            overlay.sourceDurationMs, overlay.sourceStartMs, overlay.isImage
        )
        val safeDurationMs = overlay.durationMs.coerceAtLeast(1L)
            .coerceAtMost(outputDurationMs - safeStartMs)
            .coerceAtMost(sourceRemainingMs)
        require(safeDurationMs > 0L) { "Bindirme süresi zaman çizelgesinin dışında." }
        val sequenceBuilder = EditedMediaItemSequence.Builder(
            setOf(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        )
        if (safeStartMs > 0L) sequenceBuilder.addGap(safeStartMs * 1000L)

        val mediaItem = if (overlay.isImage) {
            MediaItem.Builder()
                .setUri(overlay.uri)
                .setImageDurationMs(safeDurationMs)
                .build()
        } else {
            MediaItem.Builder()
                .setUri(overlay.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(overlay.sourceStartMs)
                        .setEndPositionMs(overlay.sourceStartMs + safeDurationMs)
                        .build()
                )
                .build()
        }
        val editedItem = EditedMediaItem.Builder(mediaItem)
            .apply {
                if (overlay.isImage) {
                    // Media3 ImageAssetLoader requires an explicit frame rate in
                    // addition to the image duration. Without this, Transformer.start()
                    // throws IllegalStateException before encoding begins.
                    setFrameRate(30)
                } else {
                    setRemoveAudio(true)
                }
            }
            .build()
        sequenceBuilder.addItem(editedItem)

        val trailingGapMs = (outputDurationMs - safeStartMs - safeDurationMs).coerceAtLeast(0L)
        if (trailingGapMs > 0L) sequenceBuilder.addGap(trailingGapMs * 1000L)
        return sequenceBuilder.build()
    }

    private inner class OverlayVideoCompositorSettings(
        private val layers: List<OverlayClip>,
        private val baseVideoInputId: Int
    ) : VideoCompositorSettings {
        override fun getOutputSize(
            inputSizes: MutableList<androidx.media3.common.util.Size>
        ): androidx.media3.common.util.Size {
            return inputSizes.getOrNull(baseVideoInputId)
                ?: inputSizes.lastOrNull()
                ?: androidx.media3.common.util.Size(1080, 1920)
        }

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
            val layer = layers.getOrNull(inputId) ?: return StaticOverlaySettings.Builder().build()
            val timeMs = presentationTimeUs / 1_000L
            val visible = timeMs >= layer.timelineStartMs &&
                timeMs < layer.timelineStartMs + layer.durationMs
            val state = overlayStateAtTime(layer, timeMs)
            return StaticOverlaySettings.Builder()
                .setAlphaScale(if (visible) state.opacity else 0f)
                .setScale(state.scale, state.scale)
                .setBackgroundFrameAnchor(
                    PreviewCanvasMath.media3AnchorForFraction(state.xFraction),
                    PreviewCanvasMath.media3AnchorForFraction(state.yFraction, invertY = true)
                )
                .setRotationDegrees(state.rotationDegrees)
                .build()
        }
    }

    private fun buildVideoCompositionSequences(): List<EditedMediaItemSequence> {
        val outputDurationMs = totalOutputDurationMs().coerceAtLeast(1L)
        val orderedOverlays = overlayClips.sortedByDescending { it.id }
        val overlaySequences = orderedOverlays.map { overlay ->
            buildOverlayVideoSequence(overlay, outputDurationMs)
        }
        // Media3 uses the first sequence as a foreground input. Keep the main edited
        // video last so it remains the full-frame background under every bindirme.
        return overlaySequences + buildFlattenedVideoSequence()
    }

    private fun overlayBaseTransformState(overlay: OverlayClip) = OverlayTransformState(
        scale = overlay.scale,
        xFraction = overlay.xFraction,
        yFraction = overlay.yFraction,
        rotationDegrees = overlay.rotationDegrees,
        opacity = overlay.opacity
    )

    private fun overlayLocalTimeMs(overlay: OverlayClip): Long =
        (timelinePlayheadMs - overlay.timelineStartMs).coerceIn(0L, overlay.durationMs.coerceAtLeast(0L))

    private fun overlayStateAtTime(overlay: OverlayClip, projectTimeMs: Long): OverlayTransformState {
        val localTimeMs = (projectTimeMs - overlay.timelineStartMs)
            .coerceIn(0L, overlay.durationMs.coerceAtLeast(0L))
        return OverlayKeyframeMath.stateAt(
            overlayBaseTransformState(overlay),
            overlay.keyframes,
            localTimeMs
        )
    }

    private fun updateOverlayTransformAtPlayhead(
        overlay: OverlayClip,
        updatedState: OverlayTransformState
    ) {
        val normalized = OverlayTransformState.normalize(updatedState)
        if (overlay.keyframes.isEmpty()) {
            overlay.scale = normalized.scale
            overlay.xFraction = normalized.xFraction
            overlay.yFraction = normalized.yFraction
            overlay.rotationDegrees = normalized.rotationDegrees
            overlay.opacity = normalized.opacity
            return
        }
        val localTimeMs = overlayLocalTimeMs(overlay)
        val frames = OverlayKeyframeMath.upsert(
            overlay.keyframes,
            OverlayTransformKeyframe(localTimeMs, normalized)
        )
        overlay.keyframes.clear()
        overlay.keyframes.addAll(frames)
    }

    private fun addOverlayKeyframeAtPlayhead() {
        val overlay = selectedOverlay() ?: run {
            status.text = "Önce bir bindirme katmanı seç."
            return
        }
        recordProjectEdit()
        val localTimeMs = overlayLocalTimeMs(overlay)
        if (overlay.keyframes.isEmpty() && localTimeMs > 0L) {
            overlay.keyframes.add(OverlayTransformKeyframe(0L, overlayBaseTransformState(overlay)))
        }
        val currentState = overlayStateAtTime(overlay, timelinePlayheadMs)
        val frames = OverlayKeyframeMath.upsert(
            overlay.keyframes,
            OverlayTransformKeyframe(localTimeMs, currentState)
        )
        overlay.keyframes.clear()
        overlay.keyframes.addAll(frames)
        loadOverlayControls()
        refreshTimelineTracks()
        rebuildTimelinePreviewForOverlayEdit()
        status.text = "Anahtar kare eklendi: ${formatTimelineMs(timelinePlayheadMs)}."
    }

    private fun removeOverlayKeyframeAtPlayhead() {
        val overlay = selectedOverlay() ?: run {
            status.text = "Önce bir bindirme katmanı seç."
            return
        }
        val index = OverlayKeyframeMath.nearestIndex(
            overlay.keyframes, overlayLocalTimeMs(overlay), toleranceMs = 250L
        )
        if (index == null) {
            status.text = "Oynatma noktasına yakın bir anahtar kare yok."
            return
        }
        recordProjectEdit()
        overlay.keyframes.removeAt(index)
        loadOverlayControls()
        refreshTimelineTracks()
        rebuildTimelinePreviewForOverlayEdit()
        status.text = "Anahtar kare silindi."
    }

    private fun buildOverlayCompositorSettings(): VideoCompositorSettings =
        OverlayVideoCompositorSettings(overlayClips.sortedByDescending { it.id }, overlayClips.size)

    private fun installVideoFilterListeners() {
        fun attach(seekBar: SeekBar, onValue: (Int) -> Unit) {
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingVideoFilterControls) return
                    onValue(progress)
                    updateVideoFilterLabels()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    pauseActivePreview()
                    activeProjectHistorySnapshot = beginProjectHistoryGesture()
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    finishProjectHistoryGesture()
                    refreshColorGradePreview()
                }
            })
        }
        attach(filterBrightnessSeek) { filterBrightness = it - 100 }
        attach(filterContrastSeek) { filterContrast = it - 100 }
        attach(filterSaturationSeek) { filterSaturation = it - 100 }
        attach(filterHueSeek) { filterHue = it - 180 }
    }

    private fun updateVideoFilterLabels() {
        if (!::videoFilterSummary.isInitialized) return
        videoFilterSummary.text = "Görünüm: ${selectedVideoFilter.title}"
        filterBrightnessLabel.text = "Parlaklık: $filterBrightness"
        filterContrastLabel.text = "Kontrast: $filterContrast"
        filterSaturationLabel.text = "Doygunluk: $filterSaturation"
        filterHueLabel.text = "Renk tonu: ${if (filterHue > 0) "+" else ""}$filterHue°"
    }

    private fun loadVideoFilterControls() {
        if (!::filterBrightnessSeek.isInitialized) return
        updatingVideoFilterControls = true
        try {
            filterBrightnessSeek.progress = (filterBrightness + 100).coerceIn(0, 200)
            filterContrastSeek.progress = (filterContrast + 100).coerceIn(0, 200)
            filterSaturationSeek.progress = (filterSaturation + 100).coerceIn(0, 200)
            filterHueSeek.progress = (filterHue + 180).coerceIn(0, 360)
            updateVideoFilterLabels()
            videoFilterButtons.forEach { (preset, button) ->
                val selected = preset == selectedVideoFilter
                button.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(39, 107, 103) else Color.rgb(27, 43, 59))
                    cornerRadius = dp(9).toFloat()
                    setStroke(dp(if (selected) 2 else 1),
                        if (selected) Color.rgb(57, 220, 190) else Color.rgb(47, 66, 84))
                }
                button.setTextColor(if (selected) Color.WHITE else Color.rgb(205, 216, 228))
            }
        } finally {
            updatingVideoFilterControls = false
        }
    }

    private fun applyVideoFilterPreset(preset: VideoFilterPreset) {
        if (preset == selectedVideoFilter) return
        recordProjectEdit()
        selectedVideoFilter = preset
        when (preset) {
            VideoFilterPreset.ORIGINAL, VideoFilterPreset.MONOCHROME, VideoFilterPreset.NEGATIVE -> {
                filterBrightness = 0
                filterContrast = 0
                filterSaturation = 0
                filterHue = 0
            }
            VideoFilterPreset.VIVID -> {
                filterBrightness = 2
                filterContrast = 12
                filterSaturation = 28
                filterHue = 0
            }
            VideoFilterPreset.CINEMATIC -> {
                filterBrightness = -3
                filterContrast = 18
                filterSaturation = -18
                filterHue = 0
            }
            VideoFilterPreset.WARM -> {
                filterBrightness = 2
                filterContrast = 4
                filterSaturation = 10
                filterHue = -8
            }
            VideoFilterPreset.COOL -> {
                filterBrightness = 0
                filterContrast = 4
                filterSaturation = 6
                filterHue = 12
            }
        }
        loadVideoFilterControls()
        refreshColorGradePreview()
        status.text = "Görünüm güncellendi: ${preset.title}."
    }

    private fun buildEditorVideoEffects(): List<androidx.media3.common.Effect> {
        val effects = mutableListOf<androidx.media3.common.Effect>()
        when (selectedVideoFilter) {
            VideoFilterPreset.MONOCHROME -> effects.add(RgbFilter.createGrayscaleFilter())
            VideoFilterPreset.NEGATIVE -> effects.add(RgbFilter.createInvertedFilter())
            else -> Unit
        }
        if (filterBrightness != 0) effects.add(Brightness(filterBrightness / 100f))
        if (filterContrast != 0) effects.add(Contrast(filterContrast / 100f))
        if (filterSaturation != 0 || filterHue != 0) {
            effects.add(
                HslAdjustment.Builder()
                    .adjustHue(filterHue.toFloat())
                    .adjustSaturation(filterSaturation.toFloat())
                    .build()
            )
        }
        return effects
    }

    private fun refreshColorGradePreview() {
        if (clips.isEmpty()) return
        val wasPlaying = timelineCompositionPlayer?.playWhenReady == true
        val position = timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs())
        releaseTimelineCompositionPlayer()
        ensureTimelinePreviewLoaded()
        timelineCompositionPlayer?.seekTo(position)
        timelineCompositionPlayer?.playWhenReady = wasPlaying
        updateTimelinePlayButtonState()
    }

    private fun buildVideoTimelineComposition():Composition {
        val sequences = buildVideoCompositionSequences()
        val builder = Composition.Builder(sequences)
        if (overlayClips.isNotEmpty()) {
            builder.setVideoCompositorSettings(buildOverlayCompositorSettings())
        }
        applyEditorVideoEffects(builder)
        return builder.build()
    }

    /**
     * The interactive preview keeps the base timeline in a single Media3 input.
     * Editable overlays are ordinary views above the preview surface, refreshed
     * from the exact same playhead clock. Export still uses the full multi-input
     * composition from buildVideoTimelineComposition().
     */
    private fun buildTimelinePreviewComposition(): Composition {
        val builder = Composition.Builder(listOf(buildFlattenedVideoSequence()))
        applyEditorVideoEffects(builder)
        return builder.build()
    }

    private fun applyEditorVideoEffects(builder: Composition.Builder) {
        val colorEffects = buildEditorVideoEffects().toMutableList()
        exportCanvasPreset.aspectRatio?.let { ratio ->
            colorEffects.add(Presentation.createForAspectRatio(
                ratio, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            ))
        }
        if (colorEffects.isNotEmpty()) {
            builder.setEffects(Effects(emptyList(), colorEffects))
        }
    }

    private fun pauseActivePreview(){
        player?.playWhenReady=false
        timelineCompositionPlayer?.playWhenReady=false
    }

    /**
     * Detach a composition player before releasing it. Media3 can surface a
     * release-time ExoTimeoutException through its listener while teardown is
     * in progress; a player that is already being discarded must not put the
     * replacement timeline into the ERROR state or overwrite its controls.
     */
    private fun releaseTimelineCompositionPlayer() {
        val previous = timelineCompositionPlayer
        timelineCompositionPlayer = null
        timelinePreviewLoaded = false
        awaitingInitialPreviewBootstrap = false
        if (previous == null) return

        runCatching { previous.playWhenReady = false }
        if (::playerView.isInitialized && playerView.player === previous) {
            playerView.player = null
        }
        runCatching { previous.release() }.onFailure {
            android.util.Log.w("MathMotorTimeline", "Composition player release failed during teardown", it)
        }
    }
    private fun showSingleClipPreview(){
        hidePreviewFrameOverlay()
        releaseTimelineCompositionPlayer()
        if(::playerView.isInitialized)playerView.player=player
    }
    private fun refreshTimelineSourceAudio(){
        if(!timelinePreviewLoaded)return
        val wasPlaying=timelineCompositionPlayer?.playWhenReady==true
        val position=timelinePlayheadMs
        releaseTimelineCompositionPlayer()
        ensureTimelinePreviewLoaded()
        timelineCompositionPlayer?.seekTo(position)
        timelineCompositionPlayer?.playWhenReady=wasPlaying
    }
    private fun ensureTimelinePreviewLoaded(){
        if(timelinePreviewLoaded&&timelineCompositionPlayer!=null)return
        if(clips.isEmpty())return
        if (timelineSyncTestEnabled) android.util.Log.i("TimelineSyncTest",
            "TIMELINE_PREVIEW_INIT clips=${clips.size} playheadMs=$timelinePlayheadMs playerViewInitialized=${::playerView.isInitialized}")
        previewSingleClip=false
        pauseActivePreview()
        releaseTimelineCompositionPlayer()
        try{
            val comp = CompositionPlayer.Builder(this).build()
            if (timelineSyncTestEnabled) android.util.Log.i("TimelineSyncTest", "TIMELINE_PREVIEW_BUILDER_OK")
            // The initial paused-frame bootstrap must run once per CompositionPlayer.
            // Scheduling it on every READY event creates an endless seek(+frame)/seek(back)
            // loop while overlays are present. Media3's frame queue can then be torn down
            // while frames are still in flight, causing ExternalTextureManager's queue
            // removal to throw NoSuchElementException and forcing the player to IDLE.
            var initialPausedOverlayFrameRefreshScheduled = false
            var initialPausedBaseFrameRefreshScheduled = false
            comp.addListener(object:androidx.media3.common.Player.Listener{
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (timelineCompositionPlayer !== comp) return
                    if (isPlaying) hidePreviewFrameOverlay()
                    updateOverlaySelectionChrome()
                    requestTimelineSync()
                }
                override fun onVideoSizeChanged(videoSize:androidx.media3.common.VideoSize){
                    if (timelineCompositionPlayer !== comp) return
                    playerView.post{
                        if (timelineCompositionPlayer === comp) updatePreviewCanvasSize()
                    }
                }
                override fun onPlayerError(error:androidx.media3.common.PlaybackException){
                    if (timelineCompositionPlayer !== comp) {
                        android.util.Log.i(
                            "MathMotorTimeline",
                            "Ignoring error from released composition player: ${error.message}"
                        )
                        return
                    }
                    android.util.Log.e("MathMotorTimeline","Composition player failed",error)
                    if (timelineSyncTestEnabled) android.util.Log.e(
                        "TimelineSyncTest",
                        "TIMELINE_PLAYER_ERROR message=${error.message} " +
                            "cause=${error.cause?.javaClass?.name}:${error.cause?.message}",
                        error
                    )
                    timelinePreviewError = error.message ?: "Media3 oynatma hatası"
                    timelinePlaybackState = TimelinePlaybackState.ERROR
                    updateTimelinePlayButtonState()
                    status.text = "Oynatıcı hatası: " + timelinePreviewError
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (timelineCompositionPlayer !== comp) return
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineSyncTest",
                        "TIMELINE_PLAYER_PLAYBACK_STATE state=$playbackState " +
                            "playWhenReady=${comp.playWhenReady} isPlaying=${comp.isPlaying} " +
                            "windowCount=${comp.currentTimeline.windowCount} " +
                            "durationMs=${comp.duration} positionMs=${comp.currentPosition}"
                    )
                    if (playbackState == androidx.media3.common.Player.STATE_READY) {
                        // CompositionPlayer.prepare() is asynchronous. Seeking before its
                        // concatenated timeline exposes a period can crash Media3 with
                        // IndexOutOfBoundsException(-1). Apply edit seeks only after READY.
                        val pendingSeek = pendingTimelineCompositionSeekMs
                        if (pendingSeek != null && !comp.currentTimeline.isEmpty) {
                            pendingTimelineCompositionSeekMs = null
                            comp.seekTo(pendingSeek.coerceIn(0L, totalOutputDurationMs()))
                            timelinePlayheadMs = pendingSeek.coerceIn(0L, totalOutputDurationMs())
                            comp.playWhenReady = pendingTimelineCompositionResumeAfterSeek
                            pendingTimelineCompositionResumeAfterSeek = false
                            // A seek can move CompositionPlayer back to BUFFERING after the
                            // READY callback that delivered it. Keep the cold-still gate closed
                            // here; the next READY callback owns the single bootstrap request.
                            // Starting MMR now races the seek's decoder preparation and the
                            // delayed bootstrap below would immediately cancel this first task.
                            awaitingInitialPreviewBootstrap = true
                            if (timelineSyncTestEnabled) android.util.Log.i(
                                "TimelineSyncTest",
                                "TIMELINE_PREVIEW_SEEK_APPLIED positionMs=$timelinePlayheadMs waitingForReady=true"
                            )
                            updateTimelinePlayheadLabel()
                        }
                    }
                    if (playbackState == androidx.media3.common.Player.STATE_READY &&
                        pendingTimelineCompositionSeekMs == null &&
                        !initialPausedBaseFrameRefreshScheduled
                    ) {
                        // Do not cold-open MediaMetadataRetriever while CompositionPlayer
                        // is still preparing its decoder/surface. That overlap produced
                        // ~1s first-frame stalls. Wait until the live preview is READY.
                        initialPausedBaseFrameRefreshScheduled = true
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineSyncTest",
                            "TIMELINE_INITIAL_BASE_FRAME_BOOTSTRAP scheduled=true"
                        )
                        // CompositionPlayer is now STATE_READY. Release the queued
                        // filmstrip batch during the existing 180ms surface-settle
                        // window, rather than making every visible cell wait for the
                        // exact still decode to finish. This does not overlap MMR with
                        // player preparation; the live preview is already READY.
                        playerView.postDelayed({
                            if (timelineCompositionPlayer === comp) {
                                // A seek issued by the preceding READY callback can put the
                                // player back into BUFFERING. Do not release the still-decode
                                // gate or start MMR until that seek has reached READY too.
                                if (comp.playbackState != androidx.media3.common.Player.STATE_READY ||
                                    pendingTimelineCompositionSeekMs != null
                                ) {
                                    initialPausedBaseFrameRefreshScheduled = false
                                    if (timelineSyncTestEnabled) android.util.Log.i(
                                        "TimelineSyncTest",
                                        "TIMELINE_INITIAL_BASE_FRAME_BOOTSTRAP deferred=true " +
                                            "state=${comp.playbackState} pendingSeek=${pendingTimelineCompositionSeekMs != null}"
                                    )
                                    return@postDelayed
                                }
                                // READY is stable after any pending seek. Release the startup
                                // gate even if playback began during the surface-settle window.
                                awaitingInitialPreviewBootstrap = false
                                if (!comp.isPlaying && !comp.playWhenReady &&
                                    !isFinishing && !isDestroyed
                                ) {
                                    if (timelineSyncTestEnabled) android.util.Log.i(
                                        "TimelineSyncTest",
                                        "TIMELINE_INITIAL_BASE_FRAME_BOOTSTRAP executed=true"
                                    )
                                    requestPreviewFrameAt(timelinePlayheadMs, keepPreviousFrame = true)
                                }
                            }
                        }, 180L)
                    }
                    if (playbackState == androidx.media3.common.Player.STATE_READY &&
                        overlayClips.isNotEmpty() &&
                        !initialPausedOverlayFrameRefreshScheduled
                    ) {
                        // READY means the paused composition is prepared, but a
                        // SurfaceView may not have emitted its first composed frame
                        // yet. Perform this bootstrap once for this player only.
                        // Repeating it for every READY caused a self-sustaining seek
                        // loop (+84ms, then back) and raced Media3's external texture
                        // frame queue while playback was starting.
                        initialPausedOverlayFrameRefreshScheduled = true
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineSyncTest",
                            "TIMELINE_INITIAL_OVERLAY_FRAME_REFRESH scheduled=true"
                        )
                        playerView.postDelayed({
                            if (timelineCompositionPlayer === comp &&
                                !comp.isPlaying && !comp.playWhenReady
                            ) {
                                if (timelineSyncTestEnabled) android.util.Log.i(
                                    "TimelineSyncTest",
                                    "TIMELINE_INITIAL_OVERLAY_FRAME_REFRESH executed=true"
                                )
                                refreshPausedOverlayCompositionFrame(force = true)
                            }
                        }, 140L)
                    }
                    if (playbackState == androidx.media3.common.Player.STATE_ENDED) {
                        timelinePlayheadMs = totalOutputDurationMs()
                        timelinePlaybackState = TimelinePlaybackState.PAUSED
                        timelineCompositionPlayer?.playWhenReady = false
                        requestPreviewFrameAt((totalOutputDurationMs() - 1L).coerceAtLeast(0L))
                        scrollTimelineToPlayhead()
                        updateTimelinePlayheadLabel()
                        updateTimelinePlayButtonState()
                        requestTimelineSync()
                    }
                }
            })
            comp.setComposition(buildTimelinePreviewComposition())
            if (timelineSyncTestEnabled) android.util.Log.i("TimelineSyncTest", "TIMELINE_PREVIEW_COMPOSITION_OK")
            awaitingInitialPreviewBootstrap = true
            comp.prepare()
            comp.playWhenReady=false
            timelineCompositionPlayer=comp
            if (timelineSyncTestEnabled) android.util.Log.i("TimelineSyncTest", "TIMELINE_PREVIEW_ASSIGNED")
            playerView.player=comp
            timelinePreviewLoaded=true
            if (timelineSyncTestEnabled) android.util.Log.i("TimelineSyncTest", "TIMELINE_PREVIEW_READY")
        }catch(error:Throwable){
            android.util.Log.e("MathMotorTimeline", "Timeline preview setup failed", error)
            if (timelineSyncTestEnabled) android.util.Log.e("TimelineSyncTest",
                "TIMELINE_PREVIEW_FAILED type=${error.javaClass.name} message=${error.message}", error)
            releaseTimelineCompositionPlayer()
            playerView.player=player
            status.text="Zaman çizelgesi önizlemesi kurulamadı: ${error.message ?: error.javaClass.simpleName}"
        }
    }
    /**
     * Coalesces rapid HorizontalScrollView updates before asking Media3 to decode.
     * The latest requested time is retained, so a stopped drag always lands exactly
     * on the frame represented by the fixed playhead.
     */
    private fun scheduleTimelineScrubPreviewSeek(targetMs: Long) {
        pendingTimelineScrubPreviewTargetMs = targetMs
        val delayMs = TimelineScaleMath.scrubSeekDelayMs(
            nowMs = SystemClock.uptimeMillis(),
            lastSeekUptimeMs = lastTimelineScrubPreviewSeekUptimeMs,
            // Target roughly 30fps while scrubbing; the newest target replaces stale work.
            minimumIntervalMs = 33L
        )
        timelineHandler.removeCallbacks(timelineScrubPreviewSeekTask)
        timelineHandler.postDelayed(timelineScrubPreviewSeekTask, delayMs)
    }

    private fun seekTimelinePreview(
        requestedMs: Long,
        preservePreviewWhileScrubbing: Boolean = false
    ) {
        timelineHandler.removeCallbacks(timelineScrubPreviewSeekTask)
        pendingTimelineScrubPreviewTargetMs = null
        if(clips.isEmpty())return
        ensureTimelinePreviewLoaded()
        val comp=timelineCompositionPlayer?:return
        val total=totalOutputDurationMs()
        if(total<=0L)return
        val target=requestedMs.coerceIn(0L,total)
        comp.seekTo(target);timelinePlayheadMs=target
        if (comp.isPlaying || comp.playWhenReady) hidePreviewFrameOverlay()
        else requestPreviewFrameAt(
            target,
            keepPreviousFrame = preservePreviewWhileScrubbing
        )
        val active=activeClipIndexAt(target)
        if(active!=null&&selectedClipIndex!=active){
            // Playback/scrubbing can follow another active clip, but it must not
            // transfer the user's explicit selection or reveal trim handles automatically.
            clipHandlesVisible = false
            if (activeEditorPanel == "clip") toggleEditorPanel("clip")
            selectedClipIndex=active;refreshTimelineAfterClipChange();loadTrimControls()
        }
        updateTimelinePlayheadLabel()
        updateOverlayTransformTouchAvailability()
    }
    private fun syncTimelinePlayheadFromPlayer(){
        val comp=timelineCompositionPlayer?:return
        if(!timelinePreviewLoaded||clips.isEmpty())return
        timelinePlayheadMs=comp.currentPosition.coerceIn(0L,totalOutputDurationMs())
        val active=activeClipIndexAt(timelinePlayheadMs)
        if(active!=null&&selectedClipIndex!=active){
            // Playback/scrubbing can follow another active clip, but it must not
            // transfer the user's explicit selection or reveal trim handles automatically.
            clipHandlesVisible = false
            if (activeEditorPanel == "clip") toggleEditorPanel("clip")
            selectedClipIndex=active;refreshTimelineAfterClipChange();loadTrimControls()
        }
        scrollTimelineToPlayhead()
        updateTimelinePlayheadLabel()
        updateOverlayTransformTouchAvailability()
    }
    private fun syncSingleClipPlayheadFromPlayer(){
        val current=player?:return
        val clip=clips.getOrNull(selectedClipIndex)?:return
        val duration=ClipSpeedMath.timelineDurationMs(clip.endMs-clip.startMs,clip.speed)
        timelinePlayheadMs=(clip.timelineStartMs+current.currentPosition.coerceIn(0L,duration)).coerceIn(0L,totalOutputDurationMs())
        scrollTimelineToPlayhead()
        updateTimelinePlayheadLabel()
    }

    private fun normalizeClipTransform(clip: Clip) {
        val normalized = ClipTransformMath.normalize(
            clip.transformScale,
            clip.transformRotationDegrees,
            clip.transformTranslateX,
            clip.transformTranslateY
        )
        clip.transformScale = normalized.scale
        clip.transformRotationDegrees = normalized.rotationDegrees
        clip.transformTranslateX = normalized.translateX
        clip.transformTranslateY = normalized.translateY
    }

    private fun updateClipSelectionChrome() {
        if (!::clipSelectionFrame.isInitialized || !::previewCanvas.isInitialized) return
        val clip = clips.getOrNull(selectedClipIndex)
        val selectedAtPlayhead = clip != null &&
            clipHandlesVisible &&
            activeClipIndexAt(timelinePlayheadMs) == selectedClipIndex &&
            previewCanvas.width > 0 && previewCanvas.height > 0
        if (!selectedAtPlayhead || clip == null) {
            clipSelectionFrame.visibility = View.GONE
            return
        }

        normalizeClipTransform(clip)
        val width = previewCanvas.width
        val height = previewCanvas.height
        val params = clipSelectionFrame.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(width, height, Gravity.CENTER)
        if (params.width != width || params.height != height || params.gravity != Gravity.CENTER) {
            params.width = width
            params.height = height
            params.gravity = Gravity.CENTER
            clipSelectionFrame.layoutParams = params
        }
        clipSelectionFrame.pivotX = width / 2f
        clipSelectionFrame.pivotY = height / 2f
        clipSelectionFrame.scaleX = clip.transformScale
        clipSelectionFrame.scaleY = clip.transformScale
        clipSelectionFrame.rotation = clip.transformRotationDegrees
        clipSelectionFrame.translationX = clip.transformTranslateX * width / 2f
        clipSelectionFrame.translationY = clip.transformTranslateY * height / 2f
        clipSelectionFrame.visibility = View.VISIBLE
    }

    private fun updateClipTransformTouchAvailability() {
        if (!::clipTransformTouchOverlay.isInitialized) return
        val enabled = clipHandlesVisible &&
            selectedClipIndex in clips.indices &&
            activeEditorPanel == "clip"
        clipTransformTouchOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
        clipTransformTouchOverlay.isClickable = enabled
        if (!enabled) resetPlayerViewTransform()
        updateClipSelectionChrome()
        applyPreviewTouchPriority()
    }

    /**
     * One z-order contract for preview hit targets: media beneath active gestures,
     * selectable text above paused media, and non-clickable selection chrome above all.
     * Only the currently active tool surface is visible; this avoids a full-screen
     * transparent layer stealing taps from unrelated tools.
     */
    private fun applyPreviewTouchPriority() {
        val gestureElevation = dp(TouchPriority.ACTIVE_CANVAS_GESTURE_DP).toFloat()
        val passiveElevation = dp(TouchPriority.PASSIVE_PREVIEW_DP).toFloat()
        val chromeElevation = dp(TouchPriority.SELECTION_CHROME_DP).toFloat()
        if (::clipTransformTouchOverlay.isInitialized) clipTransformTouchOverlay.elevation = gestureElevation
        if (::overlayTransformTouchOverlay.isInitialized) overlayTransformTouchOverlay.elevation = gestureElevation
        if (::clipSelectionFrame.isInitialized) clipSelectionFrame.elevation = chromeElevation
        if (::textSelectionFrame.isInitialized) textSelectionFrame.elevation = chromeElevation
        if (::overlaySelectionFrame.isInitialized) overlaySelectionFrame.elevation = chromeElevation
        previewTextOverlays.forEach { textView ->
            textView.elevation = if (
                textOverlayEditingEnabled && activeEditorPanel == "text" && textView.visibility == View.VISIBLE
            ) {
                gestureElevation
            } else {
                passiveElevation
            }
        }
    }

    /** Shared touch width for timeline trim targets. Even short clips need a usable touch area. */
    private fun timelineEdgeTouchWidth(blockWidth: Int): Int = minOf(
        dp(TouchPriority.TIMELINE_EDGE_TARGET_DP),
        maxOf(dp(48), (blockWidth / 2).coerceAtLeast(1))
    )

    /**
     * Centre each edge hit target on the clip boundary. Half of the target may
     * extend into the adjacent empty timeline area, so short clips still have
     * independent start/end hit regions without widening their visual duration.
     */
    private fun timelineEdgeHandleLayoutParams(
        edgeWidth: Int,
        blockWidth: Int,
        isStart: Boolean
    ): FrameLayout.LayoutParams = FrameLayout.LayoutParams(
        edgeWidth,
        ViewGroup.LayoutParams.MATCH_PARENT,
        Gravity.LEFT
    ).apply {
        leftMargin = if (isStart) -edgeWidth / 2 else blockWidth - edgeWidth / 2
    }

    /** Keep leftward drags on a trailing trim handle out of Android's back gesture. */
    private fun applyTrailingTimelineGestureExclusion(handle: View, isStart: Boolean) {
        if (isStart || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        handle.post {
            if (handle.width > 0 && handle.height > 0) {
                handle.systemGestureExclusionRects = listOf(
                    android.graphics.Rect(0, 0, handle.width, handle.height)
                )
            }
        }
    }

    private fun resetPlayerViewTransform() {
        if (!::playerView.isInitialized) return
        playerView.pivotX = playerView.width / 2f
        playerView.pivotY = playerView.height / 2f
        playerView.scaleX = 1f
        playerView.scaleY = 1f
        playerView.rotation = 0f
        playerView.translationX = 0f
        playerView.translationY = 0f
        resetPreviewFrameTransform()
        updateClipSelectionChrome()
    }

    private fun applyTemporaryClipTransform(clip: Clip) {
        normalizeClipTransform(clip)
        if (!::playerView.isInitialized) return
        playerView.pivotX = playerView.width / 2f
        playerView.pivotY = playerView.height / 2f
        playerView.scaleX = clip.transformScale
        playerView.scaleY = clip.transformScale
        playerView.rotation = clip.transformRotationDegrees
        playerView.translationX = clip.transformTranslateX * playerView.width / 2f
        playerView.translationY = clip.transformTranslateY * playerView.height / 2f
        applyPreviewFrameTransform(clip)
        updateClipSelectionChrome()
    }

    private fun finishClipTransformGesture(
        clipIndex: Int,
        before: ProjectEditSnapshot?,
        cancelled: Boolean
    ) {
        val clip = clips.getOrNull(clipIndex)
        val original = before?.clips?.getOrNull(clipIndex)
        if (cancelled && clip != null && original != null) {
            clip.transformScale = original.transformScale
            clip.transformRotationDegrees = original.transformRotationDegrees
            clip.transformTranslateX = original.transformTranslateX
            clip.transformTranslateY = original.transformTranslateY
        }
        clip?.let(::normalizeClipTransform)
        resetPlayerViewTransform()
        if (!cancelled && before != null && before.clips != clips) {
            pushProjectUndoSnapshot(before)
        }
        if (clip != null) {
            timelinePreviewLoaded = false
            previewSingleClip = false
            ensureTimelinePreviewLoaded()
            seekTimelinePreview(timelinePlayheadMs)
            status.text = if (cancelled) {
                "Video dönüşümü geri alındı."
            } else {
                "Video konumu, boyutu ve açısı bu klibe kaydedildi."
            }
        }
        updateClipTransformTouchAvailability()
    }

    private fun installClipTransformTouch() {
        var activeIndex = -1
        var beforeSnapshot: ProjectEditSnapshot? = null
        // Keep one-finger drag coordinates in the gesture surface's local space,
        // matching the project canvas and the overlay/text transform handlers.
        var downX = 0f
        var downY = 0f
        var baseScale = 1f
        var baseRotation = 0f
        var baseTranslateX = 0f
        var baseTranslateY = 0f
        var twoFingerStartDistance = 0f
        var twoFingerStartAngle = 0f
        var twoFingerStartCenterX = 0f
        var twoFingerStartCenterY = 0f
        var twoFingerBaseScale = 1f
        var twoFingerBaseRotation = 0f
        var twoFingerBaseTranslateX = 0f
        var twoFingerBaseTranslateY = 0f

        clipTransformTouchOverlay.setOnTouchListener { view, event ->
            val clip = clips.getOrNull(activeIndex)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!clipHandlesVisible || activeEditorPanel != "clip" ||
                        selectedClipIndex !in clips.indices
                    ) return@setOnTouchListener false

                    activeIndex = selectedClipIndex
                    val selected = clips[activeIndex]
                    beforeSnapshot = beginProjectHistoryGesture().copy(previewSingleClip = false)
                    if (!timelinePreviewLoaded || timelineCompositionPlayer == null ||
                        playerView.player !== timelineCompositionPlayer
                    ) {
                        timelinePreviewLoaded = false
                        previewSingleClip = false
                        ensureTimelinePreviewLoaded()
                        seekTimelinePreview(timelinePlayheadMs)
                    }
                    player?.playWhenReady = false
                    timelineCompositionPlayer?.playWhenReady = false
                    baseScale = selected.transformScale
                    baseRotation = selected.transformRotationDegrees
                    baseTranslateX = selected.transformTranslateX
                    baseTranslateY = selected.transformTranslateY
                    downX = event.x
                    downY = event.y
                    twoFingerStartDistance = 0f
                    if (timelineSyncTestEnabled) {
                        android.util.Log.i(
                            "EditorTouchTest",
                            "VIDEO_CANVAS_TOUCH_DOWN host=${view.width}x${view.height} canvas=${previewCanvas.width}x${previewCanvas.height} local=${downX},${downY} raw=${event.rawX},${event.rawY} startTransform=${selected.transformTranslateX},${selected.transformTranslateY}"
                        )
                    }
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (clip == null || event.pointerCount < 2) return@setOnTouchListener true
                    val dx = event.getX(0) - event.getX(1)
                    val dy = event.getY(0) - event.getY(1)
                    twoFingerStartDistance = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
                        .toFloat().coerceAtLeast(1f)
                    twoFingerStartAngle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
                    twoFingerStartCenterX = (event.getX(0) + event.getX(1)) / 2f
                    twoFingerStartCenterY = (event.getY(0) + event.getY(1)) / 2f
                    twoFingerBaseScale = clip.transformScale
                    twoFingerBaseRotation = clip.transformRotationDegrees
                    twoFingerBaseTranslateX = clip.transformTranslateX
                    twoFingerBaseTranslateY = clip.transformTranslateY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (clip == null) return@setOnTouchListener true
                    val canvasWidth = previewCanvas.width.coerceAtLeast(1)
                    val canvasHeight = previewCanvas.height.coerceAtLeast(1)
                    if (event.pointerCount >= 2 && twoFingerStartDistance > 0f) {
                        val dx = event.getX(0) - event.getX(1)
                        val dy = event.getY(0) - event.getY(1)
                        val distance = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val angle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
                        val centerX = (event.getX(0) + event.getX(1)) / 2f
                        val centerY = (event.getY(0) + event.getY(1)) / 2f
                        val angleDelta = ((angle - twoFingerStartAngle + 180f) % 360f + 360f) % 360f - 180f
                        clip.transformScale = (twoFingerBaseScale * distance / twoFingerStartDistance)
                            .coerceIn(0.25f, 4f)
                        clip.transformRotationDegrees = twoFingerBaseRotation + angleDelta
                        clip.transformTranslateX = (
                            twoFingerBaseTranslateX + (centerX - twoFingerStartCenterX) * 2f /
                                canvasWidth
                            ).coerceIn(-2f, 2f)
                        clip.transformTranslateY = (
                            twoFingerBaseTranslateY + (centerY - twoFingerStartCenterY) * 2f /
                                canvasHeight
                            ).coerceIn(-2f, 2f)
                    } else if (event.pointerCount == 1) {
                        // Transform fractions are normalized against the exact project
                        // canvas, not a potentially inset/scaled gesture-host View.
                        clip.transformTranslateX = (
                            baseTranslateX + (event.x - downX) * 2f /
                                canvasWidth
                            ).coerceIn(-2f, 2f)
                        clip.transformTranslateY = (
                            baseTranslateY + (event.y - downY) * 2f /
                                canvasHeight
                            ).coerceIn(-2f, 2f)
                    }
                    applyTemporaryClipTransform(clip)
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (clip != null && event.pointerCount >= 2) {
                        val remainingIndex = if (event.actionIndex == 0) 1 else 0
                        // ACTION_POINTER_UP continues as a one-finger local drag.
                        // Re-anchor in that same local coordinate system; mixing raw
                        // screen coordinates here would create a jump on finger handoff.
                        downX = event.getX(remainingIndex)
                        downY = event.getY(remainingIndex)
                        baseTranslateX = clip.transformTranslateX
                        baseTranslateY = clip.transformTranslateY
                        baseScale = clip.transformScale
                        baseRotation = clip.transformRotationDegrees
                        twoFingerStartDistance = 0f
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (timelineSyncTestEnabled && clip != null) {
                        android.util.Log.i(
                            "EditorTouchTest",
                            "VIDEO_CANVAS_TOUCH_UP host=${view.width}x${view.height} canvas=${previewCanvas.width}x${previewCanvas.height} local=${event.x},${event.y} raw=${event.rawX},${event.rawY} transform=${clip.transformTranslateX},${clip.transformTranslateY} scale=${clip.transformScale}"
                        )
                    }
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    finishClipTransformGesture(activeIndex, beforeSnapshot, cancelled = false)
                    activeIndex = -1
                    beforeSnapshot = null
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    finishClipTransformGesture(activeIndex, beforeSnapshot, cancelled = true)
                    activeIndex = -1
                    beforeSnapshot = null
                    true
                }
                else -> true
            }
        }
    }

    // A track tap is selection only: switch the bottom contextual dock and keep
    // the timeline touch surface unobstructed until the user chooses a tool.
    private fun selectTimelineClip(index:Int){
        if(index !in clips.indices)return
        finishTextHistoryEdit()
        selectedTextLayerId = null
        selectedOverlayId = null
        updatePreviewTextOverlay()
        clipHandlesVisible = true
        timelinePreviewLoaded=false;previewSingleClip=false
        selectedClipIndex=index;timelinePlayheadMs=clips[index].timelineStartMs
        ensureTrimHandlesReachable(index)
        val clip=clips[index]
        refreshTimelineAfterClipChange();loadTrimControls()
        ensureTimelinePreviewLoaded();seekTimelinePreview(timelinePlayheadMs)
        // Selecting a filmstrip changes only the bottom contextual tool row.
        // The expanded trim/settings sheet is opened only after an explicit tool tap,
        // leaving the selected strip unobstructed for immediate long-press dragging.
        enterClipTools()
        updateClipTransformTouchAvailability()
        status.text="Seçili klip: ${clip.title}. Alt araç satırından bir işlem seçebilir veya şeridi sürükleyerek taşıyabilirsin."
        updateTimelinePlayheadLabel()
    }

    private fun clearTimelineClipSelection() {
        if (!clipHandlesVisible && selectedClipIndex < 0) return
        finishTextHistoryEdit()
        clipHandlesVisible = false
        selectedClipIndex = -1
        if (activeEditorPanel == "clip") toggleEditorPanel("clip")
        updateClipTransformTouchAvailability()
        refreshTimelineTracks()
        updateTimelinePlayheadLabel()
    }

    private fun copyOverlayForHistory(overlay: OverlayClip): OverlayClip =
        overlay.copy(keyframes = overlay.keyframes.map { it.copy() }.toMutableList())

    private fun captureProjectEditSnapshot(): ProjectEditSnapshot {
        // History snapshots are model-only. TextWatcher and each text-tool gesture
        // commit user input to the selected TextLayer as it changes. Reading the
        // EditText here is unsafe during Undo/Redo: after restoring an older empty
        // snapshot, an IME/editor view can still expose its previous composing value
        // for a frame and silently overwrite the restored model before Redo.
        return ProjectEditSnapshot(
            clips = clips.map { it.copy() },
            overlays = overlayClips.map(::copyOverlayForHistory),
            textLayers = textLayers.map { it.copy() },
            selectedClipIndex = selectedClipIndex,
            selectedOverlayId = selectedOverlayId,
            selectedTextLayerId = selectedTextLayerId,
            clipHandlesVisible = clipHandlesVisible,
            timelinePlayheadMs = timelinePlayheadMs,
            timelinePxPerSec = timelinePxPerSec,
            previewSingleClip = previewSingleClip,
            canvasPreset = exportCanvasPreset,
            timelineLaneOrder = timelineLaneOrder.toList(),
            nextOverlayId = nextOverlayId,
            nextTextLayerId = nextTextLayerId,
            musicUri = musicUri,
            musicTitle = musicTitle,
            musicSourceDurationMs = musicSourceDurationMs,
            musicSourceStartMs = musicSourceStartMs,
            musicSourceEndMs = musicSourceEndMs,
            musicStartMs = musicStartMs,
            musicDurationMs = musicDurationMs,
            soundUri = soundUri,
            soundTitle = soundTitle,
            soundSourceDurationMs = soundSourceDurationMs,
            soundSourceStartMs = soundSourceStartMs,
            soundDurationMs = soundDurationMs,
            soundStartMs = soundStartMs,
            sourceAudioVolume = sourceAudioVolume,
            musicVolume = musicVolume,
            soundVolume = soundVolume,
            keepSourceAudio = ::keepSourceAudio.isInitialized && keepSourceAudio.isChecked,
            videoFilterPreset = selectedVideoFilter,
            filterBrightness = filterBrightness,
            filterContrast = filterContrast,
            filterSaturation = filterSaturation,
            filterHue = filterHue
        )
    }

    private fun hasProjectContentChanged(
        before: ProjectEditSnapshot,
        after: ProjectEditSnapshot
    ): Boolean =
        before.clips != after.clips ||
            before.overlays != after.overlays ||
            before.textLayers != after.textLayers ||
            before.musicUri != after.musicUri ||
            before.musicTitle != after.musicTitle ||
            before.musicSourceDurationMs != after.musicSourceDurationMs ||
            before.musicSourceStartMs != after.musicSourceStartMs ||
            before.musicSourceEndMs != after.musicSourceEndMs ||
            before.musicStartMs != after.musicStartMs ||
            before.musicDurationMs != after.musicDurationMs ||
            before.soundUri != after.soundUri ||
            before.soundTitle != after.soundTitle ||
            before.soundSourceDurationMs != after.soundSourceDurationMs ||
            before.soundSourceStartMs != after.soundSourceStartMs ||
            before.soundDurationMs != after.soundDurationMs ||
            before.soundStartMs != after.soundStartMs ||
            before.sourceAudioVolume != after.sourceAudioVolume ||
            before.musicVolume != after.musicVolume ||
            before.soundVolume != after.soundVolume ||
            before.keepSourceAudio != after.keepSourceAudio ||
            before.canvasPreset != after.canvasPreset ||
            before.timelineLaneOrder != after.timelineLaneOrder ||
            before.videoFilterPreset != after.videoFilterPreset ||
            before.filterBrightness != after.filterBrightness ||
            before.filterContrast != after.filterContrast ||
            before.filterSaturation != after.filterSaturation ||
            before.filterHue != after.filterHue

    private fun beginProjectHistoryGesture(): ProjectEditSnapshot {
        // Text stays one undoable entry for the whole editing session, even if
        // the user pauses mid-sentence. Any new gesture closes that text entry
        // before taking the gesture's own starting snapshot.
        finishTextHistoryEdit()
        finishProjectHistoryGesture()
        val snapshot = captureProjectEditSnapshot()
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_GESTURE_BEGIN soundVolume=${snapshot.soundVolume} undoCount=${undoProjectHistory.size}"
            )
        }
        return snapshot
    }

    private fun recordProjectEdit() {
        finishTextHistoryEdit()
        finishProjectHistoryGesture()
        pushProjectUndoSnapshot(captureProjectEditSnapshot())
    }

    private fun pushProjectUndoSnapshot(snapshot: ProjectEditSnapshot) {
        undoProjectHistory.add(snapshot)
        if (undoProjectHistory.size > 50) undoProjectHistory.removeAt(0)
        redoProjectHistory.clear()
        updateProjectHistoryButtons()
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_PUSH undoCount=${undoProjectHistory.size} redoCount=${redoProjectHistory.size} " +
                    "soundVolume=${snapshot.soundVolume} undoEnabled=${undoProjectButton?.isEnabled}"
            )
        }
    }

    private fun finishProjectHistoryGesture(
        snapshotOverride: ProjectEditSnapshot? = activeProjectHistorySnapshot
    ) {
        val before = snapshotOverride ?: return
        // A gesture may retain its own snapshot even when a shared control has
        // cleared/replaced the global active slot. Only clear the slot when it
        // still belongs to this exact transaction.
        if (activeProjectHistorySnapshot === before) {
            activeProjectHistorySnapshot = null
        }
        val after = captureProjectEditSnapshot()
        val changed = hasProjectContentChanged(before, after)
        fun selectedTextRange(snapshot: ProjectEditSnapshot): String {
            val id = snapshot.selectedTextLayerId ?: return "none"
            val layer = snapshot.textLayers.firstOrNull { it.id == id } ?: return "missing"
            return "${layer.startMs}:${layer.endMs}"
        }
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_GESTURE_END beforeSoundVolume=${before.soundVolume} " +
                    "afterSoundVolume=${after.soundVolume} changed=$changed undoCountBefore=${undoProjectHistory.size} " +
                    "beforeTextId=${before.selectedTextLayerId} afterTextId=${after.selectedTextLayerId} " +
                    "beforeTextRange=${selectedTextRange(before)} afterTextRange=${selectedTextRange(after)}"
            )
        }
        if (changed) {
            pushProjectUndoSnapshot(before)
        }
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_GESTURE_COMMITTED soundVolume=${after.soundVolume} " +
                    "undoCountAfter=${undoProjectHistory.size} undoEnabled=${undoProjectButton?.isEnabled} " +
                    "selectedTextId=${after.selectedTextLayerId} selectedTextRange=${selectedTextRange(after)}"
            )
        }
    }

    private fun beginTextHistoryEdit() {
        if (activeTextHistorySnapshot == null) {
            activeTextHistorySnapshot = captureProjectEditSnapshot()
        }
    }

    private fun finishTextHistoryEdit() {
        val before = activeTextHistorySnapshot ?: return
        activeTextHistorySnapshot = null
        if (hasProjectContentChanged(before, captureProjectEditSnapshot())) {
            pushProjectUndoSnapshot(before)
        }
    }

    private fun clearProjectHistory() {
        undoProjectHistory.clear()
        redoProjectHistory.clear()
        activeProjectHistorySnapshot = null
        activeTextHistorySnapshot = null
        updateProjectHistoryButtons()
    }

    private fun updateProjectHistoryButtons() {
        undoProjectButton?.isEnabled = undoProjectHistory.isNotEmpty()
        redoProjectButton?.isEnabled = redoProjectHistory.isNotEmpty()
    }

    private fun logProjectHistoryTransition(
        action: String,
        current: ProjectEditSnapshot,
        restored: ProjectEditSnapshot
    ) {
        if (!timelineSyncTestEnabled) return
        val beforeTextChars = current.textLayers.sumOf { it.text.length }
        val afterTextChars = restored.textLayers.sumOf { it.text.length }
        fun videoHistoryValue(items: List<Clip>): String = items.joinToString(";") { clip ->
            String.format(
                Locale.US,
                "%d,%d,%d,%d,%.3f,%.4f,%.1f,%.4f,%.4f",
                clip.timelineStartMs, clip.startMs, clip.endMs, clip.durationMs, clip.speed,
                clip.transformScale, clip.transformRotationDegrees,
                clip.transformTranslateX, clip.transformTranslateY
            )
        }
        val beforeClipRanges = videoHistoryValue(current.clips)
        val afterClipRanges = videoHistoryValue(restored.clips)
        fun selectedTextRange(snapshot: ProjectEditSnapshot): String {
            val id = snapshot.selectedTextLayerId ?: return "none"
            val layer = snapshot.textLayers.firstOrNull { it.id == id } ?: return "missing"
            return "${layer.startMs}:${layer.endMs}"
        }
        val beforeSelectedTextRange = selectedTextRange(current)
        val afterSelectedTextRange = selectedTextRange(restored)
        val beforeSelectedOverlay = current.selectedOverlayId?.let { id -> current.overlays.firstOrNull { it.id == id } }
        val afterSelectedOverlay = restored.selectedOverlayId?.let { id -> restored.overlays.firstOrNull { it.id == id } }
        fun overlayHistoryValue(overlay: OverlayClip?): String = overlay?.let {
            String.format(
                Locale.US,
                "%.4f,%.4f,%.4f,%.1f,%d,%d,%d",
                it.xFraction, it.yFraction, it.scale, it.rotationDegrees,
                it.timelineStartMs, it.durationMs, it.keyframes.size
            )
        } ?: "none"
        val beforeOverlayTransform = overlayHistoryValue(beforeSelectedOverlay)
        val afterOverlayTransform = overlayHistoryValue(afterSelectedOverlay)
        android.util.Log.i(
            "ProjectHistoryTest",
            "PROJECT_HISTORY_APPLIED action=$action " +
                "beforeClips=${current.clips.size} afterClips=${restored.clips.size} " +
                "beforeOverlays=${current.overlays.size} afterOverlays=${restored.overlays.size} " +
                "beforeTexts=${current.textLayers.size} afterTexts=${restored.textLayers.size} " +
                "beforeTextChars=$beforeTextChars afterTextChars=$afterTextChars " +
                "beforeSelectedTextId=${current.selectedTextLayerId} afterSelectedTextId=${restored.selectedTextLayerId} " +
                "beforeSelectedTextRange=$beforeSelectedTextRange afterSelectedTextRange=$afterSelectedTextRange " +
                "beforeMusic=${current.musicUri != null} afterMusic=${restored.musicUri != null} " +
                "beforeMusicStartMs=${current.musicStartMs} afterMusicStartMs=${restored.musicStartMs} " +
                "beforeMusicDurationMs=${current.musicDurationMs} afterMusicDurationMs=${restored.musicDurationMs} " +
                "beforeMusicSourceStartMs=${current.musicSourceStartMs} afterMusicSourceStartMs=${restored.musicSourceStartMs} " +
                "beforeMusicSourceEndMs=${current.musicSourceEndMs} afterMusicSourceEndMs=${restored.musicSourceEndMs} " +
                "beforeMusicVolume=${current.musicVolume} afterMusicVolume=${restored.musicVolume} " +
                "beforeSound=${current.soundUri != null} afterSound=${restored.soundUri != null} " +
                "beforeSoundStartMs=${current.soundStartMs} afterSoundStartMs=${restored.soundStartMs} " +
                "beforeSoundDurationMs=${current.soundDurationMs} afterSoundDurationMs=${restored.soundDurationMs} " +
                "beforeSoundSourceStartMs=${current.soundSourceStartMs} afterSoundSourceStartMs=${restored.soundSourceStartMs} " +
                "beforeSoundVolume=${current.soundVolume} afterSoundVolume=${restored.soundVolume} " +
                "beforeSourceAudioVolume=${current.sourceAudioVolume} afterSourceAudioVolume=${restored.sourceAudioVolume} " +
                "beforeKeepSourceAudio=${current.keepSourceAudio} afterKeepSourceAudio=${restored.keepSourceAudio} " +
                "beforeFilter=${current.videoFilterPreset} afterFilter=${restored.videoFilterPreset} " +
                "beforeFilterBrightness=${current.filterBrightness} afterFilterBrightness=${restored.filterBrightness} " +
                "beforeFilterContrast=${current.filterContrast} afterFilterContrast=${restored.filterContrast} " +
                "beforeFilterSaturation=${current.filterSaturation} afterFilterSaturation=${restored.filterSaturation} " +
                "beforeFilterHue=${current.filterHue} afterFilterHue=${restored.filterHue} " +
                "beforeClipRanges=$beforeClipRanges afterClipRanges=$afterClipRanges " +
                "beforeOverlayTransform=$beforeOverlayTransform afterOverlayTransform=$afterOverlayTransform"
        )
    }

    /**
     * Finish the active IME composition before changing project history. Keep
     * EditText focus so the text detail panel remains active; the snapshot-restore
     * guard prevents stale control callbacks from mutating the restored model.
     */
    private fun dismissTextInputForHistoryRestore() {
        if (!::textInput.isInitialized) return
        val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        textInput.windowToken?.let { keyboard?.hideSoftInputFromWindow(it, 0) }
        textInput.clearComposingText()
    }

    private fun undoProjectEdit() {
        dismissTextInputForHistoryRestore()
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_UNDO_REQUEST undoBeforeFinish=${undoProjectHistory.size} " +
                    "activeText=${activeTextHistorySnapshot != null} activeGesture=${activeProjectHistorySnapshot != null}"
            )
        }
        finishTextHistoryEdit()
        finishProjectHistoryGesture()
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_UNDO_READY undoAfterFinish=${undoProjectHistory.size} " +
                    "activeText=${activeTextHistorySnapshot != null} activeGesture=${activeProjectHistorySnapshot != null}"
            )
        }
        if (undoProjectHistory.isEmpty()) {
            status.text = "Geri alınacak proje işlemi yok."
            return
        }
        val current = captureProjectEditSnapshot()
        redoProjectHistory.add(current)
        val snapshot = undoProjectHistory.removeAt(undoProjectHistory.lastIndex)
        restoreProjectEditSnapshot(snapshot)
        logProjectHistoryTransition("undo", current, snapshot)
        status.text = "Son proje işlemi geri alındı."
        updateProjectHistoryButtons()
    }

    private fun redoProjectEdit() {
        dismissTextInputForHistoryRestore()
        finishTextHistoryEdit()
        finishProjectHistoryGesture()
        if (redoProjectHistory.isEmpty()) {
            status.text = "Yinelenecek proje işlemi yok."
            return
        }
        val current = captureProjectEditSnapshot()
        undoProjectHistory.add(current)
        if (undoProjectHistory.size > 50) undoProjectHistory.removeAt(0)
        val snapshot = redoProjectHistory.removeAt(redoProjectHistory.lastIndex)
        restoreProjectEditSnapshot(snapshot)
        logProjectHistoryTransition("redo", current, snapshot)
        status.text = "Proje işlemi yinelendi."
        updateProjectHistoryButtons()
    }

    private fun restoreProjectEditSnapshot(snapshot: ProjectEditSnapshot) {
        val wasRestoringProjectEditSnapshot = restoringProjectEditSnapshot
        restoringProjectEditSnapshot = true
        try {
        // A text-only Undo/Redo does not change the Media3 composition. Keep the
        // already prepared preview player in place instead of synchronously
        // releasing/rebuilding its codecs for an edit that lives in Android views.
        // Be conservative: reuse only when every media/composition input is identical.
        val canReuseTimelinePreview =
            timelinePreviewLoaded &&
                timelineCompositionPlayer != null &&
                ::playerView.isInitialized &&
                playerView.player === timelineCompositionPlayer &&
                clips == snapshot.clips &&
                overlayClips == snapshot.overlays &&
                musicUri == snapshot.musicUri &&
                musicTitle == snapshot.musicTitle &&
                musicSourceDurationMs == snapshot.musicSourceDurationMs &&
                musicSourceStartMs == snapshot.musicSourceStartMs &&
                musicSourceEndMs == snapshot.musicSourceEndMs &&
                musicStartMs == snapshot.musicStartMs &&
                musicDurationMs == snapshot.musicDurationMs &&
                soundUri == snapshot.soundUri &&
                soundTitle == snapshot.soundTitle &&
                soundSourceDurationMs == snapshot.soundSourceDurationMs &&
                soundSourceStartMs == snapshot.soundSourceStartMs &&
                soundDurationMs == snapshot.soundDurationMs &&
                soundStartMs == snapshot.soundStartMs &&
                sourceAudioVolume == snapshot.sourceAudioVolume &&
                musicVolume == snapshot.musicVolume &&
                soundVolume == snapshot.soundVolume &&
                (::keepSourceAudio.isInitialized && keepSourceAudio.isChecked) == snapshot.keepSourceAudio &&
                selectedVideoFilter == snapshot.videoFilterPreset &&
                filterBrightness == snapshot.filterBrightness &&
                filterContrast == snapshot.filterContrast &&
                filterSaturation == snapshot.filterSaturation &&
                filterHue == snapshot.filterHue &&
                exportCanvasPreset == snapshot.canvasPreset
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_PREVIEW_REUSE reused=$canReuseTimelinePreview"
            )
        }
        clips.clear()
        clips.addAll(snapshot.clips.map { it.copy() })
        overlayClips.clear()
        overlayClips.addAll(snapshot.overlays.map(::copyOverlayForHistory))
        textLayers.clear()
        textLayers.addAll(snapshot.textLayers.map { it.copy() })

        nextOverlayId = maxOf(snapshot.nextOverlayId, (overlayClips.maxOfOrNull { it.id } ?: 0L) + 1L)
        nextTextLayerId = maxOf(snapshot.nextTextLayerId, (textLayers.maxOfOrNull { it.id } ?: 0L) + 1L)
        selectedClipIndex = snapshot.selectedClipIndex.takeIf { it in clips.indices } ?: -1
        selectedOverlayId = snapshot.selectedOverlayId.takeIf { id -> overlayClips.any { it.id == id } }
        selectedTextLayerId = snapshot.selectedTextLayerId.takeIf { id -> textLayers.any { it.id == id } }
        clipHandlesVisible = snapshot.clipHandlesVisible && selectedClipIndex in clips.indices

        musicUri = snapshot.musicUri
        musicTitle = snapshot.musicTitle
        musicSourceDurationMs = snapshot.musicSourceDurationMs
        musicSourceStartMs = snapshot.musicSourceStartMs
        musicSourceEndMs = snapshot.musicSourceEndMs
        musicStartMs = snapshot.musicStartMs
        musicDurationMs = snapshot.musicDurationMs
        soundUri = snapshot.soundUri
        soundTitle = snapshot.soundTitle
        soundSourceDurationMs = snapshot.soundSourceDurationMs
        soundSourceStartMs = snapshot.soundSourceStartMs
        soundDurationMs = snapshot.soundDurationMs
        soundStartMs = snapshot.soundStartMs
        sourceAudioVolume = snapshot.sourceAudioVolume
        musicVolume = snapshot.musicVolume
        soundVolume = snapshot.soundVolume
        selectedVideoFilter = snapshot.videoFilterPreset
        filterBrightness = snapshot.filterBrightness
        filterContrast = snapshot.filterContrast
        filterSaturation = snapshot.filterSaturation
        filterHue = snapshot.filterHue

        timelinePxPerSec = snapshot.timelinePxPerSec
        restoringProjectHistory = true
        exportCanvasPreset = snapshot.canvasPreset
        exportCanvasGroup.check(340 + VideoCanvasPreset.values().indexOf(snapshot.canvasPreset))
        restoringProjectHistory = false
        timelineLaneOrder.clear()
        timelineLaneOrder.addAll(snapshot.timelineLaneOrder)
        if (!canReuseTimelinePreview) {
            timelinePreviewLoaded = false
            previewSingleClip = false
        }
        timelinePlayheadMs = snapshot.timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs())
        pendingTimelineScrollX = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        timelineHorizontalScrollX = pendingTimelineScrollX ?: 0

        lastKeepSourceAudioValue = snapshot.keepSourceAudio
        suppressHistoryMutationCallbacks = true
        if (::keepSourceAudio.isInitialized) keepSourceAudio.isChecked = snapshot.keepSourceAudio
        suppressHistoryMutationCallbacks = false
        // Undo/Redo must restore the controls as well as the underlying mix.
        // Programmatic SeekBar updates do not dispatch user edits, so they do not
        // create new history entries.
        if (::musicVolumeSeek.isInitialized) musicVolumeSeek.progress = musicVolume
        if (::musicVolumeLabel.isInitialized) musicVolumeLabel.text = "Müzik sesi: $musicVolume%"
        if (::soundVolumeSeek.isInitialized) soundVolumeSeek.progress = soundVolume
        if (::soundVolumeLabel.isInitialized) soundVolumeLabel.text = "Efekt sesi: $soundVolume%"
        if (::sourceVolumeSeek.isInitialized) sourceVolumeSeek.progress = sourceAudioVolume
        if (::sourceVolumeLabel.isInitialized) sourceVolumeLabel.text = "Orijinal video sesi: $sourceAudioVolume%"
        if (::clipVolumeSeek.isInitialized) clipVolumeSeek.progress = sourceAudioVolume
        if (::clipVolumeLabel.isInitialized) clipVolumeLabel.text = "Orijinal video sesi: $sourceAudioVolume%"
        player?.volume = if (snapshot.keepSourceAudio) sourceAudioVolume / 100f else 0f
        // Restore preset highlighting, color-grade labels and every filter SeekBar
        // before any diagnostics or downstream UI assertions inspect the controls.
        loadVideoFilterControls()
        if (timelineSyncTestEnabled) {
            android.util.Log.i(
                "ProjectHistoryTest",
                "PROJECT_HISTORY_CONTROLS musicModel=$musicVolume musicSeek=${if (::musicVolumeSeek.isInitialized) musicVolumeSeek.progress else -1} " +
                    "soundModel=$soundVolume soundSeek=${if (::soundVolumeSeek.isInitialized) soundVolumeSeek.progress else -1} " +
                    "soundLabel=${if (::soundVolumeLabel.isInitialized) soundVolumeLabel.text else "uninitialized"} " +
                    "sourceModel=$sourceAudioVolume sourceSeek=${if (::sourceVolumeSeek.isInitialized) sourceVolumeSeek.progress else -1} " +
                    "clipSourceSeek=${if (::clipVolumeSeek.isInitialized) clipVolumeSeek.progress else -1} " +
                    "filterPreset=$selectedVideoFilter brightnessModel=$filterBrightness brightnessSeek=${if (::filterBrightnessSeek.isInitialized) filterBrightnessSeek.progress else -1} " +
                    "contrastModel=$filterContrast contrastSeek=${if (::filterContrastSeek.isInitialized) filterContrastSeek.progress else -1} " +
                    "saturationModel=$filterSaturation saturationSeek=${if (::filterSaturationSeek.isInitialized) filterSaturationSeek.progress else -1} " +
                    "hueModel=$filterHue hueSeek=${if (::filterHueSeek.isInitialized) filterHueSeek.progress else -1}"
            )
        }
        if (::soundLabel.isInitialized) {
            soundLabel.text = soundTitle?.let { "Ses/efekt: $it • ${formatMs(soundSourceDurationMs)}" }
                ?: "Ses efekti seçilmedi."
        }
        updateMusicSourceRangeControls()
        updateMusicTimingLabel()
        updateSoundControls()
        loadTrimControls()
        loadOverlayControls()
        loadTextLayerIntoControls(selectedTextLayer())
        refreshTextLayerList()
        refreshTimelineAfterClipChange()
        syncPreviewAudio()
        updateTimelinePlayheadDisplay()
        updatePreviewCanvasSize()

        if (clips.isNotEmpty()) {
            // Restore every media layer through the shared composition so the
            // preview matches the project timeline and the eventual MP4 export.
            ensureTimelinePreviewLoaded()
            seekTimelinePreview(timelinePlayheadMs)
        } else {
            pauseActivePreview()
            releaseTimelineCompositionPlayer()
            player?.clearMediaItems()
            updatePausedOverlayPreviewLayers(timelinePlayheadMs)
        }
        updateProjectHistoryButtons()
        } finally {
            restoringProjectEditSnapshot = wasRestoringProjectEditSnapshot
        }
    }

    private fun selectedTextLayer(): TextLayer? =
        selectedTextLayerId?.let { id -> textLayers.firstOrNull { it.id == id } }

    private fun syncSelectedTextLayerFromControls() {
        // During project Undo/Redo the snapshot is the source of truth. A stale
        // EditText/IME callback must never write back over the restored TextLayer.
        if (loadingTextLayerControls || restoringProjectEditSnapshot || !::textInput.isInitialized) return
        val layer = selectedTextLayer() ?: return
        // Preserve trailing spaces while typing; trim only when rendering/exporting.
        layer.text = textInput.text?.toString().orEmpty()
        layer.startMs = textStartMs.coerceAtLeast(0L)
        layer.endMs = textEndMs.coerceAtLeast(layer.startMs)
        layer.timingCustomized = textTimingCustomized
        layer.position = textPosition
        layer.sizeSp = textSizeSp.coerceIn(12, 96)
        layer.colorPreset = textColorPreset
        layer.isBold = textBold
        layer.animationPreset = textAnimationPreset
        layer.animationDurationMs = textAnimationDurationMs.coerceIn(100L, 1_500L)
        layer.fontPreset = textFontPreset
        layer.backgroundEnabled = textBackgroundEnabled
    }

    private fun refreshTextLayerList() {
        updatePreviewEmptyStateVisibility()
        if (!::textLayerList.isInitialized) return
        textLayerList.removeAllViews()
        if (textLayers.isEmpty()) {
            textLayerList.addView(label("Henüz yazı katmanı yok. Yeni yazı ile ekle.", 11f, Color.rgb(154, 171, 190), false))
            return
        }
        textLayers.forEachIndexed { index, layer ->
            val selected = layer.id == selectedTextLayerId
            val title = layer.text.trim().ifBlank {
                if (layer.kind == TextLayerKind.STICKER) "Çıkartma ${index + 1}" else "Yazı ${index + 1}"
            }.take(14)
            val button = Button(this).apply {
                text = "${if (selected) "✓ " else ""}${index + 1}. $title"
                isAllCaps = false
                textSize = 11f
                minHeight = dp(38)
                setPadding(dp(8), 0, dp(8), 0)
                setTextColor(if (selected) Color.rgb(5, 25, 29) else Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(57, 220, 190) else Color.rgb(27, 43, 59))
                    cornerRadius = dp(9).toFloat()
                    setStroke(dp(1), if (selected) Color.rgb(100, 245, 218) else Color.rgb(47, 66, 84))
                }
                setOnClickListener { selectTextLayer(layer.id) }
            }
            textLayerList.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { rightMargin = dp(5) })
        }
    }

    private fun addTextLayer() {
        if (textLayers.size >= 12) {
            status.text = "En fazla 12 metin katmanı ekleyebilirsin."
            return
        }
        recordProjectEdit()
        syncSelectedTextLayerFromControls()
        val total = totalOutputDurationMs()
        if (total > 0L && timelinePlayheadMs >= total) {
            player?.playWhenReady = false
            seekTimelinePreview(0L)
        }
        val layer = TextLayer(
            id = nextTextLayerId++,
            text = "",
            startMs = 0L,
            endMs = total,
            timingCustomized = false,
            position = TextPosition.BOTTOM,
            sizeSp = 24,
            colorPreset = textColorPreset,
            isBold = textBold,
            xFraction = 0.5f,
            yFraction = defaultTextYFraction(TextPosition.BOTTOM),
            fontPreset = textFontPreset,
            backgroundEnabled = textBackgroundEnabled
        )
        textLayers.add(layer)
        selectedTextLayerId = layer.id
        loadTextLayerIntoControls(layer)
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
        showEditorPanel("text")
        focusTextInputAndShowKeyboard()
        status.text = "Yeni yazı katmanı eklendi. Metnini yazıp süresini ve konumunu ayarla."
    }

    private fun addSticker(glyph: String) {
        if (clips.isEmpty()) {
            status.text = "Çıkartma eklemeden önce bir video seç."
            return
        }
        if (textLayers.size >= 12) {
            status.text = "En fazla 12 metin ve çıkartma katmanı ekleyebilirsin."
            return
        }
        recordProjectEdit()
        syncSelectedTextLayerFromControls()
        val total = totalOutputDurationMs()
        val start = timelinePlayheadMs.coerceIn(0L, (total - 1L).coerceAtLeast(0L))
        val layer = TextLayer(
            id = nextTextLayerId++,
            text = glyph,
            startMs = start,
            endMs = total,
            timingCustomized = true,
            position = TextPosition.CENTER,
            sizeSp = 48,
            colorPreset = TextColorPreset.WHITE,
            isBold = true,
            xFraction = 0.5f,
            yFraction = 0.5f,
            kind = TextLayerKind.STICKER
        )
        textLayers.add(layer)
        selectedTextLayerId = layer.id
        loadTextLayerIntoControls(layer)
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
        status.text = "Çıkartma eklendi. Zaman çizelgesinde bağımsız katman olarak taşıyabilir ve süresini değiştirebilirsin."
    }

    private fun focusTextInputAndShowKeyboard() {
        if (!::textInput.isInitialized) return
        textInput.post {
            textInput.requestFocus()
            val keyboard = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            keyboard?.showSoftInput(textInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun adjustSelectedTextSize(delta: Int) {
        val layer = selectedTextLayer()
        if (layer == null) {
            status.text = "Önce bir yazı ekle veya mevcut yazıyı seç."
            return
        }
        syncSelectedTextLayerFromControls()
        val next = (layer.sizeSp + delta).coerceIn(12, 96)
        if (next == layer.sizeSp) return
        recordProjectEdit()
        layer.sizeSp = next
        textSizeSp = next
        textSizeLabel.text = "Yazı boyutu: " + next + " sp"
        textSizeSeek.progress = next - 12
        updatePreviewTextOverlay()
        status.text = "Yazı boyutu: " + next + " sp. Videonun üzerinde iki parmakla da boyutlandırabilirsin."
    }

    private fun duplicateSelectedTextLayer() {
        if (textLayers.size >= 12) {
            status.text = "En fazla 12 metin katmanı ekleyebilirsin."
            return
        }
        syncSelectedTextLayerFromControls()
        val source = selectedTextLayer()
        if (source == null) {
            status.text = "Kopyalamak için önce bir yazı katmanı seç."
            return
        }
        recordProjectEdit()
        val copy = source.copy(id = nextTextLayerId++, text = source.text)
        textLayers.add(textLayers.indexOf(source) + 1, copy)
        selectedTextLayerId = copy.id
        loadTextLayerIntoControls(copy)
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
        focusTextInputAndShowKeyboard()
        status.text = "Yazı katmanı kopyalandı. Metni ve ayarları bağımsız değiştirebilirsin."
    }

    private fun removeSelectedTextLayer() {
        val index = textLayers.indexOfFirst { it.id == selectedTextLayerId }
        if (index < 0) {
            status.text = "Silmek için önce bir yazı katmanı seç."
            return
        }
        recordProjectEdit()
        textLayers.removeAt(index)
        val next = textLayers.getOrNull(index.coerceAtMost(textLayers.lastIndex))
        selectedTextLayerId = next?.id
        loadTextLayerIntoControls(next)
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
        status.text = "Metin katmanı kaldırıldı."
    }

    /** Text-track selection mirrors video and overlay: selection changes only the dock. */
    /** Text tool selection opens its own dock; detail panels are a separate level. */
    private fun enterTextTools() {
        if (!::editorDock.isInitialized || !::editorPanelScroll.isInitialized) return
        finishTextHistoryEdit()
        if (::editorPanelReturnButton.isInitialized) editorPanelReturnButton.visibility = View.GONE
        clipToolsMode = true
        textToolsDockActive = true
        activeClipTool = null
        activeEditorPanel = null
        // Returning from a detail panel to the text-tool dock must also restore
        // the transport row; the previous panel may have hidden it.
        if (::centeredPlaybackRow.isInitialized) {
            centeredPlaybackRow.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        if (::editorDockScroll.isInitialized) {
            editorDockScroll.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        }
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        updateTextOverlayEditToggle()
        editorPanels.values.forEach { it.visibility = View.GONE }
        editorPanelScroll.animate().cancel()
        editorPanelScroll.visibility = View.GONE
        editorPanelScroll.translationY = 0f
        editorPanelScroll.alpha = 1f
        val focusedForTextTools = currentFocus
        val textToolsIme = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        focusedForTextTools?.windowToken?.let { textToolsIme?.hideSoftInputFromWindow(it, 0) }
        focusedForTextTools?.clearFocus()
        if (::textInput.isInitialized) textInput.clearFocus()

        editorDock.removeAllViews()
        val tools = listOf(
            Triple("‹", "Geri", "Ana araçlara dön"),
            Triple("T+", "Metin ekle", "Yeni metin katmanı ekle"),
            Triple("☺", "Çıkartmalar", "Çıkartma galerisini aç"),
            Triple("Aa", "Metin şablonları", "Metin şablonlarını ve stillerini aç")
        )
        tools.forEach { (symbol, title, description) ->
            val action: () -> Unit = when (title) {
                "Geri" -> ({ exitClipTools() })
                "Metin ekle" -> ({ addTextLayer() })
                "Çıkartmalar" -> ({ showEditorPanel("stickers") })
                "Metin şablonları" -> ({ showEditorPanel("text") })
                else -> ({})
            }
            editorDock.addView(
                makeClipDockTool(symbol, title, description, action),
                LinearLayout.LayoutParams(dp(82), dp(58))
            )
        }
        editorDockScroll.scrollTo(0, 0)
        editorDockScroll.visibility = if (keyboardLayoutActive) View.GONE else View.VISIBLE
        if (timelineSyncTestEnabled) {
            val toolLabels = (0 until editorDock.childCount).map { index ->
                (editorDock.getChildAt(index) as? TextView)?.text?.toString()?.replace('\n', ' ') ?: "?"
            }
            android.util.Log.i(
                "EditorTouchTest",
                "TEXT_TOOLS_DOCK_VISIBLE childCount=${editorDock.childCount} labels=${toolLabels.joinToString("|")}"
            )
        }
        logEditorPanelGeometry("text-tools")
    }

    /** Audio-track selection mirrors every other timeline track. */
    private fun enterAudioTools() {
        if (!::editorDock.isInitialized || !::editorPanelScroll.isInitialized) return
        finishTextHistoryEdit()
        textToolsDockActive = false
        selectedTextLayerId = null
        selectedOverlayId = null
        clipHandlesVisible = false
        selectedClipIndex = -1
        updatePreviewTextOverlay()
        updateClipTransformTouchAvailability()
        clipToolsMode = true
        activeClipTool = null
        activeEditorPanel = null
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        updateTextOverlayEditToggle()
        editorPanels.values.forEach { it.visibility = View.GONE }
        editorPanelScroll.animate().cancel()
        editorPanelScroll.visibility = View.GONE
        editorPanelScroll.translationY = 0f
        editorPanelScroll.alpha = 1f
        editorDock.removeAllViews()
        val tools = listOf(
            Triple("‹", "Geri", "Ana araçlara dön"),
            Triple("♫", "Düzenle", "Seçili ses katmanını düzenle")
        )
        tools.forEach { (symbol, title, description) ->
            val action: () -> Unit = when (title) {
                "Geri" -> ({ exitClipTools() })
                "Düzenle" -> ({ showEditorPanel("audio") })
                else -> ({})
            }
            editorDock.addView(makeClipDockTool(symbol, title, description, action),
                LinearLayout.LayoutParams(dp(60), dp(58)))
        }
        editorDockScroll.scrollTo(0, 0)
        logEditorPanelGeometry("audio-tools")
    }

    private fun selectTextLayer(id: Long) {
        if (textLayers.none { it.id == id }) return
        finishTextHistoryEdit()
        syncSelectedTextLayerFromControls()
        selectedOverlayId = null
        selectedClipIndex = -1
        clipHandlesVisible = false
        selectedTextLayerId = id
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        val layer = selectedTextLayer()
        loadTextLayerIntoControls(layer)
        val total = totalOutputDurationMs()
        if (layer != null && total > 0L &&
            (timelinePlayheadMs < layer.startMs || timelinePlayheadMs >= layer.endMs)) {
            player?.playWhenReady = false
            val targetMs = layer.startMs.coerceIn(0L, (total - 1L).coerceAtLeast(0L))
            seekTimelinePreview(targetMs)
        }
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
        enterTextTools()
        status.text = "Yazı katmanı seçildi."
    }

    private fun loadTextLayerIntoControls(layer: TextLayer?) {
        loadingTextLayerControls = true
        try {
            textStartMs = layer?.startMs?.coerceAtLeast(0L) ?: 0L
            textEndMs = layer?.endMs?.coerceAtLeast(textStartMs) ?: totalOutputDurationMs()
            textTimingCustomized = layer?.timingCustomized ?: false
            textPosition = layer?.position ?: TextPosition.BOTTOM
            textSizeSp = layer?.sizeSp?.coerceIn(12, 96) ?: 24
            textColorPreset = layer?.colorPreset ?: TextColorPreset.WHITE
            textBold = layer?.isBold ?: true
            textAnimationPreset = layer?.animationPreset ?: TextAnimationPreset.NONE
            textAnimationDurationMs = layer?.animationDurationMs?.coerceIn(100L, 1_500L) ?: 350L
            textFontPreset = layer?.fontPreset ?: TextFontPreset.SYSTEM
            textBackgroundEnabled = layer?.backgroundEnabled ?: false
            // Discard any stale composing span before reflecting a restored
            // project value in the editor. The project model remains authoritative.
            textInput.clearComposingText()
            textInput.setText(layer?.text.orEmpty())
            textInput.setSelection(textInput.text?.length ?: 0)
            textSizeLabel.text = "Yazı boyutu: $textSizeSp sp"
            textSizeSeek.progress = textSizeSp - 12
            textPositionGroup.check(when (textPosition) {
                TextPosition.TOP -> 1
                TextPosition.CENTER -> 2
                TextPosition.BOTTOM -> 3
            })
            textColorGroup.check(11 + TextColorPreset.values().indexOf(textColorPreset).coerceAtLeast(0))
            textBoldCheck.isChecked = textBold
            textFontGroup.check(51 + TextFontPreset.values().indexOf(textFontPreset).coerceAtLeast(0))
            textBackgroundCheck.isChecked = textBackgroundEnabled
            textAnimationGroup.check(
                31 + TextAnimationPreset.values().indexOf(textAnimationPreset).coerceAtLeast(0)
            )
            textAnimationDurationSeek.progress = (textAnimationDurationMs - 100L).toInt().coerceIn(0, 1_400)
            textAnimationDurationLabel.text = "Animasyon süresi: $textAnimationDurationMs ms"
            // The caller rebuilds the timeline immediately after rebinding these controls.
            // Avoid a second full filmstrip/view reconstruction from the control refresh.
            updateTextControls(refreshTimeline = false)
        } finally {
            loadingTextLayerControls = false
        }
        // updateTextControls() normalizes the timing while the controls are
        // loading. Persist only those normalized timing values; never copy the
        // EditText value back into the restored TextLayer from this load path.
        selectedTextLayer()?.let { restoredLayer ->
            restoredLayer.startMs = textStartMs.coerceAtLeast(0L)
            restoredLayer.endMs = textEndMs.coerceAtLeast(restoredLayer.startMs)
            restoredLayer.timingCustomized = textTimingCustomized
            if (timelineSyncTestEnabled) {
                android.util.Log.i(
                    "ProjectHistoryTest",
                    "TEXT_CONTROLS_RESTORED modelChars=${restoredLayer.text.length} " +
                        "inputChars=${textInput.text?.length ?: 0} selectedId=${restoredLayer.id}"
                )
            }
        }
        refreshTextLayerList()
        updatePreviewTextOverlay()
        refreshTimelineTracks()
    }

    private fun updatePreviewTextOverlay() {
        if (!::previewTextOverlay.isInitialized || !::textInput.isInitialized ||
            !::textSelectionFrame.isInitialized
        ) return
        val totalMs = totalOutputDurationMs()
        val active = textLayers.filter { layer ->
            layer.text.isNotBlank() &&
                TextTimingMath.isVisibleAt(timelinePlayheadMs, layer.startMs, layer.endMs, totalMs)
        }
        activePreviewTextLayers = active
        while (previewTextOverlays.size < active.size) {
            val overlay = createPreviewTextOverlayView()
            previewTextOverlays.add(overlay)
            previewCanvas.addView(overlay, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ))
        }
        val visiblePositionCounts = mutableMapOf<TextPosition, Int>()
        previewTextOverlays.forEachIndexed { index, overlay ->
            val layer = active.getOrNull(index)
            if (layer == null) {
                overlay.visibility = View.GONE
                return@forEachIndexed
            }
            val positionIndex = visiblePositionCounts[layer.position] ?: 0
            visiblePositionCounts[layer.position] = positionIndex + 1
            overlay.tag = layer.id
            val desiredText = layer.text.trim()
            if (overlay.text.toString() != desiredText) overlay.text = desiredText
            val videoWidth = previewCanvas.width.coerceAtLeast(1)
            val videoHeight = previewCanvas.height.coerceAtLeast(1)
            val referenceWidth = referencePreviewCanvasWidth.takeIf { it > 0 } ?: videoWidth
            val referenceHeight = referencePreviewCanvasHeight.takeIf { it > 0 } ?: videoHeight
            val previewScale = minOf(
                videoWidth.toFloat() / referenceWidth.toFloat(),
                videoHeight.toFloat() / referenceHeight.toFloat()
            ).coerceIn(0.15f, 1f)
            // Text is authored in project coordinates. Avoid re-applying identical
            // TextView properties on every playback/layout sync: TextView setters
            // request another measure/layout even when the displayed value is unchanged.
            val desiredTextSizePx = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP,
                (layer.sizeSp * previewScale).coerceAtLeast(6f),
                resources.displayMetrics
            )
            if (kotlin.math.abs(overlay.textSize - desiredTextSizePx) > 0.5f) {
                overlay.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, desiredTextSizePx)
            }
            if (overlay.currentTextColor != layer.colorPreset.colorInt) {
                overlay.setTextColor(layer.colorPreset.colorInt)
            }
            val desiredTypeface = Typeface.create(
                layer.fontPreset.familyName,
                if (layer.isBold) Typeface.BOLD else Typeface.NORMAL
            )
            if (overlay.typeface != desiredTypeface) overlay.typeface = desiredTypeface
            val animationState = TextAnimationMath.stateAt(
                layer.animationPreset,
                timelinePlayheadMs - layer.startMs,
                layer.endMs - timelinePlayheadMs,
                layer.animationDurationMs
            )
            if (overlay.alpha != animationState.alpha) overlay.alpha = animationState.alpha
            if (overlay.scaleX != animationState.scale) overlay.scaleX = animationState.scale
            if (overlay.scaleY != animationState.scale) overlay.scaleY = animationState.scale
            val desiredRotation = PreviewCanvasMath.normalizeRotationDegrees(layer.rotationDegrees)
            if (overlay.rotation != desiredRotation) overlay.rotation = desiredRotation
            if (layer.kind == TextLayerKind.STICKER) {
                if (overlay.paddingLeft != 0 || overlay.paddingTop != 0 ||
                    overlay.paddingRight != 0 || overlay.paddingBottom != 0
                ) overlay.setPadding(0, 0, 0, 0)
                if (overlay.background != null) overlay.background = null
                overlay.setShadowLayer(4f, 0f, 2f, Color.BLACK)
            } else {
                if (layer.backgroundEnabled) {
                    val hInset = dp((10f * previewScale).toInt().coerceAtLeast(1))
                    val vInset = dp((6f * previewScale).toInt().coerceAtLeast(1))
                    if (overlay.paddingLeft != hInset || overlay.paddingTop != vInset || overlay.paddingRight != hInset || overlay.paddingBottom != vInset) {
                        overlay.setPadding(hInset, vInset, hInset, vInset)
                    }
                    if (overlay.background == null) {
                        overlay.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.argb(190, 0, 0, 0)); cornerRadius = dp((8f * previewScale).toInt().coerceAtLeast(1)).toFloat()
                        }
                    }
                } else {
                    if (overlay.paddingLeft != 0 || overlay.paddingTop != 0 || overlay.paddingRight != 0 || overlay.paddingBottom != 0) overlay.setPadding(0, 0, 0, 0)
                    if (overlay.background != null) overlay.background = null
                }
                overlay.setShadowLayer(2f * previewScale, previewScale, previewScale, Color.BLACK)
            }
            if (overlay.visibility != View.VISIBLE) overlay.visibility = View.VISIBLE
            val params = overlay.layoutParams as? FrameLayout.LayoutParams ?: return@forEachIndexed
            if (params.gravity != Gravity.CENTER || params.topMargin != 0 ||
                params.bottomMargin != 0 || params.leftMargin != 0 || params.rightMargin != 0
            ) {
                params.gravity = Gravity.CENTER
                params.topMargin = 0
                params.bottomMargin = 0
                params.leftMargin = 0
                params.rightMargin = 0
                overlay.layoutParams = params
            }
            // Text geometry must use the real project-canvas bounds. A fixed dp
            // minimum makes overlays wider/taller than the canvas when the editor
            // workspace is compressed (for example, while the keyboard is open).
            val availableTextWidth = (videoWidth - dp(16)).coerceAtLeast(1)
            val availableTextHeight = (videoHeight - dp(8)).coerceAtLeast(1)
            if (overlay.maxWidth != availableTextWidth) overlay.maxWidth = availableTextWidth
            val desiredMinWidth = minOf(dp(48), availableTextWidth)
            if (overlay.minWidth != desiredMinWidth) overlay.minWidth = desiredMinWidth
            val desiredMinimumHeight = minOf(dp(44), availableTextHeight)
            if (overlay.minimumHeight != desiredMinimumHeight) overlay.minimumHeight = desiredMinimumHeight
            overlay.measure(
                View.MeasureSpec.makeMeasureSpec(availableTextWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(availableTextHeight, View.MeasureSpec.AT_MOST)
            )

            // Keep the complete selection chrome inside the project canvas. This
            // matters for short previews and for layers that have been rotated.
            val frameWidth = overlay.measuredWidth + dp(8)
            val frameHeight = overlay.measuredHeight + dp(8)
            val angle = Math.toRadians(overlay.rotation.toDouble())
            val cosine = kotlin.math.abs(kotlin.math.cos(angle)).toFloat()
            val sine = kotlin.math.abs(kotlin.math.sin(angle)).toFloat()
            val rotatedBoundsWidth = frameWidth * cosine + frameHeight * sine
            val rotatedBoundsHeight = frameHeight * cosine + frameWidth * sine
            // Leave a tiny safety inset so the selection stroke is not clipped
            // by the project's own edge when a layer is dragged to a canvas boundary.
            val selectionEdgeInset = dp(2).toFloat()
            val maxTranslationX = PreviewCanvasMath.maxCenterTranslation(
                videoWidth.toFloat(), rotatedBoundsWidth, selectionEdgeInset
            )
            val maxTranslationY = PreviewCanvasMath.maxCenterTranslation(
                videoHeight.toFloat(), rotatedBoundsHeight, selectionEdgeInset
            )
            val requestedTranslationX =
                PreviewCanvasMath.screenTranslationForFraction(layer.xFraction, videoWidth.toFloat()) +
                    animationState.offsetXFraction * videoWidth
            val requestedTranslationY =
                PreviewCanvasMath.screenTranslationForFraction(layer.yFraction, videoHeight.toFloat()) +
                    animationState.offsetYFraction * videoHeight
            overlay.translationX = requestedTranslationX.coerceIn(-maxTranslationX, maxTranslationX)
            overlay.translationY = requestedTranslationY.coerceIn(-maxTranslationY, maxTranslationY)
            overlay.bringToFront()
        }

        val selectedTextView = selectedTextLayerId?.let { selectedId ->
            previewTextOverlays.firstOrNull { it.visibility == View.VISIBLE && it.tag == selectedId }
        }
        if (selectedTextView == null) {
            textSelectionFrame.visibility = View.GONE
        } else {
            val frameWidth = (selectedTextView.measuredWidth + dp(8)).coerceAtLeast(dp(12))
            val frameHeight = (selectedTextView.measuredHeight + dp(8)).coerceAtLeast(dp(12))
            val frameParams = textSelectionFrame.layoutParams as? FrameLayout.LayoutParams
                ?: FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER)
            val frameParamsChanged = frameParams.width != frameWidth ||
                frameParams.height != frameHeight || frameParams.gravity != Gravity.CENTER ||
                frameParams.leftMargin != 0 || frameParams.topMargin != 0 ||
                frameParams.rightMargin != 0 || frameParams.bottomMargin != 0
            if (frameParamsChanged) {
                frameParams.width = frameWidth
                frameParams.height = frameHeight
                frameParams.gravity = Gravity.CENTER
                frameParams.leftMargin = 0
                frameParams.topMargin = 0
                frameParams.rightMargin = 0
                frameParams.bottomMargin = 0
                textSelectionFrame.layoutParams = frameParams
            }
            textSelectionFrame.pivotX = frameWidth / 2f
            textSelectionFrame.pivotY = frameHeight / 2f
            textSelectionFrame.translationX = selectedTextView.translationX
            textSelectionFrame.translationY = selectedTextView.translationY
            textSelectionFrame.scaleX = selectedTextView.scaleX
            textSelectionFrame.scaleY = selectedTextView.scaleY
            textSelectionFrame.rotation = selectedTextView.rotation
            textSelectionFrame.visibility = View.VISIBLE
            textSelectionFrame.bringToFront()
        }
        applyPreviewTouchPriority()
    }

    private fun createPreviewTextOverlayView(): TextView = TextView(this).apply {
        textSize = 24f
        gravity = Gravity.CENTER
        maxLines = 2
        maxWidth = dp(170)
        minimumWidth = dp(48)
        minimumHeight = dp(44)
        setTextColor(Color.WHITE)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, 0, 0, 0)
        setShadowLayer(2f, 1f, 1f, Color.BLACK)
        background = null
        visibility = View.GONE
        isClickable = true
        elevation = dp(TouchPriority.PASSIVE_PREVIEW_DP).toFloat()
        setOnClickListener {
            // Direct-edit gestures call performClick() on ACTION_UP for accessibility.
            // Do not treat the end of a drag/pinch/rotate as a new selection tap.
            if (!textOverlayEditingEnabled) {
                val layerId = tag as? Long ?: return@setOnClickListener
                selectTextLayer(layerId)
            }
        }
        installPreviewTextTouch(this)
    }

    private fun installPreviewTextTouch(overlay: TextView) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0.5f
        var startY = 0.5f
        var startDistance = 0f
        var startAngle = 0f
        var startSize = 24
        var startRotationDegrees = 0f

        overlay.isClickable = true
        overlay.setOnTouchListener { view, event ->
            val layerId = view.tag as? Long ?: return@setOnTouchListener false
            val layer = textLayers.firstOrNull { it.id == layerId }
                ?: return@setOnTouchListener false

            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    // Text is a directly-manipulable project layer even when its
                    // properties panel is closed. Select it before beginning a drag.
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    finishTextHistoryEdit()
                    if (selectedTextLayerId != layer.id) {
                        syncSelectedTextLayerFromControls()
                        selectedTextLayerId = layer.id
                        loadTextLayerIntoControls(layer)
                    }
                    beginTextHistoryEdit()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    val canvasWidth = previewCanvas.width.coerceAtLeast(1).toFloat()
                    val canvasHeight = previewCanvas.height.coerceAtLeast(1).toFloat()
                    // Use the actually rendered (possibly edge-clamped) position as
                    // the gesture origin, never the stale stored project fraction.
                    startX = PreviewCanvasMath.screenFractionForTranslation(
                        view.translationX, canvasWidth
                    )
                    startY = PreviewCanvasMath.screenFractionForTranslation(
                        view.translationY, canvasHeight
                    )
                    startSize = layer.sizeSp
                    startRotationDegrees = layer.rotationDegrees
                    startDistance = 0f
                    startAngle = 0f
                    timelineCompositionPlayer?.pause()
                    timelineCompositionPlayer?.playWhenReady = false
                    player?.pause()
                    player?.playWhenReady = false
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        val dx = (event.getX(0) - event.getX(1)).toDouble()
                        val dy = (event.getY(0) - event.getY(1)).toDouble()
                        startDistance = kotlin.math.sqrt(dx * dx + dy * dy).toFloat().coerceAtLeast(1f)
                        startAngle = Math.toDegrees(kotlin.math.atan2(dy, dx)).toFloat()
                        startSize = layer.sizeSp
                        startRotationDegrees = layer.rotationDegrees
                    }
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2 && startDistance > 0f) {
                        val dx = (event.getX(0) - event.getX(1)).toDouble()
                        val dy = (event.getY(0) - event.getY(1)).toDouble()
                        val distance = kotlin.math.sqrt(dx * dx + dy * dy).toFloat()
                        val currentAngle = Math.toDegrees(kotlin.math.atan2(dy, dx)).toFloat()
                        val rotationDelta = PreviewCanvasMath.rotationDeltaDegrees(startAngle, currentAngle)
                        layer.rotationDegrees = PreviewCanvasMath.normalizeRotationDegrees(
                            startRotationDegrees + rotationDelta
                        )
                        layer.sizeSp = (startSize * distance / startDistance).toInt().coerceIn(12, 96)
                        textSizeSp = layer.sizeSp
                        if (selectedTextLayerId == layer.id && ::textSizeLabel.isInitialized &&
                            ::textSizeSeek.isInitialized
                        ) {
                            loadingTextLayerControls = true
                            try {
                                textSizeLabel.text = "Yazı boyutu: ${layer.sizeSp} sp"
                                textSizeSeek.progress = layer.sizeSp - 12
                            } finally {
                                loadingTextLayerControls = false
                            }
                        }
                    } else if (event.pointerCount == 1) {
                        val videoWidth = previewCanvas.width.coerceAtLeast(1).toFloat()
                        val videoHeight = previewCanvas.height.coerceAtLeast(1).toFloat()
                        layer.xFraction = (
                            startX + (event.rawX - downRawX) / videoWidth
                        ).coerceIn(0.03f, 0.97f)
                        layer.yFraction = (
                            startY + (event.rawY - downRawY) / videoHeight
                        ).coerceIn(0.04f, 0.96f)
                        layer.position = when {
                            layer.yFraction < 0.34f -> TextPosition.TOP
                            layer.yFraction > 0.66f -> TextPosition.BOTTOM
                            else -> TextPosition.CENTER
                        }
                        if (selectedTextLayerId == layer.id && ::textPositionGroup.isInitialized) {
                            textPosition = layer.position
                            loadingTextLayerControls = true
                            try {
                                textPositionGroup.check(when (layer.position) {
                                    TextPosition.TOP -> 1
                                    TextPosition.CENTER -> 2
                                    TextPosition.BOTTOM -> 3
                                })
                            } finally {
                                loadingTextLayerControls = false
                            }
                        }
                    }
                    updatePreviewTextOverlay()
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_UP -> {
                    // Re-anchor the remaining finger so a two-to-one-finger
                    // transition cannot jump the text layer.
                    val remainingIndex = if (event.actionIndex == 0) 1 else 0
                    if (remainingIndex < event.pointerCount) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            downRawX = event.getRawX(remainingIndex)
                            downRawY = event.getRawY(remainingIndex)
                        } else {
                            val location = IntArray(2)
                            view.getLocationOnScreen(location)
                            downRawX = location[0] + event.getX(remainingIndex)
                            downRawY = location[1] + event.getY(remainingIndex)
                        }
                    }
                    val canvasWidth = previewCanvas.width.coerceAtLeast(1).toFloat()
                    val canvasHeight = previewCanvas.height.coerceAtLeast(1).toFloat()
                    startX = PreviewCanvasMath.screenFractionForTranslation(
                        view.translationX, canvasWidth
                    )
                    startY = PreviewCanvasMath.screenFractionForTranslation(
                        view.translationY, canvasHeight
                    )
                    startSize = layer.sizeSp
                    startRotationDegrees = layer.rotationDegrees
                    startDistance = 0f
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (selectedTextLayerId == layer.id) syncSelectedTextLayerFromControls()
                    refreshTextLayerList()
                    refreshTimelineTracks()
                    status.text = "Yazı katmanı taşındı veya dönüştürüldü."
                    // The selection chrome can sit above the TextView in the
                    // preview hit-test order. Route the completed gesture directly
                    // to layer selection so a tap/drag after closing the text panel
                    // always restores the contextual text dock.
                    if (activeEditorPanel == null) {
                        if (selectedTextLayerId == layer.id && clipToolsMode) {
                            enterTextTools()
                        } else {
                            selectTextLayer(layer.id)
                        }
                    }
                    finishTextHistoryEdit()
                    view.sendAccessibilityEvent(
                        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED
                    )
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    finishTextHistoryEdit()
                    startDistance = 0f
                    true
                }
                else -> true
            }
        }
    }

    private fun volumeListener(onValue: (Int) -> Unit): SeekBar.OnSeekBarChangeListener =
        object : SeekBar.OnSeekBarChangeListener {
            private var gestureStartProgress = -1

            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val normalized = progress.coerceIn(0, 100)
                if (seekBar?.contentDescription == "Ses efekti ses seviyesi" &&
                    timelineSyncTestEnabled
                ) {
                    android.util.Log.i(
                        "AudioVolumeTouchTest",
                        "VOLUME_SEEK_PROGRESS value=$normalized start=$gestureStartProgress"
                    )
                }
                onValue(normalized)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                gestureStartProgress = seekBar?.progress ?: -1
                if (seekBar?.contentDescription == "Ses efekti ses seviyesi") {
                    android.util.Log.i(
                        "AudioVolumeTouchTest",
                        "VOLUME_SEEK_START progress=$gestureStartProgress width=${seekBar.width} " +
                            "height=${seekBar.height} enabled=${seekBar.isEnabled}"
                    )
                }
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (seekBar?.contentDescription == "Ses efekti ses seviyesi") {
                    android.util.Log.i(
                        "AudioVolumeTouchTest",
                        "VOLUME_SEEK_STOP start=$gestureStartProgress end=${seekBar.progress} model=$soundVolume"
                    )
                }
                finishProjectHistoryGesture()
                gestureStartProgress = -1
            }
        }

    private fun installTextTimeListeners() {
        textStartSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                textTimingCustomized = true
                val interval = TextTimingMath.moveStart(
                    requestedStartMs = progress * TextTimingMath.SEEK_STEP_MS,
                    currentEndMs = textEndMs,
                    totalMs = totalOutputDurationMs()
                )
                textStartMs = interval.startMs
                textEndMs = interval.endMs
                updateTextControls()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = true
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = false
                finishProjectHistoryGesture()
                refreshTimelineTracks()
            }
        })
        textEndSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                textTimingCustomized = true
                val interval = TextTimingMath.moveEnd(
                    requestedEndMs = progress * TextTimingMath.SEEK_STEP_MS,
                    currentStartMs = textStartMs,
                    totalMs = totalOutputDurationMs()
                )
                textStartMs = interval.startMs
                textEndMs = interval.endMs
                updateTextControls()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = true
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                deferTimelineRefresh = false
                finishProjectHistoryGesture()
                refreshTimelineTracks()
            }
        })
    }

    private fun updateTextControls(refreshTimeline: Boolean = true) {
        if (!::textStartSeek.isInitialized || !::textEndSeek.isInitialized) return
        val total = totalOutputDurationMs()
        // Seek controls use tenths of a second, but the final end may be a
        // partial tenth; normalize the interval before reflecting it in the UI.
        val maxTenths = ceil(total / TextTimingMath.SEEK_STEP_MS.toDouble()).toInt().coerceAtLeast(0)
        if (total <= 0L) {
            textStartMs = 0L
            textEndMs = 0L
        } else {
            if (!textTimingCustomized) textEndMs = total
            val interval = TextTimingMath.normalize(textStartMs, textEndMs, total)
            textStartMs = interval.startMs
            textEndMs = interval.endMs
        }
        textStartSeek.max = maxTenths
        textEndSeek.max = maxTenths
        textStartSeek.progress = (textStartMs / TextTimingMath.SEEK_STEP_MS).toInt().coerceAtMost(maxTenths)
        textEndSeek.progress = ceil(textEndMs / TextTimingMath.SEEK_STEP_MS.toDouble()).toInt().coerceAtMost(maxTenths)
        textStartSeek.isEnabled = total > 0L
        textEndSeek.isEnabled = total > 0L
        textStartLabel.text = "Yazı başlangıcı: " + formatTimelineMs(textStartMs)
        textEndLabel.text = "Yazı bitişi: " + formatTimelineMs(textEndMs)
        syncSelectedTextLayerFromControls()
        updatePreviewTextOverlay()
        if (!deferTimelineRefresh && refreshTimeline) refreshTimelineTracks()
    }

    /** Debug-only readiness diagnostics for independently prepared audio preview players. */
    private fun attachAudioPreviewDiagnostics(
        preview: ExoPlayer,
        kind: String
    ) {
        if (!timelineLifecycleDiagnosticsEnabled) return
        preview.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    androidx.media3.common.Player.STATE_IDLE -> "idle"
                    androidx.media3.common.Player.STATE_BUFFERING -> "buffering"
                    androidx.media3.common.Player.STATE_READY -> "ready"
                    androidx.media3.common.Player.STATE_ENDED -> "ended"
                    else -> "unknown"
                }
                android.util.Log.i(
                    "TimelineAudioPreview",
                    "AUDIO_PREVIEW_STATE kind=$kind state=$stateName positionMs=${preview.currentPosition} " +
                        "uptimeMs=${SystemClock.uptimeMillis()}"
                )
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                android.util.Log.i(
                    "TimelineAudioPreview",
                    "AUDIO_PREVIEW_IS_PLAYING kind=$kind isPlaying=$isPlaying " +
                        "positionMs=${preview.currentPosition} uptimeMs=${SystemClock.uptimeMillis()}"
                )
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w(
                    "TimelineAudioPreview",
                    "AUDIO_PREVIEW_ERROR kind=$kind message=${error.message} " +
                        "uptimeMs=${SystemClock.uptimeMillis()}",
                    error
                )
            }
        })
    }

    /**
     * Plays selected music and sound effects alongside the video preview. Both are
     * driven by the output timeline, so scrubbing and clip changes keep them aligned.
     */
    private fun syncPreviewAudio() {
        if (isFinishing || isDestroyed) return

        if (musicPreviewUri != musicUri) {
            musicPreviewPlayer?.release()
            musicPreviewPlayer = null
            musicPreviewUri = musicUri
            musicUri?.let { uri ->
                musicPreviewPlayer = ExoPlayer.Builder(this).build().apply {
                    attachAudioPreviewDiagnostics(this, "music")
                    setMediaItem(MediaItem.fromUri(uri))
                    repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    volume = musicVolume / 100f
                    prepare()
                    if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                        "TimelineAudioPreview",
                        "AUDIO_PREVIEW_PREPARE_REQUESTED kind=music state=$playbackState " +
                            "uptimeMs=${SystemClock.uptimeMillis()}"
                    )
                }
            }
        }
        if (soundPreviewUri != soundUri) {
            soundPreviewPlayer?.release()
            soundPreviewPlayer = null
            soundPreviewUri = soundUri
            soundUri?.let { uri ->
                soundPreviewPlayer = ExoPlayer.Builder(this).build().apply {
                    attachAudioPreviewDiagnostics(this, "sound")
                    setMediaItem(MediaItem.fromUri(uri))
                    volume = soundVolume / 100f
                    prepare()
                    if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                        "TimelineAudioPreview",
                        "AUDIO_PREVIEW_PREPARE_REQUESTED kind=sound state=$playbackState " +
                            "uptimeMs=${SystemClock.uptimeMillis()}"
                    )
                }
            }
        }

        // Multi-clip playback is driven by CompositionPlayer, not the legacy single-clip ExoPlayer.
        // Keep music/effects clocked to whichever preview player is actually active.
        val videoIsPlaying = !exporting && (
            (timelinePreviewLoaded && timelineCompositionPlayer?.isPlaying == true) ||
                (previewSingleClip && player?.isPlaying == true)
            )
        val outputTimeMs = timelinePlayheadMs.coerceAtLeast(0L)

        musicPreviewPlayer?.let { music ->
            music.volume = musicVolume / 100f
            val musicEndMs = (musicStartMs + musicDurationMs).coerceAtMost(totalOutputDurationMs())
            val insideMusic = videoIsPlaying && musicDurationMs > 0L &&
                outputTimeMs >= musicStartMs && outputTimeMs < musicEndMs
            if (!insideMusic) {
                music.playWhenReady = false
            } else {
                val sourceDuration = music.duration
                if (sourceDuration > 0L && sourceDuration != androidx.media3.common.C.TIME_UNSET) {
                    val sourceRange = MusicSourceRangeMath.normalize(MusicSourceRange(musicSourceStartMs, musicSourceEndMs.takeIf { it > 0L } ?: sourceDuration), sourceDuration)
                    val target = MusicSourceRangeMath.sourcePosition(sourceRange, outputTimeMs - musicStartMs, sourceDuration)
                    // The preview player repeats the whole file; force a seek as soon as
                    // playback escapes the selected in/out range instead of leaking audio
                    // from beyond the trimmed end for the 400ms drift tolerance.
                    if (MusicSourceRangeMath.needsPreviewSeek(
                            music.currentPosition, target, sourceRange
                        )
                    ) {
                        music.seekTo(target)
                    }
                }
                music.playWhenReady = true
            }
        }

        soundPreviewPlayer?.let { sound ->
            sound.volume = soundVolume / 100f
            val outputDurationMs = totalOutputDurationMs()
            val effectStart = soundStartMs.coerceIn(0L, outputDurationMs)
            val effectEnd = (effectStart + soundDurationMs.coerceAtMost((outputDurationMs - effectStart).coerceAtLeast(0L)))
                .coerceAtLeast(effectStart)
            val insideEffect = videoIsPlaying && outputTimeMs >= effectStart &&
                outputTimeMs < effectEnd && soundDurationMs > 0L
            if (insideEffect) {
                val target = soundSourceStartMs + (outputTimeMs - effectStart).coerceAtLeast(0L)
                if (kotlin.math.abs(sound.currentPosition - target) > 400L) sound.seekTo(target)
                sound.playWhenReady = true
            } else {
                sound.playWhenReady = false
            }
        }
    }

    private fun audioEffects(volumePercent: Int): List<AudioProcessor> {
        val gain = volumePercent.coerceIn(0, 100) / 100f
        val processor = ChannelMixingAudioProcessor()
        // Normalize original clip audio, music and effects to stereo before Media3 mixes
        // their parallel sequences. This avoids mono/stereo/multichannel composition errors.
        for (channels in 1..8) {
            processor.putChannelMixingMatrix(AudioChannelMixingMath.stereoMatrix(channels, gain))
        }
        return listOf(processor)
    }

    private fun addClip(uri: Uri, replaceExisting: Boolean) {
        val smokeTest = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (smokeTest) android.util.Log.i("EditorSmokeTest", "EDITOR_SMOKE_ADDCLIP_STARTED uri=$uri")
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        status.text = "Video bilgileri okunuyor…"
        Thread {
            var sourceFrameRate: Double? = null
            var sourceAspectRatio: Float? = null
            val duration = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    sourceFrameRate = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
                    )?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..240.0 }
                    val sourceWidth = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                    )?.toIntOrNull() ?: 0
                    val sourceHeight = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                    )?.toIntOrNull() ?: 0
                    val rotationDegrees = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                    )?.toIntOrNull() ?: 0
                    sourceAspectRatio = TimelineThumbnailMath.sourceAspectRatio(
                        sourceWidth, sourceHeight, rotationDegrees
                    )
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(0L)
            if (sourceFrameRate == null) sourceFrameRate = readFrameRateFromMediaExtractor(uri)
            val title = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Video klibi"
            if (smokeTest) android.util.Log.i(
                "EditorSmokeTest",
                "EDITOR_SMOKE_METADATA_READ durationMs=$duration title=$title uri=$uri"
            )
            runOnUiThread {
                if (duration <= 0L) {
                    if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) android.util.Log.e(
                        "EditorSmokeTest",
                        "EDITOR_SMOKE_CLIP_REJECTED durationMs=$duration uri=$uri"
                    )
                    status.text = "Bu videonun süresi okunamadı. Başka bir video dosyası seç."
                    return@runOnUiThread
                }
                recordProjectEdit()
                val startsFreshVideoTimeline = replaceExisting || clips.isEmpty()
                if (replaceExisting) {
                    clips.map { it.uri }.distinct().forEach { oldUri ->
                        invalidateTimelineThumbnailSource(oldUri, "video-replaced")
                    }
                    clips.clear()
                    selectedClipIndex = -1
                }
                if (startsFreshVideoTimeline) {
                    timelineHorizontalScrollX = 0
                    pendingTimelineScrollX = 0
                    timelinePlayheadMs = 0L
                }
                // The import retriever already read dimensions and rotation for
                // this source. Seed the filmstrip aspect cache now so its workers
                // do not reopen the same media just to discover the source ratio.
                sourceAspectRatio?.let { ratio ->
                    timelineVideoAspectRatios[uri.toString()] = ratio
                    timelineVideoAspectRatioMetadataCache[uri.toString()] = ratio
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_METADATA_ASPECT source=$uri cacheHit=import durationMs=0 ratio=$ratio"
                    )
                }
                timelinePreviewLoaded = false
                previewSingleClip = true
                // Append after the furthest VIDEO clip, not after a longer music/text layer.
                // This prevents unrelated tracks from creating a gray gap before a new clip.
                val timelineStartMs = TimelineVideoMath.totalDuration(videoTimelineSegments())
                clips.add(Clip(uri,title,duration,0L,duration,timelineStartMs, frameRate = sourceFrameRate))
                selectedClipIndex = clips.lastIndex
                clipHandlesVisible = false
                showSingleClipPreview()
                player?.setMediaItem(MediaItem.fromUri(uri))
                player?.prepare()
                // Keep the imported clip paused so the user can align the initial frame, ruler and fixed playhead.
                player?.playWhenReady = false
                // Prepare the composed playback surface before the still decoder's
                // per-source cold start. STATE_READY schedules its exact paused bitmap
                // while leaving the live PlayerView visible during bootstrap.
                updatePreviewEmptyStateVisibility()
                loadTrimControls()
                refreshTimelineTracks()
                ensureTimelinePreviewLoaded()
                // A debug-only signal lets CI verify clip import even when the
                // emulator accessibility tree cannot be captured reliably.
                if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) android.util.Log.i(
                    "EditorSmokeTest",
                    "EDITOR_SMOKE_CLIP_ADDED title=$title durationMs=$duration clipCount=${clips.size}"
                )
                if (timelineSyncTestEnabled && timelineTestExpectedReplacementUri == uri) {
                    android.util.Log.i(
                        "EditorSmokeTest",
                        "EDITOR_SMOKE_CLIP_REPLACED newUri=$uri clipCount=${clips.size} videoLaneSources=${clips.joinToString("|") { it.uri.toString() }}"
                    )
                }
                if (smokeTest) {
                    val testOverlayUri = intent.getStringExtra("overlay_uri")
                    if (!testOverlayUri.isNullOrBlank()) {
                        intent.removeExtra("overlay_uri")
                        addOverlayAsset(Uri.parse(testOverlayUri))
                    }
                }
            }
        }.start()
    }

    private fun requestSaveProject() {
        if (clips.isEmpty()) {
            status.text = "Projeyi kaydetmeden önce en az bir video ekle."
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "MathMotor_Proje.json")
        }
        try {
            startActivityForResult(intent, REQUEST_SAVE_PROJECT)
        } catch (e: Exception) {
            status.text = "Proje kaydetme ekranı açılamadı: ${e.message}"
        }
    }

    private fun requestOpenProject() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_OPEN_PROJECT)
        } catch (e: Exception) {
            status.text = "Proje açma ekranı açılamadı: ${e.message}"
        }
    }

    private fun createProjectJson(includeCoverAssets: Boolean = false): JSONObject {
        syncSelectedTextLayerFromControls()
        val clipArray = JSONArray()
        val textLayerArray = JSONArray()
        val overlayArray = JSONArray()
        textLayers.forEach { layer ->
            textLayerArray.put(JSONObject().apply {
                put("id", layer.id)
                put("text", layer.text)
                put("startMs", layer.startMs)
                put("endMs", layer.endMs)
                put("timingCustomized", layer.timingCustomized)
                put("position", layer.position.name)
                put("sizeSp", layer.sizeSp)
                put("xFraction", layer.xFraction)
                put("yFraction", layer.yFraction)
                put("rotationDegrees", layer.rotationDegrees)
                put("colorPreset", layer.colorPreset.name)
                put("isBold", layer.isBold)
                put("fontPreset", layer.fontPreset.name)
                put("backgroundEnabled", layer.backgroundEnabled)
                put("kind", layer.kind.name)
                put("animationPreset", layer.animationPreset.key)
                put("animationDurationMs", layer.animationDurationMs)
            })
        }
        clips.forEach { clip ->
            clipArray.put(JSONObject().apply {
                put("uri", clip.uri.toString())
                put("title", clip.title)
                put("durationMs", clip.durationMs)
                put("startMs", clip.startMs)
                put("endMs", clip.endMs)
                put("timelineStartMs",clip.timelineStartMs)
                clip.frameRate?.let { put("frameRate", it) }
                put("transformScale", clip.transformScale)
                put("transformRotationDegrees", clip.transformRotationDegrees)
                put("transformTranslateX", clip.transformTranslateX)
                put("transformTranslateY", clip.transformTranslateY)
                put("coverTimeMs", clip.coverTimeMs ?: JSONObject.NULL)
                put("coverImagePath", clip.coverImagePath ?: JSONObject.NULL)
                if (includeCoverAssets) {
                    val coverBytes = clip.coverImagePath?.let { path ->
                        runCatching { File(path).takeIf { it.isFile && it.length() in 1..6_000_000L }?.readBytes() }.getOrNull()
                    }
                    coverBytes?.let { bytes ->
                        put("coverImageBase64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                    }
                }
                put("speed", clip.speed)
            })
        }
        overlayClips.forEach { overlay ->
            overlayArray.put(JSONObject().apply {
                put("id", overlay.id)
                put("uri", overlay.uri.toString())
                put("title", overlay.title)
                put("isImage", overlay.isImage)
                put("sourceDurationMs", overlay.sourceDurationMs)
                put("sourceStartMs", overlay.sourceStartMs)
                put("timelineStartMs", overlay.timelineStartMs)
                put("durationMs", overlay.durationMs)
                put("scale", overlay.scale)
                put("xFraction", overlay.xFraction)
                put("yFraction", overlay.yFraction)
                put("rotationDegrees", overlay.rotationDegrees)
                put("opacity", overlay.opacity)
                put("aspectRatio", overlay.aspectRatio)
                put("keyframes", JSONArray().apply {
                    overlay.keyframes.sortedBy { it.timeMs }.forEach { frame ->
                        put(JSONObject().apply {
                            put("timeMs", frame.timeMs)
                            put("scale", frame.state.scale)
                            put("xFraction", frame.state.xFraction)
                            put("yFraction", frame.state.yFraction)
                            put("rotationDegrees", frame.state.rotationDegrees)
                            put("opacity", frame.state.opacity)
                        })
                    }
                })
            })
        }
        return JSONObject().apply {
            put("format", "MathMotorVideoProject")
            put("version", 1)
            // Versioned separately from the project container format. Older drafts
            // could contain stale non-contiguous VIDEO offsets; migrate those once.
            put("videoLaneLayoutVersion", 1)
            put("clips", clipArray)
            put("overlays", overlayArray)
            put("selectedOverlayId", selectedOverlayId ?: JSONObject.NULL)
            put("nextOverlayId", nextOverlayId)
            put("selectedClipIndex", selectedClipIndex)
            put("timelinePlayheadMs", timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs()))
            put("timelinePxPerSec", timelinePixelsPerSecond())
            put("timelineScaleVersion", 1)
            // Backward compatibility for older project files.
            put("timelineZoom", timelinePixelsPerSecond() / timelineDefaultPixelsPerSecond().coerceAtLeast(1f))
            put("timelineLaneOrder", JSONArray().apply {
                timelineLaneOrder.forEach { put(it) }
            })
            // The cached value is authoritative during the short interval between
            // scheduling a scroll restore and the ScrollView applying it.
            val currentScrollX = pendingTimelineScrollX ?: timelineHorizontalScrollX
            put("timelineHorizontalScrollX", currentScrollX)
            put("timelineHorizontalScrollMs", TimelineScaleMath.millisecondsForPixels(
                currentScrollX.toFloat(), timelinePixelsPerSecond()
            ).coerceAtLeast(0L))
            put("musicUri", musicUri?.toString() ?: JSONObject.NULL)
            put("musicTitle", musicTitle ?: JSONObject.NULL)
            put("musicSourceDurationMs", musicSourceDurationMs)
            put("musicSourceStartMs", musicSourceStartMs)
            put("musicSourceEndMs", musicSourceEndMs)
            put("musicStartMs", musicStartMs)
            put("musicDurationMs", musicDurationMs)
            put("soundUri", soundUri?.toString() ?: JSONObject.NULL)
            put("soundTitle", soundTitle ?: JSONObject.NULL)
            put("soundDurationMs", soundDurationMs)
            put("soundSourceDurationMs", soundSourceDurationMs)
            put("soundSourceStartMs", soundSourceStartMs)
            put("soundStartMs", soundStartMs)
            put("text", textInput.text?.toString().orEmpty())
            put("textColorPreset", textColorPreset.name)
            put("textBold", textBold)
            put("textLayers", textLayerArray)
            put("selectedTextLayerId", selectedTextLayerId ?: JSONObject.NULL)
            put("textStartMs", textStartMs)
            put("textEndMs", textEndMs)
            put("textTimingCustomized", textTimingCustomized)
            put("textPosition", textPosition.name)
            put("textSizeSp", textSizeSp)
            put("videoFilterPreset", selectedVideoFilter.key)
            put("filterBrightness", filterBrightness)
            put("filterContrast", filterContrast)
            put("filterSaturation", filterSaturation)
            put("filterHue", filterHue)
            put("sourceAudioVolume", sourceAudioVolume)
            put("musicVolume", musicVolume)
            put("soundVolume", soundVolume)
            put("keepSourceAudio", keepSourceAudio.isChecked)
            put("exportName", exportNameInput.text?.toString().orEmpty())
            put("exportResolutionShortSide", exportResolutionShortSide)
            put("exportCanvasPreset", exportCanvasPreset.key)
        }
    }

    private fun applyProjectJson(json: JSONObject) {
        require(json.optString("format") == "MathMotorVideoProject") { "Bu dosya MathMotorVideo proje dosyası değil." }
        require(json.optInt("version", 0) == 1) { "Bu proje sürümü desteklenmiyor." }
        val migrateLegacyVideoLane = json.optInt("videoLaneLayoutVersion", 0) < 1
        var migratedSelectedClipIndex: Int? = null
        val loadedClips = mutableListOf<Clip>()
        val clipArray = json.optJSONArray("clips") ?: JSONArray()
        var legacyTimelineCursorMs=0L
        for (i in 0 until clipArray.length()) {
            val item = clipArray.getJSONObject(i)
            val uri = Uri.parse(item.getString("uri"))
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            val duration = item.optLong("durationMs", 0L)
            val start = item.optLong("startMs", 0L).coerceIn(0L, duration)
            val end = item.optLong("endMs", duration).coerceIn(start, duration)
            require(duration > 0L && end > start) { "Projede geçersiz klip aralığı var." }
            val timelineStartMs=if(item.has("timelineStartMs"))item.optLong("timelineStartMs",legacyTimelineCursorMs).coerceAtLeast(0L) else legacyTimelineCursorMs
            val embeddedCoverPath = item.optString("coverImageBase64").takeIf { it.isNotBlank() }?.let { encoded ->
                runCatching {
                    require(encoded.length <= 8_000_000) { "Kapak görseli proje dosyasında çok büyük." }
                    val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                    require(bytes.isNotEmpty() && bytes.size <= 6_000_000) { "Kapak görseli geçersiz." }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096) { "Kapak görseli boyutları geçersiz." }
                    val directory = File(filesDir, "project_covers").apply { mkdirs() }
                    val destination = File(directory, "cover_import_${java.util.UUID.randomUUID()}.jpg")
                    destination.writeBytes(bytes)
                    destination.absolutePath
                }.getOrNull()
            }
            val existingCoverPath = item.optString("coverImagePath")
                .takeIf { it.isNotBlank() && it != "null" && File(it).isFile }
            val loadedCoverPath = embeddedCoverPath ?: existingCoverPath
            val loadedClip = Clip(
                uri = uri,
                title = item.optString("title", "Video klibi"),
                durationMs = duration,
                startMs = start,
                endMs = end,
                timelineStartMs = timelineStartMs,
                frameRate = item.optDouble("frameRate", Double.NaN)
                    .takeIf { it.isFinite() && it in 1.0..240.0 },
                transformScale = item.optDouble("transformScale", 1.0).toFloat(),
                transformRotationDegrees = item.optDouble("transformRotationDegrees", 0.0).toFloat(),
                transformTranslateX = item.optDouble("transformTranslateX", 0.0).toFloat(),
                transformTranslateY = item.optDouble("transformTranslateY", 0.0).toFloat(),
                coverTimeMs = if (item.has("coverTimeMs") && !item.isNull("coverTimeMs")) {
                    item.optLong("coverTimeMs", start).coerceIn(start, (end - 1L).coerceAtLeast(start))
                } else null,
                coverImagePath = loadedCoverPath,
                speed = ClipSpeedMath.normalize(item.optDouble("speed", 1.0).toFloat())
            )
            normalizeClipTransform(loadedClip)
            loadedClips.add(loadedClip)
            legacyTimelineCursorMs=maxOf(
                legacyTimelineCursorMs,
                timelineStartMs + ClipSpeedMath.timelineDurationMs((end - start).coerceAtLeast(0L), loadedClip.speed)
            )
        }
        val loadedOverlays = mutableListOf<OverlayClip>()
        val overlayArray = json.optJSONArray("overlays") ?: JSONArray()
        var maxOverlayId = 0L
        for (i in 0 until overlayArray.length()) {
            val item = overlayArray.getJSONObject(i)
            val uri = Uri.parse(item.getString("uri"))
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            val isImage = item.optBoolean("isImage", false)
            val sourceDurationMs = item.optLong("sourceDurationMs", if (isImage) 60_000L else 0L)
                .coerceAtLeast(1L)
            val sourceStartMs = item.optLong("sourceStartMs", 0L)
                .coerceIn(0L, sourceDurationMs - 1L)
            val durationMs = item.optLong("durationMs", sourceDurationMs - sourceStartMs)
                .coerceIn(1L, sourceDurationMs - sourceStartMs)
            val overlay = OverlayClip(
                id = item.optLong("id", i + 1L).coerceAtLeast(1L),
                uri = uri,
                title = item.optString("title", "Bindirme"),
                isImage = isImage,
                sourceDurationMs = sourceDurationMs,
                sourceStartMs = sourceStartMs,
                timelineStartMs = item.optLong("timelineStartMs", 0L).coerceAtLeast(0L),
                durationMs = durationMs,
                scale = item.optDouble("scale", 0.35).toFloat().coerceIn(0.10f, 1.50f),
                xFraction = item.optDouble("xFraction", 0.78).toFloat().coerceIn(0f, 1f),
                yFraction = item.optDouble("yFraction", 0.22).toFloat().coerceIn(0f, 1f),
                rotationDegrees = item.optDouble("rotationDegrees", 0.0).toFloat().coerceIn(-180f, 180f),
                opacity = item.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
                aspectRatio = item.optDouble("aspectRatio", 1.0).toFloat().coerceIn(0.10f, 10f),
                keyframes = mutableListOf<OverlayTransformKeyframe>().apply {
                    val savedKeyframes = item.optJSONArray("keyframes") ?: JSONArray()
                    for (frameIndex in 0 until savedKeyframes.length()) {
                        val frame = savedKeyframes.optJSONObject(frameIndex) ?: continue
                        val state = OverlayTransformState.normalize(
                            OverlayTransformState(
                                scale = frame.optDouble("scale", item.optDouble("scale", 0.35)).toFloat(),
                                xFraction = frame.optDouble("xFraction", item.optDouble("xFraction", 0.78)).toFloat(),
                                yFraction = frame.optDouble("yFraction", item.optDouble("yFraction", 0.22)).toFloat(),
                                rotationDegrees = frame.optDouble("rotationDegrees", item.optDouble("rotationDegrees", 0.0)).toFloat(),
                                opacity = frame.optDouble("opacity", item.optDouble("opacity", 1.0)).toFloat()
                            )
                        )
                        add(
                            OverlayTransformKeyframe(
                                timeMs = frame.optLong("timeMs", 0L).coerceIn(0L, durationMs),
                                state = state
                            )
                        )
                    }
                    val ordered = sortedBy { it.timeMs }
                    clear()
                    addAll(ordered)
                }
            )
            loadedOverlays.add(overlay)
            maxOverlayId = maxOf(maxOverlayId, overlay.id)
        }

        require(loadedClips.isNotEmpty()) { "Projede video klibi bulunamadı." }

        val previousClipDurations = clips.associate { it.uri.toString() to it.durationMs }
        val loadedClipDurations = loadedClips.associate { it.uri.toString() to it.durationMs }
        previousClipDurations.forEach { (sourceUri, oldDuration) ->
            if (loadedClipDurations[sourceUri] != oldDuration) {
                invalidateTimelineThumbnailSource(
                    Uri.parse(sourceUri),
                    "project-source-removed-or-changed"
                )
            }
        }
        clearProjectHistory()
        clips.clear()
        clips.addAll(loadedClips)
        if (migrateLegacyVideoLane && clips.size > 1) {
            // Repack old draft offsets once during migration. The live timeline refresh
            // also enforces the same zero-based, gapless sequence after every main-video edit.
            val previous = clips.toList()
            val plan = TimelineVideoMath.packSequentially(videoTimelineSegments())
            if (plan != null) {
                val originalSelected = json.optInt("selectedClipIndex", 0)
                    .coerceIn(0, previous.lastIndex)
                clips.clear()
                clips.addAll(plan.orderedClipIndices.map { originalIndex ->
                    previous[originalIndex].copy(
                        timelineStartMs = plan.timelineStartByClipIndex[originalIndex]
                            ?: previous[originalIndex].timelineStartMs
                    )
                })
                migratedSelectedClipIndex =
                    plan.orderedClipIndices.indexOf(originalSelected).takeIf { it >= 0 }
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineSyncTest",
                    "VIDEO_LANE_LEGACY_MIGRATED starts=${clips.indices.joinToString(","){ "$it:${clips[it].timelineStartMs}" }}"
                )
            }
        }
        overlayClips.clear()
        overlayClips.addAll(loadedOverlays)
        updatePreviewEmptyStateVisibility()
        selectedOverlayId = json.optLong("selectedOverlayId", maxOverlayId).takeIf { id ->
            overlayClips.any { it.id == id }
        } ?: overlayClips.lastOrNull()?.id
        nextOverlayId = maxOf(json.optLong("nextOverlayId", maxOverlayId + 1L), maxOverlayId + 1L)
        selectedClipIndex = migratedSelectedClipIndex
            ?: json.optInt("selectedClipIndex", 0).coerceIn(0, clips.lastIndex)
        timelinePreviewLoaded = false
        previewSingleClip = true
        timelineLaneOrder.clear()
        json.optJSONArray("timelineLaneOrder")?.let { savedOrder ->
            for (i in 0 until savedOrder.length()) {
                val key = savedOrder.optString(i).takeIf { it.isNotBlank() }
                if (key != null && key !in timelineLaneOrder) timelineLaneOrder.add(key)
            }
        }
        val savedTimelineScale = json.optDouble("timelinePxPerSec", Double.NaN)
            .toFloat().takeIf { it.isFinite() && it > 0f }
        timelinePxPerSec = TimelineScaleMath.restorePixelsPerSecond(
            savedPixelsPerSecond = savedTimelineScale,
            savedScaleVersion = json.optInt("timelineScaleVersion", 0),
            defaultPixelsPerSecond = timelineDefaultPixelsPerSecond(),
            minimumPixelsPerSecond = dp(11).toFloat(),
            maximumPixelsPerSecond = dp(720).toFloat()
        )
        val savedTimelineScrollMs: Long? = when {
            migrateLegacyVideoLane -> null
            json.has("timelineHorizontalScrollMs") ->
                json.optLong("timelineHorizontalScrollMs", 0L).coerceAtLeast(0L)
            json.has("timelineHorizontalScrollX") ->
                TimelineScaleMath.millisecondsForPixels(
                    json.optInt("timelineHorizontalScrollX", 0).coerceAtLeast(0).toFloat(),
                    timelinePixelsPerSecond()
                ).coerceAtLeast(0L)
            else -> null
        }
        timelineHorizontalScrollX = savedTimelineScrollMs?.let {
            TimelineScaleMath.pixelsForTime(it, timelinePixelsPerSecond())
        } ?: 0
        pendingTimelineScrollX = savedTimelineScrollMs?.let {
            TimelineScaleMath.pixelsForTime(it, timelinePixelsPerSecond())
        }

        val defaultPlayheadMs=clips[selectedClipIndex].timelineStartMs
        timelinePlayheadMs = if (!migrateLegacyVideoLane && json.has("timelinePlayheadMs")) {
            json.optLong("timelinePlayheadMs", defaultPlayheadMs)
                .coerceIn(0L, totalOutputDurationMs())
        } else {
            defaultPlayheadMs
        }
        val hasSavedTimelineScroll = savedTimelineScrollMs != null
        val restoredActiveIndex=activeClipIndexAt(timelinePlayheadMs)
        selectedClipIndex=restoredActiveIndex ?: json.optInt("selectedClipIndex",0).coerceIn(0,clips.lastIndex)
        musicUri = json.optString("musicUri").takeIf { it.isNotBlank() && it != "null" }?.let(Uri::parse)
        musicTitle = json.optString("musicTitle").takeIf { it.isNotBlank() && it != "null" }
        musicSourceDurationMs = json.optLong("musicSourceDurationMs", 0L).coerceAtLeast(0L)
        musicSourceStartMs = json.optLong("musicSourceStartMs", 0L).coerceAtLeast(0L)
        musicSourceEndMs = json.optLong("musicSourceEndMs", musicSourceDurationMs).coerceAtLeast(musicSourceStartMs)
        musicStartMs = json.optLong("musicStartMs", 0L).coerceAtLeast(0L)
        musicDurationMs = json.optLong("musicDurationMs", totalOutputDurationMs()).coerceAtLeast(0L)
        musicSourceEndMs = MusicSourceRangeMath.normalize(MusicSourceRange(musicSourceStartMs, musicSourceEndMs), musicSourceDurationMs).endMs
        updateMusicSourceRangeControls()
        musicUri?.let { ensureMusicSourceDuration(it) }
        soundUri = json.optString("soundUri").takeIf { it.isNotBlank() && it != "null" }?.let(Uri::parse)
        soundTitle = json.optString("soundTitle").takeIf { it.isNotBlank() && it != "null" }
        val legacySoundDurationMs = json.optLong("soundDurationMs", 0L).coerceAtLeast(0L)
        soundSourceDurationMs = json.optLong("soundSourceDurationMs", legacySoundDurationMs)
            .coerceAtLeast(0L)
        soundSourceStartMs = json.optLong("soundSourceStartMs", 0L)
            .coerceIn(0L, soundSourceDurationMs)
        soundDurationMs = legacySoundDurationMs.coerceAtMost(
            (soundSourceDurationMs - soundSourceStartMs).coerceAtLeast(0L)
        )
        soundStartMs = json.optLong("soundStartMs", 0L).coerceAtLeast(0L)
        val restoredSound = TimelineAudioMath.normalize(
            TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs),
            soundSourceDurationMs,
            totalOutputDurationMs()
        )
        soundStartMs = restoredSound.timelineStartMs
        soundSourceStartMs = restoredSound.sourceStartMs
        soundDurationMs = restoredSound.durationMs
        textStartMs = json.optLong("textStartMs", 0L).coerceAtLeast(0L)
        textEndMs = json.optLong("textEndMs", totalOutputDurationMs()).coerceAtLeast(0L)
        textTimingCustomized = json.optBoolean("textTimingCustomized", false)
        textPosition = runCatching { TextPosition.valueOf(json.optString("textPosition", "BOTTOM")) }.getOrDefault(TextPosition.BOTTOM)
        textSizeSp = json.optInt("textSizeSp", 24).coerceIn(12, 96)
        textLayers.clear()
        val savedTextLayers = json.optJSONArray("textLayers")
        if (savedTextLayers != null) {
            for (i in 0 until savedTextLayers.length()) {
                val item = savedTextLayers.optJSONObject(i) ?: continue
                val id = item.optLong("id", i + 1L).coerceAtLeast(1L)
                val start = item.optLong("startMs", 0L).coerceAtLeast(0L)
                val end = item.optLong("endMs", totalOutputDurationMs()).coerceAtLeast(start)
                val position = runCatching {
                    TextPosition.valueOf(item.optString("position", "BOTTOM"))
                }.getOrDefault(TextPosition.BOTTOM)
                textLayers.add(TextLayer(
                    id = id,
                    text = item.optString("text", ""),
                    startMs = start,
                    endMs = end,
                    timingCustomized = item.optBoolean("timingCustomized", false),
                    position = position,
                    sizeSp = item.optInt("sizeSp", 24).coerceIn(12, 96),
                    colorPreset = runCatching {
                        TextColorPreset.valueOf(item.optString("colorPreset", "WHITE"))
                    }.getOrDefault(TextColorPreset.WHITE),
                    isBold = item.optBoolean("isBold", true),
                    fontPreset = runCatching { TextFontPreset.valueOf(item.optString("fontPreset", "SYSTEM")) }.getOrDefault(TextFontPreset.SYSTEM),
                    backgroundEnabled = item.optBoolean("backgroundEnabled", false),
                    kind = runCatching {
                        TextLayerKind.valueOf(item.optString("kind", "TEXT"))
                    }.getOrDefault(TextLayerKind.TEXT),
                    animationPreset = TextAnimationPreset.fromKey(item.optString("animationPreset", "none")),
                    animationDurationMs = item.optLong("animationDurationMs", 350L).coerceIn(100L, 1_500L),
                    xFraction = item.optDouble("xFraction", 0.5).toFloat().coerceIn(0f, 1f),
                    yFraction = item.optDouble("yFraction", defaultTextYFraction(position).toDouble()).toFloat().coerceIn(0f, 1f),
                    rotationDegrees = PreviewCanvasMath.normalizeRotationDegrees(
                        item.optDouble("rotationDegrees", 0.0).toFloat()
                    )
                ))
            }
        } else {
            val legacyText = json.optString("text", "")
            if (legacyText.isNotBlank()) {
                textLayers.add(TextLayer(
                    id = 1L,
                    text = legacyText,
                    startMs = textStartMs,
                    endMs = textEndMs,
                    timingCustomized = textTimingCustomized,
                    position = textPosition,
                    sizeSp = textSizeSp,
                    colorPreset = runCatching {
                        TextColorPreset.valueOf(json.optString("textColorPreset", "WHITE"))
                    }.getOrDefault(TextColorPreset.WHITE),
                    isBold = json.optBoolean("textBold", true),
                    xFraction = 0.5f,
                    yFraction = defaultTextYFraction(textPosition)
                ))
            }
        }
        nextTextLayerId = (textLayers.maxOfOrNull { it.id } ?: 0L) + 1L
        val savedSelectedTextId = json.optLong("selectedTextLayerId", textLayers.firstOrNull()?.id ?: -1L)
        selectedTextLayerId = savedSelectedTextId.takeIf { id -> textLayers.any { it.id == id } }
        selectedVideoFilter = VideoFilterPreset.fromKey(json.optString("videoFilterPreset", "original"))
        filterBrightness = json.optInt("filterBrightness", 0).coerceIn(-100, 100)
        filterContrast = json.optInt("filterContrast", 0).coerceIn(-100, 100)
        filterSaturation = json.optInt("filterSaturation", 0).coerceIn(-100, 100)
        filterHue = json.optInt("filterHue", 0).coerceIn(-180, 180)
        loadVideoFilterControls()
        sourceAudioVolume = json.optInt("sourceAudioVolume", 100).coerceIn(0, 100)
        musicVolume = json.optInt("musicVolume", 45).coerceIn(0, 100)
        soundVolume = json.optInt("soundVolume", 100).coerceIn(0, 100)

        loadTextLayerIntoControls(selectedTextLayer())
        refreshTextLayerList()
        lastKeepSourceAudioValue = json.optBoolean("keepSourceAudio", true)
        suppressHistoryMutationCallbacks = true
        keepSourceAudio.isChecked = lastKeepSourceAudioValue
        suppressHistoryMutationCallbacks = false
        exportNameInput.setText(json.optString("exportName", "MathMotor_Edit"))
        exportResolutionShortSide = when (json.optInt("exportResolutionShortSide", 0)) {
            720 -> 720
            1080 -> 1080
            else -> 0
        }
        exportResolutionGroup.check(when (exportResolutionShortSide) {
            720 -> 302
            1080 -> 303
            else -> 301
        })
        restoringProjectHistory = true
        exportCanvasPreset = VideoCanvasPreset.fromKey(json.optString("exportCanvasPreset", "source"))
        exportCanvasGroup.check(340 + VideoCanvasPreset.values().indexOf(exportCanvasPreset))
        restoringProjectHistory = false
        updateMusicTimingLabel()
        soundLabel.text = soundTitle?.let { "Ses/efekt: $it • ${formatMs(soundDurationMs)}" } ?: "Ses veya efekt seçilmedi."
        updateMusicTimingLabel()
        musicVolumeSeek.progress = musicVolume
        musicVolumeLabel.text = "Müzik ses seviyesi: $musicVolume%"
        soundVolumeSeek.progress = soundVolume
        soundVolumeLabel.text = "Ses/efekt seviyesi: $soundVolume%"
        sourceVolumeSeek.progress = sourceAudioVolume
        sourceVolumeLabel.text = "Orijinal video sesi: $sourceAudioVolume%"
        refreshTimelineAfterClipChange()
        loadTrimControls()
        selectedClip()?.let {
            previewSingleClip = false
            timelinePreviewLoaded = false
            ensureTimelinePreviewLoaded()
            seekTimelinePreview(timelinePlayheadMs)
        }
        ensureTrimHandlesReachable(selectedClipIndex)
        if (hasSavedTimelineScroll) {
            val restoredScrollX = TimelineScaleMath.pixelsForTime(
                savedTimelineScrollMs ?: 0L,
                timelinePixelsPerSecond()
            )
            pendingTimelineScrollX = restoredScrollX
            timelineHorizontalScrollX = restoredScrollX
        }
        updateTimelinePlayheadDisplay()
        loadOverlayControls()
        refreshTimelineTracks()
        status.text = "PROJE AÇILDI. Klipler, bindirmeler, kesmeler, oynatma noktası, yazı ve ses ayarları geri yüklendi."
        loadMissingClipFrameRates()
    }

    private fun chooseVideo(append: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, append)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, if (append) REQUEST_ADD_VIDEO else REQUEST_MAIN_VIDEO)
        } catch (e: Exception) {
            status.text = "Video seçici açılamadı: ${e.message}"
        }
    }

    private fun chooseAnyOverlayAsset() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_OVERLAY_ASSET)
        } catch (_: Exception) {
            status.text = "Fotoğraf/video seçici açılamadı."
        }
    }

    private fun chooseOverlayAsset(imagesOnly: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (imagesOnly) "image/*" else "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_OVERLAY_ASSET)
        } catch (error: Exception) {
            status.text = "Fotoğraf/video seçici açılamadı: ${error.message}"
        }
    }

    private fun readOverlayAssetAspectRatio(uri: Uri, isImage: Boolean): Float {
        val ratio = runCatching {
            if (isImage) {
                val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, options)
                }
                if (options.outWidth > 0 && options.outHeight > 0) {
                    options.outWidth.toFloat() / options.outHeight.toFloat()
                } else 1f
            } else {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    val width = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                    )?.toFloatOrNull() ?: 1f
                    val height = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                    )?.toFloatOrNull() ?: 1f
                    val rotation = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                    )?.toIntOrNull() ?: 0
                    if (rotation % 180 != 0) height / width else width / height
                } finally {
                    retriever.release()
                }
            }
        }.getOrDefault(1f)
        return ratio.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.10f, 10f) ?: 1f
    }

    private fun addOverlayAsset(uri: Uri, initialPhoto: Boolean = false) {
        val mimeType = contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
        val extension = (uri.lastPathSegment ?: "").substringAfterLast('.', "").lowercase(Locale.US)
        val isImage = mimeType.startsWith("image/") ||
            (mimeType.isBlank() && extension in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif"))
        val isVideo = mimeType.startsWith("video/") ||
            (mimeType.isBlank() && extension in setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp"))
        if (!isImage && !isVideo) {
            status.text = "Bindirme için yalnızca fotoğraf veya video dosyası seçebilirsin."
            return
        }
        // Prefer persistable ACTION_OPEN_DOCUMENT grants. Providers that return a
        // temporary content:// grant (including photo pickers) are copied into the
        // app's private files so drafts never depend on an expiring external token.
        val persistedReadGrant = runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        val title = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Bindirme"
        status.text = "Bindirme dosyası hazırlanıyor…"
        Thread {
            val durableUri = if (persistedReadGrant || uri.scheme == "file") uri else {
                runCatching {
                    val directory = java.io.File(filesDir, "overlay-media")
                    if (!directory.exists() && !directory.mkdirs()) error("Bindirme klasörü oluşturulamadı.")
                    val safeExtension = extension.takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
                        ?: if (isImage) "img" else "video"
                    val destination = java.io.File(directory, "overlay-${java.util.UUID.randomUUID()}.$safeExtension")
                    contentResolver.openInputStream(uri)?.use { input ->
                        destination.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Seçilen dosya okunamadı.")
                    require(destination.isFile && destination.length() > 0L) { "Seçilen dosya boş." }
                    Uri.fromFile(destination)
                }.getOrElse {
                    runOnUiThread { status.text = "Bindirme dosyası kalıcı olarak saklanamadı: ${it.message}" }
                    return@Thread
                }
            }
            if (!persistedReadGrant && uri.scheme != "file" &&
                (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            ) {
                android.util.Log.i("EditorSmokeTest", "OVERLAY_URI_COPIED_TO_PRIVATE_STORAGE source=$uri durable=$durableUri")
            }
            val aspectRatio = readOverlayAssetAspectRatio(durableUri, isImage)
            val sourceDuration = if (isImage) 60_000L else runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, durableUri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(0L)
            runOnUiThread {
                if (sourceDuration <= 0L) {
                    status.text = "Bindirme dosyasının süresi okunamadı. Başka bir görsel veya video seç."
                    return@runOnUiThread
                }
                val beforeProjectEdit = beginProjectHistoryGesture()
                val projectDuration = TimelineVideoMath.totalDuration(videoTimelineSegments()).coerceAtLeast(1_000L)
                val imageDefaults = if (isImage) {
                    if (initialPhoto) OverlayAssetDefaultsMath.fullFramePhoto(projectDuration)
                    else OverlayAssetDefaultsMath.imageLogo(projectDuration)
                } else null
                // Still images begin at project time zero. A photo opened from the
                // home screen starts full-frame; an explicitly added logo keeps its
                // small upper-right preset. Video overlays still start at the playhead.
                val startMs = if (imageDefaults != null) 0L
                    else timelinePlayheadMs.coerceIn(0L, projectDuration - 1L)
                val effectiveSourceDuration = imageDefaults?.sourceDurationMs ?: sourceDuration
                val defaultDuration = imageDefaults?.durationMs
                    ?: minOf(sourceDuration, (projectDuration - startMs).coerceAtLeast(1_000L))
                val overlay = OverlayClip(
                    id = nextOverlayId++,
                    uri = durableUri,
                    title = title,
                    isImage = isImage,
                    sourceDurationMs = effectiveSourceDuration,
                    sourceStartMs = 0L,
                    timelineStartMs = startMs,
                    durationMs = defaultDuration.coerceIn(1L, effectiveSourceDuration),
                    scale = imageDefaults?.scale ?: 0.35f,
                    xFraction = imageDefaults?.xFraction ?: 0.78f,
                    yFraction = imageDefaults?.yFraction ?: 0.22f,
                    opacity = imageDefaults?.opacity ?: 1f,
                    aspectRatio = aspectRatio
                )
                overlayClips.add(overlay)
                pushProjectUndoSnapshot(beforeProjectEdit)
                updatePreviewEmptyStateVisibility()
                selectedOverlayId = overlay.id
                selectedClipIndex = -1
                clipHandlesVisible = false
                timelinePlayheadMs = startMs
                loadOverlayControls()
                refreshTimelineTracks()
                updateTimelinePlayheadDisplay()
                enterOverlayTools()
                rebuildTimelinePreviewForOverlayEdit()
                updateOverlayTransformTouchAvailability()
                if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    android.util.Log.i("EditorSmokeTest",
                        "EDITOR_SMOKE_OVERLAY_ADDED id=" + overlay.id + " aspect=" + overlay.aspectRatio)
                }
                if (initialPhoto && isImage &&
                    (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                ) {
                    android.util.Log.i(
                        "EditorSmokeTest",
                        "EDITOR_SMOKE_INITIAL_PHOTO_FULL_FRAME scale=" + overlay.scale +
                            " xFraction=" + overlay.xFraction +
                            " yFraction=" + overlay.yFraction +
                            " opacity=" + overlay.opacity
                    )
                }
                // Test-only replacement path mirrors the user's exact sequence: remove
                // the current video through the production removal handler, then import
                // a second source through the normal addClip path.
                val replacementUri = timelineTestReplacementAfterOverlayUri
                if (replacementUri != null && timelineSyncTestEnabled) {
                    timelineTestReplacementAfterOverlayUri = null
                    val oldClipIndex = clips.indexOfFirst { it.uri != replacementUri }
                    if (oldClipIndex >= 0) {
                        val oldUri = clips[oldClipIndex].uri
                        timelineTestExpectedReplacementUri = replacementUri
                        android.util.Log.i(
                            "EditorSmokeTest",
                            "EDITOR_SMOKE_REPLACEMENT_BEGIN oldUri=$oldUri newUri=$replacementUri"
                        )
                        removeClipAt(oldClipIndex)
                        // Exercise the same gallery multi-select import path that
                        // users take, rather than the single-clip draft-launch path.
                        addClipsInOrder(listOf(replacementUri), replaceExisting = false)
                    } else {
                        android.util.Log.e(
                            "EditorSmokeTest",
                            "EDITOR_SMOKE_REPLACEMENT_SKIPPED no-old-video newUri=$replacementUri"
                        )
                    }
                }
                status.text = if (isImage) {
                    "Fotoğraf bindirme olarak eklendi. Süre, boyut ve konumu aşağıdan düzenle."
                } else {
                    "Video bindirme olarak eklendi. Süre, boyut ve konumu aşağıdan düzenle."
                }
            }
        }.start()
    }

    private fun selectedOverlay(): OverlayClip? =
        overlayClips.firstOrNull { it.id == selectedOverlayId }

    /** Select an overlay track without opening its settings sheet over the timeline. */
    private fun enterOverlayTools() {
        if (!::editorDock.isInitialized || !::editorPanelScroll.isInitialized) return
        finishTextHistoryEdit()
        textToolsDockActive = false
        selectedTextLayerId = null
        updatePreviewTextOverlay()
        clipToolsMode = true
        activeClipTool = null
        activeEditorPanel = null
        updateClipTransformTouchAvailability()
        updateOverlayTransformTouchAvailability()
        textOverlayEditingEnabled = false
        updateTextOverlayEditToggle()
        editorPanels.values.forEach { it.visibility = View.GONE }
        editorPanelScroll.animate().cancel()
        editorPanelScroll.visibility = View.GONE
        editorPanelScroll.translationY = 0f
        editorPanelScroll.alpha = 1f
        editorDock.removeAllViews()
        clipHandlesVisible = false
        selectedClipIndex = -1
        updateClipTransformTouchAvailability()
        val tools = listOf(
            Triple("‹", "Geri", "Ana araçlara dön"),
            Triple("＋", "Bindirme ekle", "Fotoğraf veya video bindirmesi ekle"),
            Triple("✂", "Böl", "Seçili bindirmeyi oynatma çizgisinde böl"),
            Triple("⧉", "Birleştir", "Bitişik aynı kaynak bindirme parçalarını birleştir"),
            Triple("◇", "Animasyonlar", "Konum, boyut ve saydamlık anahtar karelerini düzenle"),
            Triple("×", "Sil", "Seçili bindirmeyi kaldır")
        )
        tools.forEach { (symbol, title, description) ->
            val action: () -> Unit = when (title) {
                "Geri" -> ({ exitClipTools() })
                "Bindirme ekle" -> ({ chooseAnyOverlayAsset() })
                "Böl" -> ({ splitSelectedOverlayAtPlayhead() })
                "Birleştir" -> ({ mergeSelectedOverlayWithAdjacent() })
                "Animasyonlar" -> ({ showEditorPanel("overlay") })
                "Sil" -> ({ removeSelectedOverlay() })
                else -> ({})
            }
            editorDock.addView(
                makeClipDockTool(symbol, title, description, action),
                LinearLayout.LayoutParams(dp(60), dp(58))
            )
        }
        editorDockScroll.scrollTo(0, 0)
        logEditorPanelGeometry("overlay-tools")
    }

    private fun selectOverlay(id: Long) {
        val overlay = overlayClips.firstOrNull { it.id == id } ?: return
        finishTextHistoryEdit()
        selectedTextLayerId = null
        selectedOverlayId = id
        selectedClipIndex = -1
        updatePreviewTextOverlay()
        clipHandlesVisible = false
        timelinePlayheadMs = overlay.timelineStartMs
        loadOverlayControls()
        refreshTimelineTracks()
        updateTimelinePlayheadDisplay()
        enterOverlayTools()
        // Selecting a layer establishes its paused composed frame immediately.
        rebuildTimelinePreviewForOverlayEdit()
        updateOverlayTransformTouchAvailability()
    }

    private fun updateOverlayTransformTouchAvailability() {
        if (!::overlayTransformTouchOverlay.isInitialized) return
        val overlay = selectedOverlay()
        val selectedTrackActive = overlay != null &&
            (activeEditorPanel == "overlay" || (clipToolsMode && activeEditorPanel == null))
        val playheadInsideLayer = overlay != null &&
            timelinePlayheadMs >= overlay.timelineStartMs &&
            timelinePlayheadMs < overlay.timelineStartMs + overlay.durationMs
        overlayTransformTouchOverlay.visibility =
            if (selectedTrackActive && playheadInsideLayer &&
                timelineCompositionPlayer?.isPlaying != true
            ) View.VISIBLE else View.GONE
        updateOverlaySelectionChrome()
        applyPreviewTouchPriority()
    }

    private fun overlayCanvasSize(): Pair<Float, Float> {
        // Fractions and gesture deltas are measured against the same fitted
        // project-frame view used by the player and every other visual layer.
        val width = previewCanvas.width.toFloat().coerceAtLeast(1f)
        val height = previewCanvas.height.toFloat().coerceAtLeast(1f)
        return width to height
    }

    private fun updateOverlaySelectionChrome() {
        if (!::overlaySelectionFrame.isInitialized || !::previewCanvas.isInitialized) return
        updatePausedOverlayPreviewLayers(timelinePlayheadMs)
        val overlay = selectedOverlay()
        val selectedTrackActive = overlay != null &&
            (activeEditorPanel == "overlay" || (clipToolsMode && activeEditorPanel == null))
        val playheadInsideLayer = overlay != null &&
            timelinePlayheadMs >= overlay.timelineStartMs &&
            timelinePlayheadMs < overlay.timelineStartMs + overlay.durationMs
        if (!selectedTrackActive || !playheadInsideLayer ||
            timelineCompositionPlayer?.isPlaying == true ||
            previewCanvas.width <= 0 || previewCanvas.height <= 0
        ) {
            overlaySelectionFrame.visibility = View.GONE
            return
        }
        val (canvasWidth, canvasHeight) = overlayCanvasSize()
        val overlayAspect = overlay.aspectRatio.takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(0.10f, 10f) ?: 1f
        val frameWidth = canvasWidth.toInt().coerceAtLeast(dp(12))
        val frameHeight = (canvasWidth / overlayAspect).toInt().coerceAtLeast(dp(12))
        val params = overlaySelectionFrame.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER)
        if (params.width != frameWidth || params.height != frameHeight) {
            params.width = frameWidth
            params.height = frameHeight
            params.gravity = Gravity.CENTER
            overlaySelectionFrame.layoutParams = params
        }
        val state = overlayStateAtTime(overlay, timelinePlayheadMs)
        overlaySelectionFrame.pivotX = frameWidth / 2f
        overlaySelectionFrame.pivotY = frameHeight / 2f
        overlaySelectionFrame.scaleX = state.scale
        overlaySelectionFrame.scaleY = state.scale
        overlaySelectionFrame.rotation = state.rotationDegrees
        overlaySelectionFrame.translationX =
            PreviewCanvasMath.screenTranslationForFraction(state.xFraction, canvasWidth)
        overlaySelectionFrame.translationY =
            PreviewCanvasMath.screenTranslationForFraction(state.yFraction, canvasHeight)
        val inverseScale = (1f / state.scale.coerceAtLeast(0.10f)).coerceAtMost(10f)
        overlaySelectionHandles.forEach { handle ->
            handle.scaleX = inverseScale
            handle.scaleY = inverseScale
        }
        overlaySelectionFrame.visibility = View.VISIBLE
    }

    /**
     * A paused CompositionPlayer can keep its already-composited frame when the
     * mutable overlay transform changes. Seek one source frame away and back so
     * the compositor evaluates the latest OverlaySettings without rebuilding the
     * player or blanking the preview surface.
     */
    private fun refreshPausedOverlayCompositionFrame(force: Boolean = false) {
        val composition = timelineCompositionPlayer ?: return
        if (composition.isPlaying || composition.playWhenReady) return

        val now = SystemClock.uptimeMillis()
        if (!force && now - lastOverlayCompositionRefreshUptimeMs < 80L) return
        lastOverlayCompositionRefreshUptimeMs = now

        val totalDurationMs = totalOutputDurationMs().coerceAtLeast(1L)
        val positionMs = timelinePlayheadMs.coerceIn(0L, totalDurationMs - 1L)
        val frameStepMs = 84L // Two frames at the 24 fps smoke-test rate.
        val refreshPositionMs = if (positionMs + frameStepMs < totalDurationMs) {
            positionMs + frameStepMs
        } else {
            (positionMs - frameStepMs).coerceAtLeast(0L)
        }
        if (refreshPositionMs == positionMs) return

        val generation = ++overlayCompositionRefreshGeneration
        composition.seekTo(refreshPositionMs)
        timelineHandler.postDelayed({
            if (generation != overlayCompositionRefreshGeneration ||
                timelineCompositionPlayer !== composition ||
                composition.isPlaying || composition.playWhenReady
            ) return@postDelayed

            // Return to the fixed playhead after the compositor has emitted a fresh
            // frame using the newest overlay transform.
            composition.seekTo(positionMs)
            updateOverlaySelectionChrome()
        }, 150L)
    }

    private fun installOverlayTransformTouch() {
        var gestureOverlay: OverlayClip? = null
        var downX = 0f
        var downY = 0f
        var downCenterX = 0f
        var downCenterY = 0f
        var downXFraction = 0f
        var downYFraction = 0f
        var downScale = 1f
        var downRotation = 0f
        var downDistance = 0f
        var downAngle = 0f

        fun distance(event: android.view.MotionEvent): Float {
            val dx = event.getX(1) - event.getX(0)
            val dy = event.getY(1) - event.getY(0)
            return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        }
        fun angle(event: android.view.MotionEvent): Float = Math.toDegrees(
            kotlin.math.atan2(
                (event.getY(1) - event.getY(0)).toDouble(),
                (event.getX(1) - event.getX(0)).toDouble()
            )
        ).toFloat()
        fun centroidX(event: android.view.MotionEvent): Float =
            if (event.pointerCount >= 2) (event.getX(0) + event.getX(1)) / 2f else event.x
        fun centroidY(event: android.view.MotionEvent): Float =
            if (event.pointerCount >= 2) (event.getY(0) + event.getY(1)) / 2f else event.y

        fun isInsideSelectedOverlay(view: View, x: Float, y: Float): Boolean {
            val overlay = selectedOverlay() ?: return false
            val (canvasWidth, canvasHeight) = overlayCanvasSize()
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            val centerX = view.width / 2f +
                PreviewCanvasMath.screenTranslationForFraction(state.xFraction, canvasWidth)
            val centerY = view.height / 2f +
                PreviewCanvasMath.screenTranslationForFraction(state.yFraction, canvasHeight)
            val dx = x - centerX
            val dy = y - centerY
            val radians = Math.toRadians(state.rotationDegrees.toDouble())
            val localX = dx * kotlin.math.cos(radians).toFloat() +
                dy * kotlin.math.sin(radians).toFloat()
            val localY = -dx * kotlin.math.sin(radians).toFloat() +
                dy * kotlin.math.cos(radians).toFloat()
            val aspect = overlay.aspectRatio.coerceIn(0.10f, 10f)
            val halfWidth = canvasWidth * state.scale / 2f
            val halfHeight = canvasWidth / aspect * state.scale / 2f
            val tolerance = dp(16).toFloat()
            return kotlin.math.abs(localX) <= halfWidth + tolerance &&
                kotlin.math.abs(localY) <= halfHeight + tolerance
        }

        overlayTransformTouchOverlay.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    val overlay = selectedOverlay() ?: return@setOnTouchListener false
                    if (!isInsideSelectedOverlay(view, event.x, event.y)) {
                        return@setOnTouchListener false
                    }
                    gestureOverlay = overlay
                    pauseActivePreview()
                    downX = event.x
                    downY = event.y
                    downCenterX = event.x
                    downCenterY = event.y
                    // The base transform is not the visible transform once keyframes
                    // exist. Start every gesture from the interpolated playhead state.
                    val currentState = overlayStateAtTime(overlay, timelinePlayheadMs)
                    downXFraction = currentState.xFraction
                    downYFraction = currentState.yFraction
                    downScale = currentState.scale
                    downRotation = currentState.rotationDegrees
                    downDistance = 0f
                    downAngle = 0f
                    activeProjectHistorySnapshot = beginProjectHistoryGesture()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    val overlay = gestureOverlay
                    if (overlay != null && event.pointerCount >= 2) {
                        downCenterX = centroidX(event)
                        downCenterY = centroidY(event)
                        downDistance = distance(event)
                        downAngle = angle(event)
                        val state = overlayStateAtTime(overlay, timelinePlayheadMs)
                        downXFraction = state.xFraction
                        downYFraction = state.yFraction
                        downScale = state.scale
                        downRotation = state.rotationDegrees
                    }
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val overlay = gestureOverlay ?: return@setOnTouchListener false
                    val (width, height) = overlayCanvasSize()
                    if (event.pointerCount >= 2 && downDistance > 0f) {
                        val centerX = centroidX(event)
                        val centerY = centroidY(event)
                        val rawRotationDelta = angle(event) - downAngle
                        val rotationDelta = ((rawRotationDelta + 540f) % 360f) - 180f
                        val updated = OverlayTransformState(
                            scale = (downScale * distance(event) / downDistance).coerceIn(0.10f, 1.50f),
                            xFraction = (downXFraction + (centerX - downCenterX) / width).coerceIn(0f, 1f),
                            yFraction = (downYFraction + (centerY - downCenterY) / height).coerceIn(0f, 1f),
                            rotationDegrees = (downRotation + rotationDelta).coerceIn(-180f, 180f),
                            opacity = overlayStateAtTime(overlay, timelinePlayheadMs).opacity
                        )
                        updateOverlayTransformAtPlayhead(overlay, updated)
                    } else if (event.pointerCount == 1) {
                        val state = overlayStateAtTime(overlay, timelinePlayheadMs)
                        updateOverlayTransformAtPlayhead(
                            overlay,
                            state.copy(
                                xFraction = (downXFraction + (event.x - downX) / width).coerceIn(0f, 1f),
                                yFraction = (downYFraction + (event.y - downY) / height).coerceIn(0f, 1f)
                            )
                        )
                    }
                    updateOverlayControlLabels(overlay)
                    updateOverlaySelectionChrome()
                    refreshPausedOverlayCompositionFrame()
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_UP -> {
                    val overlay = gestureOverlay
                    if (overlay != null && event.pointerCount > 1) {
                        val remaining = if (event.actionIndex == 0) 1 else 0
                        downX = event.getX(remaining)
                        downY = event.getY(remaining)
                        // Keyframed overlays intentionally keep their base transform
                        // unchanged. Re-anchor the remaining finger from the interpolated
                        // state at the playhead, or the next one-finger move jumps back
                        // toward the pre-animation position.
                        val currentState = overlayStateAtTime(overlay, timelinePlayheadMs)
                        downXFraction = currentState.xFraction
                        downYFraction = currentState.yFraction
                        downScale = currentState.scale
                        downRotation = currentState.rotationDegrees
                        downDistance = 0f
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    val overlay = gestureOverlay
                    gestureOverlay = null
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (overlay != null) {
                        finishProjectHistoryGesture()
                        loadOverlayControls()
                        refreshTimelineTracks()
                        // The Media3 composition already owns this mutable OverlayClip.
                        // Rebuilding it on ACTION_UP tears down the video surface and leaves
                        // the paused canvas black until another playback prepare. Keep the
                        // current graph alive and request its final frame at the playhead.
                        refreshPausedOverlayCompositionFrame(force = true)
                        requestPreviewFrameAt(timelinePlayheadMs)
                        updateOverlayTransformTouchAvailability()
                    }
                    true
                }
                else -> gestureOverlay != null
            }
        }
    }

    private fun splitSelectedOverlayAtPlayhead() {
        val overlay = selectedOverlay() ?: run {
            status.text = "Bölmek için zaman çizelgesinden bir bindirme seç."
            return
        }
        val offsetMs = timelinePlayheadMs - overlay.timelineStartMs
        if (offsetMs < 250L || offsetMs > overlay.durationMs - 250L) {
            status.text = "Bölme çizgisini bindirmenin iç kısmına getir."
            return
        }

        recordProjectEdit()
        val originalDuration = overlay.durationMs
        val rightDuration = originalDuration - offsetMs
        val cutState = overlayStateAtTime(overlay, timelinePlayheadMs)
        val startState = overlayStateAtTime(overlay, overlay.timelineStartMs)
        val originalFrames = overlay.keyframes.toList()
        val leftFrames = if (originalFrames.isEmpty()) emptyList() else {
            OverlayKeyframeMath.upsert(
                OverlayKeyframeMath.upsert(
                    originalFrames.filter { it.timeMs < offsetMs },
                    OverlayTransformKeyframe(0L, startState)
                ),
                OverlayTransformKeyframe(offsetMs, cutState)
            )
        }
        val rightFrames = if (originalFrames.isEmpty()) emptyList() else {
            OverlayKeyframeMath.rebaseAfterStartTrim(
                originalFrames,
                offsetMs,
                rightDuration,
                cutState
            )
        }

        overlay.durationMs = offsetMs
        overlay.keyframes.clear()
        overlay.keyframes.addAll(leftFrames)
        val right = overlay.copy(
            id = nextOverlayId++,
            sourceStartMs = if (overlay.isImage) overlay.sourceStartMs
                else (overlay.sourceStartMs + offsetMs).coerceAtMost(overlay.sourceDurationMs - 1L),
            timelineStartMs = timelinePlayheadMs,
            durationMs = rightDuration,
            keyframes = rightFrames.toMutableList()
        )
        overlayClips.add(right)
        selectedOverlayId = right.id
        refreshTimelineTracks()
        loadOverlayControls()
        rebuildTimelinePreviewForOverlayEdit()
        updateOverlayTransformTouchAvailability()
        status.text = "Bindirme iki ayrı katmana bölündü."
    }

    private fun mergeSelectedOverlayWithAdjacent() {
        val selected = selectedOverlay() ?: run {
            status.text = "Birleştirmek için önce bir bindirme seç."
            return
        }
        val ordered = overlayClips.sortedBy { it.timelineStartMs }
        val index = ordered.indexOfFirst { it.id == selected.id }
        val candidates = listOfNotNull(
            ordered.getOrNull(index - 1),
            ordered.getOrNull(index + 1)
        )
        val adjacent = candidates.firstOrNull { other ->
            val left = if (other.timelineStartMs < selected.timelineStartMs) other else selected
            val right = if (left.id == selected.id) other else selected
            val continuousSource = left.isImage ||
                left.sourceStartMs + left.durationMs == right.sourceStartMs
            val sameTransform = kotlin.math.abs(left.scale - right.scale) < 0.0001f &&
                kotlin.math.abs(left.xFraction - right.xFraction) < 0.0001f &&
                kotlin.math.abs(left.yFraction - right.yFraction) < 0.0001f &&
                kotlin.math.abs(left.rotationDegrees - right.rotationDegrees) < 0.0001f &&
                kotlin.math.abs(left.opacity - right.opacity) < 0.0001f
            left.uri == right.uri &&
                left.isImage == right.isImage &&
                left.timelineStartMs + left.durationMs == right.timelineStartMs &&
                continuousSource &&
                sameTransform &&
                left.keyframes.isEmpty() &&
                right.keyframes.isEmpty()
        }
        if (adjacent == null) {
            status.text = "Birleştirme için aynı kaynaklı, bitişik ve animasyonsuz iki bindirme gerekir."
            return
        }
        recordProjectEdit()
        val left = if (adjacent.timelineStartMs < selected.timelineStartMs) adjacent else selected
        val right = if (left.id == selected.id) adjacent else selected
        left.durationMs += right.durationMs
        overlayClips.removeAll { it.id == right.id }
        selectedOverlayId = left.id
        timelinePlayheadMs = left.timelineStartMs
        refreshTimelineTracks()
        loadOverlayControls()
        rebuildTimelinePreviewForOverlayEdit()
        updateOverlayTransformTouchAvailability()
        status.text = "Bitişik bindirme katmanları birleştirildi."
    }

    private fun removeSelectedOverlay() {
        val selected = selectedOverlay() ?: run {
            status.text = "Kaldırmak için önce zaman çizelgesinden bir bindirme seç."
            return
        }
        recordProjectEdit()
        overlayClips.removeAll { it.id == selected.id }
        selectedOverlayId = overlayClips.lastOrNull()?.id
        updatePreviewEmptyStateVisibility()
        loadOverlayControls()
        refreshTimelineTracks()
        rebuildTimelinePreviewForOverlayEdit()
        status.text = "Bindirme katmanı kaldırıldı."
    }

    private fun installOverlayControlListeners() {
        fun attach(seek: SeekBar, update: (OverlayClip, Int) -> Unit) {
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingOverlayControls) return
                    val overlay = selectedOverlay() ?: return
                    update(overlay, progress)
                    updateOverlayControlLabels(overlay)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    pauseActivePreview()
                    activeProjectHistorySnapshot = beginProjectHistoryGesture()
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    finishProjectHistoryGesture()
                    if (!updatingOverlayControls) {
                        loadOverlayControls()
                        refreshTimelineTracks()
                        rebuildTimelinePreviewForOverlayEdit()
                    }
                }
            })
        }
        attach(overlayStartSeek) { overlay, progress ->
            val rangeMs = TimelineTrimMath.timeForProgress(progress, overlayStartSeek.max.toLong().coerceAtLeast(1L))
            overlay.timelineStartMs = rangeMs.coerceAtLeast(0L)
        }
        attach(overlayDurationSeek) { overlay, progress ->
            val availableDurationMs = OverlaySourceRangeMath.availableDurationMs(
                overlay.sourceDurationMs, overlay.sourceStartMs, overlay.isImage
            )
            val requested = TimelineTrimMath.timeForProgress(progress, availableDurationMs)
            overlay.durationMs = OverlaySourceRangeMath.clampDurationMs(
                requested, overlay.sourceDurationMs, overlay.sourceStartMs, overlay.isImage
            )
        }
        attach(overlayScaleSeek) { overlay, progress ->
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            updateOverlayTransformAtPlayhead(
                overlay, state.copy(scale = (0.10f + progress / 1000f * 1.40f).coerceIn(0.10f, 1.50f))
            )
        }
        attach(overlayXSeek) { overlay, progress ->
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            updateOverlayTransformAtPlayhead(overlay, state.copy(xFraction = progress / 1000f))
        }
        attach(overlayYSeek) { overlay, progress ->
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            updateOverlayTransformAtPlayhead(overlay, state.copy(yFraction = progress / 1000f))
        }
        attach(overlayRotationSeek) { overlay, progress ->
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            updateOverlayTransformAtPlayhead(overlay, state.copy(rotationDegrees = progress / 10f - 180f))
        }
        attach(overlayOpacitySeek) { overlay, progress ->
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            updateOverlayTransformAtPlayhead(overlay, state.copy(opacity = (progress / 1000f).coerceIn(0f, 1f)))
        }
    }

    private fun loadOverlayControls() {
        if (!::overlayTitleLabel.isInitialized) return
        val overlay = selectedOverlay()
        updatingOverlayControls = true
        try {
            if (overlay == null) {
                overlayTitleLabel.text = "Henüz bindirme seçilmedi. Fotoğraf veya video ekle."
                listOf(overlayStartSeek, overlayDurationSeek, overlayScaleSeek,
                    overlayXSeek, overlayYSeek, overlayRotationSeek, overlayOpacitySeek).forEach { it.isEnabled = false }
                overlayStartLabel.text = "Başlangıç"
                overlayDurationLabel.text = "Katman süresi"
                overlayScaleLabel.text = "Boyut"
                overlayPositionLabel.text = "Konum • yatay / dikey"
                overlayRotationLabel.text = "Döndürme"
                overlayOpacityLabel.text = "Saydamlık"
                overlayKeyframeLabel.text = "Anahtar kare: 0"
                return
            }
            listOf(overlayStartSeek, overlayDurationSeek, overlayScaleSeek,
                overlayXSeek, overlayYSeek, overlayRotationSeek, overlayOpacitySeek).forEach { it.isEnabled = true }
            val projectDuration = maxOf(
                totalOutputDurationMs(),
                overlay.timelineStartMs + overlay.durationMs,
                1_000L
            )
            overlayStartSeek.max = TimelineTrimMath.progressMax(projectDuration)
            overlayStartSeek.progress = TimelineTrimMath.progressForTime(
                overlay.timelineStartMs, projectDuration
            )
            val availableDurationMs = OverlaySourceRangeMath.availableDurationMs(
                overlay.sourceDurationMs, overlay.sourceStartMs, overlay.isImage
            )
            overlayDurationSeek.max = TimelineTrimMath.progressMax(availableDurationMs)
            overlayDurationSeek.progress = TimelineTrimMath.progressForTime(
                overlay.durationMs.coerceAtMost(availableDurationMs), availableDurationMs
            )
            val state = overlayStateAtTime(overlay, timelinePlayheadMs)
            overlayScaleSeek.progress = (((state.scale - 0.10f) / 1.40f) * 1000f).toInt().coerceIn(0, 1000)
            overlayXSeek.progress = (state.xFraction * 1000f).toInt().coerceIn(0, 1000)
            overlayYSeek.progress = (state.yFraction * 1000f).toInt().coerceIn(0, 1000)
            overlayRotationSeek.progress = ((state.rotationDegrees + 180f) * 10f).toInt().coerceIn(0, 3600)
            overlayOpacitySeek.progress = (state.opacity * 1000f).toInt().coerceIn(0, 1000)
            updateOverlayControlLabels(overlay)
        } finally {
            updatingOverlayControls = false
            updateOverlayTransformTouchAvailability()
        }
    }

    private fun updateOverlayControlLabels(overlay: OverlayClip) {
        overlayTitleLabel.text = (if (overlay.isImage) "Fotoğraf" else "Video") + " • " + overlay.title
        overlayStartLabel.text = "Başlangıç: " + formatTimelineMs(overlay.timelineStartMs)
        overlayDurationLabel.text = "Süre: " + formatTimelineMs(overlay.durationMs) + " / Kaynak: " + formatTimelineMs(overlay.sourceDurationMs)
        val state = overlayStateAtTime(overlay, timelinePlayheadMs)
        overlayScaleLabel.text = "Boyut: " + (state.scale * 100f).toInt() + "%"
        overlayPositionLabel.text = "Konum: X " + (state.xFraction * 100f).toInt() + "% • Y " + (state.yFraction * 100f).toInt() + "%"
        overlayRotationLabel.text = "Döndürme: " + state.rotationDegrees.toInt() + "°"
        overlayOpacityLabel.text = "Saydamlık: " + (state.opacity * 100f).toInt() + "%"
        val localTimeMs = overlayLocalTimeMs(overlay)
        val currentKeyframe = OverlayKeyframeMath.nearestIndex(overlay.keyframes, localTimeMs, 100L) != null
        overlayKeyframeLabel.text = "Anahtar kare: ${overlay.keyframes.size} • ${formatTimelineMs(localTimeMs)}" +
            if (currentKeyframe) " ◆" else ""
    }

    private fun rebuildTimelinePreviewForOverlayEdit() {
        val wasPlaying = timelineCompositionPlayer?.playWhenReady == true
        val position = timelinePlayheadMs.coerceAtMost(totalOutputDurationMs())
        pauseActivePreview()
        releaseTimelineCompositionPlayer()
        pendingTimelineCompositionSeekMs = null
        pendingTimelineCompositionResumeAfterSeek = false
        if (clips.isNotEmpty()) {
            // Keep the requested playhead, but do not seek the replacement composition
            // until Media3 reports STATE_READY and has a non-empty timeline.
            pendingTimelineCompositionSeekMs = position
            pendingTimelineCompositionResumeAfterSeek = wasPlaying
            ensureTimelinePreviewLoaded()
            val replacement = timelineCompositionPlayer
            if (replacement != null &&
                replacement.playbackState == androidx.media3.common.Player.STATE_READY &&
                !replacement.currentTimeline.isEmpty
            ) {
                pendingTimelineCompositionSeekMs = null
                replacement.seekTo(position)
                replacement.playWhenReady = wasPlaying
                pendingTimelineCompositionResumeAfterSeek = false
            }
        }
    }

    private fun chooseAudio(forMusic: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, if (forMusic) REQUEST_MUSIC else REQUEST_SOUND)
        } catch (e: Exception) {
            status.text = "Ses seçici açılamadı: ${e.message}"
        }
    }

    /** Shared importer for picker selections and the debug-only emulator fixtures. */
    private fun loadAudioTrack(uri: Uri, forMusic: Boolean) {
        status.text = if (forMusic) "Müzik dosyasının süresi okunuyor…" else "Ses dosyasının süresi okunuyor…"
        Thread {
            val duration = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(0L)
            val fallbackTitle = if (forMusic) "Müzik" else "Ses efekti"
            val title = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: fallbackTitle
            runOnUiThread {
                if (duration <= 0L) {
                    status.text = if (forMusic) {
                        "Müzik dosyasının süresi okunamadı. Başka bir ses dosyası seç."
                    } else {
                        "Ses dosyasının süresi okunamadı. Başka bir ses dosyası seç."
                    }
                    if (timelineSyncTestEnabled) {
                        android.util.Log.e("EditorTouchTest", "EDITOR_SMOKE_AUDIO_REJECTED kind=${if (forMusic) "music" else "sound"} uri=$uri")
                    }
                    return@runOnUiThread
                }

                val beforeProjectEdit = beginProjectHistoryGesture()
                if (forMusic) {
                    musicUri = uri
                    musicTitle = title
                    musicSourceDurationMs = duration
                    musicSourceStartMs = 0L
                    musicSourceEndMs = duration
                    updateMusicSourceRangeControls()
                    musicStartMs = 0L
                    if (::musicSourceStartSeek.isInitialized) musicSourceStartSeek.progress = 0
                    if (::musicSourceEndSeek.isInitialized) musicSourceEndSeek.progress = 1000
                    if (::musicSourceRangeLabel.isInitialized) {
                        musicSourceRangeLabel.text = "Dosya içi: 00:00 – ${formatTimelineMs(duration)}"
                    }
                    // Keep the full selected source range; if it extends beyond the
                    // video, the shared project timeline grows to include the music.
                    musicDurationMs = (musicSourceEndMs - musicSourceStartMs).coerceAtLeast(0L)
                    updateMusicTimingLabel()
                    refreshTimelineTracks()
                    status.text = "Müzik eklendi. Zaman çizelgesinde sürükleyip başlangıç ve bitişini ayarlayabilirsin."
                } else {
                    soundUri = uri
                    soundTitle = title
                    soundSourceDurationMs = duration
                    soundSourceStartMs = 0L
                    soundDurationMs = duration
                    soundStartMs = 0L
                    soundLabel.text = "Ses/efekt: ${title} • ${formatMs(duration)}"
                    updateSoundControls()
                    refreshTimelineTracks()
                    status.text = "Ses katmanı eklendi. Başlama saniyesini aşağıdaki kaydırıcıdan ayarla."
                }
                pushProjectUndoSnapshot(beforeProjectEdit)
                // Prepare audio while the editor is paused. The timeline sync loop
                // intentionally sleeps when paused, so waiting for its first playback
                // tick would start video before these independent players are ready.
                syncPreviewAudio()

                if (timelineSyncTestEnabled) {
                    android.util.Log.i(
                        "EditorTouchTest",
                        "EDITOR_SMOKE_AUDIO_ADDED kind=${if (forMusic) "music" else "sound"} durationMs=$duration title=$title"
                    )
                }
            }
        }.start()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_LEGACY_STORAGE) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            exportEditedVideo()
        } else {
            status.text = "Depolama izni verilmedi. Video kaydedilemedi."
        }
    }

    @Deprecated("Use Activity Result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQUEST_MAIN_VIDEO || requestCode == REQUEST_ADD_VIDEO) {
            val selectedUris = mutableListOf<Uri>()
            val picked = data?.clipData
            if (picked != null) {
                for (i in 0 until picked.itemCount) selectedUris.add(picked.getItemAt(i).uri)
            } else {
                data?.data?.let { selectedUris.add(it) }
            }
            if (selectedUris.isEmpty()) {
                status.text = "Video seçilmedi."
                return
            }
            addClipsInOrder(selectedUris, requestCode == REQUEST_MAIN_VIDEO)
            return
        }
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }

        when (requestCode) {
            REQUEST_SAVE_PROJECT -> {
                runCatching {
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(createProjectJson(includeCoverAssets = true).toString(2)) }
                        ?: error("Proje dosyası açılamadı.")
                }.onSuccess {
                    status.text = "PROJE KAYDEDİLDİ. Daha sonra 'Kayıtlı projeyi aç' ile devam edebilirsin."
                    Toast.makeText(this, "Düzenleme projesi kaydedildi.", Toast.LENGTH_LONG).show()
                }.onFailure { status.text = "Proje kaydedilemedi: ${it.message}" }
            }
            REQUEST_OPEN_PROJECT -> {
                runCatching {
                    val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Proje dosyası okunamadı.")
                    applyProjectJson(JSONObject(json))
                }.onFailure { status.text = "Proje açılamadı: ${it.message}" }
            }
            REQUEST_MUSIC -> loadAudioTrack(uri, forMusic = true)
            REQUEST_OVERLAY_ASSET -> addOverlayAsset(uri)
            REQUEST_SOUND -> loadAudioTrack(uri, forMusic = false)
        }
    }

    private fun addClipsInOrder(uris: List<Uri>, replaceExisting: Boolean) {
        if (uris.isEmpty()) return
        status.text = "Seçilen ${uris.size} video sırayla hazırlanıyor…"
        Thread {
            val sourceAspectRatios = mutableMapOf<Uri, Float>()
            val ready = uris.mapNotNull { uri ->
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) { }
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    var frameRate: Double? = null
                    val duration = try {
                        retriever.setDataSource(this, uri)
                        frameRate = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
                        )?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..240.0 }
                        val sourceWidth = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                        )?.toIntOrNull() ?: 0
                        val sourceHeight = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                        )?.toIntOrNull() ?: 0
                        val rotationDegrees = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                        )?.toIntOrNull() ?: 0
                        TimelineThumbnailMath.sourceAspectRatio(
                            sourceWidth, sourceHeight, rotationDegrees
                        )?.let { sourceAspectRatios[uri] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    } finally {
                        retriever.release()
                    }
                    if (frameRate == null) frameRate = readFrameRateFromMediaExtractor(uri)
                    if (duration <= 0L) null else Clip(
                        uri = uri,
                        title = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Video klibi",
                        durationMs = duration,
                        startMs = 0L,
                        endMs = duration,
                        frameRate = frameRate
                    )
                }.getOrNull()
            }
            runOnUiThread {
                if (ready.isEmpty()) {
                    // Keep the existing timeline untouched if every selected file failed to load.
                    status.text = "Videolar okunamadı. Mevcut kliplerin korunması için zaman çizelgesi değiştirilmedi. Başka bir MP4/video dosyası seç."
                    return@runOnUiThread
                }
                recordProjectEdit()
                val startsFreshTimeline = replaceExisting || clips.isEmpty()
                if (replaceExisting) {
                    clips.map { it.uri }.distinct().forEach { oldUri ->
                        invalidateTimelineThumbnailSource(oldUri, "video-list-replaced")
                    }
                    clips.clear()
                    selectedClipIndex = -1
                }
                if (startsFreshTimeline) {
                    // A newly opened video must begin at project time zero even if
                    // the previous editor session was scrolled to a later timestamp.
                    timelineHorizontalScrollX = 0
                    pendingTimelineScrollX = 0
                    timelinePlayheadMs = 0L
                }
                sourceAspectRatios.forEach { (sourceUri, ratio) ->
                    timelineVideoAspectRatios[sourceUri.toString()] = ratio
                    timelineVideoAspectRatioMetadataCache[sourceUri.toString()] = ratio
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_METADATA_ASPECT source=$sourceUri cacheHit=import durationMs=0 ratio=$ratio"
                    )
                }
                // Match the single-clip import path: append after the furthest main-video
                // segment only. A longer independent overlay/text/audio lane must not
                // create a blank gap before the newly imported main-video clip.
                var appendAtMs = TimelineClipInsertionMath.startTimeMs(
                    TimelineVideoMath.totalDuration(videoTimelineSegments())
                )
                val positioned=ready.map { item ->
                    item.copy(timelineStartMs=appendAtMs).also{appendAtMs+=(it.endMs-it.startMs).coerceAtLeast(0L)}
                }
                clips.addAll(positioned)
                if (timelineSyncTestEnabled) {
                    val expectedReplacement = timelineTestExpectedReplacementUri
                    val replacementClip = clips.firstOrNull { it.uri == expectedReplacement }
                    if (replacementClip != null) {
                        android.util.Log.i(
                            "EditorSmokeTest",
                            "EDITOR_SMOKE_CLIP_REPLACED newUri=${replacementClip.uri} " +
                                "clipCount=${clips.size} clipStartMs=${replacementClip.timelineStartMs} " +
                                "videoLaneSources=${clips.joinToString("|") { it.uri.toString() }}"
                        )
                    }
                }
                selectedClipIndex=clips.lastIndex
                clipHandlesVisible = false
                timelinePreviewLoaded = false
                previewSingleClip = true
                timelinePlayheadMs = clips[selectedClipIndex].timelineStartMs
                refreshTimelineAfterClipChange()
                loadTrimControls()
                refreshTimelineTracks()
                if (selectedClip() != null) {
                    previewSingleClip = false
                    ensureTimelinePreviewLoaded()
                    seekTimelinePreview(timelinePlayheadMs)
                }
                val skipped = uris.size - ready.size
                status.text = buildString {
                    append("${ready.size} video zaman çizelgesine eklendi. Klibe dokun: seç; tutup sürükle: zaman konumunu değiştir.")
                    if (skipped > 0) append(" $skipped dosya okunamadığı için atlandı.")
                    append(" İstediğin sırada tek MP4 olarak dışa aktarabilirsin.")
                }
            }
        }.start()
    }

    private fun queryDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                cursor.getString(cursor.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME))
            } else null
        } catch (_: Exception) {
            null
        } finally {
            cursor?.close()
        }
    }

    private fun updatePreviewEmptyStateVisibility() {
        if (!::previewEmptyState.isInitialized) return
        // A photo/video overlay or text layer is visual project content even when
        // the main-video lane is empty. Do not leave the "Videonu ekle" empty card
        // covering a photo that was opened directly from the home screen.
        val hasVisualContent = clips.isNotEmpty() ||
            overlayClips.isNotEmpty() ||
            textLayers.any { it.text.isNotBlank() }
        previewEmptyState.visibility = if (hasVisualContent) View.GONE else View.VISIBLE
    }

    private fun refreshTimelineAfterClipChange() {
        // The empty-state card follows all visible project layers, not only video clips.
        updatePreviewEmptyStateVisibility()
        refreshTimelineTracks()
    }

    private fun duplicateClipAt(index:Int){
        val source=clips.getOrNull(index)?:return
        recordProjectEdit()
        val span=ClipSpeedMath.timelineDurationMs(source.endMs-source.startMs,source.speed)
        clips.add(index+1,source.copy(title="${source.title} • Kopya",timelineStartMs=source.timelineStartMs+span))
        selectedClipIndex=index+1;timelinePreviewLoaded=false;previewSingleClip=false
        timelinePlayheadMs=clips[selectedClipIndex].timelineStartMs
        refreshTimelineAfterClipChange();loadTrimControls();ensureTimelinePreviewLoaded();seekTimelinePreview(timelinePlayheadMs)
        updateTimelinePlayheadLabel()
        status.text="Klip kopyası özgün klibin bitişine yerleştirildi."
    }

    private fun removeClipAt(index:Int){
        if(index !in clips.indices)return
        recordProjectEdit()
        val removedUri = clips[index].uri
        clips.removeAt(index)
        if (clips.none { it.uri == removedUri }) {
            invalidateTimelineThumbnailSource(removedUri, "clip-removed")
        }
        timelinePreviewLoaded=false
        selectedClipIndex=when{clips.isEmpty()->-1;index<clips.size->index;else->clips.lastIndex}
        // Update the playhead BEFORE rebuilding the lanes. Previously refreshTimelineAfterClipChange()
        // rebuilt the timeline with the deleted clip's old scroll position, then the
        // shorter content clamped that scroll and made both the zero ruler mark and the
        // trailing add button appear to jump sideways. Re-anchor scroll from the new
        // playhead timestamp so every lane keeps the same centre-time coordinate.
        val selected=selectedClip()
        timelinePlayheadMs=selected?.timelineStartMs?.coerceIn(0L,totalOutputDurationMs()) ?: 0L
        pendingTimelineScrollX=TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        timelineHorizontalScrollX=pendingTimelineScrollX ?: 0
        previewSingleClip=false
        refreshTimelineAfterClipChange()
        loadTrimControls()
        if(selected==null){
            pauseActivePreview()
            releaseTimelineCompositionPlayer()
            player?.clearMediaItems()
        }else{
            ensureTimelinePreviewLoaded()
            seekTimelinePreview(timelinePlayheadMs)
        }
        updateTimelinePlayheadLabel()
        status.text=if(clips.isEmpty())"Zaman çizelgesi boş." else "Klip silindi; zaman cetveli ve ekleme düğmesi yeni oynatma noktasına sabitlendi."
    }

    private fun removeSelectedClip() {
        if (selectedClipIndex !in clips.indices) {
            status.text = "Önce kaldırılacak klibi seç."
            return
        }
        // Keep the button and long-press menu on the same, fully-synchronised removal path.
        removeClipAt(selectedClipIndex)
    }

    

    private fun splitSelectedClipAtPlayhead(expectedClipIndex:Int?=null){
        if(clips.isEmpty()){status.text="Önce klip seç.";return}
        val total=totalOutputDurationMs()
        if(total<=0L){status.text="Bölünecek video süresi yok.";return}
        val playhead=timelinePlayheadMs.coerceIn(0L,(total-1L).coerceAtLeast(0L))
        val active=activeClipIndexAt(playhead)
        if(active==null){status.text="Oynatma noktası bir klibin üzerinde değil.";return}
        if(expectedClipIndex!=null&&expectedClipIndex!=active){status.text="Oynatma noktasını seçili klibin üzerine getir.";return}
        val clip=clips[active]
        val split=TimelineVideoMath.splitAtProjectTime(
            videoTimelineSegments()[active],
            playhead,
            minimumSegmentDurationMs=350L
        ) ?: run {
            status.text="İki tarafta da en az 0,35 saniye olmalı."
            return
        }
        val firstCover=clip.coverTimeMs?.coerceIn(
            clip.startMs,(split.first.sourceEndMs-1L).coerceAtLeast(clip.startMs)
        )
        val secondCover=clip.coverTimeMs?.coerceIn(
            split.second.sourceStartMs,(clip.endMs-1L).coerceAtLeast(split.second.sourceStartMs)
        )
        recordProjectEdit()
        clips[active]=clip.copy(
            title="${clip.title} • A",
            endMs=split.first.sourceEndMs,
            coverTimeMs=firstCover
        )
        clips.add(active+1,clip.copy(
            title="${clip.title} • B",
            startMs=split.second.sourceStartMs,
            timelineStartMs=split.second.timelineStartMs,
            coverTimeMs=secondCover
        ))
        selectedClipIndex=active+1
        clipHandlesVisible=true
        timelinePreviewLoaded=false
        previewSingleClip=false
        timelinePlayheadMs=split.splitTimelineMs
        // One notch of horizontal zoom-out exposes more neighbouring timeline
        // space after a cut, making the new fragment easier to reposition.
        // Only the shared px/sec scale changes; both fragment durations stay exact.
        val splitScaleBefore = timelinePixelsPerSecond()
        timelinePxPerSec = TimelineScaleMath.zoomOutAfterSplit(
            splitScaleBefore,
            minimumPixelsPerSecond = dp(11).toFloat()
        )
        if (timelineSyncTestEnabled) android.util.Log.i(
            "TimelineSyncTest",
            "TIMELINE_SPLIT_ZOOM beforePxPerSec=$splitScaleBefore afterPxPerSec=${timelinePixelsPerSecond()}"
        )
        // The centered playhead and every lane share one scroll/time mapping.
        // Keep the split boundary under the fixed playhead after rebuilding the strip.
        pendingTimelineScrollX = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        timelineHorizontalScrollX = pendingTimelineScrollX ?: 0
        if(timelineSyncTestEnabled) android.util.Log.i(
            "TimelineSyncTest",
            "VIDEO_CLIP_SPLIT firstEndMs=${split.first.timelineEndMs} secondStartMs=${split.second.timelineStartMs} secondEndMs=${split.second.timelineEndMs} secondDurationMs=${split.second.durationMs} gapMs=${split.second.timelineStartMs-split.first.timelineEndMs} sourceCutMs=${split.second.sourceStartMs} speed=${clip.speed}"
        )
        refreshTimelineAfterClipChange();loadTrimControls();ensureTimelinePreviewLoaded();seekTimelinePreview(timelinePlayheadMs);updateTimelinePlayheadLabel()
        status.text="Klip bölündü; iki parça aynı kesim noktasında birleşiyor."
    }

    

    /**
     * Moves a main-video clip to a free timeline position, or inserts/reorders it when
     * the requested range collides with another video clip. Independent text/audio lanes
     * retain their own project timestamps in either case.
     */
    private fun reorderTimelineClipFromDrop(index: Int, requestedStartMs: Long) {
        val plan = TimelineVideoMath.reorderForDrop(
            videoTimelineSegments(),
            movingIndex = index,
            requestedStartMs = requestedStartMs
        )
        if (plan == null) {
            status.text = "Klip taşınamadı. Video kaynağını ve süre aralığını kontrol et."
            return
        }

        val previous = clips.toList()
        val reordered = plan.orderedClipIndices.map { originalIndex ->
            previous[originalIndex].copy(
                timelineStartMs = plan.timelineStartByClipIndex[originalIndex]
                    ?: previous[originalIndex].timelineStartMs
            )
        }
        val changed = reordered.indices.any { position ->
            reordered[position] != previous.getOrNull(position)
        }
        if (!changed) return

        recordProjectEdit()
        clips.clear()
        clips.addAll(reordered)
        selectedClipIndex = plan.orderedClipIndices.indexOf(index)
        clipHandlesVisible = true
        val selected = clips.getOrNull(selectedClipIndex) ?: return
        timelinePlayheadMs = selected.timelineStartMs
        pendingTimelineScrollX = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        timelineHorizontalScrollX = pendingTimelineScrollX ?: 0
        timelinePreviewLoaded = false
        previewSingleClip = false

        refreshTimelineAfterClipChange()
        loadTrimControls()
        ensureTimelinePreviewLoaded()
        seekTimelinePreview(timelinePlayheadMs)
        updateTimelinePlayheadLabel()
        // Capture the rebuilt clip View bounds after layout, not the pre-drop
        // geometry. The emulator assertion uses this to verify the visible seam.
        if (timelineSyncTestEnabled) {
            timelineTracksFrame.post {
                logTimelineAlignmentTestSnapshotIfNeeded(force = true)
            }
        }
        if(timelineSyncTestEnabled) android.util.Log.i(
            "TimelineSyncTest",
            "VIDEO_CLIP_DROP movedIndex=$index ordered=${plan.orderedClipIndices.joinToString(",")} starts=${plan.orderedClipIndices.joinToString(","){ i -> "$i:${plan.timelineStartByClipIndex[i]}" }}"
        )
        status.text = "Klip yeni zaman konumuna taşındı; video klipleri çakışmayacak şekilde hizalandı."
    }

    private fun moveSelectedClip(delta:Int) {
        if (selectedClipIndex !in clips.indices) {
            status.text = "Önce klip seç."
            return
        }
        val targetIndex = selectedClipIndex + delta
        if (targetIndex !in clips.indices) {
            status.text = "Bu klip daha fazla taşınamıyor."
            return
        }

        // Use the same insertion/reflow path as a timeline drag. Updating only the
        // backing list leaves stale project offsets behind; the next lane refresh
        // would otherwise restore the old order or leave an empty range.
        val segments = videoTimelineSegments()
        val requestedStartMs = if (delta < 0) {
            segments[targetIndex].timelineStartMs
        } else {
            val next = segments[targetIndex]
            next.timelineStartMs + next.durationMs / 2L
        }
        reorderTimelineClipFromDrop(selectedClipIndex, requestedStartMs)
    }

    

    private fun clippedMediaItem(clip: Clip): MediaItem =
        MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.startMs)
                    .setEndPositionMs(clip.endMs)
                    .build()
            )
            .build()

    private fun buildVideoClipFilmstrip(
        clip: Clip,
        index: Int,
        width: Int,
        height: Int,
        selected: Boolean
    ): FrameLayout {
        val sourceDurationMs = (clip.endMs - clip.startMs).coerceAtLeast(0L)
        val durationMs = ClipSpeedMath.timelineDurationMs(sourceDurationMs, clip.speed)
        val clipTimelineEndMs = clip.timelineStartMs + durationMs
        // A split or reordered pair is still one continuous filmstrip. Rounded
        // corners and per-view strokes on both touching clips were painting a
        // dark divider even when their measured timeline bounds met exactly.
        // Square only the two inner corners and omit strokes on shared edges.
        val hasPreviousAdjacentClip = clips.indices.any { otherIndex ->
            if (otherIndex == index) false else {
                val other = clips[otherIndex]
                val otherDuration = ClipSpeedMath.timelineDurationMs(
                    (other.endMs - other.startMs).coerceAtLeast(0L), other.speed
                )
                other.timelineStartMs + otherDuration == clip.timelineStartMs
            }
        }
        val hasNextAdjacentClip = clips.indices.any { otherIndex ->
            if (otherIndex == index) false else {
                clips[otherIndex].timelineStartMs == clipTimelineEndMs
            }
        }
        val clipRadius = dp(4).toFloat()
        val leftRadius = if (hasPreviousAdjacentClip) 0f else clipRadius
        val rightRadius = if (hasNextAdjacentClip) 0f else clipRadius
        val clipCornerRadii = floatArrayOf(
            leftRadius, leftRadius,
            rightRadius, rightRadius,
            rightRadius, rightRadius,
            leftRadius, leftRadius
        )
        val container = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(27, 39, 54))
                cornerRadii = clipCornerRadii
            }
            foreground = if (!selected) null else object : android.graphics.drawable.Drawable() {
                private val borderPaint = android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG
                ).apply {
                    color = Color.WHITE
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = dp(1).toFloat()
                }

                override fun draw(canvas: android.graphics.Canvas) {
                    val area = bounds
                    if (area.isEmpty) return
                    val half = borderPaint.strokeWidth / 2f
                    // Match CapCut's rounded white selection frame. The trim grips
                    // remain separate touch targets at both ends; the outline is an
                    // overlay and never changes the clip's measured timeline width.
                    val outline = android.graphics.RectF(
                        area.left + half,
                        area.top + half,
                        area.right - half,
                        area.bottom - half
                    )
                    canvas.drawRoundRect(
                        outline,
                        dp(4).toFloat(),
                        dp(4).toFloat(),
                        borderPaint
                    )
                    // Visible trim grips are separate lane-level views. This
                    // outline stays on the clip edge; the grips are centered on the
                    // same measured boundaries instead of being inset into the strip.
                }

                override fun setAlpha(alpha: Int) {
                    borderPaint.alpha = alpha
                }

                override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
                    borderPaint.colorFilter = colorFilter
                }

                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            }
            clipToOutline = !selected
            clipChildren = false
            clipToPadding = false
            // Keep the selected clip and its edge-owned grips above adjacent strips.
            elevation = if (selected) dp(4).toFloat() else 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { selectTimelineClip(index) }
            var filmstripTouchActive = false
            var filmstripMoved = false
            var filmstripPannedTimeline = false
            var filmstripLongPressed = false
            var downRawX = 0f
            var initialStartMs = clip.timelineStartMs
            var initialTimelineScrollX = 0
            val clipViewForTouch = this
            val longPressAction = Runnable {
                if (filmstripTouchActive && !filmstripPannedTimeline) {
                    filmstripLongPressed = true
                    // Once long-press is confirmed, reserve the following drag for
                    // clip movement instead of allowing the parent lane to scroll.
                    clipViewForTouch.parent?.requestDisallowInterceptTouchEvent(true)
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineSyncTest",
                        "VIDEO_CLIP_TOUCH longPress index=$index"
                    )
                    animate().scaleX(0.96f).scaleY(0.96f).setDuration(120L).start()
                }
            }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        filmstripTouchActive = true
                        filmstripMoved = false
                        filmstripPannedTimeline = false
                        filmstripLongPressed = false
                        downRawX = event.rawX
                        initialStartMs = clip.timelineStartMs
                        initialTimelineScrollX = timelineScrollViews.firstOrNull()?.scrollX ?: 0
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineSyncTest",
                            "VIDEO_CLIP_TOUCH down index=$index rawX=${event.rawX} rawY=${event.rawY} " +
                                "clipStartMs=$initialStartMs scrollX=$initialTimelineScrollX " +
                                "viewBounds=${left},${top},${right},${bottom}"
                        )
                        pauseActivePreview()
                        // A normal horizontal swipe is left unclaimed here so the
                        // parent HorizontalScrollView can intercept and perform a native
                        // velocity-based fling. Stationary holds remain taps/long-presses.
                        timelineHandler.postDelayed(
                            longPressAction,
                            android.view.ViewConfiguration.getLongPressTimeout().toLong()
                        )
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val touchSlop = android.view.ViewConfiguration.get(
                            this@VideoEditorActivity
                        ).scaledTouchSlop
                        if (filmstripLongPressed) {
                            if (kotlin.math.abs(dx) > touchSlop) {
                                if (!filmstripMoved && timelineSyncTestEnabled) android.util.Log.i(
                                    "TimelineSyncTest",
                                    "VIDEO_CLIP_TOUCH dragMove index=$index dx=${dx} rawX=${event.rawX} " +
                                        "scrollX=${timelineScrollViews.firstOrNull()?.scrollX ?: initialTimelineScrollX}"
                                )
                                filmstripMoved = true
                                timelineHandler.removeCallbacks(longPressAction)
                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                // Long-press then drag is the explicit clip-move gesture.
                                // Keep the shared time axis moving at viewport edges.
                                val lane = timelineScrollViews.firstOrNull()
                                if (lane != null) {
                                    val laneLocation = IntArray(2)
                                    lane.getLocationOnScreen(laneLocation)
                                    val fingerInLane = event.rawX - laneLocation[0]
                                    val edgeZone = dp(48).toFloat()
                                    val scrollStep = when {
                                        fingerInLane > lane.width - edgeZone -> dp(10)
                                        fingerInLane < edgeZone -> -dp(10)
                                        else -> 0
                                    }
                                    if (scrollStep != 0) {
                                        autoScrollingTimeline = true
                                        try {
                                            lane.scrollBy(scrollStep, 0)
                                        } finally {
                                            autoScrollingTimeline = false
                                        }
                                    }
                                }
                                val scrollDeltaPx = (
                                    (timelineScrollViews.firstOrNull()?.scrollX ?: initialTimelineScrollX) -
                                        initialTimelineScrollX
                                    ).toFloat()
                                val gestureDeltaPx = dx + scrollDeltaPx
                                val minimumPx = -TimelineScaleMath.pixelsForTime(
                                    initialStartMs, timelinePixelsPerSecond()
                                )
                                view.translationX = maxOf(minimumPx.toFloat(), gestureDeltaPx)
                            }
                        } else if (kotlin.math.abs(dx) > touchSlop) {
                            // The parent normally intercepts this move first. Never emulate
                            // scrolling with per-MOVE scrollBy: it discards release velocity.
                            filmstripPannedTimeline = true
                            timelineHandler.removeCallbacks(longPressAction)
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineSyncTest",
                            "VIDEO_CLIP_TOUCH up index=$index moved=$filmstripMoved " +
                                "longPressed=$filmstripLongPressed panned=$filmstripPannedTimeline " +
                                "rawDx=${event.rawX - downRawX} rawX=${event.rawX}"
                        )
                        timelineHandler.removeCallbacks(longPressAction)
                        filmstripTouchActive = false
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        view.translationX = 0f
                        view.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                        if (filmstripMoved) {
                            val rawDeltaPx = event.rawX - downRawX
                            val scrollDeltaPx = (
                                (timelineScrollViews.firstOrNull()?.scrollX ?: initialTimelineScrollX) -
                                    initialTimelineScrollX
                                ).toFloat()
                            val requestedStartMs = TimelineScaleMath.timeAfterHorizontalDrag(
                                initialStartMs,
                                rawDeltaPx + scrollDeltaPx,
                                timelinePixelsPerSecond()
                            )
                            if (requestedStartMs != initialStartMs) {
                                reorderTimelineClipFromDrop(index, requestedStartMs)
                            }
                        } else if (filmstripPannedTimeline) {
                            // The scroll listener has already synchronized ruler, lanes,
                            // playhead time and preview throughout the finger movement.
                        } else if (filmstripLongPressed) {
                            view.performLongClick()
                        } else {
                            view.performClick()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineSyncTest",
                            "VIDEO_CLIP_TOUCH cancel index=$index rawX=${event.rawX} rawY=${event.rawY}"
                        )
                        timelineHandler.removeCallbacks(longPressAction)
                        filmstripTouchActive = false
                        filmstripPannedTimeline = false
                        view.translationX = 0f
                        view.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> true
                }
            }
            setOnLongClickListener {
                val menu = android.widget.PopupMenu(this@VideoEditorActivity, this)
                menu.menu.add(0, 1, 0, "Kopyala")
                menu.menu.add(0, 2, 1, "Sil")
                menu.menu.add(0, 3, 2, "Böl")
                menu.menu.add(0, 4, 3, "Bir önceye al")
                menu.menu.add(0, 5, 4, "Bir sonraya al")
                val currentSegment = videoTimelineSegments().getOrNull(index)
                val overlappingIndices = videoTimelineSegments().indices.filter { otherIndex ->
                    if (otherIndex == index || currentSegment == null) return@filter false
                    val other = TimelineVideoMath.normalize(videoTimelineSegments()[otherIndex])
                    val current = TimelineVideoMath.normalize(currentSegment)
                    current.timelineStartMs < other.timelineEndMs &&
                        other.timelineStartMs < current.timelineEndMs
                }
                if (overlappingIndices.isNotEmpty()) {
                    val overlapMenu = menu.menu.addSubMenu("Örtüşen klibi seç")
                    overlappingIndices.forEach { otherIndex ->
                        overlapMenu.add(0, 1000 + otherIndex, otherIndex, clips[otherIndex].title)
                    }
                }
                menu.setOnMenuItemClickListener { item ->
                    when {
                        item.itemId >= 1000 -> selectTimelineClip(item.itemId - 1000)
                        item.itemId == 1 -> duplicateClipAt(index)
                        item.itemId == 2 -> removeClipAt(index)
                        item.itemId == 3 -> splitSelectedClipAtPlayhead(expectedClipIndex = index)
                        item.itemId == 4 -> { selectTimelineClip(index); moveSelectedClip(-1) }
                        item.itemId == 5 -> { selectTimelineClip(index); moveSelectedClip(1) }
                    }
                    true
                }
                menu.show()
                true
            }
            contentDescription = "Klip ${index + 1}: ${clip.title}, ${formatTimelineMs(durationMs)}"
        }
        val filmstrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // The surrounding area matches the clip surface; it is not a black letterbox.
            setBackgroundColor(Color.rgb(27, 39, 54))
        }
        // Render one continuous filmstrip. Cell width follows the source aspect
        // ratio at a shared strip height; cells fill the clip without a second
        // independently moving strip. Bound the count to control decode/cache pressure.
        val targetThumbnailWidth = TimelineThumbnailMath.thumbnailCellWidthPx(
            height,
            timelineVideoAspectRatio(clip.uri)
        ).coerceAtLeast(1)
        // Cell count follows the real clip width (duration × px/sec): zooming in
        // creates more timestamp samples; zooming out reduces their density.
        val thumbnailCount = TimelineThumbnailMath.thumbnailCount(width, targetThumbnailWidth)
        val availableCellWidth = width.coerceAtLeast(thumbnailCount)
        repeat(thumbnailCount) { slot ->
            // Align every cell boundary to the rounded cumulative time fraction.
            // Putting all remainder pixels at the beginning shifts early frame
            // centres away from their actual equal-duration sample timestamps.
            val cellWidth = TimelineThumbnailMath.cellPixelWidth(
                availableCellWidth, thumbnailCount, slot
            )
            val cellHeight = height.coerceAtLeast(1)
            val image = ImageView(this).apply {
                // Fit the complete source frame into its aspect-aware cell.
                // FIT_CENTER preserves every edge; no source pixels are cropped or stretched.
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.TRANSPARENT)
                contentDescription = "Klip karesi"
            }
            filmstrip.addView(image, LinearLayout.LayoutParams(cellWidth, cellHeight))
            val cellStartMs = TimelineThumbnailMath.cellStartTime(
                clip.startMs, clip.endMs, thumbnailCount, slot
            )
            val cellEndMs = TimelineThumbnailMath.cellEndTime(
                clip.startMs, clip.endMs, thumbnailCount, slot
            )
            val frameTime = TimelineThumbnailMath.sampleTime(
                clip.startMs, clip.endMs, thumbnailCount, slot
            )
            // Expose the sample timestamp for diagnostics and accessibility. The
            // image now represents the center of this cell's shared timeline range.
            image.contentDescription = "Klip karesi @${frameTime}ms"
            val projectFrameTime = clip.timelineStartMs + (frameTime - clip.startMs).coerceAtLeast(0L)
            val priorityDistanceMs = kotlin.math.abs(projectFrameTime - timelinePlayheadMs)
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_THUMBNAIL_SAMPLE slot=$slot count=$thumbnailCount sourceMs=$frameTime projectMs=$projectFrameTime"
            )
            requestTimelineThumbnail(
                clip.uri,
                frameTime,
                image,
                priorityDistanceMs,
                cellStartMs,
                cellEndMs,
                usePosterPlaceholder = slot == 0
            )
        }
        container.addView(filmstrip, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Larger, high-contrast touch targets make the trim edges easy to find and drag.
        fun addTrimHandle(isStart: Boolean) {
            if (!selected) return
            // Bound handle travel by source-time limits, not rendered clip width.
            // Otherwise short trimmed clips cannot be expanded back toward the source boundaries.
            // Keep a clear central drag area even on very short split fragments.
            // Each transparent edge target takes at most one third of the clip width.
            val handleWidth = minOf(dp(48), (width / 3).coerceAtLeast(1))
            fun allowedDeltaPx(startMs:Long,endMs:Long):Pair<Float,Float>{
                // Handle travel is measured on the project timeline, while clip in/out
                // values remain source timestamps. Convert source bounds through speed
                // before translating them into pixels.
                val minSourceDelta=if(isStart) {
                    -(if(clip.timelineStartMs==0L) startMs else minOf(startMs,clip.timelineStartMs))
                } else {
                    TimelineTrimMath.minEndMs(startMs,clip.durationMs)-endMs
                }
                val maxSourceDelta=if(isStart) {
                    TimelineTrimMath.maxStartMs(endMs,clip.durationMs)-startMs
                } else {
                    clip.durationMs-endMs
                }
                val minTimelineDelta = -ClipSpeedMath.timelineOffsetMs(
                    kotlin.math.abs(minSourceDelta), clip.speed
                )
                val maxTimelineDelta = ClipSpeedMath.timelineOffsetMs(
                    maxSourceDelta.coerceAtLeast(0L), clip.speed
                )
                val scale=timelinePixelsPerSecond()/1000f
                return minTimelineDelta*scale to maxTimelineDelta*scale
            }
            // The visible white tab is drawn inside the same view that receives
            // the gesture. No decorative sibling can cover or steal the hit target.
            val visibleTab = FrameLayout(this@VideoEditorActivity).apply {
                setBackgroundColor(Color.WHITE)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val centreMark = View(this@VideoEditorActivity).apply {
                    setBackgroundColor(Color.rgb(150, 150, 150))
                }
                addView(centreMark, FrameLayout.LayoutParams(
                    dp(2).coerceAtLeast(1), dp(14).coerceAtLeast(1), Gravity.CENTER
                ))
            }
            val handle = FrameLayout(this).apply {
                // A wide transparent touch area with one square white edge tab.
                // Allow only the visible tab to extend beyond this inside-the-clip
                // hit zone so its centre remains exactly on the cut boundary.
                setBackgroundColor(Color.TRANSPARENT)
                clipChildren = false
                clipToPadding = false
                elevation = dp(TouchPriority.TIMELINE_EDGE_HANDLE_DP).toFloat()
                contentDescription = if (isStart) "Sol beyaz tutamaç: klibin başlangıcını sürükleyerek kısalt veya uzat" else "Sağ beyaz tutamaç: klibin bitişini sürükleyerek kısalt veya uzat"
                // Explicitly keep this transparent child as the touch owner. The
                // clip body and horizontal scroller must not steal an edge drag.
                isClickable = true
                isFocusable = true
                isLongClickable = true
                val visibleTabParams = FrameLayout.LayoutParams(
                    dp(14).coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT
                ).apply {
                    if (isStart) {
                        gravity = Gravity.TOP or Gravity.LEFT
                        leftMargin = -dp(7)
                    } else {
                        gravity = Gravity.TOP or Gravity.RIGHT
                        rightMargin = -dp(7)
                    }
                }
                addView(visibleTab, visibleTabParams)
                var downRawX = 0f
                var initialStartMs = clip.startMs
                var initialEndMs = clip.endMs
                var moved = false
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downRawX = event.rawX
                            initialStartMs = clip.startMs
                            initialEndMs = clip.endMs
                            moved = false
                            activeProjectHistorySnapshot = beginProjectHistoryGesture()
                            player?.playWhenReady = false
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            if (timelineSyncTestEnabled) android.util.Log.i(
                                "EditorTouchTest",
                                "VIDEO_EDGE_TOUCH action=down edge=${if (isStart) "start" else "end"} " +
                                    "clipIndex=$index rawX=${event.rawX} rawY=${event.rawY} " +
                                    "handleWidth=${view.width} handleHeight=${view.height} " +
                                    "clipStartMs=${clip.startMs} clipEndMs=${clip.endMs}"
                            )
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val delta = event.rawX - downRawX
                            if (kotlin.math.abs(delta) > android.view.ViewConfiguration.get(this@VideoEditorActivity).scaledTouchSlop) moved = true
                            val (minimumDeltaPx, maximumDeltaPx) = allowedDeltaPx(initialStartMs, initialEndMs)
                            // Keep the handle visible while the gesture crosses beyond the
                            // current cut edge to restore trimmed-away source footage.
                            // The committed time still uses the full raw pointer delta on ACTION_UP.
                            val visibleMinDelta = if (isStart) -handleWidth * 0.25f
                                else -(width - handleWidth).coerceAtLeast(0).toFloat()
                            val visibleMaxDelta = if (isStart) (width - handleWidth).coerceAtLeast(0).toFloat()
                                else handleWidth * 0.25f
                            val visualMin = maxOf(minimumDeltaPx, visibleMinDelta)
                            val visualMax = minOf(maximumDeltaPx, visibleMaxDelta)
                            view.translationX = delta.coerceIn(visualMin, maxOf(visualMin, visualMax))
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            // Some devices coalesce the last move into ACTION_UP. Classify
                            // the completed pointer displacement as a drag as well, or a
                            // valid short edge gesture can be mistaken for a tap.
                            val finalPointerDeltaPx = event.rawX - downRawX
                            if (!moved &&
                                kotlin.math.abs(finalPointerDeltaPx) >
                                android.view.ViewConfiguration.get(this@VideoEditorActivity).scaledTouchSlop
                            ) {
                                moved = true
                            }
                            val (minimumDeltaPx, maximumDeltaPx) = allowedDeltaPx(initialStartMs, initialEndMs)
                            val deltaPx = finalPointerDeltaPx.coerceIn(minimumDeltaPx, maximumDeltaPx)
                            val deltaMs = TimelineScaleMath.millisecondsForPixels(deltaPx, timelinePixelsPerSecond())
                            view.translationX = 0f
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            if (timelineSyncTestEnabled) android.util.Log.i(
                                "EditorTouchTest",
                                "VIDEO_EDGE_TOUCH action=up edge=${if (isStart) "start" else "end"} " +
                                    "clipIndex=$index moved=$moved deltaPx=$deltaPx deltaMs=$deltaMs " +
                                    "initialStartMs=$initialStartMs initialEndMs=$initialEndMs"
                            )
                            if (moved) {
                                val initial=TimelineVideoSegment(clip.timelineStartMs,initialStartMs,initialEndMs,clip.durationMs,clip.speed)
                                val sourceDeltaMs = ClipSpeedMath.sourceOffsetMs(kotlin.math.abs(deltaMs), clip.speed) *
                                    if (deltaMs < 0L) -1L else 1L
                                val updated=if(isStart && initial.timelineStartMs==0L)
                                    TimelineVideoMath.trimStartKeepingTimelinePosition(initial,sourceDeltaMs)
                                else if(isStart) TimelineVideoMath.trimStart(initial,sourceDeltaMs)
                                else TimelineVideoMath.trimEnd(initial,sourceDeltaMs)
                                if(updated!=initial){
                                    clip.startMs=updated.sourceStartMs;clip.endMs=updated.sourceEndMs
                                    // Trimming source footage must not move a clip already anchored at project time zero.
                                    clip.timelineStartMs=if(initial.timelineStartMs==0L) 0L else updated.timelineStartMs
                                    selectedClipIndex=index;finishTrimControlGesture()
                                    val after = selectedClip()
                                    if (timelineSyncTestEnabled && after != null) {
                                        val afterDurationMs = ClipSpeedMath.timelineDurationMs(
                                            after.endMs - after.startMs, after.speed
                                        )
                                        val laneStarts = clips.indices.joinToString(",") { clipIndex ->
                                            "$clipIndex:${clips[clipIndex].timelineStartMs}"
                                        }
                                        android.util.Log.i(
                                            "TimelineSyncTest",
                                            "VIDEO_CLIP_EDGE_TRIM edge=${if (isStart) "start" else "end"} " +
                                                "beforeTimelineStartMs=${initial.timelineStartMs} " +
                                                "beforeSourceStartMs=${initial.sourceStartMs} " +
                                                "beforeSourceEndMs=${initial.sourceEndMs} " +
                                                "beforeDurationMs=${initial.durationMs} " +
                                                "afterTimelineStartMs=${after.timelineStartMs} " +
                                                "afterSourceStartMs=${after.startMs} afterSourceEndMs=${after.endMs} " +
                                                "afterDurationMs=$afterDurationMs laneStarts=$laneStarts deltaPx=$deltaPx"
                                        )
                                    }
                                    status.text="Klip kesimi güncellendi."
                                }else activeProjectHistorySnapshot=null
                            } else {
                                activeProjectHistorySnapshot = null
                            }
                            view.performClick()
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            if (timelineSyncTestEnabled) android.util.Log.w(
                                "EditorTouchTest",
                                "VIDEO_EDGE_TOUCH action=cancel edge=${if (isStart) "start" else "end"} " +
                                    "clipIndex=$index rawX=${event.rawX} rawY=${event.rawY}"
                            )
                            view.translationX = 0f
                            activeProjectHistorySnapshot = null
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> true
                    }
                }
                setOnClickListener { /* The handle is primarily a drag control. */ }
            }
            visibleTab.post {
                if (!timelineSyncTestEnabled || visibleTab.width <= 0) return@post
                val clipLocation = IntArray(2)
                val gripLocation = IntArray(2)
                container.getLocationOnScreen(clipLocation)
                visibleTab.getLocationOnScreen(gripLocation)
                val boundaryPx = clipLocation[0] + if (isStart) 0 else container.width
                val gripCenterPx = gripLocation[0] + visibleTab.width / 2
                android.util.Log.i(
                    "EditorTouchTest",
                    "VIDEO_EDGE_GRIP_LAYOUT edge=${if (isStart) "start" else "end"} " +
                        "clipIndex=$index boundaryPx=$boundaryPx " +
                        "centerPx=$gripCenterPx offsetPx=${gripCenterPx - boundaryPx} " +
                        "gripWidthPx=${visibleTab.width} gripHeightPx=${visibleTab.height} stripHeightPx=$height"
                )
            }
            // The full transparent hit zone stays inside the clip bounds;
            // only the visible 10dp white tab straddles the measured clip edge.
            val handleParams = FrameLayout.LayoutParams(
                handleWidth, ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = if (isStart) Gravity.TOP or Gravity.LEFT else Gravity.TOP or Gravity.RIGHT
            }
            container.addView(handle, handleParams)
        }
        addTrimHandle(isStart = true)
        addTrimHandle(isStart = false)

        val durationBadge = TextView(this).apply {
            text = String.format(Locale.US, "%.1fs", durationMs / 1000.0)
            textSize = if (height <= dp(18)) 8f else 9f
            setTextColor(Color.WHITE)
            setPadding(dp(3), 0, dp(3), 0)
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(190, 8, 13, 20))
                cornerRadius = dp(3).toFloat()
            }
        }
        container.addView(durationBadge, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(if (height <= dp(18)) 12 else 14),
            Gravity.TOP or Gravity.START
        ).apply { leftMargin = dp(2); topMargin = dp(2) })
        return container
    }

    private fun timelineSequentialFilmstripDecoderFor(
        uri: Uri,
        firstTargetTimeMs: Long
    ): SequentialFilmstripFrameDecoder? {
        val workerId = Thread.currentThread().id
        val current = timelineSequentialFilmstripDecoders[workerId]
        if (current != null) {
            if (current.first == uri && !current.second.isInvalidated) return current.second
            timelineSequentialFilmstripDecoders.remove(workerId, current)
            runCatching { current.second.close() }
        }
        if (timelineSequentialFilmstripFailures[workerId] == uri) return null
        timelineSequentialFilmstripFailures.remove(workerId)
        return try {
            SequentialFilmstripFrameDecoder(this, uri, firstTargetTimeMs).also { decoder ->
                timelineSequentialFilmstripDecoders[workerId] = uri to decoder
                android.util.Log.i(
                    "TimelineThumbnail",
                    "TIMELINE_SEQUENTIAL_DECODER_OPEN uri=$uri decoder=" + decoder.decoderName +
                        " worker=$workerId firstTargetMs=$firstTargetTimeMs"
                )
            }
        } catch (error: Exception) {
            timelineSequentialFilmstripFailures[workerId] = uri
            android.util.Log.w(
                "TimelineThumbnail",
                "Sequential MediaCodec setup failed for $uri; using compatibility decoder",
                error
            )
            null
        }
    }

    private fun releaseTimelineSequentialFilmstripDecoder() {
        val workerId = Thread.currentThread().id
        timelineSequentialFilmstripDecoders.remove(workerId)?.second?.let { decoder ->
            runCatching { decoder.close() }
        }
        timelineSequentialFilmstripFailures.remove(workerId)
    }

    private fun timelineThumbnailRetrieverFor(uri: Uri, tag: String): MediaMetadataRetriever? {
        val threadId = Thread.currentThread().id
        val current = timelineThumbnailRetrievers[threadId]
        if (current != null && current.first == uri) return current.second
        if (current != null) {
            runCatching { current.second.release() }
            timelineThumbnailRetrievers.remove(threadId, current)
        }
        return try {
            MediaMetadataRetriever().also { retriever ->
                retriever.setDataSource(this, uri)
                timelineThumbnailRetrievers[threadId] = uri to retriever
            }
        } catch (error: Exception) {
            android.util.Log.w(tag, "Could not open thumbnail source $uri", error)
            null
        }
    }

    private fun releaseTimelineThumbnailRetriever() {
        val threadId = Thread.currentThread().id
        timelineThumbnailLastFrameTimesMs.remove(threadId)
        timelineThumbnailRetrievers.remove(threadId)?.second?.let { retriever ->
            runCatching { retriever.release() }
        }
    }

    private fun timelineThumbnailExtractorFor(uri: Uri): FrameExtractor? {
        val threadId = Thread.currentThread().id
        val current = timelineThumbnailExtractors[threadId]
        if (current != null && current.first == uri) return current.second
        if (current != null) {
            runCatching { current.second.close() }
            timelineThumbnailExtractors.remove(threadId, current)
        }
        return try {
            FrameExtractor.Builder(this, MediaItem.fromUri(uri))
                // Filmstrip cells are representative images, not frame-accurate preview.
            // Seeking to sync samples avoids decoding every inter-frame from the
            // previous keyframe for each separate thumbnail request.
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                .setEffects(listOf(Presentation.createForHeight(144)))
                .build()
                .also { timelineThumbnailExtractors[threadId] = uri to it }
        } catch (error: Exception) {
            android.util.Log.w("TimelineThumbnail", "Could not open Media3 thumbnail extractor for $uri", error)
            null
        }
    }

    private fun releaseTimelineThumbnailExtractor() {
        val threadId = Thread.currentThread().id
        timelineThumbnailExtractors.remove(threadId)?.second?.let { extractor ->
            runCatching { extractor.close() }
        }
    }

    private fun releasePreviewFrameExtractor() {
        val threadId = Thread.currentThread().id
        previewFrameExtractors.remove(threadId)?.third?.let { extractor ->
            runCatching { extractor.close() }
        }
    }

    private fun cancelPausedOverlayPreviewTask(overlayId: Long) {
        val task = pausedOverlayPreviewTasks.remove(overlayId) ?: return
        val wasRunning = task.isRunning()
        coverThumbnailExecutor.remove(task)
        task.cancelForSupersededRequest()
        if (timelineSyncTestEnabled) android.util.Log.i(
            "TimelineFrameSyncTest",
            "TIMELINE_OVERLAY_FRAME_SUPERSEDED overlayId=$overlayId running=$wasRunning"
        )
    }

    private fun hidePausedOverlayPreviewLayers() {
        if (::pausedOverlayPreviewContainer.isInitialized) {
            pausedOverlayPreviewContainer.visibility = View.GONE
        }
    }

    private fun pausedOverlayPreviewKey(overlay: OverlayClip, projectTimeMs: Long): String {
        if (overlay.isImage) return "image:" + overlay.uri
        val sourceTimeMs = (
            overlay.sourceStartMs + (projectTimeMs - overlay.timelineStartMs).coerceAtLeast(0L)
        ).coerceIn(0L, (overlay.sourceDurationMs - 1L).coerceAtLeast(0L))
        // Decode video overlays at a bounded preview cadence instead of requesting a
        // new decoder frame on every 50ms timeline synchronization tick.
        val frameBucketMs = if (
            timelineCompositionPlayer?.playWhenReady == true ||
            timelineCompositionPlayer?.isPlaying == true ||
            player?.isPlaying == true
        ) 100L else 1L
        val bucketedTimeMs = sourceTimeMs / frameBucketMs * frameBucketMs
        return "video:" + overlay.uri + "#" + bucketedTimeMs
    }

    private fun decodePausedOverlayPreviewFrame(
        overlay: OverlayClip,
        projectTimeMs: Long,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        if (overlay.isImage) {
            val bounds = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            runCatching {
                contentResolver.openInputStream(overlay.uri)?.use { input ->
                    android.graphics.BitmapFactory.decodeStream(input, null, bounds)
                }
            }
            if (Thread.currentThread().isInterrupted ||
                bounds.outWidth <= 0 || bounds.outHeight <= 0
            ) return null

            // Image logos/stills can be several thousand pixels across even though
            // the project canvas is much smaller. Decode one oversampled canvas-sized
            // bitmap instead of retaining the original camera/photo resolution.
            val sourceScale = minOf(
                1f,
                maxWidthPx.coerceAtLeast(1).toFloat() / bounds.outWidth,
                maxHeightPx.coerceAtLeast(1).toFloat() / bounds.outHeight
            )
            val targetWidth = (bounds.outWidth * sourceScale).toInt().coerceAtLeast(1)
            val targetHeight = (bounds.outHeight * sourceScale).toInt().coerceAtLeast(1)
            var sampleSize = 1
            while (
                bounds.outWidth / (sampleSize * 2) >= targetWidth &&
                bounds.outHeight / (sampleSize * 2) >= targetHeight
            ) {
                sampleSize *= 2
            }
            val decoded = runCatching {
                contentResolver.openInputStream(overlay.uri)?.use { input ->
                    android.graphics.BitmapFactory.decodeStream(
                        input,
                        null,
                        android.graphics.BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                    )
                }
            }.getOrNull()
            if (Thread.currentThread().isInterrupted) {
                decoded?.let { if (!it.isRecycled) it.recycle() }
                return null
            }
            return decoded
        }
        val sourceTimeMs = (
            overlay.sourceStartMs + (projectTimeMs - overlay.timelineStartMs).coerceAtLeast(0L)
        ).coerceIn(0L, (overlay.sourceDurationMs - 1L).coerceAtLeast(0L))
        val frameTimeUs = sourceTimeMs * 1_000L
        val retriever = timelineThumbnailRetrieverFor(overlay.uri, "TimelineOverlayPreview")
            ?: return null
        val scaled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching {
                retriever.getScaledFrameAtTime(
                    frameTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    maxWidthPx.coerceAtLeast(1),
                    maxHeightPx.coerceAtLeast(1)
                )
            }.getOrNull()
        } else {
            null
        }
        if (Thread.currentThread().isInterrupted) {
            scaled?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        if (scaled != null) return scaled
        val full = runCatching {
            retriever.getFrameAtTime(
                frameTimeUs,
                MediaMetadataRetriever.OPTION_CLOSEST
            )
        }.getOrNull()
        if (Thread.currentThread().isInterrupted) {
            full?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        return full
    }

    /**
     * Draws the exact paused frame as ordinary Android image layers. This avoids
     * depending on a CompositionPlayer/SurfaceView first-frame callback just to
     * make an editable overlay visible while playback is stopped.
     */
    private fun updatePausedOverlayPreviewLayers(projectTimeMs: Long) {
        if (!::pausedOverlayPreviewContainer.isInitialized || !::previewCanvas.isInitialized) return
        // These layer views remain visible during both paused editing and timeline
        // playback; only their frame/time is refreshed as the shared playhead moves.
        if (previewCanvas.width <= 0 || previewCanvas.height <= 0) {
            previewCanvas.post { updatePausedOverlayPreviewLayers(timelinePlayheadMs) }
            return
        }

        val active = overlayClips
            .filter { projectTimeMs >= it.timelineStartMs &&
                projectTimeMs < it.timelineStartMs + it.durationMs }
            .sortedBy { it.id }
        val activeIds = active.mapTo(mutableSetOf()) { it.id }
        (pausedOverlayPreviewViews.keys - activeIds).toList().forEach { id ->
            cancelPausedOverlayPreviewTask(id)
            pausedOverlayPreviewViews.remove(id)?.let(pausedOverlayPreviewContainer::removeView)
            pausedOverlayPreviewPendingKeys.remove(id)
            pausedOverlayPreviewBitmaps.remove(id)?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            pausedOverlayPreviewBitmapKeys.remove(id)
        }
        if (active.isEmpty()) {
            hidePausedOverlayPreviewLayers()
            return
        }
        pausedOverlayPreviewContainer.visibility = View.VISIBLE
        val (canvasWidth, canvasHeight) = overlayCanvasSize()

        active.forEach { overlay ->
            val aspect = overlay.aspectRatio.takeIf { it.isFinite() && it > 0f }
                ?.coerceIn(0.10f, 10f) ?: 1f
            val frameWidth = canvasWidth.toInt().coerceAtLeast(dp(12))
            val frameHeight = (canvasWidth / aspect).toInt().coerceAtLeast(dp(12))
            val imageView = pausedOverlayPreviewViews.getOrPut(overlay.id) {
                ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.TRANSPARENT)
                    isClickable = true
                    isFocusable = false
                    contentDescription = "Önizlemede bindirme katmanını seç"
                    setOnClickListener {
                        val layerId = tag as? Long ?: return@setOnClickListener
                        selectOverlay(layerId)
                    }
                    visibility = View.INVISIBLE
                }.also { view ->
                    pausedOverlayPreviewContainer.addView(
                        view,
                        FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER)
                    )
                }
            }
            val params = imageView.layoutParams as? FrameLayout.LayoutParams
                ?: FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER)
            if (params.width != frameWidth || params.height != frameHeight) {
                params.width = frameWidth
                params.height = frameHeight
                params.gravity = Gravity.CENTER
                imageView.layoutParams = params
            }
            imageView.tag = overlay.id
            val state = overlayStateAtTime(overlay, projectTimeMs)
            imageView.pivotX = frameWidth / 2f
            imageView.pivotY = frameHeight / 2f
            imageView.scaleX = state.scale
            imageView.scaleY = state.scale
            imageView.rotation = state.rotationDegrees
            imageView.translationX =
                PreviewCanvasMath.screenTranslationForFraction(state.xFraction, canvasWidth)
            imageView.translationY =
                PreviewCanvasMath.screenTranslationForFraction(state.yFraction, canvasHeight)
            imageView.alpha = state.opacity

            val desiredKey = pausedOverlayPreviewKey(overlay, projectTimeMs)
            val cachedBitmap = pausedOverlayPreviewBitmaps[overlay.id]
            if (cachedBitmap != null && !cachedBitmap.isRecycled &&
                pausedOverlayPreviewBitmapKeys[overlay.id] == desiredKey
            ) {
                cancelPausedOverlayPreviewTask(overlay.id)
                pausedOverlayPreviewPendingKeys.remove(overlay.id)
                if (imageView.drawable == null) imageView.setImageBitmap(cachedBitmap)
                imageView.visibility = View.VISIBLE
            } else {
                imageView.setImageDrawable(null)
                imageView.visibility = View.INVISIBLE
                if (pausedOverlayPreviewPendingKeys[overlay.id] != desiredKey) {
                    cancelPausedOverlayPreviewTask(overlay.id)
                    pausedOverlayPreviewPendingKeys[overlay.id] = desiredKey
                    val overlayId = overlay.id
                    val requestedTimeMs = projectTimeMs
                    // The still is shown inside the preview canvas, not exported from
                    // this bitmap. Decode at 2x the overlay's actual transformed size:
                    // a small corner logo should not trigger a full-canvas frame decode.
                    val decodeScale = (state.scale * 2f).coerceAtLeast(0.1f)
                    val decodeWidthPx = (frameWidth * decodeScale).toInt().coerceIn(1, 1440)
                    val decodeHeightPx = (frameHeight * decodeScale).toInt().coerceIn(1, 1440)
                    lateinit var task: TimelineThumbnailTask
                    task = TimelineThumbnailTask(
                        0L,
                        timelineThumbnailTaskSequence.incrementAndGet()
                    ) {
                        if (task.isCancelled()) return@TimelineThumbnailTask
                        val decoded = decodePausedOverlayPreviewFrame(
                            overlay,
                            requestedTimeMs,
                            decodeWidthPx,
                            decodeHeightPx
                        )
                        if (task.isCancelled()) {
                            decoded?.let { if (!it.isRecycled) it.recycle() }
                            return@TimelineThumbnailTask
                        }
                        runOnUiThread {
                            val ownsRequest = pausedOverlayPreviewTasks[overlayId] === task
                            if (ownsRequest) pausedOverlayPreviewTasks.remove(overlayId)
                            val stillActive = overlayClips.firstOrNull { it.id == overlayId }
                            val isStillCurrent = ownsRequest &&
                                stillActive != null &&
                                timelinePlayheadMs >= stillActive.timelineStartMs &&
                                timelinePlayheadMs < stillActive.timelineStartMs + stillActive.durationMs &&
                                pausedOverlayPreviewKey(stillActive, timelinePlayheadMs) == desiredKey &&
                                pausedOverlayPreviewPendingKeys[overlayId] == desiredKey
                            if (isStillCurrent && decoded != null && !decoded.isRecycled) {
                                pausedOverlayPreviewPendingKeys.remove(overlayId)
                                val previous = pausedOverlayPreviewBitmaps.put(overlayId, decoded)
                                pausedOverlayPreviewBitmapKeys[overlayId] = desiredKey
                                pausedOverlayPreviewViews[overlayId]?.let { view ->
                                    view.setImageBitmap(decoded)
                                    view.visibility = View.VISIBLE
                                }
                                if (previous != null && previous !== decoded && !previous.isRecycled) {
                                    previous.recycle()
                                }
                            } else {
                                if (pausedOverlayPreviewPendingKeys[overlayId] == desiredKey) {
                                    pausedOverlayPreviewPendingKeys.remove(overlayId)
                                }
                                decoded?.let { if (!it.isRecycled) it.recycle() }
                            }
                        }
                    }
                    pausedOverlayPreviewTasks[overlayId] = task
                    try {
                        // Overlay stills share the serialized secondary queue with
                        // filmstrip work and cannot occupy the reserved main-preview worker.
                        enqueueSecondaryThumbnailTask(task)
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        if (pausedOverlayPreviewTasks[overlayId] === task) {
                            pausedOverlayPreviewTasks.remove(overlayId)
                        }
                        if (pausedOverlayPreviewPendingKeys[overlayId] == desiredKey) {
                            pausedOverlayPreviewPendingKeys.remove(overlayId)
                        }
                    }
                }
            }
        }
    }

    private fun cancelPendingPreviewFrameRequest(reason: String) {
        pendingPreviewFrameDispatch?.let { dispatch ->
            timelineHandler.removeCallbacks(dispatch)
            pendingPreviewFrameDispatch = null
        }
        val task = pendingPreviewFrameTask
        if (task != null) {
            val wasRunning = task.isRunning()
            previewFrameExecutor.remove(task)
            // Removing from a ThreadPoolExecutor queue does not stop a decode that
            // already started. Interrupt the worker so obsolete requests can stop
            // before the next playhead frame is decoded.
            task.cancelForSupersededRequest()
            if (timelineSyncTestEnabled || timelineLifecycleDiagnosticsEnabled) {
                android.util.Log.i(
                    "TimelinePreviewFrame",
                    "TIMELINE_PREVIEW_TASK_SUPERSEDED reason=$reason running=$wasRunning " +
                        "queueDepth=${previewFrameExecutor.queue.size}"
                )
            }
        }
        pendingPreviewFrameTask = null
    }

    private fun hidePreviewFrameOverlay() {
        if (!::previewFrameOverlay.isInitialized) return
        previewFrameRequestGeneration.incrementAndGet()
        cancelPendingPreviewFrameRequest("hide")
        previewFrameOverlay.visibility = View.GONE
        previewFrameCacheKey = null
    }

    /** Cover the player immediately while a new playhead frame is being decoded. */
    private fun showPreviewFramePending(keepPreviousFrame: Boolean = false): Long {
        val requestId = previewFrameRequestGeneration.incrementAndGet()
        cancelPendingPreviewFrameRequest("superseded")
        if (!::previewFrameOverlay.isInitialized) return requestId
        // Pausing playback must not blank the last frame while a still is decoded.
        // The PlayerView already contains the last rendered video frame; if an overlay
        // is visible, keep that bitmap until the replacement is ready.
        if (keepPreviousFrame) return requestId
        previewFrameOverlay.setImageDrawable(null)
        previewFrameBitmap?.let { if (!it.isRecycled) it.recycle() }
        previewFrameBitmap = null
        previewFrameCacheKey = null
        previewFrameOverlay.setBackgroundColor(Color.BLACK)
        previewFrameOverlay.visibility = View.VISIBLE
        resetPreviewFrameTransform()
        return requestId
    }

    private fun resetPreviewFrameTransform() {
        if (!::previewFrameOverlay.isInitialized) return
        previewFrameOverlay.pivotX = previewFrameOverlay.width / 2f
        previewFrameOverlay.pivotY = previewFrameOverlay.height / 2f
        previewFrameOverlay.scaleX = 1f
        previewFrameOverlay.scaleY = 1f
        previewFrameOverlay.rotation = 0f
        previewFrameOverlay.translationX = 0f
        previewFrameOverlay.translationY = 0f
    }

    private fun applyPreviewFrameTransform(clip: Clip?) {
        if (!::previewFrameOverlay.isInitialized) return
        if (clip == null) {
            resetPreviewFrameTransform()
            return
        }
        normalizeClipTransform(clip)
        previewFrameOverlay.pivotX = previewFrameOverlay.width / 2f
        previewFrameOverlay.pivotY = previewFrameOverlay.height / 2f
        previewFrameOverlay.scaleX = clip.transformScale
        previewFrameOverlay.scaleY = clip.transformScale
        previewFrameOverlay.rotation = clip.transformRotationDegrees
        previewFrameOverlay.translationX = clip.transformTranslateX * previewFrameOverlay.width / 2f
        previewFrameOverlay.translationY = clip.transformTranslateY * previewFrameOverlay.height / 2f
    }

    /**
     * Decode a full-quality still for the exact project timestamp under the fixed
     * playhead. The cover stays black until that timestamp's own frame is ready;
     * no previous/nearby frame is shown as though it were current.
     */
    private fun previewFrameDecodeBounds(): Pair<Int, Int> {
        val width = if (::previewCanvas.isInitialized && previewCanvas.width > 0) {
            previewCanvas.width
        } else {
            previewFrameOverlay.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        }
        val height = if (::previewCanvas.isInitialized && previewCanvas.height > 0) {
            previewCanvas.height
        } else {
            previewFrameOverlay.height.takeIf { it > 0 }
                ?: (width / TimelineThumbnailMath.DEFAULT_SOURCE_ASPECT_RATIO).toInt().coerceAtLeast(1)
        }
        return TimelineThumbnailMath.previewDecodeBounds(width, height, oversample = 1.5f)
    }

    /**
     * Decode a still for the exact project timestamp under the fixed playhead.
     * Work is limited to the real canvas resolution and the last exact frame is
     * reused when layout/playback callbacks request the same timestamp again.
     */
    private fun requestPreviewFrameAt(
        projectTimeMs: Long,
        keepPreviousFrame: Boolean = false
    ) {
        if (!::previewFrameOverlay.isInitialized) return
        if (clips.isEmpty()) {
            hidePreviewFrameOverlay()
            return
        }
        val lastFrameMs = (totalOutputDurationMs() - 1L).coerceAtLeast(0L)
        val safeProjectTimeMs = projectTimeMs.coerceIn(0L, lastFrameMs)
        val activeIndex = activeClipIndexAt(safeProjectTimeMs)
        val clip = clips.getOrNull(activeIndex ?: -1)
        if (clip == null) {
            updatePausedOverlayPreviewLayers(safeProjectTimeMs)
            showPreviewFramePending(keepPreviousFrame)
            return // A timeline gap is intentionally rendered as black.
        }

        val segment = TimelineVideoSegment(
            clip.timelineStartMs,
            clip.startMs,
            clip.endMs,
            clip.durationMs,
            clip.speed
        )
        val sourceTimeMs = TimelineVideoMath.sourceTimeAtProjectTime(segment, safeProjectTimeMs)
            ?: run {
                showPreviewFramePending(keepPreviousFrame)
                return
            }
        val (decodeWidthPx, decodeHeightPx) = previewFrameDecodeBounds()
        val sourceKey = clip.uri.toString()
        if (awaitingInitialPreviewBootstrap &&
            !previewDecoderBootstrapSources.contains(sourceKey)
        ) {
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_PREVIEW_FRAME_DEFERRED reason=composition-not-ready sourceMs=$sourceTimeMs"
            )
            // Keep CompositionPlayer's prepared surface visible. The single delayed
            // READY callback below will issue the one cold bootstrap request.
            showPreviewFramePending(keepPreviousFrame = true)
            return
        }
        val exactFrameKey = "exact:${clip.uri}#${sourceTimeMs}@${decodeWidthPx}x${decodeHeightPx}"
        // A source is bootstrap-complete only after a still frame was actually
        // applied. A request that is cancelled after a cold decode must not consume
        // the one-time bootstrap marker.
        val requestKind = if (previewDecoderBootstrapSources.contains(sourceKey)) {
            "interactive"
        } else {
            "bootstrap"
        }

        // Some editor/layout callbacks issue the same pause/seek twice. Keep the
        // already-visible exact frame and invalidate any older queued request.
        if (previewFrameCacheKey == exactFrameKey &&
            previewFrameBitmap?.let { !it.isRecycled } == true
        ) {
            previewDecoderBootstrapSources.add(sourceKey)
            showPreviewFramePending(keepPreviousFrame = true)
            previewFrameOverlay.visibility = View.VISIBLE
            applyPreviewFrameTransform(clip)
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_PREVIEW_EXACT_CACHE_HIT projectMs=$safeProjectTimeMs sourceMs=$sourceTimeMs"
            )
            // STATE_READY can arrive after the exact still was decoded by the
            // single-clip preview. In that case this early cache return is the
            // bootstrap completion event; release thumbnails rather than leaving
            // them parked in the deferred deque until the next user interaction.
            return
        }

        val requestedAtUptimeMs = SystemClock.uptimeMillis()
        val requestId = showPreviewFramePending(keepPreviousFrame)
        // Show a nearby filmstrip frame immediately while the exact preview frame
        // is decoded. It is a temporary visual fallback, never reported as exact.
        val sourcePrefix = "${clip.uri}#"
        val nearestCached = timelineThumbnailCache.snapshot().entries.mapNotNull { entry ->
            if (!entry.key.startsWith(sourcePrefix)) return@mapNotNull null
            val cachedTimeMs = entry.key.removePrefix(sourcePrefix).toLongOrNull()
                ?: return@mapNotNull null
            val distanceMs = kotlin.math.abs(cachedTimeMs - sourceTimeMs)
            if (distanceMs > 500L || entry.value.isRecycled) return@mapNotNull null
            Triple(distanceMs, cachedTimeMs, entry.value)
        }.minByOrNull { it.first }
        val nearestCacheKey = nearestCached?.let { clip.uri.toString() + "#" + it.second }
        if (nearestCached != null && nearestCacheKey != previewFrameCacheKey) {
            val cachedCopy = runCatching { nearestCached.third.copy(Bitmap.Config.ARGB_8888, false) }
                .getOrNull()
            if (cachedCopy != null && !cachedCopy.isRecycled) {
                val previous = previewFrameBitmap
                previewFrameBitmap = cachedCopy
                previewFrameCacheKey = nearestCacheKey
                previewFrameOverlay.setImageBitmap(cachedCopy)
                previewFrameOverlay.setBackgroundColor(Color.BLACK)
                previewFrameOverlay.visibility = View.VISIBLE
                if (previous != null && previous !== cachedCopy && !previous.isRecycled) previous.recycle()
                applyPreviewFrameTransform(clip)
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineFrameSyncTest",
                    "TIMELINE_PREVIEW_CACHE_HIT requestedMs=$sourceTimeMs cachedMs=${nearestCached.second} distanceMs=${nearestCached.first}"
                )
            }
        }
        var enqueuedAtUptimeMs = requestedAtUptimeMs
        if (timelineSyncTestEnabled) android.util.Log.i(
            "TimelineFrameSyncTest",
            "TIMELINE_PREVIEW_FRAME_REQUEST projectMs=$safeProjectTimeMs sourceMs=$sourceTimeMs " +
                "requestId=$requestId requestedUptimeMs=$requestedAtUptimeMs requestKind=$requestKind " +
                "deferredMs=${if (keepPreviousFrame) previewScrubDebounceMs else 0L} " +
                "canvasPx=${if (::previewCanvas.isInitialized) "${previewCanvas.width}x${previewCanvas.height}" else "unknown"} " +
                "decodeTargetPx=${decodeWidthPx}x${decodeHeightPx} queueDepth=${previewFrameExecutor.queue.size}"
        )
        applyPreviewFrameTransform(clip)

        lateinit var task: TimelineThumbnailTask
        task = TimelineThumbnailTask(
            -1L,
            timelineThumbnailTaskSequence.incrementAndGet(),
            taskPriority = -1,
            onFinished = {
                // The preview worker has completed its non-interruptible MMR call.
                // Clear a stranded request if decoding failed before its UI callback,
                // then drain background work after the frame callback has had its turn.
                timelineHandler.post {
                    if (pendingPreviewFrameTask === task) pendingPreviewFrameTask = null
                }
            }
        ) {
            // The exact preview has now entered its reserved decoder worker. Start
            // at most one visible filmstrip decode beside it; never fan out all cold
            // MMR workers while this first exact frame is still being produced.
            if (task.isCancelled() || requestId != previewFrameRequestGeneration.get()) {
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineFrameSyncTest",
                    "TIMELINE_PREVIEW_FRAME_DISCARDED requestId=$requestId stage=before-decode"
                )
                return@TimelineThumbnailTask
            }
            val decodeStartedAtUptimeMs = SystemClock.uptimeMillis()
            val queueWaitMs = decodeStartedAtUptimeMs - enqueuedAtUptimeMs
            val decoded = decodeTimelinePreviewFrame(
                clip.uri, sourceTimeMs, decodeWidthPx, decodeHeightPx
            )
            val decodedAtUptimeMs = SystemClock.uptimeMillis()
            val decodeDurationMs = decodedAtUptimeMs - decodeStartedAtUptimeMs
            if (task.isCancelled() || requestId != previewFrameRequestGeneration.get()) {
                decoded?.let { if (!it.isRecycled) it.recycle() }
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineFrameSyncTest",
                    "TIMELINE_PREVIEW_FRAME_DISCARDED requestId=$requestId stage=after-decode " +
                        "queueWaitMs=$queueWaitMs decodeMs=$decodeDurationMs"
                )
                return@TimelineThumbnailTask
            }
            timelineHandler.postAtFrontOfQueue {
                val uiCallbackStartedAtUptimeMs = SystemClock.uptimeMillis()
                if (requestId != previewFrameRequestGeneration.get() || isFinishing || isDestroyed) {
                    decoded?.let { if (!it.isRecycled) it.recycle() }
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineFrameSyncTest",
                        "TIMELINE_PREVIEW_FRAME_DISCARDED requestId=$requestId stage=ui-dispatch " +
                            "queueWaitMs=$queueWaitMs decodeMs=$decodeDurationMs"
                    )
                    return@postAtFrontOfQueue
                }
                pendingPreviewFrameTask = null
                // Start the visible filmstrip queue immediately after the exact
                // playhead frame is applied. Do not wait for the decoder Runnable's
                // onFinished callback to make another main-loop round trip: that
                // extra handoff left the entire visible strip idle for several seconds
                // on API 35 even though the preview frame was already on screen.
                val uiDispatchWaitMs = uiCallbackStartedAtUptimeMs - decodedAtUptimeMs
                val uiApplyStartedAtUptimeMs = SystemClock.uptimeMillis()
                if (decoded != null && !decoded.isRecycled) {
                    val previous = previewFrameBitmap
                    previewFrameBitmap = decoded
                    previewFrameCacheKey = exactFrameKey
                    previewDecoderBootstrapSources.add(sourceKey)
                    previewFrameOverlay.setImageBitmap(decoded)
                    if (previous !== decoded && previous != null && !previous.isRecycled) previous.recycle()
                    previewFrameOverlay.setBackgroundColor(Color.BLACK)
                    previewFrameOverlay.visibility = View.VISIBLE
                    applyPreviewFrameTransform(clip)
                    if (timelineSyncTestEnabled) {
                        val uiApplyMs = SystemClock.uptimeMillis() - uiApplyStartedAtUptimeMs
                        val totalMs = SystemClock.uptimeMillis() - requestedAtUptimeMs
                        android.util.Log.i(
                            "TimelineFrameSyncTest",
                            "TIMELINE_PREVIEW_FRAME_READY projectMs=$safeProjectTimeMs sourceMs=$sourceTimeMs " +
                                "width=${decoded.width} height=${decoded.height} requestId=$requestId " +
                                "queueWaitMs=$queueWaitMs decodeMs=$decodeDurationMs " +
                                "uiDispatchWaitMs=$uiDispatchWaitMs uiApplyMs=$uiApplyMs totalMs=$totalMs " +
                                "requestKind=$requestKind"
                        )
                        if (keepPreviousFrame) android.util.Log.i(
                            "TimelineFrameSyncTest",
                            "TIMELINE_SCRUB_PREVIEW_FRAME_READY projectMs=$safeProjectTimeMs sourceMs=$sourceTimeMs"
                        )
                    }
                } else {
                    if (timelineSyncTestEnabled) android.util.Log.e(
                        "TimelineFrameSyncTest",
                        "TIMELINE_PREVIEW_FRAME_FAILED projectMs=$safeProjectTimeMs sourceMs=$sourceTimeMs " +
                            "requestId=$requestId queueWaitMs=$queueWaitMs decodeMs=$decodeDurationMs " +
                            "uiDispatchWaitMs=$uiDispatchWaitMs requestKind=$requestKind"
                    )
                    if (!keepPreviousFrame) {
                        previewFrameOverlay.setImageDrawable(null)
                        previewFrameOverlay.setBackgroundColor(Color.BLACK)
                        previewFrameOverlay.visibility = View.VISIBLE
                    }
                }
            }
        }
        pendingPreviewFrameTask = task
        // The exact base-frame request now owns the reserved decoder lane. Secondary
        // thumbnails may be queued again, but dispatch waits until this task completes.
        // Overlay decoders use the same secondary still lane as filmstrip and
        // cover frames. Queue them only after the exact base-frame request owns
        // the interactive decoder slot.
        updatePausedOverlayPreviewLayers(safeProjectTimeMs)
        lateinit var dispatchPreviewTask: Runnable
        dispatchPreviewTask = Runnable {
            if (pendingPreviewFrameDispatch === dispatchPreviewTask) {
                pendingPreviewFrameDispatch = null
            }
            if (task.isCancelled() || requestId != previewFrameRequestGeneration.get()) {
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineFrameSyncTest",
                    "TIMELINE_PREVIEW_FRAME_DISCARDED requestId=$requestId stage=before-enqueue"
                )
                return@Runnable
            }
            enqueuedAtUptimeMs = SystemClock.uptimeMillis()
            try {
                previewFrameExecutor.execute(task)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                if (pendingPreviewFrameTask === task) pendingPreviewFrameTask = null
            }
        }
        pendingPreviewFrameDispatch = dispatchPreviewTask
        if (keepPreviousFrame) {
            timelineHandler.postDelayed(dispatchPreviewTask, previewScrubDebounceMs)
        } else {
            // Do not start the decoder inline while the caller is still rebuilding
            // timeline views on the main thread. Let the current UI transaction
            // finish first, then enqueue the frame from the front of the UI queue.
            // Otherwise decoding can finish while refreshTimelineTracks() is still
            // monopolizing the main thread and the visible-frame callback waits >1s.
            timelineHandler.postAtFrontOfQueue(dispatchPreviewTask)
        }
    }

    /** Uses the same source URI and project-to-source timestamp mapping as the filmstrip. */
    private fun decodeTimelinePreviewFrame(
        uri: Uri,
        timeMs: Long,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        val frameTimeUs = timeMs.coerceAtLeast(0L) * 1_000L
        val retriever = timelineThumbnailRetrieverFor(uri, "TimelinePreviewFrame")
        val sourceDimensions = timelineVideoFrameDimensions.computeIfAbsent(uri.toString()) {
            val sourceWidth = retriever?.let { active ->
                runCatching {
                    active.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                }.getOrNull()
            } ?: maxWidthPx
            val sourceHeight = retriever?.let { active ->
                runCatching {
                    active.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                }.getOrNull()
            } ?: maxHeightPx
            val rotation = retriever?.let { active ->
                runCatching {
                    active.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                }.getOrNull()
            } ?: 0
            if (((rotation % 360) + 360) % 180 == 90) {
                sourceHeight.coerceAtLeast(1) to sourceWidth.coerceAtLeast(1)
            } else {
                sourceWidth.coerceAtLeast(1) to sourceHeight.coerceAtLeast(1)
            }
        }
        val decodeWidthPx = minOf(maxWidthPx.coerceAtLeast(1), sourceDimensions.first)
        val decodeHeightPx = minOf(maxHeightPx.coerceAtLeast(1), sourceDimensions.second)

        // Media3 FrameExtractor's exact-seek path can remain pending for several
        // seconds on API 35 even after its caller is interrupted. It then blocks the
        // single reserved preview lane and makes the newest playhead frame stale.
        // The platform retriever is already open for metadata on this worker; use
        // its closest-frame decode first and reserve Media3 for genuine MMR failures.
        if (Thread.currentThread().isInterrupted) return null
        // The first frame is a sync sample by definition. Asking MMR for the
        // closest arbitrary frame at t=0 needlessly enters its slower seek path on
        // cold codec startup; use the sync-sample path for this exact boundary only.
        // All non-zero playhead positions retain closest-frame accuracy.
        val frameOption = if (timeMs <= 0L) {
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        } else {
            MediaMetadataRetriever.OPTION_CLOSEST
        }
        val platformStartedAt = SystemClock.uptimeMillis()
        val platformFrame = retriever?.let { active ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching {
                    active.getScaledFrameAtTime(
                        frameTimeUs,
                        frameOption,
                        decodeWidthPx,
                        decodeHeightPx
                    )
                }.getOrNull()
            } else {
                runCatching {
                    active.getFrameAtTime(frameTimeUs, frameOption)
                }.getOrNull()
            }
        }
        if (Thread.currentThread().isInterrupted) {
            platformFrame?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        if (platformFrame != null) {
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_PREVIEW_DECODER decoder=platform-mmr-primary " +
                    "decodeMs=${SystemClock.uptimeMillis() - platformStartedAt} " +
                    "bitmap=${platformFrame.width}x${platformFrame.height}"
            )
            return fitPreviewFrameToBounds(platformFrame, decodeWidthPx, decodeHeightPx)
        }

        // Compatibility fallback only: cap the Media3 wait so a source that MMR
        // cannot decode cannot monopolize the single latest-frame worker.
        val threadId = Thread.currentThread().id
        var extractor = previewFrameExtractors[threadId]
        if (extractor == null || extractor.first != uri || extractor.second != decodeHeightPx) {
            extractor?.let { runCatching { it.third.close() } }
            previewFrameExtractors.remove(threadId)
            extractor = runCatching {
                Triple(
                    uri,
                    decodeHeightPx,
                    FrameExtractor.Builder(this, MediaItem.fromUri(uri))
                        .setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                        .setEffects(listOf(Presentation.createForHeight(decodeHeightPx)))
                        .build()
                )
            }.onFailure { error ->
                android.util.Log.w("TimelinePreviewFrame", "Could not create reusable Media3 preview fallback", error)
            }.getOrNull()
            if (extractor != null) previewFrameExtractors[threadId] = extractor
        }
        var frameFuture: java.util.concurrent.Future<FrameExtractor.Frame>? = null
        val media3StartedAt = SystemClock.uptimeMillis()
        val media3Frame = try {
            val activeExtractor = extractor?.third ?: throw IllegalStateException("Preview extractor unavailable")
            activeExtractor.getFrame(timeMs.coerceAtLeast(0L)).also { frameFuture = it }
                .get(800L, TimeUnit.MILLISECONDS).bitmap
        } catch (interrupted: InterruptedException) {
            frameFuture?.cancel(true)
            Thread.currentThread().interrupt()
            return null
        } catch (error: Exception) {
            frameFuture?.cancel(true)
            android.util.Log.w(
                "TimelinePreviewFrame",
                "Media3 preview fallback failed at ${timeMs}ms after ${SystemClock.uptimeMillis() - media3StartedAt}ms",
                error
            )
            null
        }
        if (Thread.currentThread().isInterrupted) {
            media3Frame?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        if (media3Frame != null && timelineSyncTestEnabled) android.util.Log.i(
            "TimelineFrameSyncTest",
            "TIMELINE_PREVIEW_DECODER decoder=media3-exact-fallback " +
                "decodeMs=${SystemClock.uptimeMillis() - media3StartedAt} " +
                "bitmap=${media3Frame.width}x${media3Frame.height}"
        )
        return media3Frame?.let { fitPreviewFrameToBounds(it, decodeWidthPx, decodeHeightPx) }
    }

    private fun fitPreviewFrameToBounds(
        original: Bitmap,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap {
        if (original.isRecycled) return original
        val (targetWidth, targetHeight) = TimelineThumbnailMath.fitDimensions(
            original.width, original.height, maxWidthPx, maxHeightPx
        )
        if (targetWidth == original.width && targetHeight == original.height) return original
        val scaled = Bitmap.createScaledBitmap(original, targetWidth, targetHeight, true)
        if (scaled !== original && !original.isRecycled) original.recycle()
        return scaled
    }

    /** Reads the authoritative source dimensions once per source URI, before downscaling. */
    private fun readTimelineSourceAspectRatioFromMetadata(uri: Uri): Float? {
        val sourceKey = uri.toString()
        timelineVideoAspectRatios[sourceKey]?.let { return it }

        val startedAtUptimeMs = SystemClock.uptimeMillis()
        val loadedByThisCall = java.util.concurrent.atomic.AtomicBoolean(false)
        val cachedValue = timelineVideoAspectRatioMetadataCache.computeIfAbsent(sourceKey) {
            loadedByThisCall.set(true)
            val retriever = timelineThumbnailRetrieverFor(uri, "TimelineThumbnailMetadata")
            val ratio = retriever?.let { activeRetriever ->
                runCatching {
                    val sourceWidth = activeRetriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                    )?.toIntOrNull() ?: return@runCatching null
                    val sourceHeight = activeRetriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                    )?.toIntOrNull() ?: return@runCatching null
                    val rotationDegrees = activeRetriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                    )?.toIntOrNull() ?: 0
                    TimelineThumbnailMath.sourceAspectRatio(sourceWidth, sourceHeight, rotationDegrees)
                }.getOrNull()
            }
            ratio ?: 0f
        }

        val result = timelineVideoAspectRatios[sourceKey] ?: cachedValue.takeIf { it > 0f }
        if (timelineSyncTestEnabled || timelineLifecycleDiagnosticsEnabled) {
            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_METADATA_ASPECT source=$sourceKey cacheHit=${!loadedByThisCall.get()} " +
                    "durationMs=${SystemClock.uptimeMillis() - startedAtUptimeMs} ratio=${result ?: "unavailable"}"
            )
        }
        result?.let { timelineVideoAspectRatios.putIfAbsent(sourceKey, it) }
        return timelineVideoAspectRatios[sourceKey] ?: result
    }

    private fun timelineThumbnailFingerprint(bitmap: Bitmap): Long {
        // A small, deterministic color grid is sufficient to recognize the exact
        // same decoded sync frame without retaining additional bitmap allocations.
        val sampleSide = 8
        val prime = 1_099_511_628_211L
        var hash = -3_750_764_393_456_079_579L
        hash = (hash xor bitmap.width.toLong()) * prime
        hash = (hash xor bitmap.height.toLong()) * prime
        for (sampleY in 0 until sampleSide) {
            val y = if (bitmap.height <= 1) 0 else {
                sampleY * (bitmap.height - 1) / (sampleSide - 1)
            }
            for (sampleX in 0 until sampleSide) {
                val x = if (bitmap.width <= 1) 0 else {
                    sampleX * (bitmap.width - 1) / (sampleSide - 1)
                }
                hash = (hash xor (bitmap.getPixel(x, y).toLong() and 0xffffffffL)) * prime
            }
        }
        return hash
    }

    private fun rememberTimelineSyncFrameFingerprint(
        sourceKey: String,
        timestampMs: Long,
        fingerprint: Long,
        maxNeighborDistanceMs: Long
    ): Long? {
        val samples = timelineThumbnailSyncFrameFingerprints.computeIfAbsent(sourceKey) {
            java.util.LinkedHashMap<Long, Long>()
        }
        synchronized(samples) {
            val previous = samples.entries.map { it.key to it.value }
            val duplicateTimeMs = TimelineThumbnailMath.nearbyDuplicateSyncFrameTimeMs(
                requestedTimeMs = timestampMs,
                fingerprint = fingerprint,
                previousSamples = previous,
                maxDistanceMs = maxNeighborDistanceMs
            )
            samples[timestampMs] = fingerprint
            while (samples.size > 256) {
                val iterator = samples.entries.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                } else {
                    break
                }
            }
            return duplicateTimeMs
        }
    }

    private fun decodeTimelineFrame(
        uri: Uri,
        timeMs: Long,
        maxWidthPx: Int,
        maxHeightPx: Int,
        cellWindowMs: Long,
        priorityDistanceMs: Long
    ): Bitmap? {
        val requestedTimeMs = timeMs.coerceAtLeast(0L)
        // All frame extraction, including sync probes, enters the same dedicated
        // decoder. Metadata/disk preparation remains parallel on thumbnail workers.
        val task = TimelineThumbnailDecodeTask(
            requestedTimeMs = requestedTimeMs,
            priorityDistanceMs = priorityDistanceMs.coerceAtLeast(0L),
            sequence = timelineThumbnailTaskSequence.incrementAndGet(),
            sourceUriKey = uri.toString()
        ) {
            decodeTimelineFrameOnDecoderThread(
                uri, requestedTimeMs, maxWidthPx, maxHeightPx, cellWindowMs
            )
        }
        return try {
            timelineFrameDecoderExecutor.execute(task)
            task.get()
        } catch (interrupted: InterruptedException) {
            task.cancel(true)
            timelineFrameDecoderExecutor.remove(task)
            Thread.currentThread().interrupt()
            null
        } catch (cancelled: java.util.concurrent.CancellationException) {
            null
        } catch (error: Exception) {
            task.cancel(true)
            timelineFrameDecoderExecutor.remove(task)
            android.util.Log.w(
                "TimelineThumbnail",
                "Queued frame extraction failed for $uri at ${requestedTimeMs}ms",
                error
            )
            null
        }
    }

    /**
     * Resolve an exact filmstrip frame by its decoded frame index when the source
     * exposes duration/frame-count metadata. This avoids an additional timestamp
     * seek after a duplicate sync-frame probe. Keep the full-resolution indexed
     * path bounded; larger sources retain the scaled timestamp decoder.
     */
    private fun decodeTimelineFrameOnDecoderThread(
        uri: Uri,
        requestedTimeMs: Long,
        maxWidthPx: Int,
        maxHeightPx: Int,
        cellWindowMs: Long
    ): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        val workerId = Thread.currentThread().id
        val frameTimeUs = requestedTimeMs.coerceAtLeast(0L) * 1_000L

        // Primary path: preserve the decoder position across ascending filmstrip
        // timestamps. Intermediate frames are discarded by MediaCodec before any
        // Bitmap is allocated; only each requested cell becomes an app thumbnail.
        val sequentialDecoder = timelineSequentialFilmstripDecoderFor(uri, requestedTimeMs)
        if (sequentialDecoder != null) {
            val sequentialStartedAt = SystemClock.uptimeMillis()
            try {
                val decoded = sequentialDecoder.decodeAtOrAfter(
                    requestedTimeMs,
                    maxWidthPx.coerceAtLeast(1),
                    maxHeightPx.coerceAtLeast(1),
                    TimelineThumbnailMath.sequentialDecodeGapLimitMs(cellWindowMs)
                )
                if (decoded != null && !Thread.currentThread().isInterrupted) {
                    timelineThumbnailLastFrameTimesMs[workerId] = decoded.presentationTimeMs
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineFrameSyncTest",
                        "TIMELINE_THUMBNAIL_DECODED requestedMs=$requestedTimeMs " +
                            "actualFrameMs=${decoded.presentationTimeMs} " +
                            "decoder=media-codec-sequential worker=$workerId " +
                            "decodeMs=${SystemClock.uptimeMillis() - sequentialStartedAt}"
                    )
                    return decoded.bitmap
                }
                decoded?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            } catch (error: Exception) {
                if (Thread.currentThread().isInterrupted) return null
                sequentialDecoder.markInvalidated()
                timelineSequentialFilmstripDecoders.remove(workerId)?.second?.let { decoder ->
                    runCatching { decoder.close() }
                }
                timelineSequentialFilmstripFailures[workerId] = uri
                android.util.Log.w(
                    "TimelineThumbnail",
                    "Sequential MediaCodec decode failed for $uri at " +
                        requestedTimeMs + "ms; using compatibility decoder",
                    error
                )
            }
        }

        if (Thread.currentThread().isInterrupted) return null
        val retriever = timelineThumbnailRetrieverFor(uri, "TimelineThumbnail")
            ?: return null

        // Decode each filmstrip cell once. The former sync-frame fingerprint
        // probe decoded a second frame whenever adjacent cells shared a GOP
        // anchor, doubling codec work exactly on the slowest visible cells.
        // OPTION_CLOSEST gives each cell its own requested presentation time.
        val startedAt = SystemClock.uptimeMillis()
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching {
                retriever.getScaledFrameAtTime(
                    frameTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    maxWidthPx.coerceAtLeast(1),
                    maxHeightPx.coerceAtLeast(1)
                )
            }.getOrNull()
        } else {
            runCatching {
                retriever.getFrameAtTime(
                    frameTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                )
            }.getOrNull()
        }

        if (Thread.currentThread().isInterrupted) {
            frame?.let { if (!it.isRecycled) it.recycle() }
            return null
        }
        if (frame != null && !frame.isRecycled) {
            timelineThumbnailLastFrameTimesMs[workerId] = requestedTimeMs
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_THUMBNAIL_DECODED requestedMs=$requestedTimeMs " +
                    "decoder=platform-mmr-single-pass worker=$workerId " +
                    "decodeMs=${SystemClock.uptimeMillis() - startedAt} " +
                    "path=scaled-closest bitmap=${frame.width}x${frame.height}"
            )
            return frame
        }

        if (Thread.currentThread().isInterrupted) return null

        // Unsupported formats retain the existing Media3 compatibility path.
        val extractor = timelineThumbnailExtractorFor(uri) ?: return null
        var frameFuture: java.util.concurrent.Future<FrameExtractor.Frame>? = null
        return try {
            val fallbackStartedAt = SystemClock.uptimeMillis()
            val future = extractor.getFrame(requestedTimeMs.coerceAtLeast(0L))
            frameFuture = future
            val decoded = future.get(2_500L, TimeUnit.MILLISECONDS)
            if (Thread.currentThread().isInterrupted) {
                if (!decoded.bitmap.isRecycled) decoded.bitmap.recycle()
                return null
            }
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_THUMBNAIL_DECODED requestedMs=$requestedTimeMs " +
                    "actualFrameMs=${decoded.presentationTimeMs} decoder=media3-fallback " +
                    "worker=$workerId decodeMs=${SystemClock.uptimeMillis() - fallbackStartedAt}"
            )
            decoded.bitmap
        } catch (error: Exception) {
            frameFuture?.cancel(true)
            android.util.Log.w(
                "TimelineThumbnail",
                "Media3 fallback frame extraction failed for $uri at ${requestedTimeMs}ms",
                error
            )
            null
        }
    }
    private fun requestTimelinePoster(uri: Uri) {
        val cacheKey = uri.toString()
        val sourceGeneration = timelineThumbnailSourceGeneration(uri)
        val cached = timelinePosterCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) return
        if (pendingTimelinePosterGenerations[cacheKey] == sourceGeneration) return
        pendingTimelinePosterGenerations[cacheKey] = sourceGeneration
        pendingTimelinePosterLoads.add(cacheKey)

        lateinit var task: TimelineThumbnailTask
        task = TimelineThumbnailTask(
            -3L,
            timelineThumbnailTaskSequence.incrementAndGet(),
            sourceUriKey = cacheKey,
            sourceGeneration = sourceGeneration,
            onFinished = { pendingTimelinePosterTasks.remove(cacheKey, task) }
        ) {
            val poster = runCatching { decodeTimelinePoster(uri) }.getOrNull()
            if (task.isCancelled() || sourceGeneration != timelineThumbnailSourceGeneration(uri)) {
                poster?.let { if (!it.isRecycled) it.recycle() }
                return@TimelineThumbnailTask
            }
            runOnUiThread {
                val ownsPending = pendingTimelinePosterGenerations[cacheKey] == sourceGeneration
                if (ownsPending) {
                    pendingTimelinePosterGenerations.remove(cacheKey)
                    pendingTimelinePosterLoads.remove(cacheKey)
                }
                if (task.isCancelled() ||
                    sourceGeneration != timelineThumbnailSourceGeneration(uri)
                ) {
                    poster?.let { if (!it.isRecycled) it.recycle() }
                    if (ownsPending) pendingTimelinePosterTargets.remove(cacheKey)
                    return@runOnUiThread
                }
                if (isFinishing || isDestroyed) {
                    poster?.let { if (!it.isRecycled) it.recycle() }
                    pendingTimelinePosterTargets.remove(cacheKey)
                    return@runOnUiThread
                }
                if (poster == null || poster.isRecycled) {
                    pendingTimelinePosterTargets.remove(cacheKey)
                    android.util.Log.w("TimelineThumbnail", "Temporary poster unavailable for $cacheKey")
                    return@runOnUiThread
                }
                timelinePosterCache.put(cacheKey, poster)
                pendingTimelinePosterTargets.remove(cacheKey).orEmpty().forEach { reference ->
                    val target = reference.get() ?: return@forEach
                    val targetKey = target.tag?.toString() ?: return@forEach
                    if (targetKey.startsWith("$cacheKey#") && target.drawable == null) {
                        target.setImageBitmap(poster)
                        target.contentDescription = "Klip kapak karesi (geçici)"
                    }
                }
            }
        }
        pendingTimelinePosterTasks[cacheKey] = task
        try {
            // Poster is only a temporary placeholder. Run it on the serialized
            // background still queue so it cannot create another concurrent decoder
            // beside the filmstrip; the exact playhead decoder remains independent.
            enqueueSecondaryThumbnailTask(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pendingTimelinePosterTasks.remove(cacheKey, task)
            if (pendingTimelinePosterGenerations[cacheKey] == sourceGeneration) {
                pendingTimelinePosterGenerations.remove(cacheKey)
                pendingTimelinePosterLoads.remove(cacheKey)
            }
        }
    }

    private fun decodeTimelinePoster(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val providerPoster = runCatching {
                contentResolver.loadThumbnail(
                    uri,
                    android.util.Size(dp(162), dp(96)),
                    CancellationSignal()
                )
            }.getOrNull()
            if (providerPoster != null) return providerPoster
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    dp(162).coerceAtLeast(1),
                    dp(288).coerceAtLeast(1)
                )
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (error: Exception) {
            android.util.Log.w("TimelineThumbnail", "Temporary poster decode failed for $uri", error)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun timelineThumbnailGridDiskSourceKey(uri: Uri): String =
        timelineThumbnailDiskSourceKey(uri) + "|grid-v1"

    /**
     * Starts one source-level grid job after the timeline has been laid out.
     * The source-wide job is shared by every clip cell for the same URI.
     */
    private fun scheduleTimelineFrameGridsForCurrentClips() {
        if (clips.isEmpty() || isFinishing || isDestroyed) return
        val schedule = Runnable {
            if (clips.isEmpty() || isFinishing || isDestroyed) return@Runnable
            val viewportWidth = if (::timelineSharedScrollView.isInitialized) {
                timelineSharedScrollView.width.takeIf { it > 0 }
                    ?: resources.displayMetrics.widthPixels
            } else {
                resources.displayMetrics.widthPixels
            }
            val visibleSpanMs = (
                viewportWidth.toDouble() /
                    timelinePixelsPerSecond().coerceAtLeast(1f).toDouble() * 1_000.0
            ).toLong().coerceAtLeast(500L)
            val visibleProjectStart = (timelinePlayheadMs - visibleSpanMs / 2L).coerceAtLeast(0L)
            val visibleProjectEnd = visibleProjectStart + visibleSpanMs

            clips.toList().forEach { clip ->
                val segment = TimelineVideoSegment(
                    clip.timelineStartMs, clip.startMs, clip.endMs, clip.durationMs, clip.speed
                )
                val clipDurationOnTimeline = ClipSpeedMath.timelineDurationMs(
                    (clip.endMs - clip.startMs).coerceAtLeast(0L), clip.speed
                )
                val clipProjectEnd = clip.timelineStartMs + clipDurationOnTimeline
                val overlapStart = maxOf(clip.timelineStartMs, visibleProjectStart)
                val overlapEnd = minOf(clipProjectEnd, visibleProjectEnd)
                val anchorStart = when {
                    overlapEnd > overlapStart -> overlapStart
                    clipProjectEnd <= visibleProjectStart ->
                        (clipProjectEnd - 1L).coerceAtLeast(clip.timelineStartMs)
                    else -> clip.timelineStartMs
                }
                val anchorEnd = if (overlapEnd > overlapStart) overlapEnd else anchorStart
                val visibleSourceStart = TimelineVideoMath.sourceTimeAtProjectTime(
                    segment, anchorStart
                ) ?: clip.startMs
                val visibleSourceEnd = TimelineVideoMath.sourceTimeAtProjectTime(
                    segment, anchorEnd
                ) ?: visibleSourceStart
                ensureTimelineFrameGrid(
                    clip.uri, clip.durationMs, visibleSourceStart, visibleSourceEnd
                )
            }
        }
        if (::timelineSharedScrollView.isInitialized) timelineSharedScrollView.post(schedule)
        else timelineHandler.post(schedule)
    }

    private fun ensureTimelineFrameGrid(
        uri: Uri,
        durationMs: Long,
        visibleStartMs: Long,
        visibleEndMs: Long
    ) {
        if (durationMs <= 0L || isFinishing || isDestroyed) return
        val sourceKey = uri.toString()
        if (completedTimelineFrameGridSources.contains(sourceKey)) return
        val existing = timelineFrameGridStates[sourceKey]
        if (existing != null && existing.sourceGeneration == timelineThumbnailSourceGeneration(uri)) return

        val frames = TimelineFrameGridPlanner.orderedFrames(durationMs, visibleStartMs, visibleEndMs)
        if (frames.isEmpty()) return
        val aspectRatio = timelineVideoAspectRatio(uri)
        val stripHeightPx = dp(TimelineThumbnailMath.THUMBNAIL_STRIP_HEIGHT_DP).coerceAtLeast(1)
        val stripWidthPx = dp(TimelineThumbnailMath.thumbnailCellWidthPx(stripHeightPx, aspectRatio))
            .coerceAtLeast(1)
        val decodeBounds = TimelineThumbnailMath.decodeBounds(
            stripWidthPx,
            stripHeightPx,
            aspectRatio,
            TimelineThumbnailMath.FILMSTRIP_DECODE_SCALE
        )
        val state = TimelineGridGenerationState(
            uri = uri,
            sourceKey = sourceKey,
            sourceGeneration = timelineThumbnailSourceGeneration(uri),
            durationMs = durationMs,
            frames = frames,
            decodeWidthPx = decodeBounds.first,
            decodeHeightPx = decodeBounds.second,
            startedAtUptimeMs = SystemClock.uptimeMillis()
        )
        if (timelineFrameGridStates.putIfAbsent(sourceKey, state) != null) return
        android.util.Log.i(
            "TimelineThumbnail",
            "TIMELINE_GRID_GENERATION_QUEUED uri=" + uri +
                " durationMs=" + durationMs +
                " frameCount=" + frames.size +
                " visibleStartMs=" + visibleStartMs +
                " visibleEndMs=" + visibleEndMs +
                " firstStageMs=4000"
        )
        enqueueNextTimelineGridFrame(state)
    }

    private fun markTimelineGridReady(sourceKey: String, state: TimelineGridGenerationState) {
        completedTimelineFrameGridSources.add(sourceKey)
        pendingTimelineGridTargets[sourceKey]?.forEach { target ->
            if (target.sourceGeneration == state.sourceGeneration) target.gridReady = true
        }
        timelineHandler.post { scheduleTimelineGridIdleExactPass() }
    }

    private fun enqueueNextTimelineGridFrame(state: TimelineGridGenerationState) {
        if (timelineFrameGridStates[state.sourceKey] !== state ||
            state.sourceGeneration != timelineThumbnailSourceGeneration(state.uri) ||
            isFinishing || isDestroyed
        ) return

        if (state.nextIndex >= state.frames.size) {
            val diskKey = state.diskSourceKey ?: timelineThumbnailGridDiskSourceKey(state.uri)
            state.diskSourceKey = diskKey
            // A grid is reusable after process restart only if every planned
            // timestamp was successfully read or decoded and persisted. Keep the
            // marker absent after partial failures so a later session retries them.
            val markerWritten = state.failedFrames == 0 &&
                timelineThumbnailDiskCache.markGridComplete(diskKey)
            timelineFrameGridStates.remove(state.sourceKey, state)
            markTimelineGridReady(state.sourceKey, state)
            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_GRID_GENERATION_COMPLETE uri=" + state.uri +
                    " durationMs=" + state.durationMs +
                    " frames=" + state.frames.size +
                    " persisted=" + state.persistedFrames +
                    " failed=" + state.failedFrames +
                    " elapsedMs=" + (SystemClock.uptimeMillis() - state.startedAtUptimeMs) +
                    " marker=" + markerWritten
            )
            return
        }

        val frameRequest = state.frames[state.nextIndex++]
        val timestampMs = frameRequest.timestampMs
        val queuedAtUptimeMs = SystemClock.uptimeMillis()
        lateinit var task: TimelineThumbnailTask
        task = TimelineThumbnailTask(
            kotlin.math.abs(timestampMs - timelinePlayheadMs),
            timelineThumbnailTaskSequence.incrementAndGet(),
            sourceUriKey = state.sourceKey,
            sourceGeneration = state.sourceGeneration,
            onFinished = { untrackTimelineThumbnailTask(state.sourceKey, task) }
        ) {
            if (Thread.currentThread().isInterrupted ||
                timelineFrameGridStates[state.sourceKey] !== state ||
                state.sourceGeneration != timelineThumbnailSourceGeneration(state.uri)
            ) return@TimelineThumbnailTask

            val diskKey = state.diskSourceKey ?: timelineThumbnailGridDiskSourceKey(state.uri).also {
                state.diskSourceKey = it
            }
            if (state.nextIndex == 1 && timelineThumbnailDiskCache.isGridComplete(diskKey)) {
                timelineFrameGridStates.remove(state.sourceKey, state)
                markTimelineGridReady(state.sourceKey, state)
                android.util.Log.i(
                    "TimelineThumbnail",
                    "TIMELINE_GRID_DISK_RESTORED uri=" + state.uri +
                        " durationMs=" + state.durationMs +
                        " elapsedMs=" + (SystemClock.uptimeMillis() - state.startedAtUptimeMs)
                )
                return@TimelineThumbnailTask
            }

            val taskStartedAtUptimeMs = SystemClock.uptimeMillis()
            val queueWaitMs = (taskStartedAtUptimeMs - queuedAtUptimeMs).coerceAtLeast(0L)
            var diskLookupMs = 0L
            var frameDecodeMs = 0L
            var frameBitmap: Bitmap? = null
            val diskLookupStartedAtUptimeMs = SystemClock.uptimeMillis()
            val cachedTimestampExists =
                timelineThumbnailDiskCache.containsTimestamp(diskKey, timestampMs)
            if (cachedTimestampExists) {
                frameBitmap = timelineThumbnailDiskCache.findNearest(diskKey, timestampMs, 0L)?.bitmap
            }
            diskLookupMs = SystemClock.uptimeMillis() - diskLookupStartedAtUptimeMs
            if (!cachedTimestampExists) {
                val sourceDecodeStartedAtUptimeMs = SystemClock.uptimeMillis()
                frameBitmap = decodeTimelineFrame(
                    state.uri,
                    timestampMs,
                    state.decodeWidthPx,
                    state.decodeHeightPx,
                    frameRequest.intervalMs,
                    kotlin.math.abs(timestampMs - timelinePlayheadMs)
                )
                frameDecodeMs = SystemClock.uptimeMillis() - sourceDecodeStartedAtUptimeMs
            }
            val frameElapsedMs = SystemClock.uptimeMillis() - taskStartedAtUptimeMs

            if (Thread.currentThread().isInterrupted ||
                timelineFrameGridStates[state.sourceKey] !== state ||
                state.sourceGeneration != timelineThumbnailSourceGeneration(state.uri)
            ) {
                frameBitmap?.let { if (!it.isRecycled) it.recycle() }
                return@TimelineThumbnailTask
            }

            if (frameBitmap != null && !frameBitmap.isRecycled) {
                val persisted = timelineThumbnailDiskCache.put(
                    diskKey,
                    timestampMs,
                    state.decodeWidthPx,
                    state.decodeHeightPx,
                    frameBitmap
                )
                if (persisted) {
                    state.persistedFrames++
                    timelineThumbnailCache.put(state.uri.toString() + "#" + timestampMs, frameBitmap)
                    publishTimelineGridFrame(state.uri, state.sourceGeneration, timestampMs, frameBitmap)
                } else {
                    state.failedFrames++
                    if (!frameBitmap.isRecycled) frameBitmap.recycle()
                }
            } else {
                state.failedFrames++
            }

            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_GRID_FRAME uri=" + state.uri +
                    " sourceMs=" + timestampMs +
                    " stageMs=" + frameRequest.stageMs +
                    " queueWaitMs=" + queueWaitMs +
                    " diskLookupMs=" + diskLookupMs +
                    " frameDecodeMs=" + frameDecodeMs +
                    " frameElapsedMs=" + frameElapsedMs +
                    " persisted=" + (frameBitmap != null && !frameBitmap.isRecycled) +
                    " progress=" + state.nextIndex + "/" + state.frames.size
            )
            enqueueNextTimelineGridFrame(state)
        }
        trackTimelineThumbnailTask(state.sourceKey, task)
        try {
            timelineThumbnailExecutor.execute(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            untrackTimelineThumbnailTask(state.sourceKey, task)
            state.failedFrames++
            android.util.Log.e(
                "TimelineThumbnail",
                "TIMELINE_GRID_FRAME_REJECTED uri=" + state.uri + " sourceMs=" + timestampMs
            )
            enqueueNextTimelineGridFrame(state)
        }
    }

    private fun publishTimelineGridFrame(
        uri: Uri,
        sourceGeneration: Long,
        gridTimestampMs: Long,
        bitmap: Bitmap
    ) {
        if (bitmap.isRecycled) return
        val sourceKey = uri.toString()
        pendingTimelineGridTargets[sourceKey]?.forEach { request ->
            if (request.sourceGeneration != sourceGeneration) return@forEach
            val previousTime = request.paintedTimestampMs
            val previousDistance = previousTime?.let {
                kotlin.math.abs(it - request.timestampMs)
            } ?: Long.MAX_VALUE
            val nextDistance = kotlin.math.abs(gridTimestampMs - request.timestampMs)
            if (nextDistance > previousDistance) return@forEach
            val target = request.target.get() ?: return@forEach
            if (target.tag?.toString() != sourceKey + "#" + request.timestampMs) return@forEach
            timelineHandler.post {
                if (request.sourceGeneration != timelineThumbnailSourceGeneration(uri) ||
                    target.tag?.toString() != sourceKey + "#" + request.timestampMs ||
                    bitmap.isRecycled
                ) return@post
                val currentDistance = request.paintedTimestampMs?.let {
                    kotlin.math.abs(it - request.timestampMs)
                } ?: Long.MAX_VALUE
                if (nextDistance > currentDistance) return@post
                target.setImageBitmap(bitmap)
                target.contentDescription = "Klip ızgara karesi @" + gridTimestampMs + "ms"
                request.paintedTimestampMs = gridTimestampMs
                val paintedAtUptimeMs = SystemClock.uptimeMillis()
                val elapsedMs = paintedAtUptimeMs - request.requestedAtUptimeMs
                if (previousTime == null) {
                    android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_GRID_FIRST_PAINT uri=" + uri +
                            " targetMs=" + request.timestampMs +
                            " gridMs=" + gridTimestampMs +
                            " distanceMs=" + nextDistance +
                            " elapsedMs=" + elapsedMs +
                            " requestUptimeMs=" + request.requestedAtUptimeMs +
                            " paintedUptimeMs=" + paintedAtUptimeMs +
                            " source=generated"
                    )
                } else {
                    android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_GRID_NEAREST_UPDATE uri=" + uri +
                            " targetMs=" + request.timestampMs +
                            " previousGridMs=" + previousTime +
                            " gridMs=" + gridTimestampMs +
                            " distanceMs=" + nextDistance +
                            " elapsedMs=" + elapsedMs +
                            " requestUptimeMs=" + request.requestedAtUptimeMs +
                            " paintedUptimeMs=" + paintedAtUptimeMs
                    )
                }
            }
        }
    }

    private fun scheduleTimelineGridIdleExactPass() {
        timelineHandler.removeCallbacks(timelineGridIdleExactPass)
        if (!timelineScaleGestureActive && !isFinishing && !isDestroyed) {
            timelineHandler.postDelayed(timelineGridIdleExactPass, 250L)
        }
    }

    private fun onTimelineGridMotion() {
        timelineGridMotionGeneration.incrementAndGet()
        timelineGridExactTasksToCancel()
        timelineHandler.removeCallbacks(timelineGridIdleExactPass)
        if (!timelineScaleGestureActive) {
            timelineHandler.postDelayed(timelineGridIdleExactPass, 250L)
        }
    }

    private fun timelineGridExactTasksToCancel() {
        pendingTimelineGridExactTasks.toList().forEach { task ->
            timelineThumbnailExecutor.remove(task)
            task.cancelForSupersededRequest()
        }
        pendingTimelineGridExactTasks.clear()
    }

    private fun runTimelineGridIdleExactPass() {
        if (timelineScaleGestureActive || isFinishing || isDestroyed) return
        // Keep at most one non-playhead exact fallback in flight. Missing grid
        // cells are repaired serially rather than filling the shared decoder queue.
        if (pendingTimelineGridExactTasks.isNotEmpty()) return
        val motionGeneration = timelineGridMotionGeneration.get()
        pendingTimelineGridTargets.entries.toList().forEach { (sourceKey, targets) ->
            targets.toList().forEach { request ->
                if (!request.gridReady || !request.diskLookupFinished || request.exactRequested) return@forEach
                val target = request.target.get()
                if (target == null || target.tag?.toString() != request.uri.toString() + "#" + request.timestampMs) {
                    targets.remove(request)
                    return@forEach
                }
                val nearestTime = request.paintedTimestampMs
                val nearestDistance = nearestTime?.let {
                    kotlin.math.abs(it - request.timestampMs)
                } ?: Long.MAX_VALUE
                if (nearestDistance <= 250L) {
                    targets.remove(request)
                    return@forEach
                }
                val visibleRect = android.graphics.Rect()
                if (!target.isShown || !target.getGlobalVisibleRect(visibleRect)) return@forEach
                request.exactRequested = true
                targets.remove(request)
                android.util.Log.i(
                    "TimelineThumbnail",
                    "TIMELINE_GRID_EXACT_FALLBACK uri=" + request.uri +
                        " targetMs=" + request.timestampMs +
                        " nearestGridMs=" + (nearestTime ?: "none") +
                        " distanceMs=" + nearestDistance
                )
                requestTimelineThumbnailExact(
                    request.uri,
                    request.timestampMs,
                    target,
                    request.priorityDistanceMs,
                    request.cellStartMs,
                    request.cellEndMs,
                    usePosterPlaceholder = false,
                    gridMotionGeneration = motionGeneration
                )
                android.util.Log.i(
                    "TimelineThumbnail",
                    "TIMELINE_GRID_EXACT_ENQUEUED sourceMs=" + request.timestampMs +
                        " queuedNonPlayheadExact=" + pendingTimelineGridExactTasks.size
                )
                return
            }
            if (targets.isEmpty()) pendingTimelineGridTargets.remove(sourceKey, targets)
        }
    }

    private fun requestTimelineThumbnail(
        uri: Uri,
        timeMs: Long,
        target: ImageView,
        priorityDistanceMs: Long = kotlin.math.abs(timeMs - timelinePlayheadMs),
        cellStartMs: Long = timeMs,
        cellEndMs: Long = timeMs + 1L,
        usePosterPlaceholder: Boolean = false
    ) {
        val timestampMs = timeMs.coerceAtLeast(0L)
        val sourceKey = uri.toString()
        val sourceGeneration = timelineThumbnailSourceGeneration(uri)
        val key = sourceKey + "#" + timestampMs
        val requestedAt = SystemClock.uptimeMillis()
        target.tag = key

        val request = TimelineGridTarget(
            uri = uri,
            sourceGeneration = sourceGeneration,
            timestampMs = timestampMs,
            priorityDistanceMs = priorityDistanceMs,
            cellStartMs = cellStartMs,
            cellEndMs = cellEndMs,
            target = WeakReference(target),
            requestedAtUptimeMs = requestedAt,
            gridReady = completedTimelineFrameGridSources.contains(sourceKey)
        )
        val requests = pendingTimelineGridTargets.computeIfAbsent(sourceKey) {
            java.util.concurrent.CopyOnWriteArrayList()
        }
        requests.removeIf { existing -> existing.target.get() === target }
        requests.add(request)

        val nearestMemory = timelineThumbnailCache.snapshot().entries.mapNotNull { entry ->
            if (!entry.key.startsWith(sourceKey + "#")) return@mapNotNull null
            val cachedTime = entry.key.substringAfterLast("#").toLongOrNull() ?: return@mapNotNull null
            val bitmap = entry.value
            if (bitmap.isRecycled) return@mapNotNull null
            Triple(kotlin.math.abs(cachedTime - timestampMs), cachedTime, bitmap)
        }.minByOrNull { it.first }

        if (nearestMemory != null) {
            target.setImageBitmap(nearestMemory.third)
            target.contentDescription = "Klip ızgara karesi @" + nearestMemory.second + "ms"
            request.paintedTimestampMs = nearestMemory.second
            request.diskLookupFinished = true
            android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_GRID_FIRST_PAINT uri=" + uri +
                    " targetMs=" + timestampMs +
                    " gridMs=" + nearestMemory.second +
                    " distanceMs=" + nearestMemory.first +
                    " elapsedMs=" + (SystemClock.uptimeMillis() - requestedAt) +
                    " requestUptimeMs=" + requestedAt +
                    " paintedUptimeMs=" + SystemClock.uptimeMillis() +
                    " source=memory"
            )
        } else {
            lateinit var diskTask: TimelineThumbnailTask
            diskTask = TimelineThumbnailTask(
                priorityDistanceMs,
                timelineThumbnailTaskSequence.incrementAndGet(),
                sourceUriKey = sourceKey,
                sourceGeneration = sourceGeneration,
                onFinished = { untrackTimelineThumbnailTask(sourceKey, diskTask) }
            ) {
                val gridDiskKey = timelineThumbnailGridDiskSourceKey(uri)
                val nearest = timelineThumbnailDiskCache.findNearest(
                    gridDiskKey, timestampMs, Long.MAX_VALUE
                )
                val frame = nearest?.bitmap
                val fitted = if (frame != null && !frame.isRecycled) {
                    val targetWidth = target.layoutParams?.width?.takeIf { it > 0 }
                        ?: target.width.coerceAtLeast(1)
                    val targetHeight = target.layoutParams?.height?.takeIf { it > 0 }
                        ?: target.height.coerceAtLeast(1)
                    val dimensions = TimelineThumbnailMath.fitDimensions(
                        frame.width, frame.height, targetWidth, targetHeight
                    )
                    if (dimensions.first == frame.width && dimensions.second == frame.height) {
                        frame
                    } else {
                        Bitmap.createScaledBitmap(frame, dimensions.first, dimensions.second, true).also {
                            if (!frame.isRecycled) frame.recycle()
                        }
                    }
                } else {
                    null
                }
                if (Thread.currentThread().isInterrupted ||
                    sourceGeneration != timelineThumbnailSourceGeneration(uri)
                ) {
                    fitted?.let { if (!it.isRecycled) it.recycle() }
                    return@TimelineThumbnailTask
                }
                if (nearest != null && fitted != null && !fitted.isRecycled) {
                    timelineThumbnailCache.put(sourceKey + "#" + nearest.timestampMs, fitted)
                }
                timelineHandler.post {
                    request.diskLookupFinished = true
                    if (sourceGeneration == timelineThumbnailSourceGeneration(uri) &&
                        target.tag?.toString() == key &&
                        nearest != null && fitted != null && !fitted.isRecycled
                    ) {
                        val previousTime = request.paintedTimestampMs
                        val previousDistance = previousTime?.let {
                            kotlin.math.abs(it - timestampMs)
                        } ?: Long.MAX_VALUE
                        val nextDistance = kotlin.math.abs(nearest.timestampMs - timestampMs)
                        if (nextDistance <= previousDistance) {
                            target.setImageBitmap(fitted)
                            target.contentDescription = "Klip ızgara karesi @" + nearest.timestampMs + "ms"
                            request.paintedTimestampMs = nearest.timestampMs
                            android.util.Log.i(
                                "TimelineThumbnail",
                                "TIMELINE_GRID_FIRST_PAINT uri=" + uri +
                                    " targetMs=" + timestampMs +
                                    " gridMs=" + nearest.timestampMs +
                                    " distanceMs=" + kotlin.math.abs(nearest.timestampMs - timestampMs) +
                                    " elapsedMs=" + (SystemClock.uptimeMillis() - requestedAt) +
                                    " requestUptimeMs=" + requestedAt +
                                    " paintedUptimeMs=" + SystemClock.uptimeMillis() +
                                    " source=disk"
                            )
                        }
                    } else if (fitted != null && !fitted.isRecycled) {
                        fitted.recycle()
                    }
                    if (request.gridReady) scheduleTimelineGridIdleExactPass()
                }
            }
            trackTimelineThumbnailTask(sourceKey, diskTask)
            try {
                timelineThumbnailExecutor.execute(diskTask)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                untrackTimelineThumbnailTask(sourceKey, diskTask)
                request.diskLookupFinished = true
            }
        }
        if (request.gridReady) scheduleTimelineGridIdleExactPass()
    }

    private fun requestTimelineThumbnailExact(
        uri: Uri,
        timeMs: Long,
        target: ImageView,
        priorityDistanceMs: Long = kotlin.math.abs(timeMs - timelinePlayheadMs),
        cellStartMs: Long = timeMs,
        cellEndMs: Long = timeMs + 1L,
        usePosterPlaceholder: Boolean = false,
        gridMotionGeneration: Long? = null
    ) {
        val timestampMs = timeMs.coerceAtLeast(0L)
        val sourceKey = uri.toString()
        val sourceGeneration = timelineThumbnailSourceGeneration(uri)
        val key = "${uri}#${timestampMs}"
        target.tag = key
        val cached = timelineThumbnailCache.get(key)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_THUMBNAIL_CACHE_HIT sourceMs=$timestampMs cacheBytes=${timelineThumbnailCache.size()} " +
                    "attached=${target.isAttachedToWindow}"
            )
            if (timelineSyncTestEnabled) android.util.Log.i(
                "TimelineFrameSyncTest",
                "TIMELINE_THUMBNAIL_READY sourceMs=$timestampMs width=${cached.width} height=${cached.height} cached=true"
            )
            return
        }

        // Start end-to-end timing as soon as the in-memory exact cache misses.
        // Disk lookup, poster handoff and preview-bootstrap deferral all count as
        // user-visible wait, even though only executor submission starts queueWaitMs.
        val requestedAtUptimeMs = SystemClock.uptimeMillis()
        val showTemporaryPoster = usePosterPlaceholder && priorityDistanceMs <= 2_000L
        if (showTemporaryPoster) {
            requestTimelinePoster(uri)
            val poster = timelinePosterCache.get(uri.toString())
            if (poster != null && !poster.isRecycled) {
                target.setImageBitmap(poster)
                target.contentDescription = "Klip kapak karesi (geçici)"
            } else {
                pendingTimelinePosterTargets.getOrPut(uri.toString()) { mutableListOf() }
                    .add(WeakReference(target))
            }
        }

        // When zooming out, a newly widened cell often contains a frame that was
        // already decoded at the previous zoom level. Reuse that in-range bitmap
        // immediately instead of decoding the same section of the source again.
        // Keep the cell nearest the playhead exact so preview/filmstrip sync wins.
        if (priorityDistanceMs > 150L && cellEndMs > cellStartMs) {
            val prefix = "${uri}#"
            // A zoomed-in cell is usually narrower than the samples decoded at
            // the previous scale. Reuse the nearest cached frame even when its
            // timestamp is just outside this new cell, then decode the exact
            // sample in the background only when no sufficiently close frame exists.
            val maxReusableDistanceMs = maxOf(750L, (cellEndMs - cellStartMs) / 2L)
            val reusable = timelineThumbnailCache.snapshot().entries.mapNotNull { entry ->
                if (!entry.key.startsWith(prefix)) return@mapNotNull null
                val cachedTime = entry.key.removePrefix(prefix).toLongOrNull() ?: return@mapNotNull null
                val distanceMs = kotlin.math.abs(cachedTime - timestampMs)
                if (distanceMs > maxReusableDistanceMs) return@mapNotNull null
                val bitmap = entry.value
                if (bitmap.isRecycled) return@mapNotNull null
                Triple(distanceMs, cachedTime, bitmap)
            }.minByOrNull { it.first }
            if (reusable != null) {
                target.setImageBitmap(reusable.third)
                target.contentDescription = "Klip karesi @${reusable.second}ms (önbellek; kesin kare yükleniyor)"
                if (timelineSyncTestEnabled) android.util.Log.i(
                    "TimelineFrameSyncTest",
                    "TIMELINE_THUMBNAIL_REUSED sourceMs=${reusable.second} targetMs=$timestampMs"
                )
                // Do not return: keep the cached image visible immediately while
                // the exact sample is decoded and replaces it asynchronously.
            }
        }
        // Leave the cell neutral black until its own exact sample is decoded.
        // Reusing a nearby timestamp here made stale/partial frames look current.
        val waiting = pendingTimelineThumbnails[key]
        if (waiting != null && pendingTimelineThumbnailGenerations[key] == sourceGeneration) {
            waiting.add(WeakReference(target))
            if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                "TimelineThumbnail",
                "TIMELINE_THUMBNAIL_DEDUP sourceMs=$timestampMs waitingTargets=${waiting.size}"
            )
            return
        }
        if (waiting != null) pendingTimelineThumbnails.remove(key)
        pendingTimelineThumbnailGenerations[key] = sourceGeneration
        pendingTimelineThumbnails[key] = mutableListOf(WeakReference(target))
        val targetLayoutParams = target.layoutParams
        val targetCellWidthPx = targetLayoutParams?.width?.takeIf { it > 0 }
            ?: target.width.coerceAtLeast(1)
        val targetCellHeightPx = targetLayoutParams?.height?.takeIf { it > 0 }
            ?: target.height.coerceAtLeast(1)
        val (decodeWidthPx, decodeHeightPx) = TimelineThumbnailMath.decodeBounds(
            targetCellWidthPx,
            targetCellHeightPx,
            timelineVideoAspectRatio(uri),
            TimelineThumbnailMath.FILMSTRIP_DECODE_SCALE
        )

        var submittedAtUptimeMs = 0L
        if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
            "TimelineThumbnail",
            "TIMELINE_THUMBNAIL_CACHE_MISS sourceMs=$timestampMs queueDepth=${timelineThumbnailExecutor.queue.size} " +
                "activeWorkers=${timelineThumbnailExecutor.activeCount} pendingKeys=${pendingTimelineThumbnails.size}"
        )
        lateinit var task: TimelineThumbnailTask
        task = TimelineThumbnailTask(
            timestampMs,
            timelineThumbnailTaskSequence.incrementAndGet(),
            sourceUriKey = sourceKey,
            sourceGeneration = sourceGeneration,
            onFinished = {
                untrackTimelineThumbnailTask(sourceKey, task)
                pendingTimelineGridExactTasks.remove(task)
                if (gridMotionGeneration != null) {
                    timelineHandler.post { scheduleTimelineGridIdleExactPass() }
                }
            },
            onEnqueued = { submittedAtUptimeMs = SystemClock.uptimeMillis() },
            taskPriority = 0
        ) {
            val taskStartedAtUptimeMs = SystemClock.uptimeMillis()
            val queueSubmittedAtUptimeMs = submittedAtUptimeMs.takeIf { it > 0L }
                ?: taskStartedAtUptimeMs
            val queueWaitMs = (taskStartedAtUptimeMs - queueSubmittedAtUptimeMs).coerceAtLeast(0L)
            val deferredWaitMs = (queueSubmittedAtUptimeMs - requestedAtUptimeMs).coerceAtLeast(0L)
            if (Thread.currentThread().isInterrupted ||
                sourceGeneration != timelineThumbnailSourceGeneration(uri) ||
                (gridMotionGeneration != null && gridMotionGeneration != timelineGridMotionGeneration.get())
            ) return@TimelineThumbnailTask
            var diskLookupDurationMs = 0L
            var frameDecodeDurationMs = -1L
            var bitmapScaleDurationMs = 0L
            var diskCacheHit = false
            // A timestamp may already exist on disk at a previous viewport size.
            // Reuse only that exact frame; never let a neighbouring timestamp stand in.
            var diskCacheVariantHit = false
            var decoded: Bitmap? = null
            var decodedSourceAspectRatio: Float? = null
            // Keep the fingerprint available for the asynchronous disk writer below.
            var diskSourceKey = sourceKey
            try {
                // Persistent cache reads run on the background thumbnail workers,
                // never on the main thread. A reopened project can therefore paint
                // its cached filmstrip without blocking input or layout.
                val diskLookupStartedAtUptimeMs = SystemClock.uptimeMillis()
                diskSourceKey = timelineThumbnailDiskSourceKey(uri)
                // First prefer the exact-size entry. If the same source frame was
                // already cached at another viewport size (for example after an
                // Activity/process recreation), reuse that exact timestamp and fit it
                // to the new cell instead of decoding the source video again.
                // maxDistanceMs=0 is intentional: no neighbouring frame may be shown.
                val exactSizeDiskFrame = timelineThumbnailDiskCache.getExact(
                    diskSourceKey, timestampMs, decodeWidthPx, decodeHeightPx
                )
                val diskExact = exactSizeDiskFrame ?: timelineThumbnailDiskCache.findNearest(
                    diskSourceKey,
                    timestampMs,
                    maxDistanceMs = 0L
                )?.bitmap
                diskCacheVariantHit = exactSizeDiskFrame == null && diskExact != null
                diskLookupDurationMs = SystemClock.uptimeMillis() - diskLookupStartedAtUptimeMs

                if (Thread.currentThread().isInterrupted ||
                    sourceGeneration != timelineThumbnailSourceGeneration(uri)
                ) {
                    diskExact?.let { if (!it.isRecycled) it.recycle() }
                    return@TimelineThumbnailTask
                }

                if (diskExact != null && !diskExact.isRecycled) {
                    val cachedWidth = diskExact.width
                    val cachedHeight = diskExact.height
                    decodedSourceAspectRatio = TimelineThumbnailMath.sourceAspectRatio(
                        cachedWidth, cachedHeight
                    )
                    val fittedDiskFrame = if (diskCacheVariantHit) {
                        val (fittedWidth, fittedHeight) = TimelineThumbnailMath.fitDimensions(
                            cachedWidth,
                            cachedHeight,
                            decodeWidthPx.coerceAtLeast(1),
                            decodeHeightPx.coerceAtLeast(1)
                        )
                        if (fittedWidth == cachedWidth && fittedHeight == cachedHeight) {
                            diskExact
                        } else {
                            val scaleStartedAtUptimeMs = SystemClock.uptimeMillis()
                            Bitmap.createScaledBitmap(
                                diskExact,
                                fittedWidth,
                                fittedHeight,
                                true
                            ).also {
                                bitmapScaleDurationMs = SystemClock.uptimeMillis() - scaleStartedAtUptimeMs
                                if (!diskExact.isRecycled) diskExact.recycle()
                            }
                        }
                    } else {
                        diskExact
                    }
                    timelineThumbnailCache.put(key, fittedDiskFrame)
                    decoded = fittedDiskFrame
                    frameDecodeDurationMs = 0L
                    diskCacheHit = true
                    if (timelineLifecycleDiagnosticsEnabled) android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_THUMBNAIL_DISK_CACHE_HIT uri=$uri sourceMs=$timestampMs exactTimestamp=true " +
                            "exactSize=${!diskCacheVariantHit} cached=${cachedWidth}x${cachedHeight} " +
                            "target=${decodeWidthPx}x${decodeHeightPx}"
                    )
                }

                // The bitmap's dimensions provide a fallback aspect ratio on a
                // disk hit. On a video decode, authoritative source metadata wins.
                if (!diskCacheHit) {
                    val metadataAspect = readTimelineSourceAspectRatioFromMetadata(uri)
                    if (metadataAspect != null) decodedSourceAspectRatio = metadataAspect
                    if (Thread.currentThread().isInterrupted ||
                        sourceGeneration != timelineThumbnailSourceGeneration(uri)
                    ) return@TimelineThumbnailTask
                }

                if (!diskCacheHit) {
                    val frameDecodeStartedAtUptimeMs = SystemClock.uptimeMillis()
                    val original = decodeTimelineFrame(
                        uri,
                        timestampMs,
                        decodeWidthPx,
                        decodeHeightPx,
                        (cellEndMs - cellStartMs).coerceAtLeast(1L),
                        priorityDistanceMs
                    )
                    val frameDecodedAtUptimeMs = SystemClock.uptimeMillis()
                    if (Thread.currentThread().isInterrupted ||
                        sourceGeneration != timelineThumbnailSourceGeneration(uri)
                    ) {
                        original?.let { if (!it.isRecycled) it.recycle() }
                        return@TimelineThumbnailTask
                    }
                    frameDecodeDurationMs = frameDecodedAtUptimeMs - frameDecodeStartedAtUptimeMs
                    if (original != null && !original.isRecycled &&
                        original.width > 0 && original.height > 0
                    ) {
                    // Reduce the complete source frame to thumbnail bounds. Keep its
                    // original aspect ratio; never crop, pad with bars, or stretch it.
                    val scaleStartedAtUptimeMs = SystemClock.uptimeMillis()
                    val (thumbnailWidth, thumbnailHeight) = TimelineThumbnailMath.fitDimensions(
                        original.width,
                        original.height,
                        decodeWidthPx.coerceAtLeast(1),
                        decodeHeightPx.coerceAtLeast(1)
                    )
                    val thumbnail = if (
                        original.width == thumbnailWidth && original.height == thumbnailHeight
                    ) {
                        original
                    } else {
                        Bitmap.createScaledBitmap(
                            original,
                            thumbnailWidth,
                            thumbnailHeight,
                            true
                        ).also { if (!original.isRecycled) original.recycle() }
                    }
                    bitmapScaleDurationMs = SystemClock.uptimeMillis() - scaleStartedAtUptimeMs
                    decoded = thumbnail
                    } else {
                        original?.let { if (!it.isRecycled) it.recycle() }
                    }
                }
            } catch (error: Exception) {
                android.util.Log.w("TimelineThumbnail", "Thumbnail creation failed for $uri at ${timestampMs}ms", error)
            }

            val result = decoded
            // Persist a fitted size-variant hit under the current dimensions so
            // reopening this viewport can use the constant-time exact-size lookup.
            if ((!diskCacheHit || diskCacheVariantHit) && result != null && !result.isRecycled) {
                // Keep JPEG compression and filesystem latency off both the
                // two measured MMR decode workers and the first-visible callback.
                // The bounded-size thumbnail copy remains valid if the LRU later
                // evicts/recycles the UI bitmap before persistence completes.
                val cacheCopy = runCatching {
                    result.copy(Bitmap.Config.ARGB_8888, false)
                }.getOrNull()
                if (cacheCopy != null) {
                    runCatching {
                        timelineThumbnailDiskWriter.execute {
                            try {
                                val persisted = timelineThumbnailDiskCache.put(
                                    diskSourceKey, timestampMs, decodeWidthPx, decodeHeightPx, cacheCopy
                                )
                                if (persisted && timelineLifecycleDiagnosticsEnabled) {
                                    android.util.Log.i(
                                        "TimelineThumbnail",
                                        "TIMELINE_THUMBNAIL_DISK_CACHE_PERSISTED uri=$uri sourceMs=$timestampMs " +
                                            "width=$decodeWidthPx height=$decodeHeightPx"
                                    )
                                }
                            } catch (error: Exception) {
                                if (timelineLifecycleDiagnosticsEnabled) {
                                    android.util.Log.w(
                                        "TimelineThumbnail",
                                        "TIMELINE_THUMBNAIL_DISK_CACHE_WRITE_FAILED sourceMs=$timestampMs",
                                        error
                                    )
                                }
                            } finally {
                                if (!cacheCopy.isRecycled) cacheCopy.recycle()
                            }
                        }
                    }.onFailure { error ->
                        if (!cacheCopy.isRecycled) cacheCopy.recycle()
                        if (timelineLifecycleDiagnosticsEnabled) {
                            android.util.Log.w(
                                "TimelineThumbnail",
                                "TIMELINE_THUMBNAIL_DISK_CACHE_QUEUE_FAILED sourceMs=$timestampMs",
                                error
                            )
                        }
                    }
                }
            }
            val workerCompletedAtUptimeMs = SystemClock.uptimeMillis()
            runOnUiThread {
                val uiCallbackStartedAtUptimeMs = SystemClock.uptimeMillis()
                val uiDispatchWaitMs = uiCallbackStartedAtUptimeMs - workerCompletedAtUptimeMs
                val ownsPending = pendingTimelineThumbnailGenerations[key] == sourceGeneration
                val targets = if (ownsPending) {
                    pendingTimelineThumbnailGenerations.remove(key)
                    pendingTimelineThumbnails.remove(key).orEmpty()
                } else emptyList()
                if (sourceGeneration != timelineThumbnailSourceGeneration(uri) ||
                    (gridMotionGeneration != null && gridMotionGeneration != timelineGridMotionGeneration.get())
                ) {
                    result?.let { if (!it.isRecycled) it.recycle() }
                    return@runOnUiThread
                }
                var appliedTargets = 0
                var appliedAttachedTargets = 0
                if (result != null && !isFinishing && !isDestroyed) {
                    timelineThumbnailCache.put(key, result)
                    decodedSourceAspectRatio?.let { sourceAspectRatio ->
                        val previousAspectRatio = timelineVideoAspectRatios.putIfAbsent(
                            uri.toString(), sourceAspectRatio
                        )
                        if (previousAspectRatio == null &&
                            kotlin.math.abs(sourceAspectRatio - TimelineThumbnailMath.DEFAULT_SOURCE_ASPECT_RATIO) > 0.0001f
                        ) {
                            // Reflow from exact source metadata, never from the downscaled bitmap's
                            // integer dimensions; tiny thumbnail rounding must not change the canvas.
                            refreshTimelineTracks()
                            if (exportCanvasPreset == VideoCanvasPreset.SOURCE) {
                                updatePreviewCanvasSize()
                            }
                        }
                        if (timelineSyncTestEnabled) android.util.Log.i(
                            "TimelineFrameSyncTest",
                            "TIMELINE_SOURCE_ASPECT_METADATA uri=$uri aspect=$sourceAspectRatio"
                        )
                    }
                    if (timelineSyncTestEnabled) android.util.Log.i(
                        "TimelineFrameSyncTest",
                        "TIMELINE_THUMBNAIL_READY sourceMs=$timestampMs width=${result.width} height=${result.height} cached=${if (diskCacheHit) "disk" else "false"}"
                    )
                    targets.forEach { ref ->
                        val image = ref.get()
                        if (image != null && image.tag == key) {
                            image.setImageBitmap(result)
                            // The first cell may temporarily show the project poster while its
                            // exact timestamped frame is decoding. Restore the authoritative
                            // sample label when that exact frame replaces the placeholder so
                            // accessibility and frame-alignment diagnostics identify the real
                            // image rather than continuing to report a temporary cover.
                            image.contentDescription = "Klip karesi @${timestampMs}ms"
                            appliedTargets++
                            if (image.isAttachedToWindow) appliedAttachedTargets++
                        }
                    }
                    if (timelineSyncTestEnabled &&
                        timelineTestExpectedReplacementUri == uri &&
                        appliedAttachedTargets > 0
                    ) {
                        android.util.Log.i(
                            "EditorSmokeTest",
                            "EDITOR_SMOKE_REPLACEMENT_THUMBNAIL_READY uri=$uri sourceMs=$timestampMs attachedTargets=$appliedAttachedTargets"
                        )
                    }
                } else {
                    result?.recycle()
                    // Do not leave a gray-blue empty tile when a decoder rejects a frame.
                    targets.forEach { ref ->
                        val image = ref.get()
                        if (image != null && image.tag == key && image.drawable == null) {
                            image.setBackgroundColor(Color.TRANSPARENT)
                        }
                    }
                }
                if (timelineLifecycleDiagnosticsEnabled) {
                    android.util.Log.i(
                        "TimelineThumbnail",
                        "TIMELINE_THUMBNAIL_TIMING sourceMs=$timestampMs success=${result != null} " +
                            "queueWaitMs=$queueWaitMs deferredWaitMs=$deferredWaitMs " +
                            "diskLookupMs=$diskLookupDurationMs frameDecodeMs=$frameDecodeDurationMs " +
                            "bitmapScaleMs=$bitmapScaleDurationMs " +
                            "uiDispatchWaitMs=$uiDispatchWaitMs " +
                            "uiApplyMs=${SystemClock.uptimeMillis() - uiCallbackStartedAtUptimeMs} " +
                            "enqueuedUptimeMs=$requestedAtUptimeMs submittedUptimeMs=$queueSubmittedAtUptimeMs " +
                            "uiAppliedUptimeMs=${SystemClock.uptimeMillis()} " +
                            "targets=${targets.size} applied=$appliedTargets " +
                            "cacheBytes=${timelineThumbnailCache.size()} queueDepth=${timelineThumbnailExecutor.queue.size}"
                    )
                }
            }
        }
        if (gridMotionGeneration != null) pendingTimelineGridExactTasks.add(task)
        trackTimelineThumbnailTask(sourceKey, task)
        try {
            enqueueSecondaryThumbnailTask(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            task.cancelForSourceInvalidation()
            if (pendingTimelineThumbnailGenerations[key] == sourceGeneration) {
                pendingTimelineThumbnailGenerations.remove(key)
                pendingTimelineThumbnails.remove(key)
            }
            target.setBackgroundColor(Color.TRANSPARENT)
        }
    }

    private fun finishTrimControlGesture(){
        deferTimelineRefresh=false;finishProjectHistoryGesture()
        val clip=selectedClip()
        if(clip!=null){
            clip.coverTimeMs = clip.coverTimeMs?.coerceIn(
                clip.startMs, (clip.endMs - 1L).coerceAtLeast(clip.startMs)
            )
            timelinePreviewLoaded=false;previewSingleClip=false;pauseActivePreview();timelinePlayheadMs=clip.timelineStartMs
            ensureTrimHandlesReachable(selectedClipIndex)
            ensureTimelinePreviewLoaded();seekTimelinePreview(timelinePlayheadMs)
        }else{timelinePreviewLoaded=false;previewSingleClip=false}
        refreshTimelineAfterClipChange();loadTrimControls();updateTimelinePlayheadLabel();status.text="Kesme aralığı güncellendi."
    }

    private fun installTrimListeners() {
        startSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val clip = selectedClip() ?: return
                clip.startMs = TimelineTrimMath.clampStart(
                    TimelineTrimMath.timeForProgress(progress, clip.durationMs),
                    clip.endMs,
                    clip.durationMs
                )
                val actualProgress = TimelineTrimMath.progressForTime(clip.startMs, clip.durationMs)
                if (seekBar?.progress != actualProgress) seekBar?.progress = actualProgress
                updateTrimLabels()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                player?.playWhenReady = false
                deferTimelineRefresh = true
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                finishTrimControlGesture()
            }
        })
        endSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val clip = selectedClip() ?: return
                clip.endMs = TimelineTrimMath.clampEnd(
                    TimelineTrimMath.timeForProgress(progress, clip.durationMs),
                    clip.startMs,
                    clip.durationMs
                )
                val actualProgress = TimelineTrimMath.progressForTime(clip.endMs, clip.durationMs)
                if (seekBar?.progress != actualProgress) seekBar?.progress = actualProgress
                updateTrimLabels()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                player?.playWhenReady = false
                deferTimelineRefresh = true
                activeProjectHistorySnapshot = beginProjectHistoryGesture()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                finishTrimControlGesture()
            }
        })
    }

    private fun updateClipSpeedControls() {
        if (!::clipSpeedSeek.isInitialized || !::clipSpeedLabel.isInitialized) return
        val clip = selectedClip()
        updatingClipSpeedControl = true
        try {
            if (clip == null) {
                clipSpeedSeek.isEnabled = false
                clipSpeedSeek.progress = 50
                clipSpeedLabel.text = "Hız: —"
            } else {
                clipSpeedSeek.isEnabled = true
                val speed = ClipSpeedMath.normalize(clip.speed)
                clipSpeedSeek.progress = (((Math.log10(speed.toDouble()) + 1.0) / 3.0) * 100.0)
                    .toInt().coerceIn(0, 100)
                clipSpeedLabel.text = "Hız: ${"%.2f".format(Locale.US, speed)}×"
            }
        } finally {
            updatingClipSpeedControl = false
        }
    }

    private fun setSelectedClipSpeed(speed: Float) {
        val clip = selectedClip() ?: run {
            status.text = "Hız ayarı için önce bir klip seç."
            return
        }
        val before = beginProjectHistoryGesture()
        clip.speed = ClipSpeedMath.normalize(speed)
        finishClipSpeedEdit(before)
    }

    private fun finishClipSpeedEdit(snapshot: ProjectEditSnapshot? = projectSpeedHistorySnapshot) {
        projectSpeedHistorySnapshot = null
        val before = snapshot ?: return
        if (before.clips == clips) {
            updateClipSpeedControls()
            return
        }
        val index = selectedClipIndex
        val oldClip = before.clips.getOrNull(index)
        val newClip = clips.getOrNull(index)
        if (oldClip != null && newClip != null) {
            val oldDuration = ClipSpeedMath.timelineDurationMs(oldClip.endMs - oldClip.startMs, oldClip.speed)
            val newDuration = ClipSpeedMath.timelineDurationMs(newClip.endMs - newClip.startMs, newClip.speed)
            val oldEnd = oldClip.timelineStartMs + oldDuration
            val delta = newDuration - oldDuration
            if (delta != 0L) {
                clips.forEachIndexed { otherIndex, other ->
                    if (otherIndex != index && other.timelineStartMs >= oldEnd) {
                        other.timelineStartMs = (other.timelineStartMs + delta).coerceAtLeast(0L)
                    }
                }
                val oldPlayhead = before.timelinePlayheadMs
                timelinePlayheadMs = when {
                    oldPlayhead in oldClip.timelineStartMs until oldEnd -> {
                        val sourceOffset = ClipSpeedMath.sourceOffsetMs(
                            oldPlayhead - oldClip.timelineStartMs, oldClip.speed
                        )
                        oldClip.timelineStartMs + ClipSpeedMath.timelineOffsetMs(sourceOffset, newClip.speed)
                    }
                    oldPlayhead >= oldEnd -> oldPlayhead + delta
                    else -> oldPlayhead
                }
            }
        }
        pushProjectUndoSnapshot(before)
        timelinePlayheadMs = timelinePlayheadMs.coerceIn(0L, totalOutputDurationMs().coerceAtLeast(0L))
        timelinePreviewLoaded = false
        previewSingleClip = false
        refreshTimelineAfterClipChange()
        loadTrimControls()
        refreshColorGradePreview()
        updateTimelinePlayheadLabel()
        status.text = "Klip hızı güncellendi. Takip eden video klipleri zaman çizelgesindeki yeni bitişe göre kaydırıldı."
    }

    private fun loadTrimControls() {
        val clip = selectedClip()
        updateClipSpeedControls()
        if (clip == null) {
            refreshClipCoverThumbnail(clips.firstOrNull())
            clipCoverButton?.apply { isEnabled = clips.isNotEmpty(); text = "Kapak" }
            selectedClipLabel.text = "Önce bir video seç."
            startSeek.max = 1
            endSeek.max = 1
            startSeek.progress = 0
            endSeek.progress = 1
            startSeek.isEnabled = false
            endSeek.isEnabled = false
            updateTrimLabels()
            return
        }
        // Clip selection must not repaint the project-level cover tile.
        refreshClipCoverThumbnail(clips.firstOrNull())
        startSeek.isEnabled = true
        endSeek.isEnabled = true
        val durationProgressMax = TimelineTrimMath.progressMax(clip.durationMs)
        startSeek.max = durationProgressMax
        endSeek.max = durationProgressMax
        startSeek.progress = TimelineTrimMath.progressForTime(clip.startMs, clip.durationMs)
        endSeek.progress = TimelineTrimMath.progressForTime(clip.endMs, clip.durationMs)
        selectedClipLabel.text = ""
        clipCoverButton?.apply {
            isEnabled = true
            text = if (clip.coverTimeMs == null) "Kapak" else "Kapak ✓"
            contentDescription = if (clip.coverTimeMs == null) {
                "Seçili klibin kapak karesini seç"
            } else {
                "Kapak karesi seçildi: ${formatTimelineMs(clip.coverTimeMs!!)}"
            }
        }
        updateTrimLabels()
    }

    private fun refreshClipCoverThumbnail(clip: Clip?) {
        val target = clipCoverThumbnailView ?: return
        if (clip == null) {
            target.tag = null
            target.setImageDrawable(null)
            target.setBackgroundColor(Color.rgb(37, 45, 55))
            return
        }

        val frameTimeMs = (clip.coverTimeMs ?: clip.startMs)
            .coerceIn(0L, (clip.durationMs - 1L).coerceAtLeast(0L))
        val savedPath = clip.coverImagePath?.takeIf { File(it).isFile }
        val key = savedPath?.let { "cover-file:$it" } ?: "cover-frame:${clip.uri}#$frameTimeMs"
        val requestId = ++coverThumbnailRequestSequence
        target.tag = "$key|$requestId"

        val cached = coverThumbnailCache.get(key)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            android.util.Log.i(
                "ClipCover",
                "COVER_TILE_READY source=${if (savedPath != null) "saved-cache" else "video-cache"} key=$key"
            )
            return
        }

        val waiting = pendingCoverThumbnailTargets[key]
        if (waiting != null) {
            if (waiting.none { it.get() === target }) waiting.add(WeakReference(target))
            return
        }
        pendingCoverThumbnailTargets[key] = mutableListOf(WeakReference(target))
        val targetMaxSide = (target.width.takeIf { it > 0 } ?: dp(36)) * 2
        val task = TimelineThumbnailTask(
            -4L,
            timelineThumbnailTaskSequence.incrementAndGet()
        ) {
            val decoded = if (savedPath != null) {
                runCatching {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(savedPath, bounds)
                    var sample = 1
                    val sourceMax = maxOf(bounds.outWidth, bounds.outHeight)
                    while (sourceMax > 0 && sourceMax / (sample * 2) >= targetMaxSide) sample *= 2
                    android.graphics.BitmapFactory.decodeFile(
                        savedPath,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }.getOrNull()
            } else {
                decodeIndependentCoverFrame(clip.uri, frameTimeMs, targetMaxSide)
            }
            runOnUiThread {
                val targets = pendingCoverThumbnailTargets.remove(key).orEmpty()
                if (decoded != null && !decoded.isRecycled && !isFinishing && !isDestroyed) {
                    coverThumbnailCache.put(key, decoded)
                    var appliedTargets = 0
                    targets.forEach { reference ->
                        val image = reference.get() ?: return@forEach
                        val token = image.tag?.toString() ?: return@forEach
                        if (token.startsWith("$key|")) {
                            image.setImageBitmap(decoded)
                            appliedTargets++
                        }
                    }
                    if (appliedTargets > 0) android.util.Log.i(
                        "ClipCover",
                        "COVER_TILE_READY source=${if (savedPath != null) "saved-file" else "video-frame"} " +
                            "sourceMs=$frameTimeMs width=${decoded.width} height=${decoded.height} targets=$appliedTargets"
                    )
                } else {
                    decoded?.let { if (!it.isRecycled) it.recycle() }
                }
            }
        }
        try {
            enqueueSecondaryThumbnailTask(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pendingCoverThumbnailTargets.remove(key)
        }
    }

    private fun decodeIndependentCoverFrame(uri: Uri, timeMs: Long, maxSide: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val frameTimeUs = timeMs.coerceAtLeast(0L) * 1_000L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    frameTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    maxSide.coerceAtLeast(1),
                    maxSide.coerceAtLeast(1)
                )
            } else {
                val original = retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: return null
                val largest = maxOf(original.width, original.height)
                if (largest <= maxSide) original else {
                    val scale = maxSide.toFloat() / largest.toFloat()
                    Bitmap.createScaledBitmap(
                        original,
                        (original.width * scale).toInt().coerceAtLeast(1),
                        (original.height * scale).toInt().coerceAtLeast(1),
                        true
                    ).also { if (it !== original && !original.isRecycled) original.recycle() }
                }
            }
        } catch (error: Exception) {
            android.util.Log.w("ClipCover", "Independent cover frame decode failed at ${timeMs}ms", error)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun persistClipCoverImage(bitmap: Bitmap, clip: Clip, sourceTimeMs: Long) {
        val directory = File(filesDir, "project_covers").apply { mkdirs() }
        val destination = File(directory, "cover_${java.util.UUID.randomUUID()}.jpg")
        val safeCopy = runCatching {
            val maxSide = 720
            val sourceMax = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
            val scale = minOf(1f, maxSide.toFloat() / sourceMax.toFloat())
            if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
        }.getOrNull()
        if (safeCopy == null) {
            status.text = "Kapak görseli kaydedilemedi: görüntü belleğe alınamadı."
            return
        }

        Thread({
            val saved = runCatching {
                FileOutputStream(destination).use { output ->
                    check(safeCopy.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                        "JPEG kapak dosyası oluşturulamadı."
                    }
                }
                check(destination.isFile && destination.length() > 0L) {
                    "Kapak görseli boş kaydedildi."
                }
                destination.absolutePath
            }
            if (!safeCopy.isRecycled) safeCopy.recycle()
            runOnUiThread {
                if (isFinishing || isDestroyed || saved.isFailure) {
                    destination.delete()
                    status.text = "Kapak görseli proje içine kaydedilemedi."
                    return@runOnUiThread
                }
                if (clips.none { it === clip }) {
                    destination.delete()
                    status.text = "Klip değişti; kapak kaydı iptal edildi."
                    return@runOnUiThread
                }
                recordProjectEdit()
                clip.coverTimeMs = sourceTimeMs
                clip.coverImagePath = saved.getOrThrow()
                android.util.Log.i(
                    "ClipCover",
                    "COVER_STILL_SAVED path=${clip.coverImagePath} bytes=${destination.length()} sourceMs=$sourceTimeMs"
                )
                loadTrimControls()
                status.text = "Kapak görseli projeye kaydedildi."
            }
        }, "cover-image-save").start()
    }

    private fun updateTrimLabels() {
        val clip = selectedClip()
        startLabel.text = "Başlangıç: ${formatTimelineMs(clip?.startMs ?: 0L)}"
        endLabel.text = "Bitiş: ${formatTimelineMs(clip?.endMs ?: 0L)}"
        updateSoundControls()
        updateTextControls()
    }

    /**
     * Choose a representative source frame for this clip and optionally save it as JPG.
     * The selected frame is metadata; it never replaces timestamp-accurate filmstrip cells.
     */
    private fun showClipCoverPicker() {
        // The project cover changes only after an explicit Save in this picker.
        val clipIndex = 0
        val clip = clips.firstOrNull()
        if (clip == null) {
            status.text = "Kapak seçmek için önce bir video ekle."
            return
        }

        android.util.Log.i("ClipCover", "COVER_PICKER_OPENED clip=$clipIndex coverTimeMs=${clip.coverTimeMs}")
        pauseActivePreview()
        val firstAllowedMs = clip.startMs.coerceIn(0L, clip.durationMs)
        val lastAllowedMs = (clip.endMs - 1L).coerceIn(
            firstAllowedMs, (clip.durationMs - 1L).coerceAtLeast(firstAllowedMs)
        )
        val selectableDurationMs = (lastAllowedMs - firstAllowedMs).coerceAtLeast(1L)
        var selectedSourceTimeMs = (clip.coverTimeMs ?: firstAllowedMs).coerceIn(firstAllowedMs, lastAllowedMs)
        var previewBitmap: Bitmap? = null
        var previewRequestGeneration = 0L
        var dialogOpen = true

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        val coverPreview = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Seçilen kapak karesinin önizlemesi"
        }
        content.addView(coverPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(210)
        ))
        val timestampLabel = label(
            "Kapak zamanı: ${formatTimelineMs(selectedSourceTimeMs)}", 12f, Color.WHITE, true
        )
        timestampLabel.setPadding(dp(2), dp(10), dp(2), dp(2))
        content.addView(timestampLabel)
        content.addView(label(
            "Kaydırarak videodan kullanmak istediğin kareyi seç.", 11f, Color.rgb(160, 177, 194), false
        ))
        val coverSeek = SeekBar(this).apply {
            max = TimelineTrimMath.progressMax(selectableDurationMs)
            progress = TimelineTrimMath.progressForTime(
                selectedSourceTimeMs - firstAllowedMs, selectableDurationMs
            )
            contentDescription = "Kapak karesi zaman seçici"
        }
        content.addView(coverSeek, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fun requestCoverPreview() {
            val requestId = ++previewRequestGeneration
            val requestedTimeMs = selectedSourceTimeMs
            val coverDecodeBounds = TimelineThumbnailMath.previewDecodeBounds(
                coverPreview.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(48)),
                coverPreview.height.takeIf { it > 0 } ?: dp(210)
            )
            val task = TimelineThumbnailTask(
                -2L,
                timelineThumbnailTaskSequence.incrementAndGet()
            ) {
                val decoded = decodeTimelinePreviewFrame(
                    clip.uri, requestedTimeMs, coverDecodeBounds.first, coverDecodeBounds.second
                )
                runOnUiThread {
                    if (!dialogOpen || requestId != previewRequestGeneration || isFinishing || isDestroyed) {
                        decoded?.let { if (!it.isRecycled) it.recycle() }
                        return@runOnUiThread
                    }
                    if (decoded != null && !decoded.isRecycled) {
                        val previous = previewBitmap
                        previewBitmap = decoded
                        coverPreview.setImageBitmap(decoded)
                        android.util.Log.i(
                            "ClipCover",
                            "COVER_PICKER_FRAME_READY sourceMs=$requestedTimeMs width=${decoded.width} height=${decoded.height}"
                        )
                        if (previous !== decoded && previous != null && !previous.isRecycled) previous.recycle()
                    } else {
                        timestampLabel.text = "Bu kare okunamadı: ${formatTimelineMs(requestedTimeMs)}"
                    }
                }
            }
            try {
                enqueueSecondaryThumbnailTask(task)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                timestampLabel.text = "Kapak karesi çözücü şu anda meşgul."
            }
        }

        coverSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                selectedSourceTimeMs = (firstAllowedMs + TimelineTrimMath.timeForProgress(
                    progress, selectableDurationMs
                )).coerceIn(firstAllowedMs, lastAllowedMs)
                timestampLabel.text = "Kapak zamanı: ${formatTimelineMs(selectedSourceTimeMs)}"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) { requestCoverPreview() }
        })

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Kapak karesi")
            .setView(content)
            .setNegativeButton("Vazgeç", null)
            .setPositiveButton("Kaydet", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (clips.getOrNull(clipIndex) !== clip) {
                    status.text = "Seçili klip değişti. Kapak seçimini yeniden aç."
                    dialog.dismiss()
                    return@setOnClickListener
                }
                val bitmap = previewBitmap
                if (bitmap == null || bitmap.isRecycled) {
                    status.text = "Kapak karesi henüz hazır değil; görüntünün yüklenmesini bekle."
                    requestCoverPreview()
                    return@setOnClickListener
                }
                persistClipCoverImage(bitmap, clip, selectedSourceTimeMs)
                dialog.dismiss()
            }
            requestCoverPreview()
        }
        dialog.setOnDismissListener {
            dialogOpen = false
            previewRequestGeneration++
            coverPreview.setImageDrawable(null)
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
            previewBitmap = null
        }
        dialog.show()
    }

    private fun normalizeMainVideoLaneOverlaps() {
        if (clips.isEmpty()) return
        val segments = videoTimelineSegments()
        val plan = TimelineVideoMath.packSequentially(segments) ?: return
        val previous = clips.toList()
        val reordered = plan.orderedClipIndices.map { originalIndex ->
            previous[originalIndex].copy(
                timelineStartMs = plan.timelineStartByClipIndex[originalIndex]
                    ?: previous[originalIndex].timelineStartMs
            )
        }
        val changed = reordered.indices.any { position ->
            reordered[position] != previous.getOrNull(position)
        }
        if (!changed) return

        val oldSelectedIndex = selectedClipIndex
        val oldPlayheadMs = timelinePlayheadMs
        val oldActiveIndex = TimelineVideoMath.activeSegmentIndexAt(segments, oldPlayheadMs)
        val oldLocalMs = oldActiveIndex?.let { index ->
            (oldPlayheadMs - segments[index].timelineStartMs).coerceAtLeast(0L)
        } ?: 0L

        clips.clear()
        clips.addAll(reordered)
        selectedClipIndex = plan.orderedClipIndices.indexOf(oldSelectedIndex).takeIf { it >= 0 } ?: -1
        val newActiveIndex = oldActiveIndex?.let(plan.orderedClipIndices::indexOf) ?: -1
        if (newActiveIndex >= 0) {
            val active = clips[newActiveIndex]
            val duration = ClipSpeedMath.timelineDurationMs(active.endMs - active.startMs, active.speed)
            timelinePlayheadMs = active.timelineStartMs + oldLocalMs.coerceIn(
                0L, (duration - 1L).coerceAtLeast(0L)
            )
        } else {
            timelinePlayheadMs = oldPlayheadMs.coerceIn(0L, totalOutputDurationMs())
        }
        pendingTimelineScrollX = TimelineScaleMath.pixelsForTime(
            timelinePlayheadMs, timelinePixelsPerSecond()
        ).coerceAtLeast(0)
        timelineHorizontalScrollX = pendingTimelineScrollX ?: 0
        if (timelineSyncTestEnabled) android.util.Log.i(
            "TimelineSyncTest",
            "VIDEO_LANE_GAPLESS_REFLOW clipCount=${clips.size} starts=${clips.indices.joinToString(","){ "$it:${clips[it].timelineStartMs}" }}"
        )
    }

    private fun videoTimelineSegments(): List<TimelineVideoSegment> =
        clips.map { TimelineVideoSegment(it.timelineStartMs,it.startMs,it.endMs,it.durationMs,it.speed) }

    private fun activeClipIndexAt(projectTimeMs:Long):Int? =
        TimelineVideoMath.activeSegmentIndexAt(videoTimelineSegments(),projectTimeMs)

    /** Snap to source frames while the playhead is over a clip in the gapless main-video lane. */
    private fun snapTimelineTimeToSourceFrame(projectTimeMs: Long): Long {
        val index = activeClipIndexAt(projectTimeMs) ?: return projectTimeMs
        val clip = clips.getOrNull(index) ?: return projectTimeMs
        val fps = clip.frameRate?.takeIf { it.isFinite() && it in 1.0..240.0 } ?: return projectTimeMs
        val sourceTimeMs = clip.startMs + ClipSpeedMath.sourceOffsetMs(
            (projectTimeMs - clip.timelineStartMs).coerceAtLeast(0L), clip.speed
        )
        val snappedSourceMs = TimelineScaleMath.snapTimeToFrameMs(sourceTimeMs, fps)
            .coerceIn(clip.startMs, (clip.endMs - 1L).coerceAtLeast(clip.startMs))
        return (clip.timelineStartMs + ClipSpeedMath.timelineOffsetMs(snappedSourceMs - clip.startMs, clip.speed))
            .coerceIn(clip.timelineStartMs, clip.timelineStartMs + ClipSpeedMath.timelineDurationMs(clip.endMs - clip.startMs, clip.speed))
    }

    /** Older drafts did not persist FPS; read it off the original media without blocking the UI. */
    private fun loadMissingClipFrameRates() {
        val missingUris = clips.filter { it.frameRate == null }.map { it.uri }.distinct()
        if (missingUris.isEmpty()) return
        Thread {
            val loadedRates = missingUris.associateWith { uri ->
                readSourceFrameRate(uri)
            }
            runOnUiThread {
                var changed = false
                clips.filter { it.frameRate == null }.forEach { clip ->
                    val rate = loadedRates[clip.uri]
                    if (rate != null) {
                        clip.frameRate = rate
                        changed = true
                    }
                }
                if (changed && ::timelineTracks.isInitialized) refreshTimelineTracks()
            }
        }.start()
    }

    private fun readSourceFrameRate(uri: Uri): Double? {
        val capturedRate = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..240.0 }
            } finally {
                retriever.release()
            }
        }.getOrNull()
        return capturedRate ?: readFrameRateFromMediaExtractor(uri)
    }

    private fun readFrameRateFromMediaExtractor(uri: Uri): Double? {
        val extractor = android.media.MediaExtractor()
        return try {
            extractor.setDataSource(this, uri, null)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/") ||
                    !format.containsKey(android.media.MediaFormat.KEY_FRAME_RATE)
                ) {
                    null
                } else {
                    runCatching {
                        format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE).toDouble()
                    }.getOrNull()?.takeIf { it.isFinite() && it in 1.0..240.0 }
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun totalOutputDurationMs(): Long =
        maxOf(
            TimelineProjectDurationMath.totalDuration(
                videoEndMs = TimelineVideoMath.totalDuration(videoTimelineSegments()),
                textLayerEnds = textLayers.map { layer ->
                    TimelineLayerEnd(layer.endMs, followsProjectDuration = !layer.timingCustomized)
                },
                musicEndMs = if (musicUri != null) musicStartMs + musicDurationMs else 0L,
                soundEndMs = if (soundUri != null) soundStartMs + soundDurationMs else 0L
            ),
            overlayClips.maxOfOrNull { it.timelineStartMs + it.durationMs } ?: 0L
        )

    private fun updateSoundControls() {
        if (!::soundStartSeek.isInitialized || !::soundStartLabel.isInitialized) return
        val total = totalOutputDurationMs()
        if (soundUri != null) {
            val segment = TimelineAudioMath.normalize(
                TimelineAudioSegment(soundStartMs, soundSourceStartMs, soundDurationMs),
                soundSourceDurationMs,
                total
            )
            soundStartMs = segment.timelineStartMs
            soundSourceStartMs = segment.sourceStartMs
            soundDurationMs = segment.durationMs
        }
        val latestStart = (total - soundDurationMs).coerceAtLeast(0L)
        soundStartSeek.max = TimelineTrimMath.progressMax(latestStart)
        soundStartMs = soundStartMs.coerceIn(0L, latestStart)
        soundStartSeek.progress = TimelineTrimMath.progressForTime(soundStartMs, latestStart)
        soundStartSeek.isEnabled = soundUri != null && total > 0L
        val soundEndMs = soundStartMs + soundDurationMs
        soundStartLabel.text = "Ses: ${formatTimelineMs(soundStartMs)} – ${formatTimelineMs(soundEndMs)}"
    }

    private fun previewSelectedClip(){
        val clip=selectedClip()
        if(clip==null){status.text="Önizleme için önce video seç.";return}
        timelinePreviewLoaded=false;previewSingleClip=false;timelinePlayheadMs=clip.timelineStartMs
        updateTimelinePlayheadLabel();ensureTimelinePreviewLoaded();seekTimelinePreview(timelinePlayheadMs)
        hidePreviewFrameOverlay()
        timelineCompositionPlayer?.playWhenReady=true
        requestTimelineSync()
        status.text="Seçili klibin dönüşüm ve kesme ayarlarıyla önizlemesi başladı."
    }

    

    private fun buildClipSegment(
        clip: Clip,
        localStartMs: Long,
        localEndMs: Long
    ): EditedMediaItem {
        require(localEndMs > localStartMs) { "Boş video parçası oluşturulamaz." }
        val mediaItem = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.startMs + localStartMs)
                    .setEndPositionMs(clip.startMs + localEndMs)
                    .build()
            )
            .build()

        val audio = if (keepSourceAudio.isChecked) audioEffects(sourceAudioVolume) else emptyList()
        normalizeClipTransform(clip)
        // Capture immutable values for this composition. Gesture-time preview uses a
        // temporary view transform; rebuilding then installs the committed Media3 effect.
        val transformScale = clip.transformScale
        val transformRotationDegrees = clip.transformRotationDegrees
        val transformTranslateX = clip.transformTranslateX
        val transformTranslateY = clip.transformTranslateY
        val videoEffects = if (
            transformScale != 1f ||
            transformRotationDegrees != 0f ||
            transformTranslateX != 0f ||
            transformTranslateY != 0f
        ) {
            listOf<androidx.media3.common.Effect>(
                MatrixTransformation { _ ->
                    Matrix().apply {
                        // Media3 uses normalized device coordinates (-1..1); positive Y is up.
                        setValues(ClipTransformMath.matrixValues(
                            ClipTransformValues(
                                transformScale,
                                transformRotationDegrees,
                                transformTranslateX,
                                transformTranslateY
                            )
                        ))
                    }
                }
            )
        } else emptyList()
        val speed = ClipSpeedMath.normalize(clip.speed)
        val speedProvider = object : androidx.media3.common.audio.SpeedProvider {
            override fun getSpeed(timeUs: Long): Float = speed
            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = androidx.media3.common.C.TIME_UNSET
        }
        return EditedMediaItem.Builder(mediaItem)
            .setDurationUs(clip.durationMs * 1000L)
            .setSpeed(speedProvider)
            .setEffects(Effects(audio, videoEffects))
            .apply { if (!keepSourceAudio.isChecked) setRemoveAudio(true) }
            .build()
    }

    private fun buildTimedTextOverlay(layer: TextLayer, samePositionIndex: Int): TextOverlay {
        val overlayText = layer.text
        val startMs = layer.startMs
        val endMs = layer.endMs
        val styled = SpannableString(overlayText).apply {
            setSpan(ForegroundColorSpan(layer.colorPreset.colorInt), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(TypefaceSpan(layer.fontPreset.familyName), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (layer.kind != TextLayerKind.STICKER && layer.backgroundEnabled) {
                setSpan(BackgroundColorSpan(Color.argb(190, 0, 0, 0)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (layer.isBold) {
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            setSpan(
                AbsoluteSizeSpan((layer.sizeSp * resources.displayMetrics.scaledDensity).toInt(), false),
                0,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        val x = PreviewCanvasMath.media3AnchorForFraction(layer.xFraction)
        val y = PreviewCanvasMath.media3AnchorForFraction(layer.yFraction, invertY = true)
        return object : TextOverlay() {
            override fun getText(presentationTimeUs: Long): SpannableString {
                val timeMs = presentationTimeUs / 1000L
                return if (timeMs >= startMs && timeMs < endMs) SpannableString(styled) else SpannableString("")
            }

            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                val timeMs = presentationTimeUs / 1_000L
                val animation = TextAnimationMath.stateAt(
                    layer.animationPreset,
                    timeMs - startMs,
                    endMs - timeMs,
                    layer.animationDurationMs
                )
                return StaticOverlaySettings.Builder()
                    .setAlphaScale(animation.alpha)
                    .setScale(animation.scale, animation.scale)
                    .setBackgroundFrameAnchor(
                        x + animation.offsetXFraction * 2f,
                        y - animation.offsetYFraction * 2f
                    )
                    .setOverlayFrameAnchor(0f, 0f)
                    .setRotationDegrees(PreviewCanvasMath.normalizeRotationDegrees(layer.rotationDegrees))
                    .build()
            }
        }
    }

    private fun exportEditedVideo() {
        // Keep a debug-only marker so the emulator can prove that a real tap on the
        // visible MP4 control reached this handler and started the export pipeline.
        if (timelineSyncTestEnabled) {
            android.util.Log.i("EditorExportTest", "EXPORT_BUTTON_CLICKED clips=${clips.size} exporting=$exporting")
        }
        // The export drawer can cover the compact status line; give immediate, visible
        // feedback so a tap never appears to do nothing while validation/encoding runs.
        Toast.makeText(this, "MP4 dışa aktarma isteği alındı.", Toast.LENGTH_SHORT).show()
        if (exporting) {
            if (timelineSyncTestEnabled) android.util.Log.w("EditorExportTest", "EXPORT_GUARD_ALREADY_RUNNING")
            Toast.makeText(this, "Dışa aktarma zaten devam ediyor.", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT in 26..28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_LEGACY_STORAGE)
            status.text = "Android'ın eski sürümlerinde MP4 kaydetmek için depolama izni gerekiyor."
            return
        }
        if (clips.isEmpty()) {
            if (timelineSyncTestEnabled) android.util.Log.e("EditorExportTest", "EXPORT_GUARD_NO_CLIPS")
            status.text = "Önce bir video seç."
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            return
        }
        val invalid = clips.firstOrNull { it.startMs < 0 || it.endMs <= it.startMs || it.endMs > it.durationMs }
        if (invalid != null) {
            if (timelineSyncTestEnabled) android.util.Log.e("EditorExportTest", "EXPORT_GUARD_INVALID_CLIP")
            status.text = "Bir klibin kesme aralığı geçersiz. Başlangıç ve bitişi kontrol et."
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            return
        }

        syncSelectedTextLayerFromControls()
        val requestedExportName = exportNameInput.text?.toString().orEmpty()
        val videoSequences = try {
            buildVideoCompositionSequences()
        } catch (e: Exception) {
            if (timelineSyncTestEnabled) android.util.Log.e("EditorExportTest", "EXPORT_COMPOSITION_FAILED", e)
            status.text = "Düzenleme hazırlanamadı: ${e.message ?: e.javaClass.simpleName}"
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            return
        }

        exporting = true
        pauseActivePreview()
        musicPreviewPlayer?.pause()
        soundPreviewPlayer?.pause()
        exportButton.isEnabled = false
        status.text = "MP4 dışa aktarılıyor…\nKlipler seçtiğin sırayla birleştiriliyor; yazı, müzik ve ses katmanları uygulanıyor. Uygulamayı kapatma."
        val tempOutput = File(cacheDir, "mm_editor_${System.currentTimeMillis()}.mp4")
        val compositionSequences = videoSequences.toMutableList()
        musicUri?.let { uri ->
            val outputDurationMs = totalOutputDurationMs()
            val musicRange = TimelineRangeMath.normalize(
                TimelineRange(musicStartMs, musicDurationMs),
                outputDurationMs
            )
            val sourceDurationMs = musicSourceDurationMs
            val sourceRange = MusicSourceRangeMath.normalize(MusicSourceRange(musicSourceStartMs, musicSourceEndMs.takeIf { it > 0L } ?: sourceDurationMs), sourceDurationMs)
            if (musicRange.durationMs > 0L && (sourceDurationMs <= 0L || sourceRange.durationMs <= 0L)) {
                exporting = false
                exportButton.isEnabled = true
                status.text = "Müzik dosyasının süresi okunamadı. Projeyi yeniden açıp tekrar dene."
                return
            }
            if (musicRange.durationMs > 0L) {
                val musicItems = mutableListOf<EditedMediaItem>()
                var remainingMs = musicRange.durationMs
                while (remainingMs > 0L) {
                    val chunkMs = minOf(sourceRange.durationMs, remainingMs)
                    val musicItem = MediaItem.Builder()
                        .setUri(uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(sourceRange.startMs)
                                .setEndPositionMs(sourceRange.startMs + chunkMs)
                                .build()
                        )
                        .build()
                    musicItems.add(
                        EditedMediaItem.Builder(musicItem)
                            .setRemoveVideo(true)
                            .setEffects(Effects(audioEffects(musicVolume), emptyList()))
                            .build()
                    )
                    remainingMs -= chunkMs
                }
                val trailingGapMs = (outputDurationMs - musicRange.startMs - musicRange.durationMs)
                    .coerceAtLeast(0L)
                compositionSequences.add(
                    AudioCompositionSequenceFactory.build(
                        items = musicItems,
                        leadingGapMs = musicRange.startMs,
                        trailingGapMs = trailingGapMs
                    )
                )
            }
        }
        soundUri?.let { uri ->
            val outputDurationMs = totalOutputDurationMs()
            val offsetMs = soundStartMs.coerceAtMost((outputDurationMs - 1L).coerceAtLeast(0L))
            val remainingMs = (outputDurationMs - offsetMs).coerceAtLeast(1L)
            val soundLengthMs = soundDurationMs.coerceAtLeast(1L).coerceAtMost(remainingMs)
            val safeSourceStartMs = soundSourceStartMs.coerceAtMost(
                (soundSourceDurationMs - soundLengthMs).coerceAtLeast(0L)
            )
            val soundMediaItem = MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(safeSourceStartMs)
                        .setEndPositionMs(safeSourceStartMs + soundLengthMs)
                        .build()
                )
                .build()
            val soundItem = EditedMediaItem.Builder(soundMediaItem)
                .setRemoveVideo(true)
                .setEffects(Effects(audioEffects(soundVolume), emptyList()))
                .build()
            compositionSequences.add(
                AudioCompositionSequenceFactory.build(
                    items = listOf(soundItem),
                    leadingGapMs = offsetMs
                )
            )
        }
        val compositionBuilder = Composition.Builder(compositionSequences)
        if (overlayClips.isNotEmpty()) {
            compositionBuilder.setVideoCompositorSettings(buildOverlayCompositorSettings())
        }
        val outputVideoEffects = mutableListOf<androidx.media3.common.Effect>()
        outputVideoEffects.addAll(buildEditorVideoEffects())
        exportCanvasPreset.aspectRatio?.let { ratio ->
            outputVideoEffects.add(Presentation.createForAspectRatio(
                ratio, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            ))
        }
        when (exportResolutionShortSide) {
            720 -> outputVideoEffects.add(Presentation.createForShortSide(720))
            1080 -> outputVideoEffects.add(Presentation.createForShortSide(1080))
        }
        val exportTextLayers = textLayers.filter { it.text.isNotBlank() && it.endMs > it.startMs }
        if (exportTextLayers.isNotEmpty()) {
            val positionCounts = mutableMapOf<TextPosition, Int>()
            val overlays = exportTextLayers.map { layer ->
                val samePositionIndex = positionCounts[layer.position] ?: 0
                positionCounts[layer.position] = samePositionIndex + 1
                buildTimedTextOverlay(layer, samePositionIndex)
            }
            outputVideoEffects.add(OverlayEffect(overlays))
        }
        if (outputVideoEffects.isNotEmpty()) {
            compositionBuilder.setEffects(Effects(emptyList(), outputVideoEffects))
        }
        val composition = compositionBuilder.build()

        val transformer = try {
            Transformer.Builder(this)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        Thread {
                            val encodedBytes = tempOutput.length()
                            val saved = runCatching { saveToMovies(tempOutput, requestedExportName) }
                            tempOutput.delete()
                            runOnUiThread {
                                exporting = false
                                exportButton.isEnabled = true
                                if (saved.isSuccess) {
                                    val resultUri = saved.getOrThrow()
                                    val now = System.currentTimeMillis()
                                    val savedTitle = requestedExportName.trim()
                                        .removeSuffix(".mp4").removeSuffix(".MP4")
                                        .ifBlank { "Düzenlenmiş video" }
                                    VideoRecordStore.add(this@VideoEditorActivity, VideoRecord(savedTitle, resultUri, now, now))
                                    if (timelineSyncTestEnabled) {
                                        android.util.Log.i("EditorExportTest", "EXPORT_OUTPUT_SAVED uri=$resultUri bytes=$encodedBytes")
                                    }
                                    status.text = "BAŞARILI • " + savedTitle + " kaydedildi.\n" + resultUri
                                    Toast.makeText(this@VideoEditorActivity, "Video kaydedildi.", Toast.LENGTH_LONG).show()
                                } else {
                                    if (timelineSyncTestEnabled) {
                                        android.util.Log.e("EditorExportTest", "EXPORT_OUTPUT_SAVE_FAILED", saved.exceptionOrNull())
                                    }
                                    status.text = "Video işlendi ancak kaydedilemedi: ${saved.exceptionOrNull()?.message}"
                                    Toast.makeText(this@VideoEditorActivity, status.text, Toast.LENGTH_LONG).show()
                                }
                            }
                        }.start()
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        // Keep the complete Media3 cause chain in release logcat as well:
                        // the short user-facing "Asset loader error" message otherwise
                        // hides which source asset failed to open or decode.
                        android.util.Log.e(
                            "MathMotorExport",
                            "EXPORT_FAILED code=${exportException.errorCode} " +
                                "videoClips=${clips.size} overlays=${overlayClips.size} " +
                                "imageOverlays=${overlayClips.count { it.isImage }} " +
                                "outputDurationMs=${totalOutputDurationMs()} result=$exportResult",
                            exportException
                        )
                        if (timelineSyncTestEnabled) {
                            android.util.Log.e("EditorExportTest", "EXPORT_ENCODING_FAILED", exportException)
                        }
                        tempOutput.delete()
                        val causeSummary = generateSequence<Throwable>(exportException) { it.cause }
                            .take(6)
                            .map { cause ->
                                cause.message?.takeIf { it.isNotBlank() } ?: cause.javaClass.simpleName
                            }
                            .distinct()
                            .joinToString(" → ")
                            .ifBlank { "Kod ${exportException.errorCode}" }
                        runOnUiThread {
                            exporting = false
                            exportButton.isEnabled = true
                            // Show nested asset/decoder failures instead of hiding them
                            // behind Media3's generic "Asset loader error" headline.
                            status.text = "DIŞA AKTARMA BAŞARISIZ\n$causeSummary"
                            Toast.makeText(this@VideoEditorActivity, status.text, Toast.LENGTH_LONG).show()
                        }
                    }
                })
                .build()
        } catch (e: Exception) {
            if (timelineSyncTestEnabled) android.util.Log.e("EditorExportTest", "EXPORT_TRANSFORMER_BUILD_FAILED", e)
            exporting = false
            exportButton.isEnabled = true
            status.text = "Dışa aktarıcı başlatılamadı: ${e.message}"
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            return
        }

        try {
            transformer.start(composition, tempOutput.absolutePath)
            if (timelineSyncTestEnabled) {
                android.util.Log.i("EditorExportTest", "EXPORT_TRANSFORMER_STARTED output=${tempOutput.name}")
            }
        } catch (e: Exception) {
            if (timelineSyncTestEnabled) android.util.Log.e("EditorExportTest", "EXPORT_TRANSFORMER_START_FAILED", e)
            tempOutput.delete()
            exporting = false
            exportButton.isEnabled = true
            status.text = "Dışa aktarma başlatılamadı: ${e.message ?: e.javaClass.simpleName}"
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
        }
    }

    private fun saveToMovies(source: File, requestedName: String): String {
        val cleaned = requestedName.trim().removeSuffix(".mp4").removeSuffix(".MP4")
            .replace(Regex("[^A-Za-z0-9_ -]"), "")
            .replace(Regex("\\s+"), "_")
            .trim('_', '-', ' ')
            .take(80)
        val baseName = cleaned.ifBlank { "MathMotor_Edit_${System.currentTimeMillis()}" }
        val name = if (baseName.lowercase(Locale.US).endsWith(".mp4")) baseName else "$baseName.mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MathMotorVideo")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Movies klasöründe video kaydı oluşturulamadı.")
            try {
                contentResolver.openOutputStream(uri)?.use { output ->
                    FileInputStream(source).use { input -> input.copyTo(output) }
                } ?: error("Kayıt dosyası açılamadı.")
                contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                val savedBytes = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                check(savedBytes > 0L) { "Kaydedilen MP4 dosyası boş." }
                return uri.toString()
            } catch (t: Throwable) {
                contentResolver.delete(uri, null, null)
                throw t
            }
        }
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MathMotorVideo")
        if (!folder.exists() && !folder.mkdirs()) error("Movies/MathMotorVideo klasörü oluşturulamadı.")
        val target = File(folder, name)
        source.copyTo(target, overwrite = true)
        check(target.isFile && target.length() > 0L) { "Kaydedilen MP4 dosyası boş." }
        return Uri.fromFile(target).toString()
    }

    private fun selectedClip(): Clip? = clips.getOrNull(selectedClipIndex)

    private fun formatTimelineMs(ms: Long): String {
        // Round to centiseconds rather than truncating the real player position to tenths.
        val centiseconds = (ms.coerceAtLeast(0L) + 5L) / 10L
        val totalSeconds = centiseconds / 100L
        val fraction = (centiseconds % 100L).toInt()
        return String.format(Locale.US, "%02d:%02d.%02d", totalSeconds / 60L, totalSeconds % 60L, fraction)
    }

    private fun formatMs(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L).toInt()
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(5))
        }

    private fun actionButton(value: String, action: () -> Unit): Button = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.rgb(35, 95, 117))
            cornerRadius = dp(10).toFloat()
        }
        minHeight = dp(44)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(4); bottomMargin = dp(4) }
    }

    private fun gap(dpValue: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(dpValue))
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onStop() {
        timelineLifecycleState = "stopped"
        logTimelineLifecycle("onStop")
        saveLocalDraftIfNeeded()
        pauseActivePreview()
        musicPreviewPlayer?.pause()
        soundPreviewPlayer?.pause()
        super.onStop()
    }

    private fun saveLocalDraftIfNeeded() {
        if (clips.isEmpty()) return
        val id = draftId ?: return
        runCatching {
            val typedTitle = if (::exportNameInput.isInitialized) exportNameInput.text?.toString()?.trim().orEmpty() else ""
            val title = typedTitle.takeIf { it.isNotBlank() && it != "MathMotor_Edit" }
                ?: clips.firstOrNull()?.title
                ?: "Video taslağı"
            check(VideoProjectDraftStore.save(this, id, title, createProjectJson())) {
                "Yerel taslak dosyası kaydedilemedi."
            }
            android.util.Log.i("MathMotorDraft", "LOCAL_DRAFT_SAVED id=$id clips=${clips.size}")
        }.onFailure {
            android.util.Log.w("MathMotorDraft", "Local draft autosave failed", it)
        }
    }

    override fun onDestroy() {
        timelineLifecycleState = "destroyed"
        logTimelineLifecycle("onDestroy")
        timelineHandler.removeCallbacks(timelineSyncTask)
        timelineHandler.removeCallbacks(pausedTimelineSyncSampleTask)
        timelineHandler.removeCallbacks(textTimelineRefreshTask)
        timelineHandler.removeCallbacks(timelineScrubPreviewSeekTask)
        pendingTimelineScrubPreviewTargetMs = null
        previewFrameRequestGeneration.incrementAndGet()
        cancelPendingPreviewFrameRequest("destroy")
        if (::previewFrameOverlay.isInitialized) previewFrameOverlay.setImageDrawable(null)
        hidePausedOverlayPreviewLayers()
        pausedOverlayPreviewTasks.keys.toList().forEach(::cancelPausedOverlayPreviewTask)
        pausedOverlayPreviewViews.values.forEach { view -> view.setImageDrawable(null) }
        pausedOverlayPreviewViews.clear()
        pausedOverlayPreviewPendingKeys.clear()
        pausedOverlayPreviewBitmaps.values.forEach { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        pausedOverlayPreviewBitmaps.clear()
        pausedOverlayPreviewBitmapKeys.clear()
        previewFrameBitmap?.let { if (!it.isRecycled) it.recycle() }
        previewFrameBitmap = null
        // Drop queued thumbnail work. Each decoder worker releases its own retriever
        // in the worker-thread finally block when the executor shuts down.
        pendingCoverThumbnailTargets.clear()
        timelineThumbnailDiskWriter.shutdown()
        coverThumbnailExecutor.shutdownNow()
        coverThumbnailCache.evictAll()
        pendingAudioWaveforms.clear()
        audioWaveformExecutor.shutdownNow()
        audioWaveformCache.evictAll()
        timelineThumbnailExecutor.queue.clear()
        timelineThumbnailExecutor.shutdownNow()
        timelineFrameDecoderExecutor.queue.clear()
        timelineFrameDecoderExecutor.shutdownNow()
        pendingTimelinePosterTasks.values.toList().forEach { task ->
            coverThumbnailExecutor.remove(task)
            task.cancelForSourceInvalidation()
        }
        pendingTimelinePosterTasks.clear()
        pendingTimelineThumbnails.clear()
        pendingTimelineThumbnailGenerations.clear()
        pendingTimelinePosterTargets.clear()
        pendingTimelinePosterLoads.clear()
        pendingTimelinePosterGenerations.clear()
        timelineThumbnailSourceGenerations.clear()
        timelinePosterCache.evictAll()
        timelineThumbnailCache.evictAll()
        playerView.player = null
        player?.release()
        player = null
        releaseTimelineCompositionPlayer()
        musicPreviewPlayer?.release()
        musicPreviewPlayer = null
        soundPreviewPlayer?.release()
        soundPreviewPlayer = null
        super.onDestroy()
    }
}
