package lt.ongsa.heliotrope.android.ui

import lt.ongsa.heliotrope.android.ui.transition.shouldCommitLeftSwipeDismiss
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionTest {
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
