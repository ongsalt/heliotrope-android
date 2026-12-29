package lt.ongsa.heliotrope.android.ui.transition

import androidx.activity.BackEventCompat
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import lt.ongsa.heliotrope.android.domain.model.PostSummary

/**
 * Capability adapter connecting OS predictive back to [DetailVisitController] in normal viewing
 * mode (2D rounded-card finger-follow + smooth hero close on release, or direct hero close on
 * non-edge Back presses).
 */
@Composable
fun DetailViewPredictiveBackEffect(
  enabled: Boolean,
  visitController: DetailVisitController?,
  currentPostProvider: () -> PostSummary?,
  mediaFileFor: (PostSummary) -> File?,
  onClosed: () -> Unit,
) {
  val target = remember(visitController) {
    object : PredictiveBackCapability {
      private var activeSha: String? = null

      override fun onPrepareBack() {
        val summary = currentPostProvider()
        activeSha = summary?.sha256
        if (summary != null && visitController != null && visitController.activeSha != summary.sha256) {
          visitController.syncActiveHero(summary.sha256, mediaFileFor(summary))
        }
      }

      override fun onEdgeBackProgress(rawDelta: Offset, progress: Float, swipeEdge: Int) {
        val sha = activeSha ?: return
        val sign = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val dx = if (abs(rawDelta.x) > 1f) {
          rawDelta.x * 0.9f
        } else {
          sign * progress * (visitController?.dismissThresholdPx ?: 600f) * 0.9f
        }
        val dy = rawDelta.y * 0.85f
        visitController?.updatePredictiveBack(
          sha256 = sha,
          offset = Offset(dx, dy),
          progress = progress,
        )
      }

      override fun onEdgeBackCommit(velocity: Velocity, lastSwipeEdge: Int) {
        if (visitController != null) {
          val visualVelocity = Velocity(velocity.x * 0.9f, velocity.y * 0.85f)
          visitController.startClosing(velocity = visualVelocity, onClosed = onClosed)
        } else {
          onClosed()
        }
      }

      override fun onEdgeBackCancel(velocity: Velocity) {
        val visualVelocity = Velocity(velocity.x * 0.9f, velocity.y * 0.85f)
        visitController?.cancelDrag(velocity = visualVelocity)
      }

      override fun onNonEdgeBack() {
        if (visitController != null) {
          visitController.startClosing(velocity = Velocity.Zero, onClosed = onClosed)
        } else {
          onClosed()
        }
      }
    }
  }
  BindPredictiveBack(enabled = enabled, target = target)
}

/**
 * Capability adapter connecting OS predictive back in Detail edit mode (zoom rubber-band feedback
 * that springs back on release and prompts discard/exit, or exits directly on non-edge Back).
 */
@Composable
fun DetailEditPredictiveBackEffect(
  enabled: Boolean,
  visitController: DetailVisitController?,
  editBackWidthPx: Float,
  currentPostProvider: () -> PostSummary?,
  mediaFileFor: (PostSummary) -> File?,
  onExitingChanged: (Boolean) -> Unit,
  onRequestExitEdit: () -> Unit,
) {
  val target = remember(visitController, editBackWidthPx) {
    object : PredictiveBackCapability {
      private var activeSha: String? = null

      override fun onPrepareBack() {
        val summary = currentPostProvider()
        activeSha = summary?.sha256
        if (summary != null && visitController != null && visitController.activeSha != summary.sha256) {
          visitController.syncActiveHero(summary.sha256, mediaFileFor(summary))
        }
      }

      override fun onEdgeBackProgress(rawDelta: Offset, progress: Float, swipeEdge: Int) {
        onExitingChanged(true)
        val sha = activeSha ?: return
        val sign = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val effectiveDx = if (abs(rawDelta.x) > 1f) rawDelta.x else sign * progress * editBackWidthPx * 0.5f
        val rubberDx = applyPopGuardResistance(effectiveDx, editBackWidthPx) * 0.65f
        val rubberDy = applyPopGuardResistance(rawDelta.y, editBackWidthPx) * 0.65f
        val rubberProgress = (progress * 0.35f).coerceIn(0f, 0.35f)
        visitController?.updatePredictiveBack(
          sha256 = sha,
          offset = Offset(rubberDx, rubberDy),
          progress = rubberProgress,
        )
      }

      override fun onEdgeBackCommit(velocity: Velocity, lastSwipeEdge: Int) {
        onExitingChanged(false)
        visitController?.cancelDrag(velocity = velocity)
        onRequestExitEdit()
      }

      override fun onEdgeBackCancel(velocity: Velocity) {
        onExitingChanged(false)
        visitController?.cancelDrag(velocity = velocity)
      }

      override fun onNonEdgeBack() {
        onExitingChanged(false)
        onRequestExitEdit()
      }
    }
  }
  BindPredictiveBack(enabled = enabled, target = target)
}

/**
 * Pull-down-to-dismiss + hero-tap-to-fullscreen gesture modifier for `PostDetailPagerScreen`.
 *
 * Uses `VelocityTracker.addPointerInputChange(change)` (skipping zero-delta frames before lift)
 * for crisp velocity handoff on fling dismiss or snap-back.
 */
fun Modifier.detailPullDownGesture(
  enabled: Boolean,
  visitController: DetailVisitController?,
  pagerState: PagerState,
  pageScrollStates: Map<String, ScrollState>,
  editBackWidthPx: Float,
  isEditingProvider: () -> Boolean,
  currentPostProvider: () -> PostSummary?,
  mediaFileFor: (PostSummary) -> File?,
  onHeroTap: (PostSummary, File) -> Unit,
  onExitingEditChanged: (Boolean) -> Unit,
  onRequestExitEdit: () -> Unit,
  onClosed: () -> Unit,
): Modifier {
  if (!enabled || visitController == null) return this
  return this.pointerInput(visitController, editBackWidthPx) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      if (!visitController.isInteractive) return@awaitEachGesture
      val currentSummary = currentPostProvider() ?: return@awaitEachGesture
      val currentSha = currentSummary.sha256
      val editingAtDown = isEditingProvider()
      val viewportTop = visitController.detailViewportTop ?: 0f
      val startedInViewport = down.position.y >= viewportTop
      val startedAtTop = (pageScrollStates[currentSha]?.value ?: 0) == 0
      val hitBounds = visitController.heroOverlayRect ?: visitController.detailHeroBounds
      val startedOnHero = !editingAtDown && startedInViewport && hitBounds?.contains(down.position) == true

      val touchSlop = viewConfiguration.touchSlop
      val velocityTracker = VelocityTracker()
      velocityTracker.addPointerInputChange(down)

      var lockedPullDown = false
      var startOffset = Offset.Zero
      var dragOrigin = down.position
      var lastRawDy = 0f

      while (true) {
        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id } ?: break

        val dx = change.position.x - down.position.x
        val dy = change.position.y - down.position.y

        if (!change.pressed) {
          if (!lockedPullDown && startedOnHero) {
            val awayFromBackEdge =
              down.position.x > visitController.edgeGuardPx &&
                down.position.x < (size.width - visitController.edgeGuardPx)
            val isCleanTap =
              event.type == PointerEventType.Release &&
                change.changedToUp() &&
                awayFromBackEdge &&
                visitController.phase == VisitPhase.Resting &&
                pagerState.currentPageOffsetFraction == 0f &&
                hypot(dx, dy) < touchSlop
            if (isCleanTap) {
              mediaFileFor(currentSummary)?.let { onHeroTap(currentSummary, it) }
            }
          }
          break
        }

        if (change.positionChangeIgnoreConsumed() != Offset.Zero) {
          velocityTracker.addPointerInputChange(change)
        }

        if (!lockedPullDown) {
          val absX = abs(dx)
          val absY = abs(dy)
          if (absX > touchSlop || absY > touchSlop) {
            val isPullDownFromTop = startedInViewport &&
              startedAtTop &&
              dy > 0f &&
              absY > absX * 1.15f &&
              abs(pagerState.currentPageOffsetFraction) < 0.02f
            val grabbedOffset = if (isPullDownFromTop) {
              if (visitController.activeSha != currentSha) {
                visitController.syncActiveHero(currentSha, mediaFileFor(currentSummary))
              }
              visitController.beginDirectDrag(currentSha)
            } else {
              null
            }
            if (grabbedOffset != null) {
              startOffset = grabbedOffset
              dragOrigin = change.position
              lockedPullDown = true
              if (editingAtDown) {
                onExitingEditChanged(true)
              }
              change.consume()
            } else {
              break
            }
          }
        } else {
          change.consume()
          val rawX = change.position.x - dragOrigin.x
          val rawY = change.position.y - dragOrigin.y
          lastRawDy = rawY
          if (editingAtDown) {
            val rubberDx = applyPopGuardResistance(rawX, editBackWidthPx) * 0.65f
            val clampedRawY = if (rawY < 0f) rawY * 0.25f else rawY
            val rubberDy = applyPopGuardResistance(clampedRawY, editBackWidthPx) * 0.65f
            val rubberProgress = (clampedRawY.coerceAtLeast(0f) / visitController.dismissThresholdPx * 0.35f)
              .coerceIn(0f, 0.35f)
            visitController.updatePredictiveBack(
              sha256 = currentSha,
              offset = Offset(rubberDx, rubberDy),
              progress = rubberProgress,
            )
          } else {
            val nextX = startOffset.x + rawX
            val nextY = if (startOffset.y + rawY < 0f) (startOffset.y + rawY) * 0.25f else startOffset.y + rawY
            visitController.updateDirectDrag(Offset(nextX, nextY))
          }
        }
      }

      if (lockedPullDown) {
        val velocity = velocityTracker.calculateVelocity()
        if (editingAtDown) {
          onExitingEditChanged(false)
          visitController.cancelDrag(velocity = velocity)
          if (lastRawDy > visitController.dismissThresholdPx * 0.55f || velocity.y > 1200f) {
            onRequestExitEdit()
          }
        } else {
          visitController.finishDirectDrag(
            velocity = velocity,
            onClosed = onClosed,
          )
        }
      }
    }
  }
}
