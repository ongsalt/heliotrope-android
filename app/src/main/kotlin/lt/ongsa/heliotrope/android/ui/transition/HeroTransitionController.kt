package lt.ongsa.heliotrope.android.ui.transition

import android.view.RoundedCorner
import android.view.View
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

val LocalGalleryCellRegistry = compositionLocalOf<GalleryCellRegistry?> { null }
val LocalDetailVisitController = compositionLocalOf<DetailVisitController?> { null }

enum class VisitPhase {
  Opening,
  Resting,
  Dragging,
  SnappingBack,
  Closing,
}

/** Uniform similarity transform locking the opaque Detail page 1:1 to the moving hero image. */
data class PageTransform(
  val scale: Float,
  val translationX: Float,
  val translationY: Float,
) {
  companion object {
    val Identity = PageTransform(1f, 0f, 0f)
  }
}

/** Per-corner radii in pixels (supports asymmetric split-screen / multi-window corners). */
data class ScreenCornerRadiiPx(
  val topLeft: Float,
  val topRight: Float,
  val bottomRight: Float,
  val bottomLeft: Float,
) {
  val maxRadius: Float
    get() = maxOf(topLeft, topRight, bottomRight, bottomLeft)

  companion object {
    val Zero = ScreenCornerRadiiPx(0f, 0f, 0f, 0f)
  }
}

fun lerpCorners(
  start: ScreenCornerRadiiPx,
  stop: ScreenCornerRadiiPx,
  fraction: Float,
): ScreenCornerRadiiPx {
  val f = fraction.coerceIn(0f, 1f)
  return ScreenCornerRadiiPx(
    topLeft = lerp(start.topLeft, stop.topLeft, f),
    topRight = lerp(start.topRight, stop.topRight, f),
    bottomRight = lerp(start.bottomRight, stop.bottomRight, f),
    bottomLeft = lerp(start.bottomLeft, stop.bottomLeft, f),
  )
}

private fun readViewScreenCornersPx(view: View): ScreenCornerRadiiPx {
  val insets = view.rootWindowInsets ?: return ScreenCornerRadiiPx.Zero
  return ScreenCornerRadiiPx(
    topLeft = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 0f,
    topRight = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius?.toFloat() ?: 0f,
    bottomRight = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius?.toFloat() ?: 0f,
    bottomLeft = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius?.toFloat() ?: 0f,
  )
}

/**
 * Observes the window's actual 4 physical corner radii in pixels without overwriting Compose's
 * own `OnApplyWindowInsetsListener`. Automatically updates on split-screen, freeform multi-window,
 * rotation, and foldable layout changes.
 */
@Composable
fun rememberScreenCornerRadiiPx(): ScreenCornerRadiiPx {
  val view = LocalView.current
  val configuration = LocalConfiguration.current
  val containerSize = LocalWindowInfo.current.containerSize
  var corners by remember(view) { mutableStateOf(readViewScreenCornersPx(view)) }

  // Refresh synchronously whenever configuration or window bounds change.
  val latest = readViewScreenCornersPx(view)
  if (latest != corners) {
    corners = latest
  }

  DisposableEffect(view, configuration, containerSize) {
    val refresh = {
      val updated = readViewScreenCornersPx(view)
      if (updated != corners) corners = updated
    }
    val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      refresh()
      view.post { refresh() }
    }
    val attachListener = object : View.OnAttachStateChangeListener {
      override fun onViewAttachedToWindow(v: View) = refresh()
      override fun onViewDetachedFromWindow(v: View) = Unit
    }
    view.addOnLayoutChangeListener(layoutListener)
    view.addOnAttachStateChangeListener(attachListener)
    refresh()
    onDispose {
      view.removeOnLayoutChangeListener(layoutListener)
      view.removeOnAttachStateChangeListener(attachListener)
    }
  }

  return corners
}

/** Live display-list capture of a resting hero/thumbnail composable for zero-flicker takeoff. */
data class CapturedLayerSnapshot(
  val layer: GraphicsLayer,
  val size: IntSize,
)

/**
 * Records this composable's live display list into a lightweight HWUI `GraphicsLayer` (no bitmap
 * copy) and reports it to [onSnapshotChanged] for zero-flicker Frame-0 hero flight handoff.
 */
fun androidx.compose.ui.Modifier.captureHeroLayer(
  onSnapshotChanged: (CapturedLayerSnapshot?) -> Unit,
): androidx.compose.ui.Modifier = this then CaptureHeroLayerElement(onSnapshotChanged)

private data class CaptureHeroLayerElement(
  val onSnapshotChanged: (CapturedLayerSnapshot?) -> Unit,
) : ModifierNodeElement<CaptureHeroLayerNode>() {
  override fun create(): CaptureHeroLayerNode = CaptureHeroLayerNode(onSnapshotChanged)
  override fun update(node: CaptureHeroLayerNode) {
    node.onSnapshotChanged = onSnapshotChanged
  }
  override fun InspectorInfo.inspectableProperties() {
    name = "captureHeroLayer"
  }
}

private class CaptureHeroLayerNode(
  var onSnapshotChanged: (CapturedLayerSnapshot?) -> Unit,
) : androidx.compose.ui.Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
  private var layer: GraphicsLayer? = null
  private var lastSize: IntSize = IntSize.Zero

  override fun onAttach() {
    layer = currentValueOf(LocalGraphicsContext).createGraphicsLayer()
  }

  override fun onDetach() {
    onSnapshotChanged(null)
    val current = layer
    layer = null
    lastSize = IntSize.Zero
    if (current != null && !current.isReleased) {
      currentValueOf(LocalGraphicsContext).releaseGraphicsLayer(current)
    }
  }

  override fun ContentDrawScope.draw() {
    val active = layer?.takeIf { !it.isReleased }
    val w = size.width.roundToInt()
    val h = size.height.roundToInt()
    if (active == null || w <= 0 || h <= 0) {
      drawContent()
      return
    }
    val intSize = IntSize(w, h)
    active.record(intSize) {
      this@draw.drawContent()
    }
    if (intSize != lastSize) {
      lastSize = intSize
      onSnapshotChanged(CapturedLayerSnapshot(active, intSize))
    }
    drawLayer(active)
  }
}

/**
 * Per-GalleryLayerHost registry of thumbnail cell bounds, live display corner radii, and
 * active/closing [DetailVisitController]s.
 */
@Stable
class GalleryCellRegistry {
  var rootCoords: LayoutCoordinates? = null
  var screenCorners by mutableStateOf(ScreenCornerRadiiPx.Zero)

  private val cellBounds = HashMap<String, Rect>()
  private val cellVelocityTrackers = HashMap<String, BoundsVelocityTracker>()
  private val cellLayers = HashMap<String, CapturedLayerSnapshot>()
  val activeVisits = mutableStateListOf<DetailVisitController>()

  fun rootSize(): Size? {
    val root = rootCoords ?: return null
    if (!root.isAttached) return null
    val s = root.size
    return if (s.width > 0 && s.height > 0) Size(s.width.toFloat(), s.height.toFloat()) else null
  }

  fun cellRectFor(sha256: String): Rect? = cellBounds[sha256]

  fun cellLayerFor(sha256: String): CapturedLayerSnapshot? =
    cellLayers[sha256]?.takeIf { !it.layer.isReleased }

  fun registerCellLayer(sha256: String, snapshot: CapturedLayerSnapshot?) {
    if (snapshot == null) {
      cellLayers.remove(sha256)
    } else {
      cellLayers[sha256] = snapshot
    }
  }

  fun cellVelocityFor(sha256: String, maxSpeedPxPerSec: Float): Rect =
    cellVelocityTrackers[sha256]?.velocityRect(
      nowNanos = System.nanoTime(),
      maxSpeedPxPerSec = maxSpeedPxPerSec,
    ) ?: Rect.Zero

  fun registerCellBounds(sha256: String, coords: LayoutCoordinates) {
    val root = rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    val rect = root.localBoundingBoxOf(coords, clipBounds = false)
    cellBounds[sha256] = rect
    val tracker = cellVelocityTrackers.getOrPut(sha256) { BoundsVelocityTracker() }
    tracker.add(System.nanoTime(), rect)
    for (i in activeVisits.indices) {
      val visit = activeVisits[i]
      if (visit.activeSha == sha256) {
        visit.onTargetCellMoved(rect)
      }
    }
  }

  /** True when Gallery cell [sha256] is currently owned by any mounted visit (open or closing). */
  fun shouldHideGalleryCell(sha256: String): Boolean {
    for (i in activeVisits.indices) {
      if (activeVisits[i].activeSha == sha256) return true
    }
    return false
  }
}

/**
 * Self-contained, 100% symmetric transition controller for ONE mounted `PostDetail` visit.
 *
 * Driven by a single unified pair of screen-space rects (`heroRect`, `containerRect`) across ALL
 * phases (`Opening`, `Dragging`, `SnappingBack`, `Closing`):
 * - The opaque Detail page (`Layer B`) always derives its `(scale, tx, ty)` directly from
 *   `currentHeroRect` vs `restingHeroRect`, so the entire page follows the image everywhere.
 * - The outer rounded clip (`Layer A`) always matches `currentContainerRect` and interpolates
 *   between sharp cell corners (`0px`), live 4-corner display/window radii (`screenCorners`),
 *   and floating drag-card corners cleanly across every phase and multi-window state.
 */
@Stable
class DetailVisitController(
  val visitId: Long,
  initialSha: String,
  initialMediaFile: File?,
  private val cellRegistry: GalleryCellRegistry,
  private val scope: CoroutineScope,
  val dismissThresholdPx: Float,
  val edgeGuardPx: Float,
  private val minDragCornerPx: Float,
  private val maxVelocityPxPerSec: Float,
  private val initialHeroRect: Rect? = null,
  private val initialContainerRect: Rect? = null,
  private val initialCorners: ScreenCornerRadiiPx = ScreenCornerRadiiPx.Zero,
  private val initialHeroVelocity: Rect = Rect.Zero,
  private val onStartClosing: () -> Unit = {},
) {
  var activeSha by mutableStateOf(initialSha)
    private set

  var activeMediaFile by mutableStateOf(initialMediaFile)
    private set

  var phase by mutableStateOf(
    if (initialHeroRect != null && initialHeroRect.width > 0f && initialHeroRect.height > 0f) {
      VisitPhase.Opening
    } else {
      VisitPhase.Resting
    },
  )
    private set

  val isInteractive: Boolean
    get() = phase != VisitPhase.Closing

  private val detailBoundsBySha = HashMap<String, Rect>()
  private val detailLayersBySha = HashMap<String, CapturedLayerSnapshot>()

  val detailHeroBounds: Rect?
    get() = detailBoundsBySha[activeSha]

  fun registerDetailHeroLayer(sha256: String, snapshot: CapturedLayerSnapshot?) {
    if (snapshot == null) {
      detailLayersBySha.remove(sha256)
    } else {
      detailLayersBySha[sha256] = snapshot
    }
  }

  /** Live `GraphicsLayer` snapshot of the hero (detail hero on close, gallery cell on open). */
  val capturedHeroLayer: CapturedLayerSnapshot?
    get() = when (phase) {
      VisitPhase.Closing -> detailLayersBySha[activeSha]?.takeIf { !it.layer.isReleased }
        ?: cellRegistry.cellLayerFor(activeSha)
      VisitPhase.Opening -> cellRegistry.cellLayerFor(activeSha)
        ?: detailLayersBySha[activeSha]?.takeIf { !it.layer.isReleased }
      else -> null
    }

  var detailViewportTop by mutableStateOf<Float?>(null)
    private set

  // Single lockstep SpecAnimation set driven by ONE withFrameNanos loop across Opening,
  // Dragging, SnappingBack, and Closing (zero Frame-0 coroutine delay, zero cross-job drift).
  private val heroRectAnim = SpecAnimation(Rect.VectorConverter, ZeroVector4D, initialHeroRect ?: Rect.Zero)
  private val containerRectAnim = SpecAnimation(
    Rect.VectorConverter,
    ZeroVector4D,
    initialContainerRect ?: initialHeroRect ?: Rect.Zero,
  )
  private val dragFractionAnim = SpecAnimation(Float.VectorConverter, ZeroVector1D, 0f)

  // Snapshot-backed current frame values updated synchronously on drag or once per frame tick.
  private var heroRectState by mutableStateOf(initialHeroRect)
  private var containerRectState by mutableStateOf(initialContainerRect ?: initialHeroRect)
  private var dragFractionState by mutableFloatStateOf(0f)

  // Corner & scrim interpolation anchors for Opening and Closing.
  private var openStartWidthPx = initialContainerRect?.width ?: initialHeroRect?.width ?: 0f
  private var openStartCorners = initialCorners
  private var closeStartWidthPx = 0f
  private var closeTargetWidthPx = 0f
  private var closeStartCorners = ScreenCornerRadiiPx.Zero
  private var closeStartScrimAlpha = 0f

  // Optional layout/draw-phase reader returning the opening page's unscaled local displacement
  // (horizontal pager drag + vertical scroll) so VisitHeroOverlay tracks live scroll/paging
  // mid-Opening by adding the scaled delta directly without restarting or retargeting the spring.
  var openContentOffsetReader: (() -> Offset)? = null

  // Live scroll tracking during Closing (gallery scroll).
  private var targetAnchorTopLeft: Offset? = null
  private var targetScrollDelta by mutableStateOf(Offset.Zero)

  // Real 4D per-edge rect velocity trackers during drag/predictive-back (captures both 2D
  // translation and shrink-scale edge velocities, matching caif's BoundsVelocityTracker).
  private val heroDragTracker = BoundsVelocityTracker()
  private val containerDragTracker = BoundsVelocityTracker()
  private var lastMotionNanos: Long? = null

  private var dragOffset = Offset.Zero
  private var predictiveBackStartOffset = Offset.Zero
  private var openAnimationLaunched = false

  private var frameJob: Job? = null

  /** True when THIS visit's own [VisitHeroOverlay] owns drawing the hero image (aspect morphing). */
  val isHeroOverlayVisible: Boolean
    get() = phase == VisitPhase.Opening || phase == VisitPhase.Closing

  fun shouldHideDetailHero(sha256: String): Boolean =
    activeSha == sha256 && isHeroOverlayVisible

  /** Base screen-space hero rect from the spring / drag (un-shifted by live Opening page scroll). */
  val currentHeroRect: Rect?
    get() {
      if (phase == VisitPhase.Resting) return null
      val base = heroRectState ?: return null
      if (base.width <= 0f || base.height <= 0f) return null
      return if (phase == VisitPhase.Closing && targetScrollDelta != Offset.Zero) {
        base.translate(targetScrollDelta)
      } else {
        base
      }
    }

  /** Hero overlay rect during Opening / Closing (includes live pager + vertical scroll delta on Opening). */
  val heroOverlayRect: Rect?
    get() {
      if (!isHeroOverlayVisible) return null
      val base = currentHeroRect ?: return null
      if (phase != VisitPhase.Opening) return base
      val localDelta = openContentOffsetReader?.invoke() ?: Offset.Zero
      if (localDelta == Offset.Zero) return base
      val scale = pageTransform.scale
      return base.translate(localDelta.x * scale, localDelta.y * scale)
    }

  val currentHeroVelocity: Rect
    get() = heroRectAnim.velocityAsValue

  /** Current screen-space clip rect for the opaque Detail card in ALL animated phases (`null` at `Resting`). */
  val containerClipRect: Rect?
    get() {
      if (phase == VisitPhase.Resting) return null
      val raw = containerRectState ?: return null
      if (raw.width <= 0f || raw.height <= 0f) return null
      val translated = if (phase == VisitPhase.Closing && targetScrollDelta != Offset.Zero) {
        raw.translate(targetScrollDelta)
      } else {
        raw
      }
      if (phase == VisitPhase.Opening) {
        val rootSize = cellRegistry.rootSize() ?: return translated
        return Rect(
          left = translated.left.coerceIn(0f, rootSize.width),
          top = translated.top.coerceIn(0f, rootSize.height),
          right = translated.right.coerceIn(0f, rootSize.width),
          bottom = translated.bottom.coerceIn(0f, rootSize.height),
        )
      }
      return translated
    }

  /**
   * Computes the exact `(scale, tx, ty)` (with `TransformOrigin(0f, 0f)`) that locks the Detail
   * page 1:1 to [currentHeroRect] across Opening, Dragging, SnappingBack, and Closing.
   */
  val pageTransform: PageTransform
    get() {
      if (phase == VisitPhase.Resting) return PageTransform.Identity
      val hero = currentHeroRect ?: return PageTransform.Identity
      val resting = detailBoundsBySha[activeSha] ?: return PageTransform.Identity
      if (resting.width <= 0f) return PageTransform.Identity
      val scale = (hero.width / resting.width).coerceIn(0.2f, 1.25f)
      val tx = hero.center.x - resting.center.x * scale
      val ty = hero.center.y - resting.center.y * scale
      return PageTransform(scale = scale, translationX = tx, translationY = ty)
    }

  /**
   * Live 4-corner radii in pixels matching the actual display/window corners at rest, `0px` at
   * the sharp Gallery cell, and smoothly rounded floating card corners during drag.
   */
  val containerCornerRadiiPx: ScreenCornerRadiiPx
    get() {
      val screenCorners = cellRegistry.screenCorners
      return when (phase) {
        VisitPhase.Resting -> screenCorners
        VisitPhase.Opening -> {
          val clip = containerClipRect ?: return openStartCorners
          val rootW = cellRegistry.rootSize()?.width ?: return openStartCorners
          val denom = (rootW - openStartWidthPx).coerceAtLeast(1f)
          val progress = ((clip.width - openStartWidthPx) / denom).coerceIn(0f, 1f)
          lerpCorners(openStartCorners, screenCorners, progress)
        }
        VisitPhase.Dragging, VisitPhase.SnappingBack -> {
          val frac = dragFractionState.coerceIn(0f, 1f)
          val target = floatingDragCorners(screenCorners)
          lerpCorners(screenCorners, target, frac)
        }
        VisitPhase.Closing -> {
          val clip = containerClipRect ?: return ScreenCornerRadiiPx.Zero
          val denom = (closeStartWidthPx - closeTargetWidthPx).coerceAtLeast(1f)
          val remaining = ((clip.width - closeTargetWidthPx) / denom).coerceIn(0f, 1f)
          lerpCorners(ScreenCornerRadiiPx.Zero, closeStartCorners, remaining)
        }
      }
    }

  val containerElevationDp: Dp
    get() = when (phase) {
      VisitPhase.Resting -> 0.dp
      VisitPhase.Opening -> {
        val clip = containerClipRect ?: return 0.dp
        val rootW = cellRegistry.rootSize()?.width ?: return 0.dp
        val denom = (rootW - openStartWidthPx).coerceAtLeast(1f)
        val progress = ((clip.width - openStartWidthPx) / denom).coerceIn(0f, 1f)
        lerp(0f, 18f, progress).dp
      }
      VisitPhase.Dragging, VisitPhase.SnappingBack -> 18.dp
      VisitPhase.Closing -> {
        val clip = containerClipRect ?: return 0.dp
        val denom = (closeStartWidthPx - closeTargetWidthPx).coerceAtLeast(1f)
        val remaining = ((clip.width - closeTargetWidthPx) / denom).coerceIn(0f, 1f)
        lerp(0f, 18f, remaining).dp
      }
    }

  /** Subtle dark dim scrim on the underlying Gallery/Search page behind the opaque Detail card. */
  val backdropScrimAlpha: Float
    get() = when (phase) {
      VisitPhase.Resting -> 0f
      VisitPhase.Opening -> {
        val clip = containerClipRect ?: return 0f
        val rootW = cellRegistry.rootSize()?.width ?: return 0f
        val denom = (rootW - openStartWidthPx).coerceAtLeast(1f)
        val progress = ((clip.width - openStartWidthPx) / denom).coerceIn(0f, 1f)
        progress * MAX_BACKDROP_SCRIM_ALPHA
      }
      VisitPhase.Dragging, VisitPhase.SnappingBack -> {
        val frac = dragFractionState.coerceIn(0f, 1f)
        (1f - frac) * MAX_BACKDROP_SCRIM_ALPHA
      }
      VisitPhase.Closing -> {
        val clip = containerClipRect ?: return 0f
        val denom = (closeStartWidthPx - closeTargetWidthPx).coerceAtLeast(1f)
        val remaining = ((clip.width - closeTargetWidthPx) / denom).coerceIn(0f, 1f)
        remaining * closeStartScrimAlpha
      }
    }

  val overlayClipTopPx: Float?
    get() {
      if (phase != VisitPhase.Opening) return null
      val localDelta = openContentOffsetReader?.invoke() ?: Offset.Zero
      if (localDelta.y >= -0.5f) return null
      val viewportTop = detailViewportTop ?: return null
      val pt = pageTransform
      return viewportTop * pt.scale + pt.translationY
    }

  private fun floatingDragCorners(screen: ScreenCornerRadiiPx): ScreenCornerRadiiPx =
    ScreenCornerRadiiPx(
      topLeft = maxOf(screen.topLeft, minDragCornerPx),
      topRight = maxOf(screen.topRight, minDragCornerPx),
      bottomRight = maxOf(screen.bottomRight, minDragCornerPx),
      bottomLeft = maxOf(screen.bottomLeft, minDragCornerPx),
    )

  fun registerDetailViewportTop(coords: LayoutCoordinates) {
    val root = cellRegistry.rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    if (phase != VisitPhase.Resting && phase != VisitPhase.Opening) return
    if (phase == VisitPhase.Resting || !openAnimationLaunched) {
      detailViewportTop = root.localBoundingBoxOf(coords, clipBounds = false).top
    }
  }

  fun registerDetailHeroBounds(sha256: String, coords: LayoutCoordinates) {
    val root = cellRegistry.rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    val isUnscaled = phase == VisitPhase.Resting || (phase == VisitPhase.Opening && !openAnimationLaunched)
    if (!isUnscaled) return

    val rect = root.localBoundingBoxOf(coords, clipBounds = false)
    if (rect.width <= 0f || rect.height <= 0f) return
    detailBoundsBySha[sha256] = rect

    if (activeSha == sha256 && phase == VisitPhase.Opening && !openAnimationLaunched) {
      openAnimationLaunched = true
      launchOpenAnimation(rect)
    }
  }

  fun onTargetCellMoved(newCellRect: Rect) {
    if (phase != VisitPhase.Closing) return
    targetAnchorTopLeft?.let { anchor ->
      targetScrollDelta = newCellRect.topLeft - anchor
    }
  }

  fun syncActiveHero(sha256: String, mediaFile: File?) {
    if (phase == VisitPhase.Closing || phase == VisitPhase.Dragging) return
    if (activeSha == sha256) {
      if (activeMediaFile == null && mediaFile != null) activeMediaFile = mediaFile
      return
    }

    if (phase == VisitPhase.Opening || phase == VisitPhase.SnappingBack) {
      resetToResting()
    }

    activeSha = sha256
    activeMediaFile = mediaFile
  }

  private fun resetToResting() {
    cancelJobs()
    heroRectState = null
    containerRectState = null
    dragFractionState = 0f
    dragOffset = Offset.Zero
    predictiveBackStartOffset = Offset.Zero
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero
    phase = VisitPhase.Resting
  }

  private fun runFrameLoop(onSettled: () -> Unit) {
    cancelJobs()
    frameJob = scope.launch {
      val durationScale = currentCoroutineContext()[MotionDurationScale]
      while (heroRectAnim.isRunning || containerRectAnim.isRunning || dragFractionAnim.isRunning) {
        withFrameNanos { frameNanos ->
          lastMotionNanos = frameNanos
          val scale = durationScale?.scaleFactor ?: 1f
          if (heroRectAnim.isRunning) {
            heroRectAnim.advance(frameNanos, scale)
            heroRectState = heroRectAnim.value
          }
          if (containerRectAnim.isRunning) {
            containerRectAnim.advance(frameNanos, scale)
            containerRectState = containerRectAnim.value
          }
          if (dragFractionAnim.isRunning) {
            dragFractionAnim.advance(frameNanos, scale)
            dragFractionState = dragFractionAnim.value
          }
        }
      }
      frameJob = null
      onSettled()
    }
  }

  private fun launchOpenAnimation(targetHeroRect: Rect) {
    val startHero = heroRectState ?: initialHeroRect ?: targetHeroRect
    val startContainer = containerRectState ?: initialContainerRect ?: startHero
    val rootSize = cellRegistry.rootSize()
    val targetContainer = if (rootSize != null) {
      Rect(0f, 0f, rootSize.width, rootSize.height)
    } else {
      targetHeroRect
    }

    openStartWidthPx = startContainer.width
    targetAnchorTopLeft = targetHeroRect.topLeft
    targetScrollDelta = Offset.Zero

    heroRectState = startHero
    containerRectState = startContainer
    dragFractionState = 0f

    heroRectAnim.animateWithValueVelocity(
      from = startHero,
      to = targetHeroRect,
      spec = HeroOpenSpring,
      initialVelocity = initialHeroVelocity,
    )
    containerRectAnim.animateWithValueVelocity(
      from = startContainer,
      to = targetContainer,
      spec = HeroOpenSpring,
      initialVelocity = initialHeroVelocity,
    )
    dragFractionAnim.snapTo(0f)

    runFrameLoop {
      if (phase == VisitPhase.Opening) {
        resetToResting()
      }
    }
  }

  fun beginDirectDrag(sha256: String): Offset? {
    if (phase == VisitPhase.Closing || activeSha != sha256) return null
    val resting = detailBoundsBySha[sha256] ?: return null

    val current = heroOverlayRect ?: currentHeroRect ?: resting
    val initialOffset = current.center - resting.center

    cancelJobs()
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero
    heroDragTracker.reset()
    containerDragTracker.reset()
    lastMotionNanos = null

    dragOffset = initialOffset
    phase = VisitPhase.Dragging
    applyDragRects(resting, dragOffset, forcedProgress = null)
    return dragOffset
  }

  fun updateDirectDrag(offset: Offset) {
    if (phase != VisitPhase.Dragging) return
    val resting = detailBoundsBySha[activeSha] ?: return
    dragOffset = offset
    applyDragRects(resting, offset, forcedProgress = null)
  }

  fun updatePredictiveBack(sha256: String, offset: Offset, progress: Float) {
    if (phase == VisitPhase.Closing || activeSha != sha256) return
    val resting = detailBoundsBySha[sha256] ?: return
    if (phase != VisitPhase.Dragging) {
      val current = heroOverlayRect ?: currentHeroRect ?: resting
      predictiveBackStartOffset = current.center - resting.center
      cancelJobs()
      targetAnchorTopLeft = null
      targetScrollDelta = Offset.Zero
      heroDragTracker.reset()
      containerDragTracker.reset()
      lastMotionNanos = null
      phase = VisitPhase.Dragging
    }
    dragOffset = predictiveBackStartOffset + offset
    applyDragRects(resting, dragOffset, forcedProgress = progress.coerceIn(0f, 1f))
  }

  private fun applyDragRects(restingHero: Rect, offset: Offset, forcedProgress: Float?) {
    val manualFraction = if (forcedProgress != null) {
      (maxOf(abs(offset.x), abs(offset.y)) / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    } else {
      (offset.y / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }
    val fraction = if (forcedProgress != null) maxOf(manualFraction, forcedProgress) else manualFraction
    val scale = lerp(1f, 0.72f, fraction)
    val rootSize = cellRegistry.rootSize()
    // Anchor drag scaling around the visible center of the hero so images taller than the window
    // (e.g. in split-screen) don't pivot off the bottom edge of the screen.
    val pivot = if (rootSize != null) {
      val visTop = restingHero.top.coerceIn(0f, rootSize.height)
      val visBottom = restingHero.bottom.coerceIn(visTop, rootSize.height)
      Offset(restingHero.center.x, (visTop + visBottom) * 0.5f)
    } else {
      restingHero.center
    }

    val nextHero = scaleAndTranslateRect(restingHero, pivot, scale, offset)
    val nextContainer = if (rootSize != null) {
      scaleAndTranslateRect(Rect(0f, 0f, rootSize.width, rootSize.height), pivot, scale, offset)
    } else {
      nextHero
    }
    val nowNanos = System.nanoTime()
    heroDragTracker.add(nowNanos, nextHero)
    containerDragTracker.add(nowNanos, nextContainer)
    lastMotionNanos = nowNanos

    heroRectAnim.snapTo(nextHero)
    containerRectAnim.snapTo(nextContainer)
    dragFractionAnim.snapTo(fraction)
    heroRectState = nextHero
    containerRectState = nextContainer
    dragFractionState = fraction
  }

  fun finishDirectDrag(velocity: Velocity, onClosed: () -> Unit) {
    if (phase != VisitPhase.Dragging) return
    if (shouldCommitHeroPullDownDismiss(dragOffset.y, velocity.y, dismissThresholdPx)) {
      startClosing(velocity = velocity, onClosed = onClosed)
    } else {
      cancelDrag(velocity = velocity)
    }
  }

  private fun resolveHandoffVelocity(
    fromPhase: VisitPhase,
    pointerVelocity: Velocity,
    tracker: BoundsVelocityTracker,
    anim: SpecAnimation<Rect, *>,
  ): Rect {
    if (fromPhase == VisitPhase.Dragging) {
      val tracked = tracker.velocityRect(
        nowNanos = System.nanoTime(),
        maxSpeedPxPerSec = maxVelocityPxPerSec,
      )
      if (tracked != Rect.Zero) return tracked
      val vx = pointerVelocity.x.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
      val vy = pointerVelocity.y.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
      return Rect(vx, vy, vx, vy)
    }
    if (fromPhase == VisitPhase.Opening || fromPhase == VisitPhase.SnappingBack) {
      val v = anim.velocityAsValue
      return Rect(
        left = v.left.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec),
        top = v.top.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec),
        right = v.right.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec),
        bottom = v.bottom.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec),
      )
    }
    val vx = pointerVelocity.x.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
    val vy = pointerVelocity.y.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
    return Rect(vx, vy, vx, vy)
  }

  fun cancelDrag(velocity: Velocity = Velocity.Zero) {
    if (phase != VisitPhase.Dragging) return
    val restingHero = detailBoundsBySha[activeSha]
    val rootSize = cellRegistry.rootSize()
    val screenRect = rootSize?.let { Rect(0f, 0f, it.width, it.height) }
    val startHero = currentHeroRect
    val startContainer = containerClipRect ?: screenRect
    val startDragFrac = dragFractionState.coerceIn(0f, 1f)

    if (restingHero == null || startHero == null || startContainer == null || screenRect == null) {
      resetToResting()
      return
    }

    val heroVel = resolveHandoffVelocity(VisitPhase.Dragging, velocity, heroDragTracker, heroRectAnim)
    val containerVel = resolveHandoffVelocity(VisitPhase.Dragging, velocity, containerDragTracker, containerRectAnim)
    val handoffStartNanos = if (heroVel != Rect.Zero) lastMotionNanos else null

    phase = VisitPhase.SnappingBack
    heroRectState = startHero
    containerRectState = startContainer
    dragFractionState = startDragFrac

    heroRectAnim.animateWithValueVelocity(
      from = startHero,
      to = restingHero,
      spec = HeroSnapBackSpring,
      initialVelocity = heroVel,
      startNanos = handoffStartNanos,
    )
    containerRectAnim.animateWithValueVelocity(
      from = startContainer,
      to = screenRect,
      spec = HeroSnapBackSpring,
      initialVelocity = containerVel,
      startNanos = handoffStartNanos,
    )
    dragFractionAnim.animate(
      from = startDragFrac,
      to = 0f,
      spec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
      startNanos = handoffStartNanos,
    )

    runFrameLoop {
      if (phase == VisitPhase.SnappingBack) {
        resetToResting()
      }
    }
  }

  /**
   * 100% symmetric close from ANY phase (`Resting`, `Dragging`, `SnappingBack`, or `Opening`):
   * - Starts from the exact current 4-corner radii (`screenCorners` on Back button, floating drag
   *   corners on drag-release, or mid-open corners on mid-Opening cancel) and interpolates smoothly
   *   down to `0px` as `containerRect` shrinks into `targetCell`.
   */
  fun startClosing(
    velocity: Velocity = Velocity.Zero,
    onClosed: () -> Unit,
  ) {
    if (phase == VisitPhase.Closing) return

    val fromPhase = phase
    val rootSize = cellRegistry.rootSize()
    val restingHero = detailBoundsBySha[activeSha]
    val targetCell = cellRegistry.cellRectFor(activeSha)
    val screenRect = rootSize?.let { Rect(0f, 0f, it.width, it.height) }

    val startHeroRect = heroOverlayRect ?: currentHeroRect ?: restingHero
    val startContainerRect = containerClipRect ?: screenRect
    val startCorners = containerCornerRadiiPx
    val startScrimAlpha = if (fromPhase == VisitPhase.Resting) MAX_BACKDROP_SCRIM_ALPHA else backdropScrimAlpha
    val heroVel = resolveHandoffVelocity(fromPhase, velocity, heroDragTracker, heroRectAnim)
    val containerVel = resolveHandoffVelocity(fromPhase, velocity, containerDragTracker, containerRectAnim)
    val handoffStartNanos = if (heroVel != Rect.Zero) lastMotionNanos else null

    cancelJobs()
    phase = VisitPhase.Closing
    // Notify owner synchronously on Frame 0 so Back ownership hands off with zero delay.
    onStartClosing()

    val startVisible = startHeroRect != null &&
      startHeroRect.width > 0f &&
      startHeroRect.height > 0f &&
      (rootSize == null || (startHeroRect.bottom > 0f && startHeroRect.top < rootSize.height))

    if (startHeroRect == null || !startVisible || targetCell == null || targetCell.width <= 0f) {
      onClosed()
      return
    }

    val containerStart = startContainerRect ?: startHeroRect
    closeStartCorners = startCorners
    closeStartScrimAlpha = startScrimAlpha
    closeStartWidthPx = containerStart.width
    closeTargetWidthPx = targetCell.width
    targetAnchorTopLeft = targetCell.topLeft
    targetScrollDelta = Offset.Zero

    heroRectState = startHeroRect
    containerRectState = containerStart
    dragFractionState = 0f

    heroRectAnim.animateWithValueVelocity(
      from = startHeroRect,
      to = targetCell,
      spec = HeroCloseSpring,
      initialVelocity = heroVel,
      startNanos = handoffStartNanos,
    )
    containerRectAnim.animateWithValueVelocity(
      from = containerStart,
      to = targetCell,
      spec = HeroCloseSpring,
      initialVelocity = containerVel,
      startNanos = handoffStartNanos,
    )
    dragFractionAnim.snapTo(0f)

    runFrameLoop {
      cancelJobs()
      onClosed()
    }
  }

  fun cancelAll() {
    cancelJobs()
  }

  private fun cancelJobs() {
    frameJob?.cancel()
    frameJob = null
  }
}

private const val MAX_BACKDROP_SCRIM_ALPHA = 0.18f

private fun scaleAndTranslateRect(
  rect: Rect,
  pivot: Offset,
  scale: Float,
  translation: Offset,
): Rect = Rect(
  left = pivot.x + (rect.left - pivot.x) * scale + translation.x,
  top = pivot.y + (rect.top - pivot.y) * scale + translation.y,
  right = pivot.x + (rect.right - pivot.x) * scale + translation.x,
  bottom = pivot.y + (rect.bottom - pivot.y) * scale + translation.y,
)
