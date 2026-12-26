package lt.ongsa.heliotrope.android.data

import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.data.index.InMemoryVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.ThumbnailDiskCache
import lt.ongsa.heliotrope.android.data.storage.ThumbnailEncoder
import lt.ongsa.heliotrope.android.data.storage.computeThumbnailDimensions
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailCacheTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun fakePngBytes(width: Int, height: Int, seed: Byte): ByteArray =
    ByteBuffer.allocate(28)
      .put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
      .putInt(13)
      .put("IHDR".toByteArray(Charsets.US_ASCII))
      .putInt(width)
      .putInt(height)
      .put(byteArrayOf(seed, 1, 2, 3))
      .array()

  @Test
  fun computeThumbnailDimensionsPreservesAspectAndRespectsCaps() {
    // Portrait 2:3 -> short side 512, long side 768
    assertEquals(ImageDimensions(512, 768), computeThumbnailDimensions(2000, 3000))
    // Landscape 2:1 -> short side 512, long side 1024
    assertEquals(ImageDimensions(1024, 512), computeThumbnailDimensions(4000, 2000))
    // Ultra-tall 1:6 strip -> capped at maxLongSidePx = 1024
    assertEquals(ImageDimensions(171, 1024), computeThumbnailDimensions(1000, 6000))
    // Ultra-wide 6:1 panorama -> capped at maxLongSidePx = 1024
    assertEquals(ImageDimensions(1024, 171), computeThumbnailDimensions(6000, 1000))
    // Small image -> never upscaled
    assertEquals(ImageDimensions(300, 400), computeThumbnailDimensions(300, 400))
    // Invalid dimensions
    assertEquals(ImageDimensions(0, 0), computeThumbnailDimensions(0, 500))
  }

  @Test
  fun diskCacheCachesAtomicallyRecoversCorruptAndClears() = runTest {
    val cacheRoot = tempFolder.newFolder("thumbs")
    val srcFile = File(tempFolder.root, "source.png").apply { writeBytes(fakePngBytes(1200, 1600, 7)) }
    val encodeCalls = AtomicInteger(0)
    val fakeEncoder = ThumbnailEncoder { _, out, _, _ ->
      encodeCalls.incrementAndGet()
      out.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
      true
    }

    val cache = ThumbnailDiskCache(cacheRoot, encoder = fakeEncoder)
    val sha = "a1b2c3d4e5f60000111122223333444455556666777788889999aaaabbbbcccc"

    // First access encodes once into sharded v1/<aa>/<sha>.webp path.
    val first = cache.getOrCreate(sha, srcFile)
    assertNotNull(first)
    assertTrue(first!!.absolutePath.endsWith("v1/a1/$sha.webp"))
    assertEquals(1, encodeCalls.get())

    // Second access hits disk without invoking encoder again.
    val second = cache.getOrCreate(sha, srcFile)
    assertEquals(first, second)
    assertEquals(1, encodeCalls.get())

    // Zero-byte corrupt cache file is regenerated automatically.
    first.writeBytes(ByteArray(0))
    val recovered = cache.getOrCreate(sha, srcFile)
    assertNotNull(recovered)
    assertEquals(5L, recovered!!.length())
    assertEquals(2, encodeCalls.get())

    val stats = cache.stats()
    assertEquals(1, stats.fileCount)
    assertEquals(5L, stats.totalBytes)

    // Clear removes all cached thumbnails.
    assertEquals(1, cache.clearAll())
    assertEquals(0, cache.stats().fileCount)
    assertNull(cache.getOrCreate(sha, File(tempFolder.root, "missing.png")))
  }

  @Test
  fun singleflightDeduplicatesSameShaAndSemaphoreCapsConcurrentEncodes() = runTest {
    val cacheRoot = tempFolder.newFolder("concurrentThumbs")
    val encodeCalls = AtomicInteger(0)
    val activeEncodes = AtomicInteger(0)
    val peakEncodes = AtomicInteger(0)

    val slowEncoder = ThumbnailEncoder { _, out, _, _ ->
      encodeCalls.incrementAndGet()
      val active = activeEncodes.incrementAndGet()
      peakEncodes.accumulateAndGet(active, ::maxOf)
      Thread.sleep(40)
      out.writeBytes(byteArrayOf(1, 2, 3, 4))
      activeEncodes.decrementAndGet()
      true
    }

    val cache = ThumbnailDiskCache(
      cacheRoot = cacheRoot,
      maxConcurrentEncodes = 2,
      encoder = slowEncoder,
    )

    val srcFile = File(tempFolder.root, "shared.png").apply { writeBytes(fakePngBytes(1000, 1000, 1)) }
    val sameSha = "1111111111111111111111111111111111111111111111111111111111111111"

    // 1. 8 concurrent callers for the same SHA -> singleflight encodes exactly once!
    val sameResults = withContext(Dispatchers.Default) {
      (1..8).map { async { cache.getOrCreate(sameSha, srcFile) } }.awaitAll()
    }
    assertEquals(1, encodeCalls.get())
    assertTrue(sameResults.all { it != null && it.exists() })

    // 2. 6 distinct SHAs with maxConcurrentEncodes = 2 -> peak concurrency never exceeds 2!
    val distinctShas = (2..7).map { i -> "%064x".format(i) }
    val distinctResults = withContext(Dispatchers.Default) {
      distinctShas.map { sha -> async { cache.getOrCreate(sha, srcFile) } }.awaitAll()
    }
    assertTrue(distinctResults.all { it != null && it.exists() })
    assertEquals(1 + distinctShas.size, encodeCalls.get())
    assertTrue("Expected peak encodes <= 2, got ${peakEncodes.get()}", peakEncodes.get() <= 2)
  }

  @Test
  fun repositoryPreWarmsThumbnailOnImportAndEvictsOnDelete() = runTest {
    val vaultDir = tempFolder.newFolder("vault")
    val cacheDir = tempFolder.newFolder("thumbCache")
    val opLog = OpLogStore(vaultDir)
    val blob = BlobStore(opLog.mediaDir)
    val index = InMemoryVaultIndex()
    val thumbCache = ThumbnailDiskCache(
      cacheRoot = cacheDir,
      encoder = ThumbnailEncoder { _, out, _, _ ->
        out.writeBytes(byteArrayOf(9, 8, 7))
        true
      },
    )
    val repo = VaultRepository(opLog, blob, index, thumbCache)

    val img = File(tempFolder.root, "pic.png").apply { writeBytes(fakePngBytes(800, 1000, 42)) }
    val saved = repo.importFile(
      sourceFile = img,
      mimeTypeHint = "image/png",
      originalFilename = "pic.png",
      tags = emptyList(),
      sources = emptyList(),
      note = null,
      importMethod = "photo_picker",
      nowMillis = 1000L,
    )

    val thumbFile = thumbCache.thumbnailFileFor(saved.sha256)
    assertTrue(thumbFile.exists())
    assertEquals(1, thumbCache.stats().fileCount)

    repo.deletePost(saved.sha256, nowMillis = 2000L)
    assertFalse(thumbFile.exists())
    assertEquals(0, thumbCache.stats().fileCount)
  }
}
