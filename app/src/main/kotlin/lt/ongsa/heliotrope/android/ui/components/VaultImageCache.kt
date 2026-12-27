package lt.ongsa.heliotrope.android.ui.components

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.data.storage.DEFAULT_THUMB_MAX_LONG_SIDE_PX
import lt.ongsa.heliotrope.android.data.storage.ThumbnailStore
import lt.ongsa.heliotrope.android.data.storage.defaultThumbnailConcurrency
import lt.ongsa.heliotrope.android.ui.transition.heroImageCacheKey
import lt.ongsa.heliotrope.android.ui.transition.thumbnailCacheKey

const val HERO_MAX_DIMENSION_PX = 1600
const val FULLSCREEN_MAX_DIMENSION_PX = 4096

val LocalVaultImageCache = compositionLocalOf<VaultImageCache> {
  error("LocalVaultImageCache not provided")
}

private data class CachedImage(
  val bitmap: ImageBitmap,
  val sizeKb: Int,
)

/**
 * Pure-Kotlin ref-counted singleflight coalescer.
 *
 * Guarantees that concurrent callers requesting the exact same [K] share ONE underlying decode
 * job. If one caller cancels while another is still waiting (e.g. `VisitHeroOverlay` finishing
 * `Opening` while `PostDetailHeroImage` still awaits the 1600px decode), the job keeps running;
 * once the last waiter cancels (e.g. a grid cell scrolling off-screen), the decode cancels
 * immediately so off-screen work never piles up.
 */
internal class SingleflightDecoder<K : Any, V : Any>(
  private val scope: CoroutineScope,
) {
  private class Entry<V>(
    val deferred: CompletableDeferred<V?> = CompletableDeferred(),
    var waiters: Int = 0,
    var job: Job? = null,
  )

  private val mutex = Mutex()
  private val inFlight = HashMap<K, Entry<V>>()

  suspend fun getOrDecode(
    key: K,
    fastLookup: () -> V?,
    onDecoded: (V) -> Unit,
    dispatcher: CoroutineDispatcher,
    decode: suspend () -> V?,
  ): V? {
    fastLookup()?.let { return it }

    val entry = mutex.withLock {
      fastLookup()?.let { return it }
      val existing = inFlight[key]
      if (existing != null) {
        existing.waiters++
        existing
      } else {
        Entry<V>(waiters = 1).also { created ->
          inFlight[key] = created
          created.job = scope.launch(dispatcher) {
            var result: V? = null
            try {
              result = decode()
              if (result != null) {
                onDecoded(result)
              }
            } catch (ce: CancellationException) {
              throw ce
            } catch (_: Throwable) {
              result = null
            } finally {
              withContext(NonCancellable) {
                mutex.withLock {
                  if (inFlight[key] === created) {
                    inFlight.remove(key)
                  }
                }
                if (!created.deferred.isCompleted) {
                  created.deferred.complete(result)
                }
              }
            }
          }
        }
      }
    }

    return try {
      entry.deferred.await()
    } finally {
      withContext(NonCancellable) {
        var jobToCancel: Job? = null
        mutex.withLock {
          entry.waiters--
          if (entry.waiters <= 0 && !entry.deferred.isCompleted) {
            if (inFlight[key] === entry) {
              inFlight.remove(key)
            }
            jobToCancel = entry.job
            entry.deferred.complete(null)
          }
        }
        jobToCancel?.cancel()
      }
    }
  }
}

fun defaultImageMemoryCacheKb(context: Context): Int {
  val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
  val memClassMb = am?.memoryClass ?: 256
  // 25% of app heap class, clamped to [32 MB, 192 MB].
  return (memClassMb / 4).coerceIn(32, 192) * 1024
}

/**
 * Lightweight local-file image cache & decoder backed directly by Android 15+ [ImageDecoder]
 * (`ALLOCATOR_HARDWARE`, automatic EXIF orientation + color-space handling) and a byte-budgeted
 * [LruCache].
 *
 * - Cache hits are synchronous (`getCached`) with zero coroutine/painter allocation.
 * - Concurrent cold requests for the same key (e.g. `VisitHeroOverlay` + `PostDetailHeroImage`)
 *   coalesce via [SingleflightDecoder] so each local image decodes at most once.
 * - Separate bounded IO dispatchers keep thumbnail & hero decodes from starving UI/RenderThread.
 */
@Stable
class VaultImageCache(
  private val thumbnailStore: ThumbnailStore,
  maxMemoryKb: Int,
  thumbConcurrency: Int = defaultThumbnailConcurrency(),
  heroConcurrency: Int = 2,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val thumbDispatcher = Dispatchers.IO.limitedParallelism(thumbConcurrency.coerceAtLeast(1))
  private val heroDispatcher = Dispatchers.IO.limitedParallelism(heroConcurrency.coerceAtLeast(1))
  private val singleflight = SingleflightDecoder<String, ImageBitmap>(scope)

  private val thumbBudgetKb = (maxMemoryKb * 35 / 100).coerceAtLeast(8 * 1024)
  private val fullBudgetKb = (maxMemoryKb - thumbBudgetKb).coerceAtLeast(16 * 1024)

  // Separate thumbnail and full-res caches so 1600px hero / 4096px fullscreen decodes never
  // evict visible gallery thumbnails needed as instant Frame-0 placeholders.
  private val thumbCache = object : LruCache<String, CachedImage>(thumbBudgetKb) {
    override fun sizeOf(key: String, value: CachedImage): Int = value.sizeKb
  }
  private val fullCache = object : LruCache<String, CachedImage>(fullBudgetKb) {
    override fun sizeOf(key: String, value: CachedImage): Int = value.sizeKb
  }

  fun getCached(key: String): ImageBitmap? =
    fullCache.get(key)?.bitmap ?: thumbCache.get(key)?.bitmap

  fun evictAll() {
    thumbCache.evictAll()
    fullCache.evictAll()
  }

  fun trimToHalf() {
    thumbCache.trimToSize(thumbCache.maxSize() / 2)
    fullCache.trimToSize(fullCache.maxSize() / 2)
  }

  fun evictPost(sha256: String) {
    thumbCache.remove(thumbnailCacheKey(sha256))
    fullCache.remove(heroImageCacheKey(sha256))
  }

  suspend fun loadThumbnail(sha256: String, mediaFile: File): ImageBitmap? {
    val key = thumbnailCacheKey(sha256)
    return singleflight.getOrDecode(
      key = key,
      fastLookup = { thumbCache.get(key)?.bitmap },
      onDecoded = { putThumb(key, it) },
      dispatcher = thumbDispatcher,
    ) {
      val thumbFile = thumbnailStore.getOrCreate(sha256, mediaFile)
      if (thumbFile != null) {
        // Disk thumbnail is already pre-scaled (512px short-side, max 1024px long-side).
        decodeHardwareImageBitmap(thumbFile, maxDimensionPx = null)
      } else {
        decodeHardwareImageBitmap(mediaFile, maxDimensionPx = DEFAULT_THUMB_MAX_LONG_SIDE_PX)
      }
    }
  }

  suspend fun loadHero(sha256: String, mediaFile: File): ImageBitmap? {
    val key = heroImageCacheKey(sha256)
    return singleflight.getOrDecode(
      key = key,
      fastLookup = { fullCache.get(key)?.bitmap },
      onDecoded = { putFull(key, it) },
      dispatcher = heroDispatcher,
    ) {
      decodeHardwareImageBitmap(mediaFile, maxDimensionPx = HERO_MAX_DIMENSION_PX)
    }
  }

  suspend fun prefetchHero(sha256: String, mediaFile: File) {
    loadHero(sha256, mediaFile)
  }

  suspend fun loadFile(file: File, maxDimensionPx: Int?): ImageBitmap? {
    val key = fileCacheKey(file, maxDimensionPx)
    return singleflight.getOrDecode(
      key = key,
      fastLookup = { fullCache.get(key)?.bitmap },
      onDecoded = { putFull(key, it) },
      dispatcher = heroDispatcher,
    ) {
      decodeHardwareImageBitmap(file, maxDimensionPx = maxDimensionPx)
    }
  }

  fun fileCacheKey(file: File, maxDimensionPx: Int?): String =
    "file:${file.absolutePath}:${file.lastModified()}:${maxDimensionPx ?: 0}"

  private fun putThumb(key: String, bitmap: ImageBitmap) {
    thumbCache.put(key, CachedImage(bitmap = bitmap, sizeKb = bitmapSizeKb(bitmap)))
  }

  private fun putFull(key: String, bitmap: ImageBitmap) {
    fullCache.put(key, CachedImage(bitmap = bitmap, sizeKb = bitmapSizeKb(bitmap)))
  }

  private fun bitmapSizeKb(bitmap: ImageBitmap): Int {
    val bytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
    return (bytes / 1024L).toInt().coerceAtLeast(1)
  }
}

private fun decodeHardwareImageBitmap(
  file: File,
  maxDimensionPx: Int?,
): ImageBitmap? {
  if (!file.exists() || file.length() <= 0L) return null
  return try {
    val source = ImageDecoder.createSource(file)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
      decoder.isMutableRequired = false
      if (maxDimensionPx != null && maxDimensionPx > 0) {
        val w = info.size.width
        val h = info.size.height
        if (w > maxDimensionPx || h > maxDimensionPx) {
          val scale = maxDimensionPx.toFloat() / maxOf(w, h).toFloat()
          val tw = (w * scale).roundToInt().coerceAtLeast(1)
          val th = (h * scale).roundToInt().coerceAtLeast(1)
          decoder.setTargetSize(tw, th)
        }
      }
    }
    bitmap.asImageBitmap()
  } catch (_: Throwable) {
    null
  }
}

/**
 * Zero-overhead local thumbnail image for `GalleryGrid` cells.
 * RAM hits resolve synchronously on Frame 0 with no coroutine launch or painter allocation.
 */
@Composable
fun LocalThumbnailImage(
  sha256: String,
  mediaFile: File,
  contentDescription: String?,
  contentScale: ContentScale,
  modifier: Modifier = Modifier,
) {
  val cache = LocalVaultImageCache.current
  val key = remember(sha256) { thumbnailCacheKey(sha256) }
  val initial = remember(key, cache) { cache.getCached(key) }
  var bitmap by remember(key) { mutableStateOf(initial) }

  LaunchedEffect(key, mediaFile, cache) {
    if (bitmap == null) {
      bitmap = cache.loadThumbnail(sha256, mediaFile)
    }
  }

  val bmp = bitmap
  if (bmp != null) {
    Image(
      bitmap = bmp,
      contentDescription = contentDescription,
      contentScale = contentScale,
      modifier = modifier,
    )
  } else {
    Box(modifier = modifier)
  }
}

/**
 * Shared hero image used by BOTH `VisitHeroOverlay` and `PostDetailHeroImage`.
 *
 * - Warm 1600px hero cache hits render synchronously on Frame 0.
 * - Cold opens render the already-cached thumbnail synchronously on Frame 0 while ONE coalesced
 *   singleflight `ImageDecoder` decode loads the 1600px hardware bitmap for both layers at once.
 */
@Composable
fun LocalHeroImage(
  sha256: String,
  mediaFile: File?,
  contentDescription: String?,
  contentScale: ContentScale,
  modifier: Modifier = Modifier,
  loadFullHero: Boolean = true,
) {
  val cache = LocalVaultImageCache.current
  val heroKey = remember(sha256) { heroImageCacheKey(sha256) }
  val thumbKey = remember(sha256) { thumbnailCacheKey(sha256) }

  val initialHero = remember(heroKey, cache) { cache.getCached(heroKey) }
  val initialDisplay = remember(heroKey, thumbKey, initialHero, cache) {
    initialHero ?: cache.getCached(thumbKey)
  }
  var displayed by remember(heroKey) { mutableStateOf(initialDisplay) }
  var hasFullHero by remember(heroKey) { mutableStateOf(initialHero != null) }

  LaunchedEffect(heroKey, mediaFile, loadFullHero, cache) {
    if (mediaFile == null) return@LaunchedEffect
    if (loadFullHero) {
      if (!hasFullHero) {
        if (displayed == null) {
          cache.loadThumbnail(sha256, mediaFile)?.let { thumb ->
            if (!hasFullHero) displayed = thumb
          }
        }
        cache.loadHero(sha256, mediaFile)?.let { hero ->
          displayed = hero
          hasFullHero = true
        }
      }
    } else if (displayed == null) {
      cache.loadThumbnail(sha256, mediaFile)?.let { thumb ->
        if (displayed == null) displayed = thumb
      }
    }
  }

  val bmp = displayed
  if (bmp != null) {
    Image(
      bitmap = bmp,
      contentDescription = contentDescription,
      contentScale = contentScale,
      modifier = modifier,
    )
  } else {
    Box(modifier = modifier)
  }
}

/** Local file image loader for staged import previews and fullscreen zoomable view. */
@Composable
fun LocalFileImage(
  file: File,
  maxDimensionPx: Int?,
  contentDescription: String?,
  contentScale: ContentScale,
  modifier: Modifier = Modifier,
  placeholderKey: String? = null,
  placeholderKeys: List<String> = emptyList(),
  thumbnailFallbackSha: String? = null,
) {
  val cache = LocalVaultImageCache.current
  val key = remember(file, maxDimensionPx) { cache.fileCacheKey(file, maxDimensionPx) }
  val initialFull = remember(key, cache) { cache.getCached(key) }
  val initialDisplay = remember(key, placeholderKey, placeholderKeys, initialFull, cache) {
    initialFull
      ?: placeholderKey?.let { cache.getCached(it) }
      ?: placeholderKeys.firstNotNullOfOrNull { cache.getCached(it) }
  }
  var displayed by remember(key) { mutableStateOf(initialDisplay) }
  var hasFull by remember(key) { mutableStateOf(initialFull != null) }

  LaunchedEffect(key, file, maxDimensionPx, thumbnailFallbackSha, cache) {
    if (!hasFull) {
      if (displayed == null && thumbnailFallbackSha != null) {
        cache.loadThumbnail(thumbnailFallbackSha, file)?.let { thumb ->
          if (!hasFull) displayed = thumb
        }
      }
      cache.loadFile(file, maxDimensionPx)?.let { loaded ->
        displayed = loaded
        hasFull = true
      }
    }
  }

  val bmp = displayed
  if (bmp != null) {
    Image(
      bitmap = bmp,
      contentDescription = contentDescription,
      contentScale = contentScale,
      modifier = modifier,
    )
  } else {
    Box(modifier = modifier)
  }
}
