package lt.ongsa.heliotrope.android.data.repository

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.data.index.VaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.ThumbnailStore
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl

data class SavedPostResult(
  val sha256: String,
  val mergedIntoExisting: Boolean,
)

enum class ImportDuplicateAction {
  IMPORT_NEW,
  SKIP,
  MERGE_METADATA,
}

sealed interface BatchImportTagDraft {
  data class Existing(val entity: TagEntity) : BatchImportTagDraft
  data class Pending(val input: ParsedTagInput) : BatchImportTagDraft
}

data class BatchImportRequest(
  val sourceFile: File,
  val mimeTypeHint: String?,
  val originalFilename: String?,
  val dimensionsHint: ImageDimensions? = null,
  val tags: Collection<BatchImportTagDraft>,
  val sources: Collection<String>,
  val note: String?,
  val importMethod: String? = null,
  val duplicateAction: ImportDuplicateAction = ImportDuplicateAction.IMPORT_NEW,
)

data class BatchImportResult(
  val savedShas: List<String>,
  val newCount: Int,
  val mergedCount: Int,
  val skippedCount: Int,
)

sealed interface TagMutationResult {
  data class Success(val tag: TagEntity) : TagMutationResult
  data class Conflict(val existingTag: TagEntity) : TagMutationResult
  data class Invalid(val message: String) : TagMutationResult
}

class VaultRepository(
  val opLogStore: OpLogStore,
  val blobStore: BlobStore,
  val index: VaultIndex,
  val thumbnailStore: ThumbnailStore? = null,
) {
  private val _revision = MutableStateFlow(0L)
  val revision: StateFlow<Long> = _revision.asStateFlow()

  private var initialized = false

  @Synchronized
  fun ensureReady() {
    if (initialized) return
    val manifest = opLogStore.ensureInitialized()
    val stats = index.getStats(manifest.deviceId)
    val logFiles = opLogStore.listOpLogFiles()
    if (stats.opCount == 0 && logFiles.isNotEmpty()) {
      val allOps = opLogStore.readAllOpsSorted()
      if (allOps.isNotEmpty()) {
        index.clearAndReplay(allOps)
      }
    }
    initialized = true
  }

  fun notifyExternalMutation() {
    _revision.value++
  }

  suspend fun searchPosts(query: SearchQuery): List<PostSummary> = withContext(Dispatchers.IO) {
    ensureReady()
    index.searchPosts(query)
  }

  suspend fun getPostDetail(sha256: String): PostDetail? = withContext(Dispatchers.IO) {
    ensureReady()
    index.getPostDetail(sha256)
  }

  suspend fun hasActivePost(sha256: String): Boolean = withContext(Dispatchers.IO) {
    ensureReady()
    index.hasActivePost(sha256)
  }

  suspend fun getTagById(tagId: String): TagEntity? = withContext(Dispatchers.IO) {
    ensureReady()
    index.getTagById(tagId)
  }

  suspend fun getAllTagsWithCounts(
    namespace: TagNamespace? = null,
    filterQuery: String? = null,
    includeUnused: Boolean = true,
  ): List<TagWithCount> = withContext(Dispatchers.IO) {
    ensureReady()
    index.getAllTagsWithCounts(namespace, filterQuery, includeUnused)
  }

  suspend fun suggestTags(rawPrefix: String, limit: Int = 20): List<TagWithCount> =
    withContext(Dispatchers.IO) {
      ensureReady()
      index.suggestTags(rawPrefix, limit)
    }

  /**
   * Resolves a user search token without forcing them to type `artist:` or `character:`.
   * - Single matching tag (by canonical name or alias across any namespace) -> [SearchFilter.ByTag]
   * - Multiple matching tags across namespaces, or unknown term -> [SearchFilter.ByTerm]
   */
  suspend fun resolveSearchFilter(input: ParsedTagInput): SearchFilter = withContext(Dispatchers.IO) {
    ensureReady()
    val matches = index.findTagsMatchingTerm(input.name, input.explicitNamespace)
    if (matches.size == 1) {
      SearchFilter.ByTag(matches.first())
    } else {
      SearchFilter.ByTerm(term = input.name, namespace = input.explicitNamespace)
    }
  }

  /**
   * Read-only lookup resolving a [ParsedTagInput] to an existing [TagEntity] (by canonical name
   * or alias) without creating a new tag or writing to the op-log.
   */
  suspend fun findExistingTag(input: ParsedTagInput): TagEntity? = withContext(Dispatchers.IO) {
    ensureReady()
    val normName = normalizeTagName(input.name)
    if (normName.isEmpty()) return@withContext null
    if (input.explicitNamespace != null) {
      index.findTagByExact(input.explicitNamespace, normName)
        ?: index.findTagsMatchingTerm(normName, input.explicitNamespace).firstOrNull()
    } else {
      index.findTagsMatchingTerm(normName, namespace = null).firstOrNull()
    }
  }

  /**
   * Resolves user tag input (including aliases and namespace-free matches!) to an existing
   * [TagEntity], or creates a new first-class [TagEntity] via `TAG_UPSERT`.
   */
  suspend fun resolveOrCreateTag(
    input: ParsedTagInput,
    nowMillis: Long = System.currentTimeMillis(),
  ): TagEntity = withContext(Dispatchers.IO) {
    ensureReady()
    resolveOrCreateTagLocked(input, nowMillis)
  }

  private fun resolveOrCreateTagLocked(input: ParsedTagInput, nowMillis: Long): TagEntity {
    val normName = normalizeTagName(input.name)
    require(normName.isNotEmpty()) { "Tag name cannot be blank" }

    if (input.explicitNamespace != null) {
      index.findTagByExact(input.explicitNamespace, normName)?.let { return it }
      index.findTagsMatchingTerm(normName, input.explicitNamespace).firstOrNull()?.let { return it }
    } else {
      // No namespace specified: reuse existing tag matching name or alias across ANY namespace!
      index.findTagsMatchingTerm(normName, namespace = null).firstOrNull()?.let { return it }
    }

    val ns = input.effectiveNamespace
    val tagId = "tag_${nextUlid(nowMillis)}"
    val op = VaultOp(
      opId = nextUlid(nowMillis),
      ts = nowMillis,
      deviceId = opLogStore.deviceId(),
      type = VaultOpType.TAG_UPSERT,
      tagId = tagId,
      tagNamespace = ns.key,
      tagName = normName,
      createdAt = nowMillis,
    )
    opLogStore.appendLocalOps(listOf(op))
    index.applyOps(listOf(op))
    _revision.value++
    return TagEntity(id = tagId, namespace = ns, name = normName, aliases = emptyList())
  }

  suspend fun createTag(
    namespace: TagNamespace,
    rawName: String,
    rawAliases: Collection<String> = emptyList(),
    nowMillis: Long = System.currentTimeMillis(),
  ): TagMutationResult = withContext(Dispatchers.IO) {
    ensureReady()
    val normName = normalizeTagName(rawName)
    if (normName.isEmpty()) return@withContext TagMutationResult.Invalid("Tag name cannot be empty.")

    index.findTagByExact(namespace, normName)?.let { conflict ->
      return@withContext TagMutationResult.Conflict(conflict)
    }

    val deviceId = opLogStore.deviceId()
    val tagId = "tag_${nextUlid(nowMillis)}"
    val cleanAliases = rawAliases.map(::normalizeTagName).filter { it.isNotEmpty() && it != normName }.distinct()

    val ops = ArrayList<VaultOp>()
    ops.add(
      VaultOp(
        opId = nextUlid(nowMillis),
        ts = nowMillis,
        deviceId = deviceId,
        type = VaultOpType.TAG_UPSERT,
        tagId = tagId,
        tagNamespace = namespace.key,
        tagName = normName,
        createdAt = nowMillis,
      ),
    )
    for (alias in cleanAliases) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.TAG_ALIAS_ADD,
          tagId = tagId,
          alias = alias,
        ),
      )
    }

    opLogStore.appendLocalOps(ops)
    index.applyOps(ops)
    _revision.value++
    TagMutationResult.Success(index.getTagById(tagId) ?: TagEntity(tagId, namespace, normName, cleanAliases.sorted()))
  }

  /**
   * Renames a tag, changes its namespace, and/or updates its aliases in-place using its stable `tagId`.
   * All posts referencing this tag immediately reflect the update.
   */
  suspend fun updateTag(
    tagId: String,
    newNamespace: TagNamespace,
    rawNewName: String,
    rawNewAliases: Collection<String>,
    nowMillis: Long = System.currentTimeMillis(),
  ): TagMutationResult = withContext(Dispatchers.IO) {
    ensureReady()
    val current = index.getTagById(tagId)
      ?: return@withContext TagMutationResult.Invalid("Tag no longer exists.")
    val normName = normalizeTagName(rawNewName)
    if (normName.isEmpty()) return@withContext TagMutationResult.Invalid("Tag name cannot be empty.")

    val existingWithTarget = index.findTagByExact(newNamespace, normName)
    if (existingWithTarget != null && existingWithTarget.id != tagId) {
      return@withContext TagMutationResult.Conflict(existingWithTarget)
    }

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()

    if (current.namespace != newNamespace || current.name != normName) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.TAG_UPSERT,
          tagId = tagId,
          tagNamespace = newNamespace.key,
          tagName = normName,
        ),
      )
    }

    val currentAliases = current.aliases.toSet()
    val desiredAliases = rawNewAliases
      .map(::normalizeTagName)
      .filter { it.isNotEmpty() && it != normName }
      .toSet()

    for (added in desiredAliases - currentAliases) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.TAG_ALIAS_ADD,
          tagId = tagId,
          alias = added,
        ),
      )
    }
    for (removed in currentAliases - desiredAliases) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.TAG_ALIAS_REMOVE,
          tagId = tagId,
          alias = removed,
        ),
      )
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }

    TagMutationResult.Success(index.getTagById(tagId) ?: current)
  }

  /**
   * Merges [sourceTagId] into [targetTagId]: moves every tagged post onto target, copies source's
   * name & aliases onto target as aliases, and soft-deletes source.
   */
  suspend fun mergeTag(
    sourceTagId: String,
    targetTagId: String,
    keepOldNameAsAlias: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
  ): TagEntity? = withContext(Dispatchers.IO) {
    ensureReady()
    if (sourceTagId == targetTagId) return@withContext index.getTagById(targetTagId)
    val source = index.getTagById(sourceTagId) ?: return@withContext null
    val target = index.getTagById(targetTagId) ?: return@withContext null

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()

    val postShas = index.getPostShasForTag(sourceTagId)
    for (sha in postShas) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_ADD,
          postSha256 = sha,
          tagId = target.id,
          tagNamespace = target.namespace.key,
          tagName = target.name,
        ),
      )
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_REMOVE,
          postSha256 = sha,
          tagId = source.id,
        ),
      )
    }

    val aliasesToCopy = buildSet {
      addAll(source.aliases)
      if (keepOldNameAsAlias) add(source.name)
    } - target.aliases.toSet() - target.name

    for (alias in aliasesToCopy) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.TAG_ALIAS_ADD,
          tagId = target.id,
          alias = alias,
        ),
      )
    }

    ops.add(
      VaultOp(
        opId = nextUlid(nowMillis),
        ts = nowMillis,
        deviceId = deviceId,
        type = VaultOpType.TAG_DELETE,
        tagId = source.id,
      ),
    )

    opLogStore.appendLocalOps(ops)
    index.applyOps(ops)
    _revision.value++
    index.getTagById(target.id)
  }

  suspend fun deleteTag(
    tagId: String,
    nowMillis: Long = System.currentTimeMillis(),
  ) = withContext(Dispatchers.IO) {
    ensureReady()
    if (index.getTagById(tagId) == null) return@withContext
    val op = VaultOp(
      opId = nextUlid(nowMillis),
      ts = nowMillis,
      deviceId = opLogStore.deviceId(),
      type = VaultOpType.TAG_DELETE,
      tagId = tagId,
    )
    opLogStore.appendLocalOps(listOf(op))
    index.applyOps(listOf(op))
    _revision.value++
  }

  suspend fun getStats(): VaultStats = withContext(Dispatchers.IO) {
    ensureReady()
    index.getStats(opLogStore.deviceId())
  }

  fun mediaFileFor(sha256: String, extension: String): File =
    blobStore.mediaFileFor(sha256, extension)

  suspend fun importFile(
    sourceFile: File,
    mimeTypeHint: String?,
    originalFilename: String?,
    dimensionsHint: ImageDimensions? = null,
    tags: Collection<TagEntity>,
    sources: Collection<String>,
    note: String?,
    importMethod: String? = null,
    nowMillis: Long = System.currentTimeMillis(),
  ): SavedPostResult = withContext(Dispatchers.IO) {
    ensureReady()
    val deviceId = opLogStore.deviceId()
    val stored = blobStore.storeFile(
      sourceFile = sourceFile,
      mimeTypeHint = mimeTypeHint,
      originalFilename = originalFilename,
      dimensionsHint = dimensionsHint,
    )
    val alreadyActive = index.hasActivePost(stored.sha256)
    val ops = ArrayList<VaultOp>()

    if (!alreadyActive) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_UPSERT,
          postSha256 = stored.sha256,
          mimeType = stored.mimeType,
          ext = stored.extension,
          width = stored.width,
          height = stored.height,
          fileSize = stored.fileSize,
          originalFilename = originalFilename,
          importMethod = importMethod,
          createdAt = nowMillis,
        ),
      )
    }

    val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanNote != null) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_SET_NOTE,
          postSha256 = stored.sha256,
          note = cleanNote,
        ),
      )
    }

    for (tag in tags.distinctBy { it.id }) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_ADD,
          postSha256 = stored.sha256,
          tagId = tag.id,
          tagNamespace = tag.namespace.key,
          tagName = tag.name,
        ),
      )
    }

    for (rawSource in sources) {
      val cleanUrl = normalizeUrl(rawSource)
      if (cleanUrl.isNotEmpty()) {
        ops.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = nowMillis,
            deviceId = deviceId,
            type = VaultOpType.POST_SOURCE_ADD,
            postSha256 = stored.sha256,
            sourceUrl = cleanUrl,
          ),
        )
      }
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }

    // Pre-warm derived thumbnail disk cache (best-effort, non-fatal).
    try {
      thumbnailStore?.getOrCreate(stored.sha256, stored.file)
    } catch (_: Throwable) {
      // Lazy regeneration will retry when scrolled into view.
    }

    SavedPostResult(sha256 = stored.sha256, mergedIntoExisting = alreadyActive)
  }

  /**
   * Atomically imports a batch of staged images in ONE op-log append, ONE SQLite transaction,
   * and ONE revision bump.
   *
   * - Resolves/creates [BatchImportTagDraft.Pending] tags once across the entire batch (zero
   *   duplicate `TAG_UPSERT` ops when multiple images introduce the same new tag).
   * - Assigns deterministic monotonic `createdAt` offsets so multi-image tweets and batch imports
   *   preserve their exact visual order under `SortOrder.NEWEST`.
   * - Respects per-item [ImportDuplicateAction] (`SKIP`, `MERGE_METADATA`, `IMPORT_NEW`).
   */
  suspend fun importBatch(
    requests: List<BatchImportRequest>,
    nowMillis: Long = System.currentTimeMillis(),
  ): BatchImportResult = withContext(Dispatchers.IO) {
    ensureReady()
    if (requests.isEmpty()) {
      return@withContext BatchImportResult(emptyList(), newCount = 0, mergedCount = 0, skippedCount = 0)
    }

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()
    val pendingTagCache = HashMap<Pair<TagNamespace, String>, TagEntity>()
    val savedShas = ArrayList<String>()
    val storedForThumbs = ArrayList<Pair<String, File>>()
    var newCount = 0
    var mergedCount = 0
    var skippedCount = 0

    fun resolveDraftTagInBatch(draft: BatchImportTagDraft): TagEntity {
      return when (draft) {
        is BatchImportTagDraft.Existing -> draft.entity
        is BatchImportTagDraft.Pending -> {
          val normName = normalizeTagName(draft.input.name)
          require(normName.isNotEmpty()) { "Tag name cannot be blank" }

          if (draft.input.explicitNamespace != null) {
            index.findTagByExact(draft.input.explicitNamespace, normName)?.let { return it }
            index.findTagsMatchingTerm(normName, draft.input.explicitNamespace).firstOrNull()?.let { return it }
          } else {
            index.findTagsMatchingTerm(normName, namespace = null).firstOrNull()?.let { return it }
          }

          val ns = draft.input.effectiveNamespace
          val cacheKey = ns to normName
          pendingTagCache[cacheKey]?.let { return it }

          val tagId = "tag_${nextUlid(nowMillis)}"
          ops.add(
            VaultOp(
              opId = nextUlid(nowMillis),
              ts = nowMillis,
              deviceId = deviceId,
              type = VaultOpType.TAG_UPSERT,
              tagId = tagId,
              tagNamespace = ns.key,
              tagName = normName,
              createdAt = nowMillis,
            ),
          )
          TagEntity(id = tagId, namespace = ns, name = normName, aliases = emptyList()).also {
            pendingTagCache[cacheKey] = it
          }
        }
      }
    }

    val actionable = requests.filter { it.duplicateAction != ImportDuplicateAction.SKIP }
    skippedCount += requests.size - actionable.size

    val seenNewShasInBatch = HashSet<String>()
    actionable.forEachIndexed { idx, req ->
      val stored = blobStore.storeFile(
        sourceFile = req.sourceFile,
        mimeTypeHint = req.mimeTypeHint,
        originalFilename = req.originalFilename,
        dimensionsHint = req.dimensionsHint,
      )
      val alreadyActiveInIndex = index.hasActivePost(stored.sha256)
      val alreadyAddedInBatch = stored.sha256 in seenNewShasInBatch
      val alreadyActive = alreadyActiveInIndex || alreadyAddedInBatch

      if (alreadyActive && req.duplicateAction == ImportDuplicateAction.SKIP) {
        skippedCount++
        return@forEachIndexed
      }

      // Preserve visual order: item #0 gets the largest createdAt so NEWEST shows #0 -> #N-1.
      val itemTs = nowMillis + (actionable.size - 1 - idx).toLong()

      if (!alreadyActive) {
        seenNewShasInBatch.add(stored.sha256)
        newCount++
        ops.add(
          VaultOp(
            opId = nextUlid(itemTs),
            ts = itemTs,
            deviceId = deviceId,
            type = VaultOpType.POST_UPSERT,
            postSha256 = stored.sha256,
            mimeType = stored.mimeType,
            ext = stored.extension,
            width = stored.width,
            height = stored.height,
            fileSize = stored.fileSize,
            originalFilename = req.originalFilename,
            importMethod = req.importMethod,
            createdAt = itemTs,
          ),
        )
        storedForThumbs.add(stored.sha256 to stored.file)
      } else {
        mergedCount++
      }

      val cleanNote = req.note?.trim()?.takeIf { it.isNotEmpty() }
      if (cleanNote != null) {
        ops.add(
          VaultOp(
            opId = nextUlid(itemTs),
            ts = itemTs,
            deviceId = deviceId,
            type = VaultOpType.POST_SET_NOTE,
            postSha256 = stored.sha256,
            note = cleanNote,
          ),
        )
      }

      val resolvedTags = req.tags
        .map(::resolveDraftTagInBatch)
        .distinctBy { it.id }
      for (tag in resolvedTags) {
        ops.add(
          VaultOp(
            opId = nextUlid(itemTs),
            ts = itemTs,
            deviceId = deviceId,
            type = VaultOpType.POST_TAG_ADD,
            postSha256 = stored.sha256,
            tagId = tag.id,
            tagNamespace = tag.namespace.key,
            tagName = tag.name,
          ),
        )
      }

      for (rawSource in req.sources) {
        val cleanUrl = normalizeUrl(rawSource)
        if (cleanUrl.isNotEmpty()) {
          ops.add(
            VaultOp(
              opId = nextUlid(itemTs),
              ts = itemTs,
              deviceId = deviceId,
              type = VaultOpType.POST_SOURCE_ADD,
              postSha256 = stored.sha256,
              sourceUrl = cleanUrl,
            ),
          )
        }
      }

      if (stored.sha256 !in savedShas) {
        savedShas.add(stored.sha256)
      }
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }

    for ((sha, file) in storedForThumbs) {
      try {
        thumbnailStore?.getOrCreate(sha, file)
      } catch (_: Throwable) {
        // Lazy regeneration will retry when scrolled into view.
      }
    }

    BatchImportResult(
      savedShas = savedShas,
      newCount = newCount,
      mergedCount = mergedCount,
      skippedCount = skippedCount,
    )
  }

  suspend fun updatePostMetadata(
    sha256: String,
    newTags: Collection<TagEntity>,
    newSources: Collection<String>,
    newNote: String?,
    nowMillis: Long = System.currentTimeMillis(),
  ) = withContext(Dispatchers.IO) {
    ensureReady()
    val current = index.getPostDetail(sha256) ?: return@withContext
    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()

    val currentById = current.tags.associateBy { it.id }
    val desiredById = newTags.associateBy { it.id }

    for ((id, tag) in desiredById) {
      if (!currentById.containsKey(id)) {
        ops.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = nowMillis,
            deviceId = deviceId,
            type = VaultOpType.POST_TAG_ADD,
            postSha256 = sha256,
            tagId = tag.id,
            tagNamespace = tag.namespace.key,
            tagName = tag.name,
          ),
        )
      }
    }
    for (id in currentById.keys) {
      if (!desiredById.containsKey(id)) {
        ops.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = nowMillis,
            deviceId = deviceId,
            type = VaultOpType.POST_TAG_REMOVE,
            postSha256 = sha256,
            tagId = id,
          ),
        )
      }
    }

    val currentSources = current.sources.toSet()
    val desiredSources = newSources.map(::normalizeUrl).filter { it.isNotEmpty() }.toSet()

    for (added in desiredSources - currentSources) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_SOURCE_ADD,
          postSha256 = sha256,
          sourceUrl = added,
        ),
      )
    }
    for (removed in currentSources - desiredSources) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_SOURCE_REMOVE,
          postSha256 = sha256,
          sourceUrl = removed,
        ),
      )
    }

    val cleanNewNote = newNote?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanNewNote != current.note) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_SET_NOTE,
          postSha256 = sha256,
          note = cleanNewNote,
        ),
      )
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }
  }

  suspend fun deletePost(
    sha256: String,
    nowMillis: Long = System.currentTimeMillis(),
  ) {
    batchDeletePosts(listOf(sha256), nowMillis)
  }

  /**
   * Returns all tags attached to at least one post in [postShas], with each `postCount` reflecting
   * how many of the selected posts carry that tag.
   */
  suspend fun getTagsForPosts(postShas: Collection<String>): List<TagWithCount> =
    withContext(Dispatchers.IO) {
      ensureReady()
      val uniqueShas = postShas.distinct()
      if (uniqueShas.isEmpty()) return@withContext emptyList()
      val tagById = LinkedHashMap<String, TagEntity>()
      val countById = HashMap<String, Int>()
      for (sha in uniqueShas) {
        val detail = index.getPostDetail(sha) ?: continue
        for (tag in detail.tags) {
          tagById.putIfAbsent(tag.id, tag)
          countById[tag.id] = (countById[tag.id] ?: 0) + 1
        }
      }
      tagById.values
        .map { tag -> TagWithCount(tag = tag, postCount = countById[tag.id] ?: 0) }
        .sortedWith(compareByDescending<TagWithCount> { it.postCount }.thenBy { it.tag })
    }

  /**
   * Atomically adds [tags] to every active post in [postShas] (skipping links already present)
   * in a single op-log append, index transaction, and revision bump. Returns links added.
   */
  suspend fun batchAddTags(
    postShas: Collection<String>,
    tags: Collection<TagEntity>,
    nowMillis: Long = System.currentTimeMillis(),
  ): Int = withContext(Dispatchers.IO) {
    ensureReady()
    val uniqueShas = postShas.distinct()
    val uniqueTags = tags.distinctBy { it.id }
    if (uniqueShas.isEmpty() || uniqueTags.isEmpty()) return@withContext 0

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()
    for (sha in uniqueShas) {
      val current = index.getPostDetail(sha) ?: continue
      val existingTagIds = current.tags.mapTo(HashSet()) { it.id }
      for (tag in uniqueTags) {
        if (tag.id !in existingTagIds) {
          ops.add(
            VaultOp(
              opId = nextUlid(nowMillis),
              ts = nowMillis,
              deviceId = deviceId,
              type = VaultOpType.POST_TAG_ADD,
              postSha256 = sha,
              tagId = tag.id,
              tagNamespace = tag.namespace.key,
              tagName = tag.name,
            ),
          )
        }
      }
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }
    ops.size
  }

  /**
   * Atomically applies per-post tag drafts (existing or pending) across multiple posts in ONE
   * op-log append, ONE SQLite transaction, and ONE revision bump (used by Gallery Batch Auto-Tag).
   * Returns total post-tag links added.
   */
  suspend fun batchAddPostTags(
    tagsByPostSha: Map<String, Collection<BatchImportTagDraft>>,
    nowMillis: Long = System.currentTimeMillis(),
  ): Int = withContext(Dispatchers.IO) {
    ensureReady()
    if (tagsByPostSha.isEmpty()) return@withContext 0

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()
    val pendingTagCache = HashMap<Pair<TagNamespace, String>, TagEntity>()
    var linksAdded = 0

    fun resolveDraft(draft: BatchImportTagDraft): TagEntity = when (draft) {
      is BatchImportTagDraft.Existing -> draft.entity
      is BatchImportTagDraft.Pending -> {
        val normName = normalizeTagName(draft.input.name)
        require(normName.isNotEmpty()) { "Tag name cannot be blank" }
        if (draft.input.explicitNamespace != null) {
          index.findTagByExact(draft.input.explicitNamespace, normName)
            ?: index.findTagsMatchingTerm(normName, draft.input.explicitNamespace).firstOrNull()
        } else {
          index.findTagsMatchingTerm(normName, namespace = null).firstOrNull()
        } ?: run {
          val ns = draft.input.effectiveNamespace
          val key = ns to normName
          pendingTagCache[key] ?: run {
            val tagId = "tag_${nextUlid(nowMillis)}"
            ops.add(
              VaultOp(
                opId = nextUlid(nowMillis),
                ts = nowMillis,
                deviceId = deviceId,
                type = VaultOpType.TAG_UPSERT,
                tagId = tagId,
                tagNamespace = ns.key,
                tagName = normName,
                createdAt = nowMillis,
              ),
            )
            TagEntity(id = tagId, namespace = ns, name = normName, aliases = emptyList()).also {
              pendingTagCache[key] = it
            }
          }
        }
      }
    }

    for ((sha, drafts) in tagsByPostSha) {
      if (drafts.isEmpty()) continue
      val current = index.getPostDetail(sha) ?: continue
      val existingIds = current.tags.mapTo(HashSet()) { it.id }
      val resolved = drafts.map(::resolveDraft).distinctBy { it.id }
      for (tag in resolved) {
        if (tag.id !in existingIds) {
          ops.add(
            VaultOp(
              opId = nextUlid(nowMillis),
              ts = nowMillis,
              deviceId = deviceId,
              type = VaultOpType.POST_TAG_ADD,
              postSha256 = sha,
              tagId = tag.id,
              tagNamespace = tag.namespace.key,
              tagName = tag.name,
            ),
          )
          linksAdded++
        }
      }
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }
    linksAdded
  }

  /**
   * Atomically removes [tagIds] from every active post in [postShas] that currently has them
   * in a single op-log append, index transaction, and revision bump. Returns links removed.
   */
  suspend fun batchRemoveTags(
    postShas: Collection<String>,
    tagIds: Collection<String>,
    nowMillis: Long = System.currentTimeMillis(),
  ): Int = withContext(Dispatchers.IO) {
    ensureReady()
    val uniqueShas = postShas.distinct()
    val removeIdSet = tagIds.toSet()
    if (uniqueShas.isEmpty() || removeIdSet.isEmpty()) return@withContext 0

    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()
    for (sha in uniqueShas) {
      val current = index.getPostDetail(sha) ?: continue
      for (tag in current.tags) {
        if (tag.id in removeIdSet) {
          ops.add(
            VaultOp(
              opId = nextUlid(nowMillis),
              ts = nowMillis,
              deviceId = deviceId,
              type = VaultOpType.POST_TAG_REMOVE,
              postSha256 = sha,
              tagId = tag.id,
            ),
          )
        }
      }
    }

    if (ops.isNotEmpty()) {
      opLogStore.appendLocalOps(ops)
      index.applyOps(ops)
      _revision.value++
    }
    ops.size
  }

  /**
   * Atomically soft-deletes all active posts in [postShas] (writing tombstones to op-log, applying
   * once, and removing local media blobs + cached thumbnails). Returns number of posts deleted.
   */
  suspend fun batchDeletePosts(
    postShas: Collection<String>,
    nowMillis: Long = System.currentTimeMillis(),
  ): Int = withContext(Dispatchers.IO) {
    ensureReady()
    val uniqueShas = postShas.distinct()
    if (uniqueShas.isEmpty()) return@withContext 0

    val deviceId = opLogStore.deviceId()
    val existing = uniqueShas.mapNotNull { sha -> index.getPostDetail(sha) }
    if (existing.isEmpty()) return@withContext 0

    val ops = existing.map { post ->
      VaultOp(
        opId = nextUlid(nowMillis),
        ts = nowMillis,
        deviceId = deviceId,
        type = VaultOpType.POST_DELETE,
        postSha256 = post.sha256,
      )
    }

    opLogStore.appendLocalOps(ops)
    index.applyOps(ops)
    for (post in existing) {
      blobStore.deleteBlob(post.sha256, post.extension)
      thumbnailStore?.delete(post.sha256)
    }
    _revision.value++
    existing.size
  }

  suspend fun rebuildIndexFromOpLog(): Int = withContext(Dispatchers.IO) {
    ensureReady()
    val allOps = opLogStore.readAllOpsSorted()
    index.clearAndReplay(allOps)
    _revision.value++
    allOps.size
  }
}
