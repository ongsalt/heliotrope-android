package lt.ongsa.heliotrope.android.ui.transition

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Full-page horizontal slide container for pushed stack layers (e.g., tag-filtered Gallery on top
 * of PostDetail, or Import / Tags / Vault Settings).
 *
 * - Pure opaque slide (no alpha fade) using the same spring physics as the hero zoom transition.
 * - Tracks 1:1 horizontal finger position for BOTH full-page swipe dismiss (swipe left or right
 *   from anywhere on the page) AND Android OS predictive back (`BackEventCompat.touchX`).
 * - Fully interruptible with preserved finger fling velocity and zero per-frame recomposition.
 */
@Composable
fun PushLayerContainer(
  isTopLayer: Boolean,
  childHandlesBack: Boolean,
  onPopped: () -> Unit,
  content: @Composable (requestAnimatedPop: () -> Unit) -> Unit,
) {
  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
    val maxVelocityPx = with(density) { 2800.dp.toPx() }
    val shadowPx = with(density) { 12.dp.toPx() }

    val offsetXAnim = remember { Animatable(widthPx) }
    var liveOffsetX by remember { mutableStateOf<Float?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isPopping by remember { mutableStateOf(false) }

    fun currentOffsetX(): Float = liveOffsetX ?: offsetXAnim.value

    fun animateToRest(velocityX: Float = 0f) {
      val start = currentOffsetX()
      isPopping = false
      liveOffsetX = start
      activeJob?.cancel()
      activeJob = scope.launch {
        offsetXAnim.snapTo(start)
        liveOffsetX = null
        offsetXAnim.animateTo(
          targetValue = 0f,
          animationSpec = PageSlideEnterSpring,
          initialVelocity = velocityX.coerceIn(-maxVelocityPx, maxVelocityPx),
        )
        activeJob = null
      }
    }

    fun commitPop(targetSign: Float = 1f, velocityX: Float = 0f) {
      if (isPopping) return
      isPopping = true
      val start = currentOffsetX()
      val targetX = targetSign * widthPx
      liveOffsetX = start
      activeJob?.cancel()
      activeJob = scope.launch {
        offsetXAnim.snapTo(start)
        liveOffsetX = null
        offsetXAnim.animateTo(
          targetValue = targetX,
          animationSpec = PageSlidePopSpring,
          initialVelocity = velocityX.coerceIn(-maxVelocityPx, maxVelocityPx),
        )
        onPopped()
      }
    }

    LaunchedEffect(Unit) {
      offsetXAnim.animateTo(
        targetValue = 0f,
        animationSpec = PageSlideEnterSpring,
      )
    }

    val canSwipePage = isTopLayer && !childHandlesBack && !isPopping

    // OS predictive back tracks actual finger X position (1:1, NOT ev.progress!) with velocity.
    PredictiveBackHandler(enabled = canSwipePage) { backEvents ->
      var startTouchX: Float? = null
      var lastDx: Float? = null
      var lastSign = 1f
      val velocityTracker = VelocityTracker()
      try {
        backEvents.collect { ev ->
          activeJob?.cancel()
          activeJob = null
          val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
          val sign = if (ev.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
          lastSign = sign
          val rawDx = ev.touchX - baseX
          val dx = if (abs(rawDx) > 1f) rawDx else sign * ev.progress * widthPx * 0.5f
          if (dx != lastDx) {
            lastDx = dx
            velocityTracker.addPosition(SystemClock.uptimeMillis(), Offset(dx, 0f))
          }
          liveOffsetX = dx
        }
        val vx = velocityTracker.calculateVelocity().x
        val finalX = currentOffsetX()
        val exitSign = when {
          abs(finalX) > 2f -> if (finalX < 0f) -1f else 1f
          else -> lastSign
        }
        commitPop(targetSign = exitSign, velocityX = vx)
      } catch (_: CancellationException) {
        animateToRest(velocityX = velocityTracker.calculateVelocity().x)
      }
    }

    // Full-page horizontal swipe dismiss (anywhere on the page, left or right) while yielding
    // cleanly to vertical lists and horizontal child scrollers (e.g. FilterChip rows).
    val pageSwipeMod = if (canSwipePage) {
      Modifier.pointerInput(widthPx) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          val touchSlop = viewConfiguration.touchSlop
          val velocityTracker = VelocityTracker()
          velocityTracker.addPosition(down.uptimeMillis, down.position)

          var lockedSwipe = false
          var startOffsetX = 0f
          var dragOriginX = down.position.x

          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break

            if (!change.pressed) break

            if (change.isConsumed) {
              if (lockedSwipe) {
                animateToRest()
                lockedSwipe = false
              }
              break
            }

            velocityTracker.addPosition(change.uptimeMillis, change.position)

            if (!lockedSwipe) {
              val dx = change.position.x - down.position.x
              val dy = change.position.y - down.position.y
              val absX = abs(dx)
              val absY = abs(dy)
              if (absX > touchSlop || absY > touchSlop) {
                val isRightSwipe = dx > 0f && absX > absY * 1.2f
                val catchingMidAir = currentOffsetX() > 2f
                if (isRightSwipe || catchingMidAir) {
                  activeJob?.cancel()
                  activeJob = null
                  startOffsetX = currentOffsetX()
                  dragOriginX = change.position.x
                  liveOffsetX = startOffsetX
                  lockedSwipe = true
                  change.consume()
                } else {
                  // Vertical scroll or leftward drag -> yield cleanly.
                  break
                }
              }
            } else {
              change.consume()
              liveOffsetX = (startOffsetX + (change.position.x - dragOriginX)).coerceAtLeast(0f)
            }
          }

          if (lockedSwipe) {
            val finalX = currentOffsetX()
            val vx = velocityTracker.calculateVelocity().x
            if (shouldCommitPageSlideDismiss(finalX, vx, widthPx)) {
              commitPop(targetSign = 1f, velocityX = vx)
            } else {
              animateToRest(velocityX = vx)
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
          val progress = (abs(currentOffsetX()) / widthPx).coerceIn(0f, 1f)
          val scrimAlpha = (1f - progress) * 0.18f
          if (scrimAlpha > 0.001f) {
            drawRect(Color.Black, alpha = scrimAlpha)
          }
        },
    )

    // Put pageSwipeMod BEFORE graphicsLayer { translationX } so change.position.x stays in
    // stationary screen coordinates (zero translation feedback jitter!).
    Box(
      modifier = Modifier
        .fillMaxSize()
        .then(pageSwipeMod)
        .graphicsLayer {
          val tx = currentOffsetX()
          translationX = tx
          shape = RectangleShape
          shadowElevation = if (abs(tx) > 0.5f) shadowPx else 0f
        }
        // Block background taps while this pushed page is active (pass through once popping).
        .then(if (!isPopping) Modifier.pointerInput(Unit) {} else Modifier),
    ) {
      content { commitPop(targetSign = 1f) }
    }
  }
}
