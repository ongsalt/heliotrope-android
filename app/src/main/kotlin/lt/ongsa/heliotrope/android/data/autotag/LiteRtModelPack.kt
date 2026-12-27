package lt.ongsa.heliotrope.android.data.autotag

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

@Serializable
data class ModelPackFileEntry(
  val name: String,
  val sha256: String = "",
  val bytes: Long = 0L,
)

@Serializable
data class ModelPackFiles(
  val model: ModelPackFileEntry,
  val tags: ModelPackFileEntry,
)

@Serializable
data class ModelPackManifest(
  val schemaVersion: Int = 1,
  val modelId: String,
  val displayName: String,
  val shortName: String,
  val sourceRepo: String = "",
  val inputSizePx: Int = 448,
  val inputLayout: String = "NHWC",
  val colorOrder: String = "RGB",
  val inputRange: String = "0_1",
  val padColorRgb: List<Int> = listOf(255, 255, 255),
  val outputIncludesSigmoid: Boolean = true,
  val tagCount: Int = 0,
  val files: ModelPackFiles,
)

data class InstalledModelPack(
  val manifest: ModelPackManifest,
  val directory: File,
  val modelFile: File,
  val tagsFile: File,
  val totalBytes: Long,
) {
  val modelId: String get() = manifest.modelId
}

/**
 * Compact flat-array tag vocabulary loaded from a model pack's `tags.csv` (e.g. 98,782 tags).
 * Keeps lookup during post-processing allocation-free and cache-friendly.
 */
class ParsedTagVocabulary(
  val names: Array<String>,
  val namespaces: Array<TagNamespace>,
) {
  val size: Int get() = names.size
}

private val manifestJson = Json {
  ignoreUnknownKeys = true
}

fun danbooruCategoryIdToNamespace(categoryId: Int): TagNamespace =
  when (categoryId) {
    1 -> TagNamespace.ARTIST
    3 -> TagNamespace.COPYRIGHT
    4 -> TagNamespace.CHARACTER
    5, 9 -> TagNamespace.META
    else -> TagNamespace.GENERAL
  }

/**
 * Parses `tags.csv` in format `index,name,category` (header row required, handles RFC-4180 quotes).
 */
fun parseTagsCsv(file: File, expectedCount: Int = 0): ParsedTagVocabulary {
  val initialCap = if (expectedCount > 0) expectedCount else 16_384
  val names = ArrayList<String>(initialCap)
  val namespaces = ArrayList<TagNamespace>(initialCap)

  BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 64 * 1024).use { reader ->
    // Skip header line ("index,name,category")
    val header = reader.readLine() ?: return ParsedTagVocabulary(emptyArray(), emptyArray())
    if (!header.trimStart('\uFEFF').startsWith("index,", ignoreCase = true)) {
      parseCsvRow(header, names, namespaces)
    }
    var line = reader.readLine()
    while (line != null) {
      if (line.isNotBlank()) {
        parseCsvRow(line, names, namespaces)
      }
      line = reader.readLine()
    }
  }

  return ParsedTagVocabulary(
    names = names.toTypedArray(),
    namespaces = namespaces.toTypedArray(),
  )
}

private fun parseCsvRow(
  line: String,
  names: MutableList<String>,
  namespaces: MutableList<TagNamespace>,
) {
  // Expected: <index>,<name>,<category>
  val firstComma = line.indexOf(',')
  val lastComma = line.lastIndexOf(',')
  if (firstComma <= 0 || lastComma <= firstComma) return

  var rawName = line.substring(firstComma + 1, lastComma).trim()
  if (rawName.length >= 2 && rawName.first() == '"' && rawName.last() == '"') {
    rawName = rawName.substring(1, rawName.length - 1).replace("\"\"", "\"")
  }
  val catId = line.substring(lastComma + 1).trim().toIntOrNull() ?: 0
  names.add(rawName)
  namespaces.add(danbooruCategoryIdToNamespace(catId))
}

fun parseModelPackManifest(file: File): ModelPackManifest =
  manifestJson.decodeFromString(ModelPackManifest.serializer(), file.readText(Charsets.UTF_8))

fun verifyModelPackFileSha256(file: File, expectedHex: String): Boolean {
  if (expectedHex.isBlank()) return true
  val digest = MessageDigest.getInstance("SHA-256")
  val buf = ByteArray(128 * 1024)
  FileInputStream(file).use { input ->
    while (true) {
      val read = input.read(buf)
      if (read <= 0) break
      digest.update(buf, 0, read)
    }
  }
  val actual = digest.digest().joinToString("") { "%02x".format(it) }
  return actual.equals(expectedHex.trim(), ignoreCase = true)
}

/**
 * Discovers installed LiteRT model packs from one or more local directories (e.g. internal
 * `files/models/` and app-private external `Android/data/<pkg>/files/models/`).
 */
class LiteRtModelPackStore(
  private val searchRoots: List<File>,
) {
  val primaryExternalDir: File?
    get() = searchRoots.lastOrNull()

  fun ensureRootsExist() {
    searchRoots.forEach { it.mkdirs() }
  }

  fun scanInstalled(): List<InstalledModelPack> {
    val byId = LinkedHashMap<String, InstalledModelPack>()
    for (root in searchRoots) {
      if (!root.exists() || !root.isDirectory) continue
      val children = root.listFiles()?.sortedBy { it.name } ?: continue
      for (dir in children) {
        if (!dir.isDirectory) continue
        val manifestFile = File(dir, MANIFEST_FILE_NAME)
        if (!manifestFile.isFile) continue
        val pack = runCatching {
          val manifest = parseModelPackManifest(manifestFile)
          val modelFile = File(dir, manifest.files.model.name)
          val tagsFile = File(dir, manifest.files.tags.name)
          if (!modelFile.isFile || !tagsFile.isFile) return@runCatching null
          // Guard against truncated/in-progress pushes if manifest declared exact bytes.
          if (manifest.files.model.bytes > 0L && modelFile.length() != manifest.files.model.bytes) {
            return@runCatching null
          }
          if (manifest.files.tags.bytes > 0L && tagsFile.length() != manifest.files.tags.bytes) {
            return@runCatching null
          }
          InstalledModelPack(
            manifest = manifest,
            directory = dir,
            modelFile = modelFile,
            tagsFile = tagsFile,
            totalBytes = modelFile.length() + tagsFile.length() + manifestFile.length(),
          )
        }.getOrNull() ?: continue
        byId.putIfAbsent(pack.modelId, pack)
      }
    }
    return byId.values.toList()
  }

  fun deletePack(modelId: String): Boolean {
    val match = scanInstalled().firstOrNull { it.modelId == modelId } ?: return false
    return match.directory.deleteRecursively()
  }

  companion object {
    const val MANIFEST_FILE_NAME = "manifest.json"
  }
}
