package lt.ongsa.heliotrope.android.data.autotag

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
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

enum class ModelPackRuntime {
  LITERT,
  VULKAN_HARUKA,
}

@Serializable
private data class HarukaModelSection(
  val name: String = "Haruka Tagger (Vulkan)",
  val architecture: String = "",
  val img_size: Int = 448,
)

@Serializable
private data class HarukaQuantSection(
  val format: String = "",
)

@Serializable
private data class HarukaConfigHeader(
  val model: HarukaModelSection = HarukaModelSection(),
  val quantization: HarukaQuantSection = HarukaQuantSection(),
  val tags: List<String> = emptyList(),
)

data class InstalledModelPack(
  val manifest: ModelPackManifest,
  val directory: File,
  val modelFile: File,
  val tagsFile: File,
  val totalBytes: Long,
  val runtime: ModelPackRuntime = ModelPackRuntime.LITERT,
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

private fun parseHarukaVulkanManifest(configFile: File, weightsFile: File): ModelPackManifest {
  val cfg = manifestJson.decodeFromString(HarukaConfigHeader.serializer(), configFile.readText(Charsets.UTF_8))
  require(cfg.model.architecture == "haruka-eva02-tree") {
    "Unsupported Haruka architecture: ${cfg.model.architecture}"
  }
  require(cfg.quantization.format == "foidfinder-haruka-rowstep1") {
    "Unsupported Haruka quantization format: ${cfg.quantization.format}"
  }
  return ModelPackManifest(
    schemaVersion = 1,
    modelId = VULKAN_HARUKA_MODEL_ID,
    displayName = "Haruka Tagger (Vulkan)",
    shortName = "Haruka VK",
    sourceRepo = "alpindale/haruka-compressed",
    inputSizePx = cfg.model.img_size,
    inputLayout = "PATCH_F16",
    colorOrder = "RGB",
    inputRange = "0_255",
    outputIncludesSigmoid = true,
    tagCount = cfg.tags.size,
    files = ModelPackFiles(
      model = ModelPackFileEntry(name = weightsFile.name, bytes = weightsFile.length()),
      tags = ModelPackFileEntry(name = configFile.name, bytes = configFile.length()),
    ),
  )
}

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
 * Progress snapshot emitted while copying or extracting a model pack into local app storage.
 */
data class ModelPackImportProgress(
  val stage: String,
  val copiedBytes: Long,
  val totalBytes: Long = -1L,
)

/**
 * Discovers installed LiteRT model packs from one or more local directories (e.g. internal
 * `files/models/` and app-private external `Android/data/<pkg>/files/models/`).
 */
class LiteRtModelPackStore(
  private val searchRoots: List<File>,
) {
  val primaryInternalDir: File
    get() = searchRoots.first()

  val primaryExternalDir: File?
    get() = searchRoots.lastOrNull()

  fun ensureRootsExist() {
    searchRoots.forEach { it.mkdirs() }
  }

  fun scanInstalled(
    onError: (File, Throwable) -> Unit = { _, _ -> },
  ): List<InstalledModelPack> {
    val byId = LinkedHashMap<String, InstalledModelPack>()
    for (root in searchRoots) {
      if (!root.exists() || !root.isDirectory) continue
      val children = root.listFiles()?.sortedBy { it.name } ?: continue
      for (dir in children) {
        if (!dir.isDirectory || dir.name.startsWith(".")) continue
        val manifestFile = File(dir, MANIFEST_FILE_NAME)
        val harukaConfigFile = File(dir, HARUKA_CONFIG_FILE_NAME)
        val harukaWeightsFile = File(dir, HARUKA_WEIGHTS_FILE_NAME)
        val pack = when {
          manifestFile.isFile -> runCatching {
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
              runtime = ModelPackRuntime.LITERT,
            )
          }.onFailure { onError(dir, it) }.getOrNull()
          harukaConfigFile.isFile && harukaWeightsFile.isFile -> runCatching {
            val manifest = parseHarukaVulkanManifest(harukaConfigFile, harukaWeightsFile)
            InstalledModelPack(
              manifest = manifest,
              directory = dir,
              modelFile = harukaWeightsFile,
              tagsFile = harukaConfigFile,
              totalBytes = harukaConfigFile.length() + harukaWeightsFile.length(),
              runtime = ModelPackRuntime.VULKAN_HARUKA,
            )
          }.onFailure { onError(dir, it) }.getOrNull()
          else -> null
        } ?: continue
        byId.putIfAbsent(pack.modelId, pack)
      }
    }
    return byId.values.toList()
  }

  fun deletePack(modelId: String): Boolean {
    val match = scanInstalled().firstOrNull { it.modelId == modelId } ?: return false
    return match.directory.deleteRecursively()
  }

  /**
   * Streams a `.zip` archive containing `manifest.json`, `model.tflite`, and `tags.csv` (either
   * at zip root or inside a single subfolder) into internal storage, verifies file sizes and
   * SHA-256 digests on the fly, and atomically installs the pack.
   */
  fun importFromZipStream(
    inputStream: InputStream,
    totalHintBytes: Long = -1L,
    onProgress: (ModelPackImportProgress) -> Unit = {},
  ): InstalledModelPack {
    ensureRootsExist()
    val installRoot = primaryInternalDir
    val stagingDir = File(installRoot, ".import-${UUID.randomUUID()}")
    check(stagingDir.mkdirs()) { "Failed to create staging directory" }

    try {
      val hashesByName = HashMap<String, String>()
      val sizesByName = HashMap<String, Long>()
      var copiedTotal = 0L

      ZipInputStream(BufferedInputStream(inputStream, COPY_BUFFER_BYTES)).use { zip ->
        val buf = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
          val entry = zip.nextEntry ?: break
          if (entry.isDirectory) {
            zip.closeEntry()
            continue
          }
          val normalizedPath = entry.name.replace('\\', '/')
          if (normalizedPath.startsWith("__MACOSX/") || normalizedPath.contains("/__MACOSX/")) {
            zip.closeEntry()
            continue
          }
          val baseName = normalizedPath.substringAfterLast('/')
          if (baseName.isEmpty() || baseName.startsWith(".") || baseName == "..") {
            zip.closeEntry()
            continue
          }
          val isPackCandidate = baseName.equals(MANIFEST_FILE_NAME, ignoreCase = true) ||
            baseName.endsWith(".tflite", ignoreCase = true) ||
            baseName.endsWith(".csv", ignoreCase = true) ||
            baseName.equals(HARUKA_CONFIG_FILE_NAME, ignoreCase = true) ||
            baseName.endsWith(".safetensors", ignoreCase = true)
          if (!isPackCandidate) {
            zip.closeEntry()
            continue
          }

          val targetFile = File(stagingDir, baseName)
          val digest = MessageDigest.getInstance("SHA-256")
          var fileBytes = 0L
          var lastReportBytes = copiedTotal
          onProgress(ModelPackImportProgress("Extracting $baseName", copiedTotal, totalHintBytes))

          FileOutputStream(targetFile).use { out ->
            while (true) {
              val read = zip.read(buf)
              if (read <= 0) break
              out.write(buf, 0, read)
              digest.update(buf, 0, read)
              fileBytes += read
              copiedTotal += read
              if (copiedTotal - lastReportBytes >= PROGRESS_STEP_BYTES) {
                lastReportBytes = copiedTotal
                onProgress(ModelPackImportProgress("Extracting $baseName", copiedTotal, totalHintBytes))
              }
            }
          }
          zip.closeEntry()
          hashesByName[baseName] = digest.digest().toHexString()
          sizesByName[baseName] = fileBytes
        }
      }

      return finalizeStagedPack(
        installRoot = installRoot,
        stagingDir = stagingDir,
        hashesByName = hashesByName,
        sizesByName = sizesByName,
        onProgress = onProgress,
      )
    } catch (t: Throwable) {
      stagingDir.deleteRecursively()
      throw t
    }
  }

  /**
   * Streams a model pack from a caller-provided file opener (e.g. SAF `DocumentFile` tree) into
   * internal storage, verifying byte counts and SHA-256 digests on the fly.
   */
  fun importFromNamedStreams(
    openStream: (fileName: String) -> InputStream?,
    expectedTotalBytes: Long = -1L,
    onProgress: (ModelPackImportProgress) -> Unit = {},
  ): InstalledModelPack {
    ensureRootsExist()
    val installRoot = primaryInternalDir
    val stagingDir = File(installRoot, ".import-${UUID.randomUUID()}")
    check(stagingDir.mkdirs()) { "Failed to create staging directory" }

    try {
      val hashesByName = HashMap<String, String>()
      val sizesByName = HashMap<String, Long>()
      var copiedTotal = 0L

      fun copyFile(fileName: String, totalBytes: Long) {
        val src = openStream(fileName)
          ?: throw IllegalArgumentException("Missing required file: $fileName")
        val target = File(stagingDir, fileName)
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(COPY_BUFFER_BYTES)
        var fileBytes = 0L
        var lastReportBytes = copiedTotal
        onProgress(ModelPackImportProgress("Copying $fileName", copiedTotal, totalBytes))
        src.use { input ->
          FileOutputStream(target).use { out ->
            while (true) {
              val read = input.read(buf)
              if (read <= 0) break
              out.write(buf, 0, read)
              digest.update(buf, 0, read)
              fileBytes += read
              copiedTotal += read
              if (copiedTotal - lastReportBytes >= PROGRESS_STEP_BYTES) {
                lastReportBytes = copiedTotal
                onProgress(ModelPackImportProgress("Copying $fileName", copiedTotal, totalBytes))
              }
            }
          }
        }
        hashesByName[fileName] = digest.digest().toHexString()
        sizesByName[fileName] = fileBytes
      }

      if (openStream(MANIFEST_FILE_NAME) != null) {
        copyFile(MANIFEST_FILE_NAME, expectedTotalBytes)
        val manifest = parseModelPackManifest(File(stagingDir, MANIFEST_FILE_NAME))
        val resolvedTotal = if (expectedTotalBytes > 0L) {
          expectedTotalBytes
        } else {
          (manifest.files.model.bytes + manifest.files.tags.bytes + (sizesByName[MANIFEST_FILE_NAME] ?: 0L))
            .takeIf { it > 0L } ?: -1L
        }

        copyFile(manifest.files.tags.name, resolvedTotal)
        copyFile(manifest.files.model.name, resolvedTotal)
      } else if (openStream(HARUKA_CONFIG_FILE_NAME) != null) {
        copyFile(HARUKA_CONFIG_FILE_NAME, expectedTotalBytes)
        copyFile(HARUKA_WEIGHTS_FILE_NAME, expectedTotalBytes)
      } else {
        throw IllegalArgumentException(
          "Missing required $MANIFEST_FILE_NAME (LiteRT) or $HARUKA_CONFIG_FILE_NAME (Haruka Vulkan)",
        )
      }

      return finalizeStagedPack(
        installRoot = installRoot,
        stagingDir = stagingDir,
        hashesByName = hashesByName,
        sizesByName = sizesByName,
        onProgress = onProgress,
      )
    } catch (t: Throwable) {
      stagingDir.deleteRecursively()
      throw t
    }
  }

  private fun finalizeStagedPack(
    installRoot: File,
    stagingDir: File,
    hashesByName: Map<String, String>,
    sizesByName: Map<String, Long>,
    onProgress: (ModelPackImportProgress) -> Unit,
  ): InstalledModelPack {
    val manifestFile = File(stagingDir, MANIFEST_FILE_NAME)
    val harukaConfigFile = File(stagingDir, HARUKA_CONFIG_FILE_NAME)
    val harukaWeightsFile = File(stagingDir, HARUKA_WEIGHTS_FILE_NAME)

    if (!manifestFile.isFile && harukaConfigFile.isFile && harukaWeightsFile.isFile) {
      val manifest = parseHarukaVulkanManifest(harukaConfigFile, harukaWeightsFile)
      val totalBytes = harukaConfigFile.length() + harukaWeightsFile.length()
      onProgress(
        ModelPackImportProgress(
          stage = "Installing ${manifest.shortName}",
          copiedBytes = totalBytes,
          totalBytes = totalBytes,
        ),
      )
      val finalDir = File(installRoot, manifest.modelId)
      if (finalDir.exists()) finalDir.deleteRecursively()
      if (!stagingDir.renameTo(finalDir)) {
        stagingDir.copyRecursively(finalDir, overwrite = true)
        stagingDir.deleteRecursively()
      }
      val installedWeights = File(finalDir, HARUKA_WEIGHTS_FILE_NAME)
      val installedConfig = File(finalDir, HARUKA_CONFIG_FILE_NAME)
      return InstalledModelPack(
        manifest = manifest,
        directory = finalDir,
        modelFile = installedWeights,
        tagsFile = installedConfig,
        totalBytes = installedWeights.length() + installedConfig.length(),
        runtime = ModelPackRuntime.VULKAN_HARUKA,
      )
    }

    require(manifestFile.isFile) {
      "Model pack is missing $MANIFEST_FILE_NAME or ($HARUKA_CONFIG_FILE_NAME + $HARUKA_WEIGHTS_FILE_NAME)"
    }
    val manifest = parseModelPackManifest(manifestFile)
    require(manifest.modelId.isNotBlank()) { "manifest.json has an empty modelId" }

    val modelEntry = manifest.files.model
    val tagsEntry = manifest.files.tags
    val modelFile = File(stagingDir, modelEntry.name)
    val tagsFile = File(stagingDir, tagsEntry.name)
    require(modelFile.isFile) { "Model pack is missing ${modelEntry.name}" }
    require(tagsFile.isFile) { "Model pack is missing ${tagsEntry.name}" }

    val actualModelBytes = sizesByName[modelEntry.name] ?: modelFile.length()
    val actualTagsBytes = sizesByName[tagsEntry.name] ?: tagsFile.length()
    if (modelEntry.bytes > 0L && actualModelBytes != modelEntry.bytes) {
      throw IllegalArgumentException(
        "${modelEntry.name} size mismatch (expected ${modelEntry.bytes} B, got $actualModelBytes B)",
      )
    }
    if (tagsEntry.bytes > 0L && actualTagsBytes != tagsEntry.bytes) {
      throw IllegalArgumentException(
        "${tagsEntry.name} size mismatch (expected ${tagsEntry.bytes} B, got $actualTagsBytes B)",
      )
    }

    if (modelEntry.sha256.isNotBlank()) {
      val actualSha = hashesByName[modelEntry.name]
      if (actualSha == null || !actualSha.equals(modelEntry.sha256.trim(), ignoreCase = true)) {
        throw IllegalArgumentException("${modelEntry.name} SHA-256 checksum mismatch")
      }
    }
    if (tagsEntry.sha256.isNotBlank()) {
      val actualSha = hashesByName[tagsEntry.name]
      if (actualSha == null || !actualSha.equals(tagsEntry.sha256.trim(), ignoreCase = true)) {
        throw IllegalArgumentException("${tagsEntry.name} SHA-256 checksum mismatch")
      }
    }

    onProgress(
      ModelPackImportProgress(
        stage = "Installing ${manifest.shortName}",
        copiedBytes = actualModelBytes + actualTagsBytes,
        totalBytes = actualModelBytes + actualTagsBytes,
      ),
    )

    val safeDirName = manifest.modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val finalDir = File(installRoot, safeDirName)
    if (finalDir.exists()) {
      finalDir.deleteRecursively()
    }
    if (!stagingDir.renameTo(finalDir)) {
      stagingDir.copyRecursively(finalDir, overwrite = true)
      stagingDir.deleteRecursively()
    }

    val installedModel = File(finalDir, modelEntry.name)
    val installedTags = File(finalDir, tagsEntry.name)
    val installedManifest = File(finalDir, MANIFEST_FILE_NAME)
    return InstalledModelPack(
      manifest = manifest,
      directory = finalDir,
      modelFile = installedModel,
      tagsFile = installedTags,
      totalBytes = installedModel.length() + installedTags.length() + installedManifest.length(),
    )
  }

  companion object {
    const val MANIFEST_FILE_NAME = "manifest.json"
    const val HARUKA_CONFIG_FILE_NAME = "config.json"
    const val HARUKA_WEIGHTS_FILE_NAME = "model.safetensors"
    private const val COPY_BUFFER_BYTES = 128 * 1024
    private const val PROGRESS_STEP_BYTES = 2 * 1024 * 1024L
  }
}

private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
