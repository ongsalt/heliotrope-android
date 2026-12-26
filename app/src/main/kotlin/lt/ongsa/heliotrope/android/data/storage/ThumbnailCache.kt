package lt.ongsa.heliotrope.android.data.storage

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.ui.transition.thumbnailCacheKey
import okio.FileSystem
import okio.Path.Companion.toOkioPath

const val DEFAULT_THUMB_SHORT_SIDE_PX = 512
const val DEFAULT_THUMB_MAX_LONG_SIDE_PX = 1024
private const val THUMB_CACHE_SUBDIR = "v1"
private const val THUMB_WEBP_QUALITY = 82

/**
 * Default thumbnail decode concurrency: half the CPU cores (clamped 2..6) so heavy bitmap decodes
 * scale with the device while leaving CPU + memory headroom for the 120Hz UI/RenderThread.
 */
fun defaultThumbnailConcurrency(): Int =
  (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)

data class ThumbnailCacheStats(
  val fileCount: Int,
  val totalBytes: Long,
)

/**
 * Derived, rebuildable disk cache for pre-scaled thumbnails stored outside `filesDir/vault/`
 * (so thumbnails are never included in portable vault exports).
 */
interface ThumbnailStore {
  fun thumbnailFileFor(sha256: String): File
  suspend fun getOrCreate(sha256: String, sourceFile: File): File?
  suspend fun delete(sha256: String)
  suspend fun clearAll(): Int
  suspend fun stats(): ThumbnailCacheStats
}

/** Strategy interface so thumbnail encoding is injectable and testable on pure JVM. */
fun interface ThumbnailEncoder {
  fun encodeToWebp(sourceFile: File, outputFile: File, targetShortSidePx: Int, maxLongSidePx: Int): Boolean
}

/**
 * Computes aspect-preserving thumbnail dimensions:
 * - Never upscales images smaller than the target bounds.
 * - Targets shorter side = [targetShortSidePx] so `1:1` `ContentScale.Crop` grid cells stay sharp
 *   while retaining the FULL uncropped aspect ratio for seamless hero-transition placeholders.
 * - Caps longer side at [maxLongSidePx] so ultra-tall strips / wide panoramas stay lightweight.
 */
fun computeThumbnailDimensions(
  srcWidth: Int,
  srcHeight: Int,
  targetShortSidePx: Int = DEFAULT_THUMB_SHORT_SIDE_PX,
  maxLongSidePx: Int = DEFAULT_THUMB_MAX_LONG_SIDE_PX,
): ImageDimensions {
  if (srcWidth <= 0 || srcHeight <= 0) return ImageDimensions(0, 0)
  val shortSide = min(srcWidth, srcHeight).toFloat()
  val longSide = max(srcWidth, srcHeight).toFloat()

  val scaleForShort = targetShortSidePx.toFloat() / shortSide
  val scaleForLong = maxLongSidePx.toFloat() / longSide
  val scale = min(1f, min(scaleForShort, scaleForLong))

  return ImageDimensions(
    width = (srcWidth * scale).roundToInt().coerceAtLeast(1),
    height = (srcHeight * scale).roundToInt().coerceAtLeast(1),
  )
}

/**
 * Hardware-accelerated Android 15+ encoder using [ImageDecoder] (automatic EXIF orientation +
 * PNG/JPEG/WebP/HEIC/AVIF support) writing compact lossy WebP with alpha transparency preserved.
 */
class AndroidImageDecoderThumbnailEncoder : ThumbnailEncoder {
  override fun encodeToWebp(
    sourceFile: File,
    outputFile: File,
    targetShortSidePx: Int,
    maxLongSidePx: Int,
  ): Boolean {
    if (!sourceFile.exists() || sourceFile.length() <= 0L) return false
    var bitmap: Bitmap? = null
    return try {
      val source = ImageDecoder.createSource(sourceFile)
      bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val dims = computeThumbnailDimensions(
          srcWidth = info.size.width,
          srcHeight = info.size.height,
          targetShortSidePx = targetShortSidePx,
          maxLongSidePx = maxLongSidePx,
        )
        if (dims.width > 0 && dims.height > 0) {
          decoder.setTargetSize(dims.width, dims.height)
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = false
      }
      outputFile.parentFile?.mkdirs()
      FileOutputStream(outputFile).use { fos ->
        bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, THUMB_WEBP_QUALITY, fos)
      }
    } catch (_: Throwable) {
      false
    } finally {
      bitmap?.recycle()
    }
  }
}

/**
 * Pure Kotlin-coroutine thumbnail disk cache at `<cacheRoot>/v1/<sha256[0..1]>/<sha256>.webp`.
 *
 * Uses [Mutex] + [CompletableDeferred] singleflight deduplication and
 * `Dispatchers.IO.limitedParallelism(...)` to cap simultaneous full-resolution bitmap decodes
 * without blocking carrier threads or saturating `Dispatchers.Default` / UI cores.
 */
class ThumbnailDiskCache(
  private val cacheRoot: File,
  private val targetShortSidePx: Int = DEFAULT_THUMB_SHORT_SIDE_PX,
  private val maxLongSidePx: Int = DEFAULT_THUMB_MAX_LONG_SIDE_PX,
  maxConcurrentEncodes: Int = defaultThumbnailConcurrency(),
  private val encoder: ThumbnailEncoder = AndroidImageDecoderThumbnailEncoder(),
) : ThumbnailStore {

  private val versionDir: File = File(cacheRoot, THUMB_CACHE_SUBDIR)
  private val inFlightMutex = Mutex()
  private val inFlight = HashMap<String, CompletableDeferred<File?>>()
  private val encodeDispatcher = Dispatchers.IO.limitedParallelism(maxConcurrentEncodes.coerceAtLeast(1))

  override fun thumbnailFileFor(sha256: String): File {
    val cleanSha = sha256.lowercase()
    return File(File(versionDir, cleanSha.take(2)), "$cleanSha.webp")
  }

  override suspend fun getOrCreate(sha256: String, sourceFile: File): File? {
    val cleanSha = sha256.lowercase()
    val target = thumbnailFileFor(cleanSha)

    // Fast path: disk cache hit without touching mutex or semaphore.
    val hit = withContext(Dispatchers.IO) { target.exists() && target.length() > 0L }
    if (hit) return target

    val sourceValid = withContext(Dispatchers.IO) { sourceFile.exists() && sourceFile.length() > 0L }
    if (!sourceValid) return null

    var isOwner = false
    val deferred = inFlightMutex.withLock {
      inFlight[cleanSha] ?: CompletableDeferred<File?>().also {
        inFlight[cleanSha] = it
        isOwner = true
      }
    }

    if (!isOwner) {
      // Waiters suspend cleanly and cancel immediately if their grid cell scrolls off-screen.
      return deferred.await()
    }

    try {
      val result = withContext(encodeDispatcher) {
        if (target.exists() && target.length() > 0L) {
          target
        } else {
          encodeAtomically(cleanSha, sourceFile, target)
        }
      }
      deferred.complete(result)
      return result
    } catch (ce: CancellationException) {
      deferred.complete(null)
      throw ce
    } catch (_: Throwable) {
      deferred.complete(null)
      return null
    } finally {
      withContext(NonCancellable) {
        inFlightMutex.withLock {
          if (inFlight[cleanSha] === deferred) {
            inFlight.remove(cleanSha)
          }
        }
        if (!deferred.isCompleted) {
          deferred.complete(null)
        }
      }
    }
  }

  private fun encodeAtomically(cleanSha: String, sourceFile: File, target: File): File? {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "$cleanSha.webp.tmp")
    if (tmp.exists()) tmp.delete()

    val encoded = encoder.encodeToWebp(
      sourceFile = sourceFile,
      outputFile = tmp,
      targetShortSidePx = targetShortSidePx,
      maxLongSidePx = maxLongSidePx,
    )
    if (!encoded || !tmp.exists() || tmp.length() <= 0L) {
      tmp.delete()
      return null
    }

    if (!tmp.renameTo(target)) {
      tmp.copyTo(target, overwrite = true)
      tmp.delete()
    }
    return target.takeIf { it.exists() && it.length() > 0L }
  }

  override suspend fun delete(sha256: String) {
    val cleanSha = sha256.lowercase()
    val pending = inFlightMutex.withLock { inFlight[cleanSha] }
    pending?.join()
    withContext(Dispatchers.IO) {
      val target = thumbnailFileFor(cleanSha)
      if (target.exists()) target.delete()
      val tmp = File(target.parentFile, "$cleanSha.webp.tmp")
      if (tmp.exists()) tmp.delete()
    }
  }

  override suspend fun clearAll(): Int {
    val pendingList = inFlightMutex.withLock { inFlight.values.toList() }
    for (pending in pendingList) {
      pending.join()
    }
    return withContext(Dispatchers.IO) {
      if (!cacheRoot.exists()) return@withContext 0
      var removed = 0
      cacheRoot.walkBottomUp().forEach { f ->
        if (f == cacheRoot) return@forEach
        if (f.isFile && f.name.endsWith(".webp")) removed++
        f.delete()
      }
      removed
    }
  }

  override suspend fun stats(): ThumbnailCacheStats = withContext(Dispatchers.IO) {
    if (!versionDir.exists()) return@withContext ThumbnailCacheStats(0, 0L)
    var count = 0
    var bytes = 0L
    versionDir.walkTopDown().forEach { f ->
      if (f.isFile && f.name.endsWith(".webp")) {
        count++
        bytes += f.length()
      }
    }
    ThumbnailCacheStats(fileCount = count, totalBytes = bytes)
  }
}

/** Coil 3 model key representing a vault thumbnail backed by [ThumbnailStore]. */
data class VaultThumbnailKey(
  val sha256: String,
  val mediaFile: File,
)

class VaultThumbnailKeyer : Keyer<VaultThumbnailKey> {
  override fun key(data: VaultThumbnailKey, options: Options): String =
    thumbnailCacheKey(data.sha256)
}

class VaultThumbnailFetcher(
  private val data: VaultThumbnailKey,
  private val thumbnailStore: ThumbnailStore,
) : Fetcher {
  override suspend fun fetch(): FetchResult {
    val thumbFile = thumbnailStore.getOrCreate(data.sha256, data.mediaFile)
    return if (thumbFile != null) {
      SourceFetchResult(
        source = ImageSource(file = thumbFile.toOkioPath(), fileSystem = FileSystem.SYSTEM),
        mimeType = "image/webp",
        dataSource = DataSource.DISK,
      )
    } else {
      // Graceful fallback to original vault file if thumbnail encoding fails for any format.
      SourceFetchResult(
        source = ImageSource(file = data.mediaFile.toOkioPath(), fileSystem = FileSystem.SYSTEM),
        mimeType = null,
        dataSource = DataSource.DISK,
      )
    }
  }

  class Factory(
    private val thumbnailStore: ThumbnailStore,
  ) : Fetcher.Factory<VaultThumbnailKey> {
    override fun create(
      data: VaultThumbnailKey,
      options: Options,
      imageLoader: ImageLoader,
    ): Fetcher = VaultThumbnailFetcher(data, thumbnailStore)
  }
}
