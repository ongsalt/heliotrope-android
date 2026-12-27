package lt.ongsa.heliotrope.android.data.autotag

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

private val PREVIEW_CHARACTER_POOL = listOf(
  "hatsune_miku" to "vocaloid",
  "kagamine_rin" to "vocaloid",
  "hoshimachi_suisei" to "hololive",
  "shirakami_fubuki" to "hololive",
  "frieren" to "sousou_no_frieren",
  "fern" to "sousou_no_frieren",
  "gotoh_hitori" to "bocchi_the_rock!",
  "kita_ikuyo" to "bocchi_the_rock!",
  "furina" to "genshin_impact",
  "raiden_shogun" to "genshin_impact",
  "shiroko" to "blue_archive",
  "hoshino" to "blue_archive",
)

private val PREVIEW_GENERAL_POOL = listOf(
  "1girl",
  "solo",
  "looking_at_viewer",
  "long_hair",
  "short_hair",
  "twin_tails",
  "smile",
  "blush",
  "blue_eyes",
  "ribbon",
  "school_uniform",
  "dress",
  "flower",
  "starry_sky",
  "sparkle",
  "upper_body",
  "full_body",
  "chibi",
)

/**
 * Lightweight built-in local preview classifier for Phase 2 UI verification.
 * Combines fast downsampled visual-feature checks with deterministic-per-image sample predictions
 * across Character, Copyright, General, and Meta namespaces so every auto-tag UI flow (namespace
 * toggles, threshold slider, long-press actions, and batch shared suggestions) can be tested
 * before Phase 3 adds real LiteRT / ONNX weights.
 */
class PreviewAutoTagger : AutoTagger {
  override val modelId: String = PREVIEW_TAGGER_MODEL_ID
  override val displayName: String = "Built-in Preview Tagger"
  override val shortName: String = "Preview"
  override val inputSizePx: Int = 64
  override val activeBackend: AcceleratorBackend = AcceleratorBackend.PREVIEW

  override suspend fun tagImage(imageFile: File): AutoTagPredictionSet = withContext(Dispatchers.Default) {
    val startMs = SystemClock.elapsedRealtime()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
    val origW = bounds.outWidth.coerceAtLeast(1)
    val origH = bounds.outHeight.coerceAtLeast(1)

    val maxSide = max(origW, origH)
    var sampleSize = 1
    while (maxSide / (sampleSize * 2) >= 64) {
      sampleSize *= 2
    }

    val decodeOpts = BitmapFactory.Options().apply {
      inSampleSize = sampleSize
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bmp = BitmapFactory.decodeFile(imageFile.absolutePath, decodeOpts)
      ?: error("Unable to decode image for auto-tagging")

    val predictions = LinkedHashMap<Pair<TagNamespace, String>, Float>()
    fun putPred(name: String, ns: TagNamespace, conf: Float) {
      val clamped = conf.coerceIn(0.20f, 0.98f)
      val key = ns to name
      val prev = predictions[key]
      if (prev == null || clamped > prev) {
        predictions[key] = clamped
      }
    }

    try {
      val w = bmp.width
      val h = bmp.height
      val pixels = IntArray(w * h)
      bmp.getPixels(pixels, 0, w, 0, 0, w, h)

      var sumSat = 0.0
      var sumLum = 0.0
      var darkPixels = 0
      var brightPixels = 0
      var bluePixels = 0
      var warmPixels = 0
      var greenPixels = 0
      var pixelHash = (origW * 31L + origH * 131L)

      val step = max(1, pixels.size / 4096)
      var count = 0
      var i = 0
      while (i < pixels.size) {
        val c = pixels[i]
        pixelHash = pixelHash * 31L + c
        val r = Color.red(c) / 255.0
        val g = Color.green(c) / 255.0
        val b = Color.blue(c) / 255.0
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val sat = if (cMax > 1e-4) delta / cMax else 0.0
        val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b

        sumSat += sat
        sumLum += lum
        if (lum < 0.22) darkPixels++
        if (lum > 0.82) brightPixels++
        if (b > r + 0.12 && b > g + 0.04) bluePixels++
        if (r > b + 0.14 && r > 0.45) warmPixels++
        if (g > r + 0.08 && g > b + 0.08) greenPixels++

        count++
        i += step
      }

      val n = count.coerceAtLeast(1).toDouble()
      val avgSat = (sumSat / n).toFloat()
      val avgLum = (sumLum / n).toFloat()
      val darkFrac = (darkPixels / n).toFloat()
      val brightFrac = (brightPixels / n).toFloat()
      val blueFrac = (bluePixels / n).toFloat()
      val warmFrac = (warmPixels / n).toFloat()
      val greenFrac = (greenPixels / n).toFloat()

      // Deterministic per-image PRNG so the same image produces stable suggestions while varied
      // images exercise Character, Copyright, General, Meta, threshold slider, and expand pill.
      val rng = Random(pixelHash)

      val primaryPair = PREVIEW_CHARACTER_POOL[rng.nextInt(PREVIEW_CHARACTER_POOL.size)]
      val secondaryPair = PREVIEW_CHARACTER_POOL[(PREVIEW_CHARACTER_POOL.indexOf(primaryPair) + 1 + rng.nextInt(4)) % PREVIEW_CHARACTER_POOL.size]
      val tertiaryPair = PREVIEW_CHARACTER_POOL[(PREVIEW_CHARACTER_POOL.indexOf(secondaryPair) + 1 + rng.nextInt(3)) % PREVIEW_CHARACTER_POOL.size]

      // Character predictions spanning high -> medium -> low confidence
      putPred(primaryPair.first, TagNamespace.CHARACTER, 0.84f + rng.nextFloat() * 0.13f)
      putPred(secondaryPair.first, TagNamespace.CHARACTER, 0.52f + rng.nextFloat() * 0.24f)
      putPred(tertiaryPair.first, TagNamespace.CHARACTER, 0.29f + rng.nextFloat() * 0.18f)

      // Copyright predictions matching the sampled characters (+ occasional original)
      putPred(primaryPair.second, TagNamespace.COPYRIGHT, 0.81f + rng.nextFloat() * 0.14f)
      if (secondaryPair.second != primaryPair.second) {
        putPred(secondaryPair.second, TagNamespace.COPYRIGHT, 0.44f + rng.nextFloat() * 0.26f)
      }
      putPred("original", TagNamespace.COPYRIGHT, 0.31f + rng.nextFloat() * 0.22f)

      // Visual heuristic General tags
      val aspect = origW.toFloat() / origH.toFloat()
      when {
        aspect < 0.82f -> putPred("portrait", TagNamespace.GENERAL, 0.92f)
        aspect > 1.25f -> putPred("landscape", TagNamespace.GENERAL, 0.91f)
        else -> putPred("square_composition", TagNamespace.GENERAL, 0.86f)
      }
      if (avgSat < 0.11f) {
        putPred("monochrome", TagNamespace.GENERAL, 0.94f)
        putPred("greyscale", TagNamespace.GENERAL, 0.88f)
      } else if (avgSat > 0.45f) {
        putPred("colorful", TagNamespace.GENERAL, 0.62f + avgSat * 0.35f)
      } else if (avgLum > 0.65f) {
        putPred("pastel_colors", TagNamespace.GENERAL, 0.72f)
      }
      if (darkFrac > 0.45f) {
        putPred("dark_background", TagNamespace.GENERAL, 0.55f + darkFrac * 0.40f)
      }
      if (brightFrac > 0.45f) {
        putPred("simple_background", TagNamespace.GENERAL, 0.52f + brightFrac * 0.38f)
      }
      if (blueFrac > 0.24f) putPred("blue_theme", TagNamespace.GENERAL, 0.50f + blueFrac * 0.60f)
      if (warmFrac > 0.28f) putPred("warm_colors", TagNamespace.GENERAL, 0.48f + warmFrac * 0.55f)
      if (greenFrac > 0.22f) putPred("outdoors", TagNamespace.GENERAL, 0.42f + greenFrac * 0.55f)

      // Sampled General tags spanning 0.30..0.96 so threshold slider & expand pill are richly testable
      val shuffledGeneral = PREVIEW_GENERAL_POOL.shuffled(rng)
      shuffledGeneral.take(9).forEachIndexed { idx, tag ->
        val conf = (0.94f - idx * 0.07f + (rng.nextFloat() - 0.5f) * 0.05f).coerceIn(0.28f, 0.96f)
        putPred(tag, TagNamespace.GENERAL, conf)
      }
      putPred("illustration", TagNamespace.GENERAL, 0.78f)

      // Meta tags
      if (maxSide >= 2000) {
        putPred("highres", TagNamespace.META, 0.95f)
      }
      putPred("rating_general", TagNamespace.META, 0.89f)
    } finally {
      bmp.recycle()
    }

    val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
    AutoTagPredictionSet(
      modelId = modelId,
      accelerator = activeBackend,
      inferenceTimeMs = elapsed,
      predictions = predictions.entries
        .map { (key, conf) -> RawTagPrediction(rawName = key.second, namespace = key.first, confidence = conf) }
        .sortedByDescending { it.confidence },
    )
  }
}
