package lt.ongsa.heliotrope.android.ui.components

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageDecoder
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
import java.lang.ref.WeakReference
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

internal enum class ImageCacheTier {
  THUMBNAIL,
  HERO,
  FULLSCREEN,
}

/**
 * Thread-safe 3-tier strong cache (`THUMBNAIL` LRU, `HERO` LRU, 1-slot `FULLSCREEN`) backed by a
 * Coil/Glide-style weak active-resources map (`weakCache`).
 *
 * - Separate strong pools prevent 4096px fullscreen decodes from evicting 1600px heroes and prevent
 *   1600px heroes from evicting visible gallery thumbnails.
 * - `weakCache` keeps any bitmap still strongly referenced by a mounted composable (e.g. a visible
 *   `GalleryGrid` cell or `PostDetailHeroImage`) synchronously reachable on Frame 0 even after LRU
 *   eviction or `onTrimMemory`, at zero extra memory cost.
 */
internal class TieredImageMemoryCache<V : Any>(
  thumbBudgetKb: Int,
  heroBudgetKb: Int,
) {
  private data class Entry<V>(
    val value: V,
    val sizeKb: Int,
  )

  private class BoundedLru<V>(
    val maxKb: Int,
  ) {
    private val map = LinkedHashMap<String, Entry<V>>(32, 0.75f, true)
    var currentKb: Int = 0
      private set

    fun get(key: String): V? = map[key]?.value

    fun put(key: String, value: V, sizeKb: Int) {
      val safeSize = sizeKb.coerceAtLeast(1)
      map.remove(key)?.let { currentKb -= it.sizeKb }
      if (safeSize > maxKb) {
        // Never allow a single oversized bitmap to wipe the entire pool.
        return
      }
      map[key] = Entry(value, safeSize)
      currentKb += safeSize
      trimToSize(maxKb)
    }

    fun remove(key: String) {
      map.remove(key)?.let { currentKb -= it.sizeKb }
    }

    fun trimToSize(targetKb: Int) {
      val limit = targetKb.coerceAtLeast(0)
      val it = map.entries.iterator()
      while (currentKb > limit && it.hasNext()) {
        val eldest = it.next()
        currentKb -= eldest.value.sizeKb
        it.remove()
      }
    }

    fun clear() {
      map.clear()
      currentKb = 0
    }
  }

  private val lock = Any()
  private val thumbPool = BoundedLru<V>(thumbBudgetKb.coerceAtLeast(1))
  private val heroPool = BoundedLru<V>(heroBudgetKb.coerceAtLeast(1))
  private var fullscreenKey: String? = null
  private var fullscreenValue: V? = null
  private val weakCache = HashMap<String, WeakReference<V>>()
  private var opsSinceCleanup = 0

  fun get(key: String): V? = synchronized(lock) {
    heroPool.get(key)?.let { return it }
    thumbPool.get(key)?.let { return it }
    if (key == fullscreenKey) {
      fullscreenValue?.let { return it }
    }
    val ref = weakCache[key] ?: return null
    val live = ref.get()
    if (live == null) {
      weakCache.remove(key)
    }
    live
  }

  fun put(tier: ImageCacheTier, key: String, value: V, sizeKb: Int) {
    synchronized(lock) {
      when (tier) {
        ImageCacheTier.THUMBNAIL -> thumbPool.put(key, value, sizeKb)
        ImageCacheTier.HERO -> heroPool.put(key, value, sizeKb)
        ImageCacheTier.FULLSCREEN -> {
          fullscreenKey = key
          fullscreenValue = value
        }
      }
      weakCache[key] = WeakReference(value)
      if (++opsSinceCleanup >= 32) {
        opsSinceCleanup = 0
        sweepDeadWeakEntriesLocked()
      }
    }
  }

  fun remove(key: String) {
    synchronized(lock) {
      thumbPool.remove(key)
      heroPool.remove(key)
      if (fullscreenKey == key) {
        fullscreenKey = null
        fullscreenValue = null
      }
      weakCache.remove(key)
    }
  }

  fun trimToHalf() {
    synchronized(lock) {
      thumbPool.trimToSize(thumbPool.maxKb / 2)
      heroPool.trimToSize(heroPool.maxKb / 2)
      fullscreenKey = null
      fullscreenValue = null
      sweepDeadWeakEntriesLocked()
    }
  }

  fun evictStrong() {
    synchronized(lock) {
      thumbPool.clear()
      heroPool.clear()
      fullscreenKey = null
      fullscreenValue = null
      sweepDeadWeakEntriesLocked()
    }
  }

  internal fun weakEntryCountForTest(): Int = synchronized(lock) {
    sweepDeadWeakEntriesLocked()
    weakCache.size
  }

  private fun sweepDeadWeakEntriesLocked() {
    val it = weakCache.entries.iterator()
    while (it.hasNext()) {
      if (it.next().value.get() == null) {
        it.remove()
      }
    }
  }
}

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
  val totalMb = if (am != null) {
    val memInfo = ActivityManager.MemoryInfo()
    am.getMemoryInfo(memInfo)
    (memInfo.totalMem / (1024L * 1024L)).toInt()
  } else {
    0
  }
  val targetMb = if (totalMb > 0) {
    // ALLOCATOR_HARDWARE bitmaps live in native GraphicBuffer memory, not the Java heap.
    // ~2% of device RAM, clamped to [64 MB, 192 MB] (32–96 MB each for thumbnail & hero pools).
    (totalMb / 50).coerceIn(64, 192)
  } else {
    val memClassMb = am?.memoryClass ?: 256
    (memClassMb / 2).coerceIn(64, 192)
  }
  return targetMb * 1024
}

/**
 * Lightweight local-file image cache & decoder backed directly by Android 15+ [ImageDecoder]
 * (`ALLOCATOR_HARDWARE`, automatic EXIF orientation + color-space handling) and a 3-tier
 * [TieredImageMemoryCache] (separate thumbnail, hero, and 1-slot fullscreen pools + weak
 * active-resources fallback).
 *
 * - Cache hits are synchronous (`getCached`) with zero coroutine/painter allocation.
 * - Any bitmap still held on screen remains synchronously reachable via the weak active-resources
 *   layer even after LRU eviction or `onTrimMemory`, eliminating Frame-0 hero handoff flicker.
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

  private val thumbBudgetKb = (maxMemoryKb / 2).coerceAtLeast(16 * 1024)
  private val heroBudgetKb = (maxMemoryKb - thumbBudgetKb).coerceAtLeast(16 * 1024)
  private val memoryCache = TieredImageMemoryCache<ImageBitmap>(
    thumbBudgetKb = thumbBudgetKb,
    heroBudgetKb = heroBudgetKb,
  )

  fun getCached(key: String): ImageBitmap? = memoryCache.get(key)

  fun evictAll() {
    memoryCache.evictStrong()
  }

  fun trimToHalf() {
    memoryCache.trimToHalf()
  }

  fun evictPost(sha256: String) {
    memoryCache.remove(thumbnailCacheKey(sha256))
    memoryCache.remove(heroImageCacheKey(sha256))
  }

  suspend fun loadThumbnail(sha256: String, mediaFile: File): ImageBitmap? {
    val key = thumbnailCacheKey(sha256)
    return singleflight.getOrDecode(
      key = key,
      fastLookup = { memoryCache.get(key) },
      onDecoded = { memoryCache.put(ImageCacheTier.THUMBNAIL, key, it, bitmapSizeKb(it)) },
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
      fastLookup = { memoryCache.get(key) },
      onDecoded = { memoryCache.put(ImageCacheTier.HERO, key, it, bitmapSizeKb(it)) },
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
    val tier = when {
      maxDimensionPx != null && maxDimensionPx <= DEFAULT_THUMB_MAX_LONG_SIDE_PX -> ImageCacheTier.THUMBNAIL
      maxDimensionPx != null && maxDimensionPx <= HERO_MAX_DIMENSION_PX -> ImageCacheTier.HERO
      else -> ImageCacheTier.FULLSCREEN
    }
    return singleflight.getOrDecode(
      key = key,
      fastLookup = { memoryCache.get(key) },
      onDecoded = { memoryCache.put(tier, key, it, bitmapSizeKb(it)) },
      dispatcher = heroDispatcher,
    ) {
      decodeHardwareImageBitmap(file, maxDimensionPx = maxDimensionPx)
    }
  }

  fun fileCacheKey(file: File, maxDimensionPx: Int?): String =
    "file:${file.absolutePath}:${file.lastModified()}:${maxDimensionPx ?: 0}"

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
