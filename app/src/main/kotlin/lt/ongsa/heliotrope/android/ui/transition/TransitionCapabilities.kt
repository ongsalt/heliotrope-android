package lt.ongsa.heliotrope.android.ui.transition

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope

private const val PAGE_POP_GUARD_INITIAL_GAIN = 0.42f
private const val PAGE_POP_GUARD_MAX_TRAVEL_FRACTION = 0.26f
private const val PAGE_SLIDE_VELOCITY_BOOST = 1.5f

/**
 * Capability interface for transition controllers driven by OS predictive back gestures
 * (inspired by `caif`'s `PredictiveBackCapability`).
 */
interface PredictiveBackCapability {
  fun onPrepareBack() = Unit
  fun onEdgeBackProgress(
    rawDelta: Offset,
    progress: Float,
    swipeEdge: Int,
  )
  fun onEdgeBackCommit(velocity: Velocity, lastSwipeEdge: Int)
  fun onEdgeBackCancel(velocity: Velocity)
  fun onNonEdgeBack()
}

/**
 * Reusable `PredictiveBackHandler` bridge that:
 * - Detects non-edge Back presses (`EDGE_NONE` / `(0, 0)`) and delegates straight to [PredictiveBackCapability.onNonEdgeBack].
 * - Tracks 2D finger delta with `ev.frameTimeMillis` (fallback `SystemClock.uptimeMillis()`) for clean velocity handoff.
 * - Forwards exact cancellation velocity on mid-gesture cancel.
 */
@Composable
fun BindPredictiveBack(
  enabled: Boolean,
  target: PredictiveBackCapability,
) {
  PredictiveBackHandler(enabled = enabled) { backEvents ->
    target.onPrepareBack()
    var hasEdgeGesture = false
    var startTouchX: Float? = null
    var startTouchY: Float? = null
    var lastDelta: Offset? = null
    var lastEdge = BackEventCompat.EDGE_LEFT
    val velocityTracker = VelocityTracker()
    try {
      backEvents.collect { ev ->
        if (isNonEdgeBackEvent(ev)) return@collect
        hasEdgeGesture = true
        lastEdge = ev.swipeEdge
        val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
        val baseY = startTouchY ?: ev.touchY.also { startTouchY = it }
        val delta = Offset(ev.touchX - baseX, ev.touchY - baseY)
        if (delta != lastDelta) {
          lastDelta = delta
          val timeMs = ev.frameTimeMillis.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
          velocityTracker.addPosition(timeMs, delta)
        }
        target.onEdgeBackProgress(
          rawDelta = delta,
          progress = ev.progress,
          swipeEdge = ev.swipeEdge,
        )
      }
      if (!hasEdgeGesture) {
        target.onNonEdgeBack()
      } else {
        target.onEdgeBackCommit(
          velocity = velocityTracker.calculateVelocity(),
          lastSwipeEdge = lastEdge,
        )
      }
    } catch (_: CancellationException) {
      if (hasEdgeGesture) {
        target.onEdgeBackCancel(velocity = velocityTracker.calculateVelocity())
      }
    }
  }
}

/**
 * Self-contained state & capability controller for a horizontal slide-in/slide-out stack layer
 * (used by [PushLayerContainer]).
 */
@Stable
class PageSlideController(
  private val scope: CoroutineScope,
  private val maxVelocityPx: Float,
  initialWidthPx: Float,
  private val onStartClosing: () -> Unit,
  private val onPopped: () -> Unit,
  private val onBeforeGesturePop: (() -> Boolean)? = null,
) : PredictiveBackCapability {
  var widthPx: Float = initialWidthPx.coerceAtLeast(1f)
  var hasPopGuard: Boolean = false

  private val offsetX = TransitionFloat(initialWidthPx)

  var phase by mutableStateOf(PushLayerPhase.Entering)
    private set

  val currentOffsetX: Float
    get() = offsetX.value

  val isInteractive: Boolean
    get() = phase != PushLayerPhase.Closing

  private var swipeStartRawX = 0f
  private var swipeCurrentRawX = 0f
  private var backGestureStarted = false
  private var backStartRawX = 0f

  fun launchEnter() {
    offsetX.launchAnimateTo(
      scope = scope,
      targetValue = 0f,
      animationSpec = PageSlideEnterSpring,
    ) {
      if (phase == PushLayerPhase.Entering) {
        phase = PushLayerPhase.Resting
      }
    }
  }

  fun beginHorizontalSwipe() {
    val visualX = offsetX.value
    swipeStartRawX = if (hasPopGuard) {
      invertPopGuardResistance(visualX, widthPx)
    } else {
      visualX
    }
    swipeCurrentRawX = swipeStartRawX
    offsetX.value = visualX
    phase = PushLayerPhase.Dragging
  }

  fun updateHorizontalSwipe(deltaFromOriginX: Float) {
    swipeCurrentRawX = (swipeStartRawX + deltaFromOriginX).coerceAtLeast(0f)
    offsetX.value = if (hasPopGuard) {
      applyPopGuardResistance(swipeCurrentRawX, widthPx)
    } else {
      swipeCurrentRawX
    }
  }

  fun finishHorizontalSwipe(velocityX: Float) {
    val commitDistance = if (hasPopGuard) swipeCurrentRawX else offsetX.value
    if (shouldCommitPageSlideDismiss(commitDistance, velocityX, widthPx)) {
      commitPop(targetSign = 1f, velocityX = velocityX, fromGesture = true)
    } else {
      animateToRest(velocityX = if (hasPopGuard) velocityX * 0.35f else velocityX)
    }
  }

  fun animateToRest(velocityX: Float = 0f) {
    if (phase == PushLayerPhase.Closing) return
    phase = PushLayerPhase.SnappingBack
    offsetX.launchAnimateTo(
      scope = scope,
      targetValue = 0f,
      animationSpec = PageSlideEnterSpring,
      initialVelocity = velocityX.coerceIn(-maxVelocityPx, maxVelocityPx),
    ) {
      if (phase == PushLayerPhase.SnappingBack) {
        phase = PushLayerPhase.Resting
      }
    }
  }

  fun commitPop(
    targetSign: Float = 1f,
    velocityX: Float = 0f,
    fromGesture: Boolean = false,
  ) {
    if (phase == PushLayerPhase.Closing) return
    if (fromGesture && onBeforeGesturePop?.invoke() == false) {
      animateToRest(velocityX = 0f)
      return
    }
    // Mark logically closed SYNCHRONOUSLY on Frame 0 so Back & gesture ownership hands off
    // immediately to the next active layer underneath while this layer slides out visually.
    phase = PushLayerPhase.Closing
    onStartClosing()

    offsetX.launchAnimateTo(
      scope = scope,
      targetValue = targetSign * widthPx,
      animationSpec = PageSlidePopSpring,
      initialVelocity = (velocityX * PAGE_SLIDE_VELOCITY_BOOST).coerceIn(-maxVelocityPx, maxVelocityPx),
      stopOnTargetReached = true,
      onFinished = onPopped,
    )
  }

  override fun onPrepareBack() {
    backGestureStarted = false
  }

  override fun onEdgeBackProgress(rawDelta: Offset, progress: Float, swipeEdge: Int) {
    if (!backGestureStarted) {
      backGestureStarted = true
      val visualX = offsetX.value
      backStartRawX = if (hasPopGuard) {
        invertPopGuardResistance(visualX, widthPx)
      } else {
        visualX
      }
      offsetX.value = visualX
    }
    phase = PushLayerPhase.Dragging
    val sign = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    val dx = if (abs(rawDelta.x) > 1f) rawDelta.x else sign * progress * widthPx * 0.5f
    val targetRawX = backStartRawX + dx
    offsetX.value = if (hasPopGuard) applyPopGuardResistance(targetRawX, widthPx) else targetRawX
  }

  override fun onEdgeBackCommit(velocity: Velocity, lastSwipeEdge: Int) {
    backGestureStarted = false
    val finalX = offsetX.value
    val fallbackSign = if (lastSwipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    val exitSign = if (abs(finalX) > 2f) {
      if (finalX < 0f) -1f else 1f
    } else {
      fallbackSign
    }
    commitPop(targetSign = exitSign, velocityX = velocity.x, fromGesture = true)
  }

  override fun onEdgeBackCancel(velocity: Velocity) {
    backGestureStarted = false
    animateToRest(velocityX = velocity.x)
  }

  override fun onNonEdgeBack() {
    backGestureStarted = false
    commitPop(targetSign = 1f, velocityX = 0f, fromGesture = true)
  }
}

/**
 * Progressive rubber-band resistance for guarded pages (e.g. Import with unsaved work):
 * starts at ~0.42x speed and asymptotes toward 26% of screen width so the user immediately feels
 * that a discard guard is active.
 */
internal fun applyPopGuardResistance(rawDx: Float, widthPx: Float): Float {
  val sign = if (rawDx < 0f) -1f else 1f
  val scaled = abs(rawDx) * PAGE_POP_GUARD_INITIAL_GAIN
  val maxTravel = (widthPx * PAGE_POP_GUARD_MAX_TRAVEL_FRACTION).coerceAtLeast(1f)
  return sign * (scaled / (1f + scaled / maxTravel))
}

/** Exact inverse of [applyPopGuardResistance] for jump-free mid-air catch during snap-back. */
internal fun invertPopGuardResistance(visualDx: Float, widthPx: Float): Float {
  val sign = if (visualDx < 0f) -1f else 1f
  val maxTravel = (widthPx * PAGE_POP_GUARD_MAX_TRAVEL_FRACTION).coerceAtLeast(1f)
  val clamped = abs(visualDx).coerceAtMost(maxTravel * 0.95f)
  val raw = clamped / (PAGE_POP_GUARD_INITIAL_GAIN * (1f - clamped / maxTravel))
  return sign * raw
}
