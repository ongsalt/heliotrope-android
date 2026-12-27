package lt.ongsa.heliotrope.android.data.autotag

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val VK_TAG = "VulkanHarukaAutoTagger"
private const val DEFAULT_BLOCKS_PER_CHUNK = 2

/**
 * On-device native Vulkan 1.3 [AutoTagger] running `alpindale/haruka-compressed`
 * (`config.json` + `model.safetensors`, format `foidfinder-haruka-rowstep1`).
 *
 * Confines all Vulkan lifecycle and inference calls to a single dedicated background OS thread,
 * matching [LiteRtAutoTagger]'s thread affinity model while chunking submits for UI smoothness.
 */
class VulkanHarukaAutoTagger(
  val pack: InstalledModelPack,
  private val compilerCacheRoot: File,
  private val blocksPerChunk: Int = DEFAULT_BLOCKS_PER_CHUNK,
) : AutoTagger {
  private val manifest = pack.manifest

  override val modelId: String = manifest.modelId
  override val displayName: String = manifest.displayName
  override val shortName: String = manifest.shortName

  @Volatile
  private var resolvedInputSizePx: Int = manifest.inputSizePx

  override val inputSizePx: Int
    get() = resolvedInputSizePx

  override val activeBackend: AcceleratorBackend = AcceleratorBackend.VULKAN

  private val _runtimeStatus = MutableStateFlow<String?>(null)
  override val runtimeStatus: StateFlow<String?> = _runtimeStatus.asStateFlow()

  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(
      {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runnable.run()
      },
      "heliotrope-vulkan-${manifest.modelId}",
    ).apply {
      isDaemon = true
    }
  }
  private val vkDispatcher = executor.asCoroutineDispatcher()

  // Accessed strictly on vkDispatcher.
  private var closed = false
  private var nativeHandle: Long = 0L
  private var vocabulary: ParsedTagVocabulary? = null

  override suspend fun tagImage(imageFile: File): AutoTagPredictionSet =
    withContext(vkDispatcher) {
      check(!closed) { "VulkanHarukaAutoTagger(${manifest.modelId}) has already been closed" }
      try {
        ensureInitializedLocked()
        _runtimeStatus.value = "Analyzing"

        val handle = nativeHandle
        val vocab = requireNotNull(vocabulary)

        val tStart = SystemClock.elapsedRealtime()
        val bitmap = decodeUnpremultipliedRgba(imageFile)
        val tDec = SystemClock.elapsedRealtime()

        val probs = try {
          nativeInferBitmap(handle, bitmap)
        } finally {
          bitmap.recycle()
        }
        val tInf = SystemClock.elapsedRealtime()

        val predictions = extractTopPredictions(probs, vocab)
        val totalMs = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(1L)

        Log.i(
          VK_TAG,
          "Tagged ${imageFile.name} with $modelId on Vulkan: " +
            "total=${totalMs}ms (decode=${tDec - tStart}ms, engine=${tInf - tDec}ms), hits=${predictions.size}",
        )

        AutoTagPredictionSet(
          modelId = modelId,
          accelerator = AcceleratorBackend.VULKAN,
          inferenceTimeMs = totalMs,
          predictions = predictions,
        )
      } finally {
        _runtimeStatus.value = null
      }
    }

  private fun ensureInitializedLocked() {
    if (nativeHandle != 0L && vocabulary != null) return

    val cacheDir = File(compilerCacheRoot, "haruka_vulkan_cache").apply { mkdirs() }
    val cacheFile = File(cacheDir, "${manifest.modelId}_pipe.cache")
    _runtimeStatus.value = if (!cacheFile.isFile || cacheFile.length() == 0L) {
      "Compiling shaders (first run)…"
    } else {
      "Loading model…"
    }

    val handle = nativeCreate(
      modelDir = pack.directory.absolutePath,
      pipelineCachePath = cacheFile.absolutePath,
      blocksPerChunk = blocksPerChunk,
    )
    check(handle != 0L) { "Failed to initialize Vulkan Haruka engine" }
    nativeHandle = handle

    val tagNames = nativeGetTags(handle)
    val catIds = nativeGetCategories(handle)
    val namespaces = Array(tagNames.size) { i ->
      danbooruCategoryIdToNamespace(if (i < catIds.size) catIds[i] else 0)
    }
    vocabulary = ParsedTagVocabulary(names = tagNames, namespaces = namespaces)
    resolvedInputSizePx = nativeGetInputSize(handle)
  }

  private fun decodeUnpremultipliedRgba(file: File): Bitmap {
    val source = ImageDecoder.createSource(file)
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      decoder.isUnpremultipliedRequired = true
      decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    if (decoded.config == Bitmap.Config.ARGB_8888) {
      return decoded
    }
    val converted = decoded.copy(Bitmap.Config.ARGB_8888, false)
    decoded.recycle()
    return converted
  }

  override fun close() {
    executor.execute {
      if (closed) return@execute
      closed = true
      if (nativeHandle != 0L) {
        nativeDestroy(nativeHandle)
        nativeHandle = 0L
      }
      vocabulary = null
    }
    executor.shutdown()
  }

  private external fun nativeCreate(
    modelDir: String,
    pipelineCachePath: String,
    blocksPerChunk: Int,
  ): Long

  private external fun nativeGetTags(handle: Long): Array<String>
  private external fun nativeGetCategories(handle: Long): IntArray
  private external fun nativeGetInputSize(handle: Long): Int
  private external fun nativeInferBitmap(handle: Long, bitmap: Bitmap): FloatArray
  private external fun nativeDestroy(handle: Long)

  companion object {
    init {
      System.loadLibrary("haruka_vulkan")
    }
  }
}
