package lt.ongsa.heliotrope.android.data.autotag

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.ui.components.formatByteSize

/**
 * Coordinates on-device auto-tagging across Import, Detail Edit, Gallery Batch, and Settings.
 *
 * Discovers installed LiteRT model packs from internal `files/models/` and app-private external
 * `Android/data/<pkg>/files/models/`, instantiates [LiteRtAutoTagger] lazily on demand, and
 * releases native weights when switching away from a model.
 */
class AutoTagManager(
  context: Context,
  private val cacheRoot: File,
  builtInTaggers: List<AutoTagger>? = null,
) {
  private val appContext = context.applicationContext
  private val isDebugBuild: Boolean =
    (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
  val preferences = AutoTagPreferences(appContext)
  val predictionCache = AutoTagPredictionCache(File(cacheRoot, "autotag_cache"))

  val packStore = LiteRtModelPackStore(
    buildList {
      add(File(appContext.filesDir, "models"))
      appContext.getExternalFilesDir("models")?.let { add(it) }
    },
  )

  private val builtInById: Map<String, AutoTagger> = (
    builtInTaggers ?: if (isDebugBuild) listOf(PreviewAutoTagger()) else emptyList()
    ).associateBy { it.modelId }
  private val lock = Any()
  private val liveLiteRtTaggers = HashMap<String, LiteRtAutoTagger>()

  @Volatile
  private var cachedVaultLookupPair: Pair<Long, VaultTagLookupIndex>? = null

  fun getCachedVaultLookup(): VaultTagLookupIndex? = cachedVaultLookupPair?.second

  suspend fun getOrRefreshVaultLookup(
    repository: VaultRepository,
    revision: Long,
  ): VaultTagLookupIndex {
    val existing = cachedVaultLookupPair
    if (existing != null && existing.first == revision) {
      return existing.second
    }
    val fresh = VaultTagLookupIndex(repository.getAllTagsWithCounts(includeUnused = true))
    cachedVaultLookupPair = revision to fresh
    return fresh
  }

  private val _installedPacks = MutableStateFlow<Map<String, InstalledModelPack>>(emptyMap())
  val installedPacks: StateFlow<Map<String, InstalledModelPack>> = _installedPacks.asStateFlow()

  private val _catalog = MutableStateFlow<List<AutoTagModelInfo>>(buildCatalog(emptyMap()))
  val catalog: StateFlow<List<AutoTagModelInfo>> = _catalog.asStateFlow()

  val queue = AutoTagInferenceQueue(
    predictionCache = predictionCache,
    onDiagnostics = { diag -> preferences.recordDiagnostics(diag) },
  )

  val sideloadDirectoryHint: String
    get() = packStore.primaryExternalDir?.absolutePath ?: File(appContext.filesDir, "models").absolutePath

  init {
    packStore.ensureRootsExist()
    refreshInstalledPacks()
  }

  fun refreshInstalledPacks(): Int {
    val scanned = packStore.scanInstalled()
    val byId = scanned.associateBy { it.modelId }
    synchronized(lock) {
      // Close any live tagger whose pack disappeared or moved.
      val staleIds = liveLiteRtTaggers.keys.filter { id ->
        val prev = liveLiteRtTaggers[id]?.pack
        val next = byId[id]
        next == null || prev?.modelFile?.absolutePath != next.modelFile.absolutePath
      }
      staleIds.forEach { id ->
        liveLiteRtTaggers.remove(id)?.close()
      }
    }
    _installedPacks.value = byId
    _catalog.value = buildCatalog(byId)
    return scanned.size
  }

  fun selectActiveModel(modelId: String?) {
    val previousId = preferences.settings.value.activeModelId
    preferences.setActiveModelId(modelId)
    if (previousId != null && previousId != modelId) {
      synchronized(lock) {
        liveLiteRtTaggers.remove(previousId)?.close()
      }
    }
  }

  fun setUseGpu(enabled: Boolean) {
    if (preferences.settings.value.useGpu == enabled) return
    preferences.setUseGpu(enabled)
    // Close active LiteRT instances so the next run recompiles with the updated accelerator setting.
    synchronized(lock) {
      liveLiteRtTaggers.values.forEach { it.close() }
      liveLiteRtTaggers.clear()
    }
  }

  fun setGpuFp16(enabled: Boolean) {
    if (preferences.settings.value.gpuFp16 == enabled) return
    preferences.setGpuFp16(enabled)
    synchronized(lock) {
      liveLiteRtTaggers.values.forEach { it.close() }
      liveLiteRtTaggers.clear()
    }
  }

  fun deleteInstalledPack(modelId: String): Boolean {
    synchronized(lock) {
      liveLiteRtTaggers.remove(modelId)?.close()
    }
    if (preferences.settings.value.activeModelId == modelId) {
      preferences.setActiveModelId(null)
    }
    val deleted = packStore.deletePack(modelId)
    refreshInstalledPacks()
    return deleted
  }

  fun importPackFromFolderUri(
    treeUri: Uri,
    onProgress: (ModelPackImportProgress) -> Unit = {},
  ): InstalledModelPack {
    val resolver = appContext.contentResolver
    val rootDoc = DocumentFile.fromTreeUri(appContext, treeUri)
      ?: throw IllegalArgumentException("Could not open selected folder")
    val children = rootDoc.listFiles()
    val byName = HashMap<String, DocumentFile>(children.size)
    var totalHint = 0L
    for (doc in children) {
      val name = doc.name ?: continue
      if (doc.isFile) {
        byName[name] = doc
        val len = doc.length()
        if (len > 0L) totalHint += len
      }
    }

    val installed = packStore.importFromNamedStreams(
      openStream = { fileName ->
        val doc = byName[fileName]
          ?: byName.entries.firstOrNull { it.key.equals(fileName, ignoreCase = true) }?.value
          ?: return@importFromNamedStreams null
        resolver.openInputStream(doc.uri)
      },
      expectedTotalBytes = totalHint.takeIf { it > 0L } ?: -1L,
      onProgress = onProgress,
    )
    onPackImported(installed)
    return installed
  }

  fun importPackFromZipUri(
    zipUri: Uri,
    onProgress: (ModelPackImportProgress) -> Unit = {},
  ): InstalledModelPack {
    val resolver = appContext.contentResolver
    val zipBytes = queryUriSize(zipUri)
    val input = resolver.openInputStream(zipUri)
      ?: throw IllegalArgumentException("Could not open selected archive")
    val installed = input.use { stream ->
      packStore.importFromZipStream(
        inputStream = stream,
        totalHintBytes = zipBytes,
        onProgress = onProgress,
      )
    }
    onPackImported(installed)
    return installed
  }

  private fun onPackImported(installed: InstalledModelPack) {
    synchronized(lock) {
      liveLiteRtTaggers.remove(installed.modelId)?.close()
    }
    refreshInstalledPacks()
    if (preferences.settings.value.activeModelId == null) {
      preferences.setActiveModelId(installed.modelId)
    }
  }

  private fun queryUriSize(uri: Uri): Long {
    val cursor = appContext.contentResolver.query(
      uri,
      arrayOf(OpenableColumns.SIZE),
      null,
      null,
      null,
    ) ?: return -1L
    return cursor.use { c ->
      if (c.moveToFirst()) {
        val idx = c.getColumnIndex(OpenableColumns.SIZE)
        if (idx >= 0 && !c.isNull(idx)) c.getLong(idx) else -1L
      } else {
        -1L
      }
    }
  }

  fun activeTagger(settings: AutoTagSettings = preferences.settings.value): AutoTagger? {
    val id = settings.activeModelId ?: return null
    builtInById[id]?.let { return it }
    val pack = _installedPacks.value[id] ?: return null
    return synchronized(lock) {
      liveLiteRtTaggers.getOrPut(id) {
        LiteRtAutoTagger(
          context = appContext,
          pack = pack,
          compilerCacheRoot = cacheRoot,
          allowGpu = settings.useGpu,
          useGpuFp16 = settings.gpuFp16,
        )
      }
    }
  }

  fun modelInfoFor(modelId: String?): AutoTagModelInfo? =
    if (modelId == null) null else _catalog.value.firstOrNull { it.id == modelId }

  fun isModelInstalled(modelId: String): Boolean =
    modelId in builtInById || modelId in _installedPacks.value

  private fun buildCatalog(installed: Map<String, InstalledModelPack>): List<AutoTagModelInfo> {
    val result = ArrayList<AutoTagModelInfo>()
    val seen = HashSet<String>()

    for (defaultInfo in DEFAULT_AUTO_TAG_MODEL_CATALOG) {
      if (defaultInfo.id == PREVIEW_TAGGER_MODEL_ID && defaultInfo.id !in builtInById) {
        continue
      }
      seen.add(defaultInfo.id)
      val pack = installed[defaultInfo.id]
      if (pack != null) {
        result.add(
          defaultInfo.copy(
            displayName = pack.manifest.displayName,
            shortName = pack.manifest.shortName,
            sizeLabel = "Installed · ${formatByteSize(pack.totalBytes)}",
            inputSizePx = pack.manifest.inputSizePx,
            isAvailableNow = true,
          ),
        )
      } else {
        result.add(defaultInfo)
      }
    }

    // Include any additional sideloaded LiteRT packs (e.g. haruka-tagger-dyn-int8) automatically.
    for (pack in installed.values) {
      if (seen.add(pack.modelId)) {
        val m = pack.manifest
        result.add(
          0,
          AutoTagModelInfo(
            id = m.modelId,
            displayName = m.displayName,
            shortName = m.shortName,
            description = buildString {
              if (m.sourceRepo.isNotBlank()) append("${m.sourceRepo} · ")
              append("${m.tagCount} tags · Local LiteRT pack")
            },
            sizeLabel = "Installed · ${formatByteSize(pack.totalBytes)}",
            inputSizePx = m.inputSizePx,
            isAvailableNow = true,
          ),
        )
      }
    }
    return result
  }
}
