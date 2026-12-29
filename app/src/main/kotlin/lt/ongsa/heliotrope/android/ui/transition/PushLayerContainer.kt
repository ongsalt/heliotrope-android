package lt.ongsa.heliotrope.android.ui.transition

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

enum class PushLayerPhase {
  Entering,
  Resting,
  Dragging,
  SnappingBack,
  Closing,
}

/**
 * Full-page horizontal slide container for pushed stack layers (e.g., tag-filtered Gallery on top
 * of PostDetail, or Import / Tags / Vault Settings).
 *
 * Implements the `PushLayer` state machine documented in `docs/navigation-state-machine.md`:
 * - Pure opaque slide (no alpha fade) using the same spring physics as the hero zoom transition.
 * - Synchronous logical pop on Frame 0 (`onStartClosing`) so rapid Back spamming immediately
 *   hands Back ownership to the next active layer underneath with zero dead window.
 * - Strict directional mid-air drag: only a deliberate rightward swipe grabs `Entering` or
 *   `SnappingBack`; vertical scroll, leftward drags, and touch-and-hold pass untouched to children.
 */
@Composable
fun PushLayerContainer(
  isTopLayer: Boolean,
  childHandlesBack: Boolean,
  onStartClosing: () -> Unit,
  onPopped: () -> Unit,
  hasPopGuard: Boolean = false,
  onBeforeGesturePop: (() -> Boolean)? = null,
  content: @Composable (requestAnimatedPop: () -> Unit) -> Unit,
) {
  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
    val maxVelocityPx = with(density) { 2800.dp.toPx() }
    val shadowPx = with(density) { 12.dp.toPx() }
    val maxScrimAlpha = if (isSystemInDarkTheme()) 0.45f else 0.18f
    val screenCorners = rememberScreenCornerRadiiPx()
    val screenCornerShape = remember(screenCorners) {
      if (screenCorners.maxRadius > 0.5f) {
        RoundedCornerShape(
          topStart = screenCorners.topLeft,
          topEnd = screenCorners.topRight,
          bottomEnd = screenCorners.bottomRight,
          bottomStart = screenCorners.bottomLeft,
        )
      } else {
        RectangleShape
      }
    }

    val offsetX = remember { TransitionFloat(widthPx) }
    var phase by remember { mutableStateOf(PushLayerPhase.Entering) }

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
        initialVelocity = (velocityX * SLIDE_VELOCITY_BOOST).coerceIn(-maxVelocityPx, maxVelocityPx),
        stopOnTargetReached = true,
        onFinished = onPopped,
      )
    }

    LaunchedEffect(Unit) {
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

    val isInteractive = phase != PushLayerPhase.Closing
    val canHandleBackAndSwipe = isTopLayer && !childHandlesBack && isInteractive

    // OS predictive back tracks actual finger X position (1:1, NOT ev.progress!) with velocity.
    // Non-edge Back presses (EDGE_NONE / (0, 0)) skip interactive drag and run the clean Back pop.
    PredictiveBackHandler(enabled = canHandleBackAndSwipe) { backEvents ->
      var hasEdgeGesture = false
      var startTouchX: Float? = null
      var lastDx: Float? = null
      var lastSign = 1f
      val velocityTracker = VelocityTracker()
      try {
        backEvents.collect { ev ->
          if (isNonEdgeBackEvent(ev)) return@collect
          hasEdgeGesture = true
          phase = PushLayerPhase.Dragging
          val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
          val sign = if (ev.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
          lastSign = sign
          val rawDx = ev.touchX - baseX
          val dx = if (abs(rawDx) > 1f) rawDx else sign * ev.progress * widthPx * 0.5f
          if (dx != lastDx) {
            lastDx = dx
            val timeMs = ev.frameTimeMillis.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
            velocityTracker.addPosition(timeMs, Offset(dx, 0f))
          }
          offsetX.value = if (hasPopGuard) applyPopGuardResistance(dx, widthPx) else dx
        }
        if (!hasEdgeGesture) {
          commitPop(targetSign = 1f, velocityX = 0f, fromGesture = true)
        } else {
          val vx = velocityTracker.calculateVelocity().x
          val finalX = offsetX.value
          val exitSign = when {
            abs(finalX) > 2f -> if (finalX < 0f) -1f else 1f
            else -> lastSign
          }
          commitPop(targetSign = exitSign, velocityX = vx, fromGesture = true)
        }
      } catch (_: CancellationException) {
        if (hasEdgeGesture) {
          animateToRest(velocityX = velocityTracker.calculateVelocity().x)
        }
      }
    }

    // Full-page rightward swipe dismiss; mid-air interception depends strictly on drag direction
    // (vertical scrolling, leftward drags, and touch-and-hold always pass untouched to children).
    val pageSwipeMod = if (canHandleBackAndSwipe) {
      Modifier.pointerInput(widthPx, hasPopGuard) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (phase == PushLayerPhase.Closing) return@awaitEachGesture
          val touchSlop = viewConfiguration.touchSlop
          val velocityTracker = VelocityTracker()
          velocityTracker.addPointerInputChange(down)

          var lockedSwipe = false
          var startRawOffsetX = 0f
          var currentRawOffsetX = 0f
          var dragOriginX = down.position.x

          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break

            if (!change.pressed) break

            if (change.isConsumed) {
              if (lockedSwipe) {
                animateToRest(velocityX = velocityTracker.calculateVelocity().x)
                lockedSwipe = false
              }
              break
            }

            if (change.positionChangeIgnoreConsumed() != Offset.Zero) {
              velocityTracker.addPointerInputChange(change)
            }

            if (!lockedSwipe) {
              val dx = change.position.x - down.position.x
              val dy = change.position.y - down.position.y
              val absX = abs(dx)
              val absY = abs(dy)
              if (absX > touchSlop || absY > touchSlop) {
                val isRightSwipe = dx > 0f && absX > absY * 1.2f
                if (isRightSwipe) {
                  val curVisualX = offsetX.value
                  startRawOffsetX = if (hasPopGuard) {
                    invertPopGuardResistance(curVisualX, widthPx)
                  } else {
                    curVisualX
                  }
                  currentRawOffsetX = startRawOffsetX
                  dragOriginX = change.position.x
                  offsetX.value = curVisualX
                  phase = PushLayerPhase.Dragging
                  lockedSwipe = true
                  change.consume()
                } else {
                  // Vertical scroll or leftward drag -> yield untouched to child content!
                  break
                }
              }
            } else {
              change.consume()
              currentRawOffsetX = (startRawOffsetX + (change.position.x - dragOriginX)).coerceAtLeast(0f)
              offsetX.value = if (hasPopGuard) {
                applyPopGuardResistance(currentRawOffsetX, widthPx)
              } else {
                currentRawOffsetX
              }
            }
          }

          if (lockedSwipe) {
            val vx = velocityTracker.calculateVelocity().x
            val commitDistance = if (hasPopGuard) currentRawOffsetX else offsetX.value
            if (shouldCommitPageSlideDismiss(commitDistance, vx, widthPx)) {
              commitPop(targetSign = 1f, velocityX = vx, fromGesture = true)
            } else {
              animateToRest(velocityX = if (hasPopGuard) vx * 0.35f else vx)
            }
          }
        }
      }
    } else {
      Modifier
    }

    // Subtle dim scrim on underlying layer (no fade on the sliding page itself).
    Box(
      modifier = Modifier
        .fillMaxSize()
        .drawBehind {
          val progress = (abs(offsetX.value) / widthPx).coerceIn(0f, 1f)
          val scrimAlpha = (1f - progress) * maxScrimAlpha
          if (scrimAlpha > 0.001f) {
            drawRect(Color.Black, alpha = scrimAlpha)
          }
        },
    )

    // Put pageSwipeMod BEFORE layout/placeWithLayer so change.position.x stays in stationary
    // screen coordinates, and place inside `withMotionFrameOfReferencePlacement` so shared
    // elements inside pushed pages follow slide motion directly without spring lag.
    Box(
      modifier = Modifier
        .fillMaxSize()
        .then(pageSwipeMod)
        .layout { measurable, constraints ->
          val placeable = measurable.measure(constraints)
          layout(placeable.width, placeable.height) {
            withMotionFrameOfReferencePlacement {
              placeable.placeWithLayer(0, 0) {
                val tx = offsetX.value
                val isMoving = abs(tx) > 0.5f
                translationX = tx
                if (isMoving && screenCorners.maxRadius > 0.5f) {
                  shape = screenCornerShape
                  clip = true
                } else {
                  shape = RectangleShape
                  clip = false
                }
                shadowElevation = if (isMoving) shadowPx else 0f
              }
            }
          }
        }
        // Block background taps while interactive; pass through immediately on Frame 0 of Closing.
        .then(if (isInteractive) Modifier.pointerInput(Unit) {} else Modifier),
    ) {
      content { commitPop(targetSign = 1f) }
    }
  }
}

private const val POP_GUARD_INITIAL_GAIN = 0.42f
private const val POP_GUARD_MAX_TRAVEL_FRACTION = 0.26f
private const val SLIDE_VELOCITY_BOOST = 1.5f

/**
 * Progressive rubber-band resistance for guarded pages (e.g. Import with unsaved work):
 * starts at ~0.42x speed and asymptotes toward 26% of screen width so the user immediately feels
 * that a discard guard is active.
 */
internal fun applyPopGuardResistance(rawDx: Float, widthPx: Float): Float {
  val sign = if (rawDx < 0f) -1f else 1f
  val scaled = abs(rawDx) * POP_GUARD_INITIAL_GAIN
  val maxTravel = (widthPx * POP_GUARD_MAX_TRAVEL_FRACTION).coerceAtLeast(1f)
  return sign * (scaled / (1f + scaled / maxTravel))
}

/** Exact inverse of [applyPopGuardResistance] for jump-free mid-air catch during snap-back. */
private fun invertPopGuardResistance(visualDx: Float, widthPx: Float): Float {
  val sign = if (visualDx < 0f) -1f else 1f
  val maxTravel = (widthPx * POP_GUARD_MAX_TRAVEL_FRACTION).coerceAtLeast(1f)
  val clamped = abs(visualDx).coerceAtMost(maxTravel * 0.95f)
  val raw = clamped / (POP_GUARD_INITIAL_GAIN * (1f - clamped / maxTravel))
  return sign * raw
}
