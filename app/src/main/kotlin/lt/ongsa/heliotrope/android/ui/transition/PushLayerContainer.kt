package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
 * of PostDetail, or Import / Tags / Vault Settings), backed by [PageSlideController].
 *
 * Implements the `PushLayer` state machine documented in `docs/navigation-state-machine.md`:
 * - Pure opaque slide (no alpha fade) using SwiftUI-style perceptual springs.
 * - Synchronous logical pop on Frame 0 (`onStartClosing`) so rapid Back spamming immediately
 *   hands Back ownership to the next active layer underneath with zero dead window.
 * - Strict directional mid-air drag with `addPointerInputChange` velocity handoff and
 *   `withMotionFrameOfReferencePlacement` so nested shared elements track slides cleanly.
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

    val controller = remember {
      PageSlideController(
        scope = scope,
        maxVelocityPx = maxVelocityPx,
        initialWidthPx = widthPx,
        onStartClosing = onStartClosing,
        onPopped = onPopped,
        onBeforeGesturePop = onBeforeGesturePop,
      )
    }
    controller.widthPx = widthPx
    controller.hasPopGuard = hasPopGuard

    LaunchedEffect(controller) {
      controller.launchEnter()
    }

    val isInteractive = controller.isInteractive
    val canHandleBackAndSwipe = isTopLayer && !childHandlesBack && isInteractive

    BindPredictiveBack(enabled = canHandleBackAndSwipe, target = controller)

    // Full-page rightward swipe dismiss; mid-air interception depends strictly on drag direction
    // (vertical scrolling, leftward drags, and touch-and-hold always pass untouched to children).
    val pageSwipeMod = if (canHandleBackAndSwipe) {
      Modifier.pointerInput(controller, widthPx, hasPopGuard) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (!controller.isInteractive) return@awaitEachGesture
          val touchSlop = viewConfiguration.touchSlop
          val velocityTracker = VelocityTracker()
          velocityTracker.addPointerInputChange(down)

          var lockedSwipe = false
          var dragOriginX = down.position.x

          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break

            if (!change.pressed) break

            if (change.isConsumed) {
              if (lockedSwipe) {
                controller.animateToRest(velocityX = velocityTracker.calculateVelocity().x)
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
                  controller.beginHorizontalSwipe()
                  dragOriginX = change.position.x
                  lockedSwipe = true
                  change.consume()
                } else {
                  break
                }
              }
            } else {
              change.consume()
              controller.updateHorizontalSwipe(change.position.x - dragOriginX)
            }
          }

          if (lockedSwipe) {
            controller.finishHorizontalSwipe(velocityX = velocityTracker.calculateVelocity().x)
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
          val progress = (abs(controller.currentOffsetX) / widthPx).coerceIn(0f, 1f)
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
                val tx = controller.currentOffsetX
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
      content { controller.commitPop(targetSign = 1f) }
    }
  }
}
