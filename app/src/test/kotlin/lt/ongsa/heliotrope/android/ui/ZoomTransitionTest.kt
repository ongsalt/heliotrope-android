package lt.ongsa.heliotrope.android.ui

import androidx.compose.ui.geometry.Rect
import lt.ongsa.heliotrope.android.ui.transition.computeFloatingDragRect
import lt.ongsa.heliotrope.android.ui.transition.shouldCommitLeftSwipeDismiss
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionTest {
  @Test
  fun floatingDragRectTracksCenterAndScalesSmoothly() {
    val anchor = Rect(0f, 100f, 400f, 500f)
    val (atRest, frac0) = computeFloatingDragRect(anchor, dx = 0f, dy = 0f, dismissThresholdPx = 200f)
    assertEquals(anchor, atRest)
    assertEquals(0f, frac0, 0.001f)

    val (dragged, fracHalf) = computeFloatingDragRect(anchor, dx = -100f, dy = 50f, dismissThresholdPx = 200f)
    assertEquals(0.5f, fracHalf, 0.001f)
    assertEquals(anchor.center.x - 100f, dragged.center.x, 0.01f)
    assertTrue(dragged.width < anchor.width)
    assertTrue(dragged.height < anchor.height)
  }

  @Test
  fun leftSwipeDismissThresholdAndVelocityCancellation() {
    // Past 22% distance with neutral velocity -> commit
    assertTrue(shouldCommitLeftSwipeDismiss(dx = -60f, velocityX = 0f, dismissThresholdPx = 200f))
    // Small drag with fast left flick -> commit
    assertTrue(shouldCommitLeftSwipeDismiss(dx = -20f, velocityX = -900f, dismissThresholdPx = 200f))
    // Small drag with slow release -> cancel
    assertFalse(shouldCommitLeftSwipeDismiss(dx = -20f, velocityX = -100f, dismissThresholdPx = 200f))
    // Dragged left but explicitly flicked back right -> cancel!
    assertFalse(shouldCommitLeftSwipeDismiss(dx = -120f, velocityX = 600f, dismissThresholdPx = 200f))
  }
}
