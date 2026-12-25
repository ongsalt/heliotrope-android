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
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl

data class SavedPostResult(
  val sha256: String,
  val mergedIntoExisting: Boolean,
)

class VaultRepository(
  val opLogStore: OpLogStore,
  val blobStore: BlobStore,
  val index: VaultIndex,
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

  suspend fun getAllTagsWithCounts(
    namespace: TagNamespace? = null,
    filterPrefix: String? = null,
  ): List<TagWithCount> = withContext(Dispatchers.IO) {
    ensureReady()
    index.getAllTagsWithCounts(namespace, filterPrefix)
  }

  suspend fun suggestTags(rawPrefix: String, limit: Int = 20): List<TagWithCount> =
    withContext(Dispatchers.IO) {
      ensureReady()
      index.suggestTags(rawPrefix, limit)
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
    tags: Collection<Tag>,
    sources: Collection<String>,
    note: String?,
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

    for (tag in tags.distinct()) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_ADD,
          postSha256 = stored.sha256,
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

    SavedPostResult(sha256 = stored.sha256, mergedIntoExisting = alreadyActive)
  }

  suspend fun updatePostMetadata(
    sha256: String,
    newTags: Collection<Tag>,
    newSources: Collection<String>,
    newNote: String?,
    nowMillis: Long = System.currentTimeMillis(),
  ) = withContext(Dispatchers.IO) {
    ensureReady()
    val current = index.getPostDetail(sha256) ?: return@withContext
    val deviceId = opLogStore.deviceId()
    val ops = ArrayList<VaultOp>()

    val currentTags = current.tags.toSet()
    val desiredTags = newTags.toSet()

    for (added in desiredTags - currentTags) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_ADD,
          postSha256 = sha256,
          tagNamespace = added.namespace.key,
          tagName = added.name,
        ),
      )
    }
    for (removed in currentTags - desiredTags) {
      ops.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = nowMillis,
          deviceId = deviceId,
          type = VaultOpType.POST_TAG_REMOVE,
          postSha256 = sha256,
          tagNamespace = removed.namespace.key,
          tagName = removed.name,
        ),
      )
    }

    val currentSources = current.sources.toSet()
    val desiredSources = newSources.map { normalizeUrl(it) }.filter { it.isNotEmpty() }.toSet()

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
  ) = withContext(Dispatchers.IO) {
    ensureReady()
    val existing = index.getPostDetail(sha256) ?: return@withContext
    val op = VaultOp(
      opId = nextUlid(nowMillis),
      ts = nowMillis,
      deviceId = opLogStore.deviceId(),
      type = VaultOpType.POST_DELETE,
      postSha256 = sha256,
    )
    opLogStore.appendLocalOps(listOf(op))
    index.applyOps(listOf(op))
    blobStore.deleteBlob(sha256, existing.extension)
    _revision.value++
  }

  suspend fun rebuildIndexFromOpLog(): Int = withContext(Dispatchers.IO) {
    ensureReady()
    val allOps = opLogStore.readAllOpsSorted()
    index.clearAndReplay(allOps)
    _revision.value++
    allOps.size
  }
}
