package lt.ongsa.heliotrope.android.data.autotag

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val TAG = "LiteRtAutoTagger"
private const val MIN_STORED_CONFIDENCE = 0.20f
private const val MAX_STORED_PREDICTIONS = 160

data class LetterboxPlacement(
  val scaledWidth: Int,
  val scaledHeight: Int,
  val padLeft: Int,
  val padTop: Int,
)

/**
 * Pure geometry helper matching Haruka's aspect-preserving square letterbox resize.
 */
fun computeLetterboxPlacement(srcWidth: Int, srcHeight: Int, targetSize: Int): LetterboxPlacement {
  require(srcWidth > 0 && srcHeight > 0 && targetSize > 0) {
    "Invalid letterbox dimensions: ${srcWidth}x${srcHeight} -> $targetSize"
  }
  val scale = targetSize.toFloat() / max(srcWidth, srcHeight).toFloat()
  val scaledW = (srcWidth * scale).roundToInt().coerceIn(1, targetSize)
  val scaledH = (srcHeight * scale).roundToInt().coerceIn(1, targetSize)
  val padLeft = (targetSize - scaledW) / 2
  val padTop = (targetSize - scaledH) / 2
  return LetterboxPlacement(
    scaledWidth = scaledW,
    scaledHeight = scaledH,
    padLeft = padLeft,
    padTop = padTop,
  )
}

/**
 * Converts ARGB_8888 pixels into flat NHWC float buffer (`RGB` or `BGR`, `[0, 1]` or `[0, 255]`).
 */
fun argbPixelsToNhwcFloat(
  pixels: IntArray,
  outFloat: FloatArray,
  bgr: Boolean = false,
  normalize01: Boolean = true,
) {
  val scale = if (normalize01) 1f / 255f else 1f
  var dst = 0
  if (!bgr) {
    for (i in pixels.indices) {
      val px = pixels[i]
      outFloat[dst++] = ((px ushr 16) and 0xFF) * scale
      outFloat[dst++] = ((px ushr 8) and 0xFF) * scale
      outFloat[dst++] = (px and 0xFF) * scale
    }
  } else {
    for (i in pixels.indices) {
      val px = pixels[i]
      outFloat[dst++] = (px and 0xFF) * scale
      outFloat[dst++] = ((px ushr 8) and 0xFF) * scale
      outFloat[dst++] = ((px ushr 16) and 0xFF) * scale
    }
  }
}

/**
 * Extracts predictions above [minConfidence] sorted by descending confidence, capped at [maxResults].
 */
fun extractTopPredictions(
  probabilities: FloatArray,
  vocabulary: ParsedTagVocabulary,
  minConfidence: Float = MIN_STORED_CONFIDENCE,
  maxResults: Int = MAX_STORED_PREDICTIONS,
): List<RawTagPrediction> {
  val count = minOf(probabilities.size, vocabulary.size)
  val collected = ArrayList<RawTagPrediction>(64)
  for (i in 0 until count) {
    val p = probabilities[i]
    if (!p.isFinite() || p < minConfidence) continue
    collected.add(
      RawTagPrediction(
        rawName = vocabulary.names[i],
        namespace = vocabulary.namespaces[i],
        confidence = p.coerceIn(0f, 1f),
      ),
    )
  }
  collected.sortByDescending { it.confidence }
  return if (collected.size > maxResults) collected.subList(0, maxResults).toList() else collected
}

/**
 * On-device LiteRT [AutoTagger] backed by a local [InstalledModelPack].
 *
 * All native LiteRT lifecycle calls (`Environment`, `CompiledModel`, `TensorBuffer`, `run`, `close`)
 * are confined to a single dedicated OS thread to preserve OpenCL/Vulkan/QNN driver thread affinity.
 */
class LiteRtAutoTagger(
  context: Context,
  val pack: InstalledModelPack,
  private val compilerCacheRoot: File,
  private val allowGpu: Boolean = true,
  private val gpuPriority: LiteRtGpuPriority = LiteRtGpuPriority.LOW,
) : AutoTagger {
  private val appContext = context.applicationContext
  private val manifest = pack.manifest

  override val modelId: String = manifest.modelId
  override val displayName: String = manifest.displayName
  override val shortName: String = manifest.shortName
  override val inputSizePx: Int = manifest.inputSizePx

  @Volatile
  private var resolvedBackend: AcceleratorBackend = AcceleratorBackend.CPU

  override val activeBackend: AcceleratorBackend
    get() = resolvedBackend

  private val _runtimeStatus = MutableStateFlow<String?>(null)
  override val runtimeStatus: StateFlow<String?> = _runtimeStatus.asStateFlow()

  // Dedicated single OS thread for LiteRT GPU context affinity, kept at background priority so
  // model compilation, preprocessing, and host dispatch don't compete with Compose UI threads.
  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(
      {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runnable.run()
      },
      "heliotrope-litert-${manifest.modelId}",
    ).apply {
      isDaemon = true
    }
  }
  private val litertDispatcher = executor.asCoroutineDispatcher()

  // Accessed strictly on litertDispatcher.
  private var closed = false
  private var environment: Environment? = null
  private var compiledModel: CompiledModel? = null
  private var inputBuffers: List<TensorBuffer> = emptyList()
  private var outputBuffers: List<TensorBuffer> = emptyList()
  private var vocabulary: ParsedTagVocabulary? = null

  // Reusable preprocessing buffers (confined to litertDispatcher).
  private var letterboxBitmap: Bitmap? = null
  private var letterboxCanvas: Canvas? = null
  private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private var pixelScratch: IntArray? = null
  private var inputFloatScratch: FloatArray? = null

  override suspend fun tagImage(imageFile: File): AutoTagPredictionSet =
    withContext(litertDispatcher) {
      check(!closed) { "LiteRtAutoTagger(${manifest.modelId}) has already been closed" }
      try {
        ensureInitializedLocked()
        _runtimeStatus.value = "Analyzing"

        val vocab = requireNotNull(vocabulary)
        val model = requireNotNull(compiledModel)
        val inputs = inputBuffers
        val outputs = outputBuffers
        val floatBuf = requireNotNull(inputFloatScratch)

        val tStart = SystemClock.elapsedRealtime()
        preprocessImageLocked(imageFile, floatBuf)
        val tPre = SystemClock.elapsedRealtime()

        inputs[0].writeFloat(floatBuf)
        model.run(inputs, outputs)
        val probs = outputs[0].readFloat()
        val tInfEnd = SystemClock.elapsedRealtime()

        val predictions = extractTopPredictions(probs, vocab)
        val totalMs = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(1L)
        val nativeNs = runCatching { model.lastNativeInferenceDurationNanoseconds }.getOrDefault(-1L)
        val nativeMs = if (nativeNs > 0L) nativeNs / 1_000_000L else (tInfEnd - tPre)

        Log.i(
          TAG,
          "Tagged ${imageFile.name} with $modelId on ${resolvedBackend.label}: " +
            "total=${totalMs}ms (prep=${tPre - tStart}ms, infer=${nativeMs}ms), hits=${predictions.size}",
        )

        AutoTagPredictionSet(
          modelId = modelId,
          accelerator = resolvedBackend,
          inferenceTimeMs = totalMs,
          predictions = predictions,
        )
      } finally {
        _runtimeStatus.value = null
      }
    }

  private fun ensureInitializedLocked() {
    if (compiledModel != null && vocabulary != null) return

    val t0 = SystemClock.elapsedRealtime()
    val cacheDir = File(compilerCacheRoot, "litert_cache").apply { mkdirs() }
    val modelPath = pack.modelFile.absolutePath
    val digestTag = manifest.files.model.sha256.take(12).ifBlank { pack.modelFile.length().toString() }
    val cacheKey = "${manifest.modelId}_gpu_fp32_$digestTag"
    val hasGpuCache = cacheDir.listFiles()?.any { it.name.contains(cacheKey) && it.length() > 0L } == true
    _runtimeStatus.value = if (allowGpu && !hasGpuCache) {
      "Compiling model (first run)…"
    } else {
      "Loading model…"
    }

    val vocab = parseTagsCsv(pack.tagsFile, expectedCount = manifest.tagCount)
    require(vocab.size > 0) { "Empty tag vocabulary in ${pack.tagsFile.absolutePath}" }
    vocabulary = vocab

    val cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    val env = Environment.create(appContext)
    environment = env
    val available = runCatching { env.getAvailableAccelerators() }.getOrDefault(setOf(Accelerator.CPU))
    Log.i(TAG, "LiteRT available accelerators for $modelId (allowGpu=$allowGpu, gpuPriority=${gpuPriority.key}): $available")

    val cpuOpts = CompiledModel.CpuOptions(
      numThreads = cpuThreads,
      xnnPackWeightCachePath = File(cacheDir, "${manifest.modelId}_$digestTag.xnnpack").absolutePath,
    )
    val litertPriority = when (gpuPriority) {
      LiteRtGpuPriority.LOW -> CompiledModel.GpuOptions.Priority.LOW
      LiteRtGpuPriority.DEFAULT -> CompiledModel.GpuOptions.Priority.DEFAULT
      LiteRtGpuPriority.NORMAL -> CompiledModel.GpuOptions.Priority.NORMAL
      LiteRtGpuPriority.HIGH -> CompiledModel.GpuOptions.Priority.HIGH
    }
    // FP32 compute avoids FP16 activation overflow in EVA02 LayerNorm/SwiGLU while keeping
    // weights compact (FP16) on disk. Priority.LOW lets HWUI/RenderThread preempt GPU inference
    // so UI stays responsive while tagging runs.
    val gpuOpts = CompiledModel.GpuOptions(
      allowSrcQuantizedFcConvOps = true,
      precision = CompiledModel.GpuOptions.Precision.FP32,
      priority = litertPriority,
      serializationDir = cacheDir.absolutePath,
      modelCacheKey = cacheKey,
      serializeProgramCache = true,
    )

    val (model, backend) = createBestCompiledModel(
      env = env,
      available = available,
      modelPath = modelPath,
      cpuOpts = cpuOpts,
      gpuOpts = gpuOpts,
    )
    compiledModel = model
    resolvedBackend = backend
    inputBuffers = model.createInputBuffers()
    outputBuffers = model.createOutputBuffers()

    val size = inputSizePx
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    letterboxBitmap = bmp
    letterboxCanvas = Canvas(bmp)
    pixelScratch = IntArray(size * size)
    inputFloatScratch = FloatArray(size * size * 3)

    val initMs = SystemClock.elapsedRealtime() - t0
    Log.i(
      TAG,
      "Initialized $modelId on ${backend.label} in ${initMs}ms " +
        "(fullyAccel=${runCatching { model.isFullyAccelerated() }.getOrNull()}, " +
        "nonCpuFull=${runCatching { model.isNonCpuFullyAccelerated() }.getOrNull()}, " +
        "tags=${vocab.size})",
    )
  }

  private fun createBestCompiledModel(
    env: Environment,
    available: Set<Accelerator>,
    modelPath: String,
    cpuOpts: CompiledModel.CpuOptions,
    gpuOpts: CompiledModel.GpuOptions,
  ): Pair<CompiledModel, AcceleratorBackend> {
    // 1. Try GPU (OpenCL / Vulkan via LiteRT GPU) with FP32 activations if enabled & available.
    if (allowGpu && Accelerator.GPU in available) {
      runCatching {
        val opts = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
          this.cpuOptions = cpuOpts
          this.gpuOptions = gpuOpts
        }
        val m = CompiledModel.create(modelPath, opts, env)
        return m to AcceleratorBackend.GPU
      }.onFailure { err ->
        Log.w(TAG, "GPU compile failed for $modelId; falling back to CPU: ${err.message}")
      }
    }

    // 2. CPU (XNNPACK) fallback — always available.
    val cpuOnlyOpts = CompiledModel.Options(Accelerator.CPU).apply {
      this.cpuOptions = cpuOpts
    }
    val m = CompiledModel.create(modelPath, cpuOnlyOpts, env)
    return m to AcceleratorBackend.CPU
  }

  private fun preprocessImageLocked(imageFile: File, outFloat: FloatArray) {
    val target = inputSizePx
    val source = ImageDecoder.createSource(imageFile)
    var placement: LetterboxPlacement? = null

    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
      val p = computeLetterboxPlacement(info.size.width, info.size.height, target)
      placement = p
      decoder.setTargetSize(p.scaledWidth, p.scaledHeight)
    }

    try {
      val p = placement ?: computeLetterboxPlacement(decoded.width, decoded.height, target)
      val bmp = requireNotNull(letterboxBitmap)
      val canvas = requireNotNull(letterboxCanvas)
      val pixels = requireNotNull(pixelScratch)

      val padRgb = manifest.padColorRgb
      val padColor = Color.rgb(
        padRgb.getOrElse(0) { 255 }.coerceIn(0, 255),
        padRgb.getOrElse(1) { 255 }.coerceIn(0, 255),
        padRgb.getOrElse(2) { 255 }.coerceIn(0, 255),
      )
      canvas.drawColor(padColor)
      val dstRect = Rect(p.padLeft, p.padTop, p.padLeft + p.scaledWidth, p.padTop + p.scaledHeight)
      canvas.drawBitmap(decoded, null, dstRect, drawPaint)

      bmp.getPixels(pixels, 0, target, 0, 0, target, target)
      val isBgr = manifest.colorOrder.equals("BGR", ignoreCase = true)
      val normalize01 = manifest.inputRange != "0_255"
      argbPixelsToNhwcFloat(
        pixels = pixels,
        outFloat = outFloat,
        bgr = isBgr,
        normalize01 = normalize01,
      )
    } finally {
      decoded.recycle()
    }
  }

  override fun close() {
    executor.execute {
      if (closed) return@execute
      closed = true
      inputBuffers.forEach { closeQuietly(it) }
      outputBuffers.forEach { closeQuietly(it) }
      inputBuffers = emptyList()
      outputBuffers = emptyList()
      closeQuietly(compiledModel)
      compiledModel = null
      closeQuietly(environment)
      environment = null
      letterboxBitmap?.recycle()
      letterboxBitmap = null
      letterboxCanvas = null
      pixelScratch = null
      inputFloatScratch = null
    }
    executor.shutdown()
  }

  private fun closeQuietly(closeable: AutoCloseable?) {
    if (closeable == null) return
    try {
      closeable.close()
    } catch (_: Throwable) {
      // Best-effort native resource teardown.
    }
  }
}
