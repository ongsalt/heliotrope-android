package lt.ongsa.heliotrope.android.ui.components

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TieredImageMemoryCacheTest {

  private class FakeBitmap(val id: String)

  @Test
  fun fullscreenPoolNeverEvictsHeroesOrThumbnails() {
    val cache = TieredImageMemoryCache<FakeBitmap>(thumbBudgetKb = 10, heroBudgetKb = 10)
    val thumb = FakeBitmap("thumb-1")
    val hero = FakeBitmap("hero-1")
    val full1 = FakeBitmap("full-1")
    val full2 = FakeBitmap("full-2")

    cache.put(ImageCacheTier.THUMBNAIL, "t1", thumb, sizeKb = 8)
    cache.put(ImageCacheTier.HERO, "h1", hero, sizeKb = 8)
    cache.put(ImageCacheTier.FULLSCREEN, "f1", full1, sizeKb = 48_000)
    cache.put(ImageCacheTier.FULLSCREEN, "f2", full2, sizeKb = 48_000)

    assertSame(thumb, cache.get("t1"))
    assertSame(hero, cache.get("h1"))
    assertSame(full2, cache.get("f2"))
  }

  @Test
  fun heroPoolNeverEvictsThumbnails() {
    val cache = TieredImageMemoryCache<FakeBitmap>(thumbBudgetKb = 10, heroBudgetKb = 10)
    val thumb = FakeBitmap("thumb-1")
    cache.put(ImageCacheTier.THUMBNAIL, "t1", thumb, sizeKb = 8)

    // Fill hero pool past capacity repeatedly.
    for (i in 0 until 10) {
      cache.put(ImageCacheTier.HERO, "h$i", FakeBitmap("hero-$i"), sizeKb = 6)
    }

    assertSame(thumb, cache.get("t1"))
  }

  @Test
  fun stronglyHeldVisibleBitmapSurvivesLruEvictionAndMemoryTrimViaWeakCache() {
    val cache = TieredImageMemoryCache<FakeBitmap>(thumbBudgetKb = 4, heroBudgetKb = 4)
    // Simulate a composable on screen keeping a strong reference to its thumbnail & hero.
    val pinnedThumb = FakeBitmap("pinned-thumb")
    val pinnedHero = FakeBitmap("pinned-hero")

    cache.put(ImageCacheTier.THUMBNAIL, "t-pinned", pinnedThumb, sizeKb = 3)
    cache.put(ImageCacheTier.HERO, "h-pinned", pinnedHero, sizeKb = 3)

    // Evict from strong LRU pools via newer inserts + trimToHalf + evictStrong (onTrimMemory).
    cache.put(ImageCacheTier.THUMBNAIL, "t-newer-1", FakeBitmap("t2"), sizeKb = 3)
    cache.put(ImageCacheTier.THUMBNAIL, "t-newer-2", FakeBitmap("t3"), sizeKb = 3)
    cache.trimToHalf()
    cache.evictStrong()

    // Both bitmaps are still strongly held on screen, so Frame-0 lookup MUST still hit!
    assertSame(pinnedThumb, cache.get("t-pinned"))
    assertSame(pinnedHero, cache.get("h-pinned"))
  }

  @Test
  fun explicitRemoveClearsStrongAndWeakEntries() {
    val cache = TieredImageMemoryCache<FakeBitmap>(thumbBudgetKb = 10, heroBudgetKb = 10)
    val pinned = FakeBitmap("deleted-post")
    cache.put(ImageCacheTier.THUMBNAIL, "t-del", pinned, sizeKb = 4)

    cache.remove("t-del")

    assertNull(cache.get("t-del"))
  }

  @Test
  fun oversizedEntryDoesNotWipeExistingPool() {
    val cache = TieredImageMemoryCache<FakeBitmap>(thumbBudgetKb = 10, heroBudgetKb = 10)
    val existing = FakeBitmap("existing-hero")
    cache.put(ImageCacheTier.HERO, "h-existing", existing, sizeKb = 6)

    // Entry larger than heroBudgetKb stays weakly reachable if held, without wiping heroPool.
    val huge = FakeBitmap("huge")
    cache.put(ImageCacheTier.HERO, "h-huge", huge, sizeKb = 25)

    assertSame(existing, cache.get("h-existing"))
    assertSame(huge, cache.get("h-huge"))
  }
}
