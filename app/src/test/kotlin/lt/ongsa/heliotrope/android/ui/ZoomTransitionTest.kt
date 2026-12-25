package lt.ongsa.heliotrope.android.ui

import lt.ongsa.heliotrope.android.ui.transition.shouldCommitHeroSwipeDismiss
import lt.ongsa.heliotrope.android.ui.transition.shouldCommitPageSlideDismiss
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionTest {
  @Test
  fun heroSwipeDismissCommitsOnlyOnRightwardSwipeOrFlick() {
    // Rightward past 45% distance threshold commits.
    assertTrue(shouldCommitHeroSwipeDismiss(dx = 95f, velocityX = 0f, dismissThresholdPx = 200f))
    // Rightward deliberate flick past 10% commits.
    assertTrue(shouldCommitHeroSwipeDismiss(dx = 25f, velocityX = 1300f, dismissThresholdPx = 200f))
    // Short/medium slow drag cancels.
    assertFalse(shouldCommitHeroSwipeDismiss(dx = 60f, velocityX = 0f, dismissThresholdPx = 200f))
    // Tiny jitter flick under 10% cancels.
    assertFalse(shouldCommitHeroSwipeDismiss(dx = 10f, velocityX = 1300f, dismissThresholdPx = 200f))
    // Leftward drag does not trigger in-page dismiss (leftward back uses OS edge gesture).
    assertFalse(shouldCommitHeroSwipeDismiss(dx = -120f, velocityX = -1500f, dismissThresholdPx = 200f))
    // Flick back left cancels even past distance threshold.
    assertFalse(shouldCommitHeroSwipeDismiss(dx = 120f, velocityX = -600f, dismissThresholdPx = 200f))
  }

  @Test
  fun pageSlideDismissCommitsOnlyOnRightwardFortyPercentOrFlick() {
    // Small drag + stop cancels (10% and 35% of 1000px page).
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 100f, velocityX = 0f, pageWidthPx = 1000f))
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 350f, velocityX = 0f, pageWidthPx = 1000f))
    // Rightward drag past 40% commits.
    assertTrue(shouldCommitPageSlideDismiss(offsetX = 420f, velocityX = 0f, pageWidthPx = 1000f))
    // Leftward drag does not commit in-page slide.
    assertFalse(shouldCommitPageSlideDismiss(offsetX = -500f, velocityX = -1500f, pageWidthPx = 1000f))
    // Deliberate rightward flick past 8% commits; tiny jitter flick under 8% cancels.
    assertTrue(shouldCommitPageSlideDismiss(offsetX = 100f, velocityX = 1400f, pageWidthPx = 1000f))
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 40f, velocityX = 1400f, pageWidthPx = 1000f))
    // Flick back left cancels even past 40%.
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 500f, velocityX = -600f, pageWidthPx = 1000f))
  }
}
