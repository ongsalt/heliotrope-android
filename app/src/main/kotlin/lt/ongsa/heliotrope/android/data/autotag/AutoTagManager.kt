package lt.ongsa.heliotrope.android.data.autotag

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
  builtInTaggers: List<AutoTagger> = listOf(PreviewAutoTagger()),
) {
  private val appContext = context.applicationContext
  val preferences = AutoTagPreferences(appContext)
  val predictionCache = AutoTagPredictionCache(File(cacheRoot, "autotag_cache"))

  val packStore = LiteRtModelPackStore(
    buildList {
      add(File(appContext.filesDir, "models"))
      appContext.getExternalFilesDir("models")?.let { add(it) }
    },
  )

  private val builtInById: Map<String, AutoTagger> = builtInTaggers.associateBy { it.modelId }
  private val lock = Any()
  private val liveLiteRtTaggers = HashMap<String, LiteRtAutoTagger>()

  private val _installedPacks = MutableStateFlow<Map<String, InstalledModelPack>>(emptyMap())
  val installedPacks: StateFlow<Map<String, InstalledModelPack>> = _installedPacks.asStateFlow()

  private val _catalog = MutableStateFlow<List<AutoTagModelInfo>>(DEFAULT_AUTO_TAG_MODEL_CATALOG)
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
