package lt.ongsa.heliotrope.android.data.autotag

import java.io.File
import java.util.LinkedHashMap
import kotlinx.serialization.json.Json

private val cacheJson = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
}

data class PredictionCacheStats(
  val fileCount: Int,
  val totalBytes: Long,
)

/**
 * Ephemeral local prediction cache keyed by `(sha256, modelId)` stored under `cacheDir/autotag_cache/`.
 * Keeps an in-memory LRU backed by compact JSON files so reopening an image, sliding the threshold,
 * or opening Batch Add Tag hits cache in <5 ms with zero re-inference.
 */
class AutoTagPredictionCache(
  private val cacheDir: File,
  private val maxMemoryEntries: Int = 256,
) {
  private val memLock = Any()
  private val memoryLru = object : LinkedHashMap<String, AutoTagPredictionSet>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AutoTagPredictionSet>?): Boolean =
      size > maxMemoryEntries
  }

  private fun cacheKey(sha256: String, modelId: String): String =
    "v2_${sha256.lowercase()}_${sanitizeModelId(modelId)}"

  private fun fileFor(sha256: String, modelId: String): File =
    File(cacheDir, "${cacheKey(sha256, modelId)}.json")

  fun get(sha256: String, modelId: String): AutoTagPredictionSet? {
    val key = cacheKey(sha256, modelId)
    synchronized(memLock) {
      memoryLru[key]?.let { return it }
    }
    val file = fileFor(sha256, modelId)
    if (!file.isFile) return null
    val parsed = runCatching {
      cacheJson.decodeFromString(AutoTagPredictionSet.serializer(), file.readText())
    }.getOrNull() ?: return null
    synchronized(memLock) {
      memoryLru[key] = parsed
    }
    return parsed
  }

  fun put(sha256: String, predictionSet: AutoTagPredictionSet) {
    val key = cacheKey(sha256, predictionSet.modelId)
    synchronized(memLock) {
      memoryLru[key] = predictionSet
    }
    try {
      cacheDir.mkdirs()
      val target = fileFor(sha256, predictionSet.modelId)
      val tmp = File(cacheDir, "${target.name}.tmp")
      tmp.writeText(cacheJson.encodeToString(AutoTagPredictionSet.serializer(), predictionSet))
      if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
      }
    } catch (_: Throwable) {
      // Cache write failure is non-fatal.
    }
  }

  fun clearAll(): Int {
    synchronized(memLock) {
      memoryLru.clear()
    }
    val files = cacheDir.listFiles()?.filter { it.isFile }.orEmpty()
    var removed = 0
    for (f in files) {
      if (f.delete()) removed++
    }
    return removed
  }

  fun stats(): PredictionCacheStats {
    val files = cacheDir.listFiles()?.filter { it.isFile }.orEmpty()
    return PredictionCacheStats(
      fileCount = files.size,
      totalBytes = files.sumOf { it.length() },
    )
  }

  private fun sanitizeModelId(modelId: String): String =
    modelId.lowercase().replace(Regex("[^a-z0-9._-]"), "_")
}
