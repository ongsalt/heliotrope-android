package lt.ongsa.heliotrope.android.ui

import lt.ongsa.heliotrope.android.ui.transition.shouldCommitHorizontalSwipeDismiss
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionTest {
  @Test
  fun horizontalSwipeDismissDecisionCoversLeftAndRight() {
    // Leftward past 22% distance threshold commits.
    assertTrue(shouldCommitHorizontalSwipeDismiss(dx = -60f, velocityX = 0f, dismissThresholdPx = 200f))
    // Leftward brisk flick commits even with small displacement.
    assertTrue(shouldCommitHorizontalSwipeDismiss(dx = -20f, velocityX = -900f, dismissThresholdPx = 200f))
    // Rightward past 22% distance threshold commits.
    assertTrue(shouldCommitHorizontalSwipeDismiss(dx = 60f, velocityX = 0f, dismissThresholdPx = 200f))
    // Rightward brisk flick commits even with small displacement.
    assertTrue(shouldCommitHorizontalSwipeDismiss(dx = 20f, velocityX = 900f, dismissThresholdPx = 200f))
    // Short slow drag cancels in either direction.
    assertFalse(shouldCommitHorizontalSwipeDismiss(dx = -20f, velocityX = -100f, dismissThresholdPx = 200f))
    assertFalse(shouldCommitHorizontalSwipeDismiss(dx = 20f, velocityX = 100f, dismissThresholdPx = 200f))
    // Flick back toward center cancels even past distance threshold.
    assertFalse(shouldCommitHorizontalSwipeDismiss(dx = -120f, velocityX = 600f, dismissThresholdPx = 200f))
    assertFalse(shouldCommitHorizontalSwipeDismiss(dx = 120f, velocityX = -600f, dismissThresholdPx = 200f))
  }
}
