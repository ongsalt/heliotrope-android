package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

val LocalHeroTransitionController = compositionLocalOf<HeroTransitionController?> { null }

enum class HeroPhase {
  Idle,
  Opening,
  Resting,
  Dragging,
  SnappingBack,
}

data class ActiveHeroSpec(
  val sha256: String,
  val mediaFile: File?,
)

/**
 * Independent closing flight so an image flying back into its Gallery cell keeps animating
 * smoothly even if the user immediately opens another image (or multiple images in rapid succession).
 */
@Stable
class ClosingHeroFlight(
  val id: Long,
  val sha256: String,
  val mediaFile: File?,
  startRect: Rect,
  private val targetRect: Rect,
  startDecoration: Float,
) {
  private val rectAnim = Animatable(startRect, Rect.VectorConverter)
  private val decorationAnim = Animatable(startDecoration)

  private var liveRect by mutableStateOf<Rect?>(startRect)
  private var liveDecoration by mutableStateOf<Float?>(startDecoration)
  private var targetScrollDelta by mutableStateOf(Offset.Zero)
  private val targetAnchorTopLeft: Offset = targetRect.topLeft

  private var rectJob: Job? = null
  private var decorationJob: Job? = null

  val displayRect: Rect
    get() {
      val base = liveRect ?: rectAnim.value
      return if (liveRect == null && targetScrollDelta != Offset.Zero) {
        base.translate(targetScrollDelta)
      } else {
        base
      }
    }

  val rectVelocity: Rect
    get() = rectAnim.velocity

  val decorationProgress: Float
    get() = (liveDecoration ?: decorationAnim.value).coerceIn(0f, 1f)

  val cornerDp: Dp
    get() = lerp(0f, 20f, decorationProgress).dp

  val elevationDp: Dp
    get() = lerp(0f, 16f, decorationProgress).dp

  fun updateTargetCellRect(newCellRect: Rect) {
    targetScrollDelta = newCellRect.topLeft - targetAnchorTopLeft
  }

  fun start(
    scope: CoroutineScope,
    initialVelocity: Rect,
    onFinished: () -> Unit,
  ) {
    val startRect = liveRect ?: rectAnim.value
    val startDeco = liveDecoration ?: decorationAnim.value

    decorationJob = scope.launch {
      decorationAnim.snapTo(startDeco)
      liveDecoration = null
      if (startDeco > 0.001f) {
        decorationAnim.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        )
      }
    }

    rectJob = scope.launch {
      rectAnim.snapTo(startRect)
      liveRect = null
      rectAnim.animateTo(
        targetValue = targetRect,
        animationSpec = HeroCloseSpring,
        initialVelocity = initialVelocity,
      )
      onFinished()
    }
  }

  fun cancel() {
    rectJob?.cancel()
    rectJob = null
    decorationJob?.cancel()
    decorationJob = null
  }
}

/**
 * Single-source-of-truth, 100% interruptible 2D hero zoom & finger-follow engine supporting
 * concurrent in-flight images (e.g., one or more closing flights + an opening hero simultaneously).
 */
@Stable
class HeroTransitionController(
  private val scope: CoroutineScope,
  val dismissThresholdPx: Float,
  val edgeGuardPx: Float,
  private val maxVelocityPxPerSec: Float,
) {
  /** Root container coordinates shared by Gallery cells, Detail hero slot, and HeroFlightOverlay. */
  var rootCoords: LayoutCoordinates? = null

  private val cellBounds = HashMap<String, Rect>()
  private val detailBoundsBySha = HashMap<String, Rect>()

  /** Currently mounted PostDetail hero slot bounds for [activeHero] in [rootCoords] space. */
  val detailHeroBounds: Rect?
    get() = activeHero?.sha256?.let { detailBoundsBySha[it] }

  /** Top edge of PostDetail's scroll viewport (below TopAppBar) in [rootCoords] space. */
  var detailViewportTop by mutableStateOf<Float?>(null)
    private set

  var activeHero by mutableStateOf<ActiveHeroSpec?>(null)
    private set

  var phase by mutableStateOf(HeroPhase.Idle)
    private set

  /** All concurrently running close flights (e.g. previous post landing while new post opens). */
  val closingFlights = mutableStateListOf<ClosingHeroFlight>()

  private val rectAnim = Animatable(Rect.Zero, Rect.VectorConverter)
  private val chromeAlphaAnim = Animatable(0f)
  private val decorationAnim = Animatable(0f)

  /** Synchronous rect during active finger drag / OS predictive back (zero coroutine lag). */
  private var liveDragRect by mutableStateOf<Rect?>(null)
  private var liveChromeAlpha by mutableStateOf<Float?>(null)
  private var liveDecorationProgress by mutableStateOf<Float?>(null)

  /** Pure visual backdrop fade after PostDetail unmounts (zero touch-blocking on Gallery). */
  private val exitingBackdropAnim = Animatable(0f)
  private var liveExitingBackdrop by mutableStateOf<Float?>(null)
  private var exitingBackdropJob: Job? = null

  /** Base resting rect captured at the start of a drag or predictive back gesture. */
  private var dragBaseRect: Rect? = null
  private var dragOffset = Offset.Zero

  /** Tracks live scroll translation of the destination slot while a spring flight is running. */
  private var targetAnchorTopLeft: Offset? = null
  private var targetScrollDelta by mutableStateOf(Offset.Zero)

  private var rectJob: Job? = null
  private var chromeJob: Job? = null
  private var decorationJob: Job? = null
  private var pendingOpenVelocity = Rect.Zero
  private var nextFlightId = 1L

  val activeSha: String?
    get() = activeHero?.sha256

  /** Exact rect currently drawn by [HeroFlightOverlay] for the active hero in [rootCoords] space. */
  val displayRect: Rect?
    get() {
      if (phase == HeroPhase.Idle || phase == HeroPhase.Resting) return null
      val base = liveDragRect ?: rectAnim.value
      if (base.width <= 0f || base.height <= 0f) return null
      return if (liveDragRect == null && targetScrollDelta != Offset.Zero) {
        base.translate(targetScrollDelta)
      } else {
        base
      }
    }

  /** Optional top clip edge when user scrolls PostDetail underneath the TopAppBar mid-flight. */
  val overlayClipTopPx: Float?
    get() = if (
      (phase == HeroPhase.Opening || phase == HeroPhase.SnappingBack) &&
      targetScrollDelta.y < -0.5f
    ) {
      detailViewportTop
    } else {
      null
    }

  /** True when [HeroFlightOverlay] owns drawing the active hero (so Detail slot hides). */
  val isOverlayActive: Boolean
    get() = phase != HeroPhase.Idle && phase != HeroPhase.Resting

  /** True when Gallery cell [sha256] should stay hidden (open in Detail OR flying home). */
  fun shouldHideGalleryCell(sha256: String): Boolean =
    activeHero?.sha256 == sha256 || closingFlights.any { it.sha256 == sha256 }

  /** True when PostDetail hero [sha256] should hide its in-scroll image because overlay owns it. */
  fun shouldHideDetailHero(sha256: String): Boolean =
    (activeHero?.sha256 == sha256 && isOverlayActive) || closingFlights.any { it.sha256 == sha256 }

  val chromeAlpha: Float
    get() = (liveChromeAlpha ?: chromeAlphaAnim.value).coerceIn(0f, 1f)

  val exitingBackdropAlpha: Float
    get() = (liveExitingBackdrop ?: exitingBackdropAnim.value).coerceIn(0f, 1f)

  private val decorationProgress: Float
    get() = (liveDecorationProgress ?: decorationAnim.value).coerceIn(0f, 1f)

  val heroCornerDp: Dp
    get() = lerp(0f, 20f, decorationProgress).dp

  val heroElevationDp: Dp
    get() = lerp(0f, 16f, decorationProgress).dp

  fun registerCellBounds(sha256: String, coords: LayoutCoordinates) {
    val root = rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    val rect = root.localBoundingBoxOf(coords, clipBounds = false)
    cellBounds[sha256] = rect
    closingFlights.forEach { flight ->
      if (flight.sha256 == sha256) {
        flight.updateTargetCellRect(rect)
      }
    }
  }

  fun registerDetailViewportTop(coords: LayoutCoordinates) {
    val root = rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    detailViewportTop = root.localBoundingBoxOf(coords, clipBounds = false).top
  }

  fun registerDetailHeroBounds(sha256: String, coords: LayoutCoordinates) {
    val root = rootCoords ?: return
    if (!root.isAttached || !coords.isAttached) return
    val rect = root.localBoundingBoxOf(coords, clipBounds = false)
    if (rect.width <= 0f || rect.height <= 0f) return
    detailBoundsBySha[sha256] = rect

    if (activeHero?.sha256 == sha256) {
      when {
        phase == HeroPhase.Opening && rectJob == null -> {
          val vel = pendingOpenVelocity
          pendingOpenVelocity = Rect.Zero
          launchOpenAnimation(rect, initialVelocity = vel)
        }
        phase == HeroPhase.Opening || phase == HeroPhase.SnappingBack -> {
          targetAnchorTopLeft?.let { anchor ->
            targetScrollDelta = rect.topLeft - anchor
          }
        }
      }
    }
  }

  /**
   * Syncs the active hero when the user swipes horizontally inside `PostDetail`'s `HorizontalPager`,
   * so Gallery underneath hides the new active cell and dismissing flies straight into it!
   */
  fun syncActiveHero(sha256: String, mediaFile: File?) {
    if (activeHero?.sha256 == sha256) return
    if (phase == HeroPhase.Dragging) return

    if (phase == HeroPhase.Opening || phase == HeroPhase.SnappingBack) {
      rectJob?.cancel()
      rectJob = null
      chromeJob?.cancel()
      chromeJob = null
      decorationJob?.cancel()
      decorationJob = null
      liveDragRect = null
      liveChromeAlpha = null
      liveDecorationProgress = null
      targetAnchorTopLeft = null
      targetScrollDelta = Offset.Zero
      scope.launch {
        chromeAlphaAnim.snapTo(1f)
        decorationAnim.snapTo(0f)
      }
    }

    activeHero = ActiveHeroSpec(sha256 = sha256, mediaFile = mediaFile)
    phase = HeroPhase.Resting
  }

  fun openPost(sha256: String, mediaFile: File?, onPushRoute: () -> Unit) {
    // Catch an in-flight closing animation for the SAME post mid-air with its exact rect & velocity!
    val existingClosing = closingFlights.lastOrNull { it.sha256 == sha256 }
    val currentVelocity: Rect
    val startRect: Rect?
    val startDecoration: Float

    if (existingClosing != null) {
      startRect = existingClosing.displayRect
      currentVelocity = existingClosing.rectVelocity
      startDecoration = existingClosing.decorationProgress
      existingClosing.cancel()
      closingFlights.remove(existingClosing)
    } else {
      startRect = cellBounds[sha256]
      currentVelocity = Rect.Zero
      startDecoration = 0f
    }

    // Clear any lingering exit backdrop immediately when opening a new post.
    exitingBackdropJob?.cancel()
    exitingBackdropJob = null
    liveExitingBackdrop = 0f
    scope.launch {
      exitingBackdropAnim.snapTo(0f)
      liveExitingBackdrop = null
    }

    rectJob?.cancel()
    rectJob = null
    chromeJob?.cancel()
    chromeJob = null
    decorationJob?.cancel()
    decorationJob = null
    liveDragRect = null
    liveChromeAlpha = null
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero
    dragBaseRect = null
    dragOffset = Offset.Zero

    liveDecorationProgress = startDecoration
    decorationJob = scope.launch {
      decorationAnim.snapTo(startDecoration)
      liveDecorationProgress = null
      if (startDecoration > 0.001f) {
        decorationAnim.animateTo(0f, animationSpec = tween(160, easing = FastOutSlowInEasing))
      }
      decorationJob = null
    }

    activeHero = ActiveHeroSpec(sha256 = sha256, mediaFile = mediaFile)
    detailBoundsBySha.remove(sha256)

    if (startRect != null && startRect.width > 0f && startRect.height > 0f) {
      phase = HeroPhase.Opening
      pendingOpenVelocity = currentVelocity
      liveDragRect = startRect
      liveChromeAlpha = 0f
      chromeJob = scope.launch {
        chromeAlphaAnim.snapTo(0f)
        liveChromeAlpha = null
        chromeAlphaAnim.animateTo(1f, animationSpec = tween(220))
        chromeJob = null
      }
      onPushRoute()

      val knownTarget = detailBoundsBySha[sha256]
      if (knownTarget != null) {
        val vel = pendingOpenVelocity
        pendingOpenVelocity = Rect.Zero
        launchOpenAnimation(knownTarget, initialVelocity = vel)
      }
    } else {
      phase = HeroPhase.Resting
      scope.launch { chromeAlphaAnim.snapTo(1f) }
      onPushRoute()
    }
  }

  private fun launchOpenAnimation(
    targetRect: Rect,
    initialVelocity: Rect = Rect.Zero,
  ) {
    val start = displayRect ?: rectAnim.value
    liveDragRect = start
    targetAnchorTopLeft = targetRect.topLeft
    targetScrollDelta = Offset.Zero
    rectJob?.cancel()
    rectJob = scope.launch {
      if (start.width > 0f && start.height > 0f) {
        rectAnim.snapTo(start)
      }
      liveDragRect = null
      rectAnim.animateTo(
        targetValue = targetRect,
        animationSpec = HeroOpenSpring,
        initialVelocity = initialVelocity,
      )
      if (phase == HeroPhase.Opening) {
        phase = HeroPhase.Resting
        targetAnchorTopLeft = null
        targetScrollDelta = Offset.Zero
        rectJob = null
      }
    }
  }

  /**
   * Begins a direct 2D drag (or catches an active snap-back / opening flight seamlessly!).
   * Returns the initial offset relative to the resting hero center, or `null` if the hero
   * is not ready to be dragged yet.
   */
  fun beginDirectDrag(sha256: String): Offset? {
    if (activeHero?.sha256 != sha256) return null
    val resting = detailBoundsBySha[sha256] ?: return null

    val currentRect = displayRect ?: resting
    rectJob?.cancel()
    rectJob = null
    chromeJob?.cancel()
    chromeJob = null
    decorationJob?.cancel()
    decorationJob = null
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero

    dragBaseRect = resting
    dragOffset = currentRect.center - resting.center
    phase = HeroPhase.Dragging
    applyDragTransform(dragOffset, forcedProgress = null)
    return dragOffset
  }

  fun updateDirectDrag(offset: Offset) {
    if (phase != HeroPhase.Dragging) return
    dragOffset = offset
    applyDragTransform(offset, forcedProgress = null)
  }

  fun updatePredictiveBack(sha256: String, offset: Offset, progress: Float) {
    if (activeHero?.sha256 != sha256) return
    val resting = detailBoundsBySha[sha256] ?: return
    if (phase != HeroPhase.Dragging) {
      rectJob?.cancel()
      rectJob = null
      chromeJob?.cancel()
      chromeJob = null
      decorationJob?.cancel()
      decorationJob = null
      targetAnchorTopLeft = null
      targetScrollDelta = Offset.Zero
      dragBaseRect = resting
      phase = HeroPhase.Dragging
    }
    dragOffset = offset
    applyDragTransform(offset, forcedProgress = progress.coerceIn(0f, 1f))
  }

  private fun applyDragTransform(offset: Offset, forcedProgress: Float?) {
    val base = dragBaseRect ?: return
    val manualFraction = if (forcedProgress != null) {
      (maxOf(abs(offset.x), abs(offset.y)) / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    } else {
      (offset.y / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }
    val fraction = if (forcedProgress != null) maxOf(manualFraction, forcedProgress) else manualFraction
    val scale = lerp(1f, 0.68f, fraction)
    val w = base.width * scale
    val h = base.height * scale
    val cx = base.center.x + offset.x
    val cy = base.center.y + offset.y

    liveDecorationProgress = fraction
    liveDragRect = Rect(
      left = cx - w / 2f,
      top = cy - h / 2f,
      right = cx + w / 2f,
      bottom = cy + h / 2f,
    )
    liveChromeAlpha = (1f - fraction * 1.45f).coerceIn(0f, 1f)
  }

  fun finishDirectDrag(velocity: Velocity, onPopRoute: () -> Unit) {
    if (phase != HeroPhase.Dragging) return
    if (shouldCommitHeroPullDownDismiss(dragOffset.y, velocity.y, dismissThresholdPx)) {
      commitDismiss(velocity = velocity, onPopRoute = onPopRoute)
    } else {
      cancelDrag(velocity = velocity)
    }
  }

  fun cancelDrag(velocity: Velocity = Velocity.Zero) {
    if (phase != HeroPhase.Dragging) return
    val target = activeHero?.sha256?.let { detailBoundsBySha[it] } ?: dragBaseRect
    val start = displayRect ?: rectAnim.value
    val startAlpha = liveChromeAlpha ?: chromeAlphaAnim.value
    val startDecoration = liveDecorationProgress ?: decorationAnim.value

    if (target == null || start.width <= 0f) {
      liveDragRect = null
      liveChromeAlpha = null
      liveDecorationProgress = null
      targetAnchorTopLeft = null
      targetScrollDelta = Offset.Zero
      phase = HeroPhase.Resting
      dragOffset = Offset.Zero
      return
    }

    phase = HeroPhase.SnappingBack
    liveDragRect = start
    liveChromeAlpha = startAlpha
    liveDecorationProgress = startDecoration
    targetAnchorTopLeft = target.topLeft
    targetScrollDelta = Offset.Zero
    val vx = velocity.x.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
    val vy = velocity.y.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)

    rectJob?.cancel()
    rectJob = scope.launch {
      rectAnim.snapTo(start)
      liveDragRect = null
      rectAnim.animateTo(
        targetValue = target,
        animationSpec = HeroSnapBackSpring,
        initialVelocity = Rect(vx, vy, vx, vy),
      )
      if (phase == HeroPhase.SnappingBack) {
        phase = HeroPhase.Resting
        targetAnchorTopLeft = null
        targetScrollDelta = Offset.Zero
        dragOffset = Offset.Zero
        rectJob = null
      }
    }

    chromeJob?.cancel()
    chromeJob = scope.launch {
      chromeAlphaAnim.snapTo(startAlpha)
      liveChromeAlpha = null
      chromeAlphaAnim.animateTo(1f, animationSpec = tween(200))
      chromeJob = null
    }

    decorationJob?.cancel()
    decorationJob = scope.launch {
      decorationAnim.snapTo(startDecoration)
      liveDecorationProgress = null
      decorationAnim.animateTo(
        targetValue = 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
      )
      decorationJob = null
    }
  }

  /**
   * Spawns an independent [ClosingHeroFlight] from the EXACT current on-screen rect with
   * preserved 2D finger fling velocity, and immediately frees [activeHero] so the user can tap
   * any other image while this photo is still flying home!
   */
  fun commitDismiss(
    velocity: Velocity = Velocity.Zero,
    onPopRoute: () -> Unit,
  ) {
    val hero = activeHero
    if (hero == null) {
      onPopRoute()
      return
    }

    val startRect = displayRect ?: detailBoundsBySha[hero.sha256]
    val targetRect = cellBounds[hero.sha256]
    val startAlpha = liveChromeAlpha ?: chromeAlphaAnim.value
    val startDecoration = liveDecorationProgress ?: decorationAnim.value

    rectJob?.cancel()
    rectJob = null
    chromeJob?.cancel()
    chromeJob = null
    decorationJob?.cancel()
    decorationJob = null
    liveDragRect = null
    liveChromeAlpha = null
    liveDecorationProgress = null
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero
    dragBaseRect = null
    dragOffset = Offset.Zero

    // Free activeHero and unmount PostDetail immediately so Gallery is 100% live on Frame 0!
    activeHero = null
    phase = HeroPhase.Idle
    onPopRoute()

    // Softly dissolve any remaining background scrim (zero pointer interception!).
    exitingBackdropJob?.cancel()
    liveExitingBackdrop = startAlpha
    exitingBackdropJob = scope.launch {
      exitingBackdropAnim.snapTo(startAlpha)
      liveExitingBackdrop = null
      if (startAlpha > 0.01f) {
        exitingBackdropAnim.animateTo(0f, animationSpec = tween(140))
      }
      exitingBackdropJob = null
    }

    val rootHeight = rootCoords?.size?.height?.toFloat() ?: Float.MAX_VALUE
    val startIsVisible = startRect != null &&
      startRect.width > 0f &&
      startRect.height > 0f &&
      startRect.bottom > 0f &&
      startRect.top < rootHeight

    if (startRect == null || !startIsVisible || targetRect == null || targetRect.width <= 0f) {
      return
    }

    val vx = velocity.x.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
    val vy = velocity.y.coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)

    // Remove any stale closing flight for the same sha before launching the fresh one.
    closingFlights.filter { it.sha256 == hero.sha256 }.forEach { old ->
      old.cancel()
      closingFlights.remove(old)
    }

    val flight = ClosingHeroFlight(
      id = nextFlightId++,
      sha256 = hero.sha256,
      mediaFile = hero.mediaFile,
      startRect = startRect,
      targetRect = targetRect,
      startDecoration = startDecoration,
    )
    closingFlights.add(flight)
    flight.start(
      scope = scope,
      initialVelocity = Rect(vx, vy, vx, vy),
      onFinished = { closingFlights.remove(flight) },
    )
  }

  /** Hard-clears all active and closing flight state (e.g. post deleted or navigated away). */
  fun clearImmediately() {
    rectJob?.cancel()
    rectJob = null
    chromeJob?.cancel()
    chromeJob = null
    decorationJob?.cancel()
    decorationJob = null
    exitingBackdropJob?.cancel()
    exitingBackdropJob = null
    closingFlights.forEach { it.cancel() }
    closingFlights.clear()
    liveDragRect = null
    liveChromeAlpha = null
    liveDecorationProgress = null
    liveExitingBackdrop = 0f
    scope.launch {
      exitingBackdropAnim.snapTo(0f)
      liveExitingBackdrop = null
    }
    targetAnchorTopLeft = null
    targetScrollDelta = Offset.Zero
    dragBaseRect = null
    dragOffset = Offset.Zero
    detailBoundsBySha.clear()
    activeHero = null
    phase = HeroPhase.Idle
  }
}

@Composable
fun rememberHeroTransitionController(): HeroTransitionController {
  val scope = rememberCoroutineScope()
  val density = LocalDensity.current
  val dismissThresholdPx = with(density) { 220.dp.toPx() }
  val edgeGuardPx = with(density) { 28.dp.toPx() }
  val maxVelocityPxPerSec = with(density) { 2800.dp.toPx() }
  return remember(scope, dismissThresholdPx, edgeGuardPx, maxVelocityPxPerSec) {
    HeroTransitionController(
      scope = scope,
      dismissThresholdPx = dismissThresholdPx,
      edgeGuardPx = edgeGuardPx,
      maxVelocityPxPerSec = maxVelocityPxPerSec,
    )
  }
}
