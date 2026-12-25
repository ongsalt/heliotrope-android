package lt.ongsa.heliotrope.android.data.index

import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.oplog.isNewerStamp
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

/**
 * Rebuildable derived query index backed by SQLite on Android (or in-memory in JVM unit tests).
 * All writes flow exclusively through deterministic [applyOps] / [clearAndReplay].
 */
interface VaultIndex {
  fun applyOps(ops: List<VaultOp>): Int
  fun clearAndReplay(ops: List<VaultOp>)
  fun searchPosts(query: SearchQuery): List<PostSummary>
  fun getPostDetail(sha256: String): PostDetail?
  fun hasActivePost(sha256: String): Boolean
  fun getAllTagsWithCounts(namespace: TagNamespace? = null, filterPrefix: String? = null): List<TagWithCount>
  fun suggestTags(rawPrefix: String, limit: Int = 20): List<TagWithCount>
  fun getAllActivePostsForExport(): List<PostDetail>
  fun getStats(deviceId: String): VaultStats
}

/**
 * Pure Kotlin reference implementation of the CRDT LWW / LWW-Element-Set index semantics.
 * Used directly in fast JVM unit tests to verify deterministic convergence and portability.
 */
class InMemoryVaultIndex : VaultIndex {
  private data class LwwElement(
    var isActive: Boolean,
    var ts: Long,
    var opId: String,
  )

  private data class MutablePost(
    val sha256: String,
    var mimeType: String = "image/jpeg",
    var extension: String = "jpg",
    var width: Int = 0,
    var height: Int = 0,
    var fileSize: Long = 0L,
    var originalFilename: String? = null,
    var note: String? = null,
    var noteTs: Long = Long.MIN_VALUE,
    var noteOpId: String = "",
    var createdAt: Long = 0L,
    var updatedAt: Long = 0L,
    var deletedAt: Long? = null,
    var stateTs: Long = Long.MIN_VALUE,
    var stateOpId: String = "",
    val tags: MutableMap<Tag, LwwElement> = LinkedHashMap(),
    val sources: MutableMap<String, LwwElement> = LinkedHashMap(),
  )

  private val appliedOpIds = HashSet<String>()
  private val posts = LinkedHashMap<String, MutablePost>()

  @Synchronized
  override fun applyOps(ops: List<VaultOp>): Int {
    var applied = 0
    for (op in ops) {
      if (!appliedOpIds.add(op.opId)) continue
      applySingleOp(op)
      applied++
    }
    return applied
  }

  @Synchronized
  override fun clearAndReplay(ops: List<VaultOp>) {
    appliedOpIds.clear()
    posts.clear()
    applyOps(ops)
  }

  private fun applySingleOp(op: VaultOp) {
    val post = posts.getOrPut(op.postSha256) {
      MutablePost(
        sha256 = op.postSha256,
        createdAt = op.createdAt ?: op.ts,
        updatedAt = op.ts,
      )
    }

    if (op.ts > post.updatedAt) {
      post.updatedAt = op.ts
    }

    when (op.type) {
      VaultOpType.POST_UPSERT -> {
        if (op.mimeType != null) post.mimeType = op.mimeType
        if (op.ext != null) post.extension = op.ext
        if (op.width != null && op.width > 0) post.width = op.width
        if (op.height != null && op.height > 0) post.height = op.height
        if (op.fileSize != null && op.fileSize > 0) post.fileSize = op.fileSize
        if (op.originalFilename != null && post.originalFilename == null) {
          post.originalFilename = op.originalFilename
        }
        val opCreated = op.createdAt ?: op.ts
        if (post.createdAt == 0L || opCreated < post.createdAt) {
          post.createdAt = opCreated
        }
        if (isNewerStamp(op.ts, op.opId, post.stateTs, post.stateOpId)) {
          post.deletedAt = null
          post.stateTs = op.ts
          post.stateOpId = op.opId
        }
      }

      VaultOpType.POST_DELETE -> {
        if (isNewerStamp(op.ts, op.opId, post.stateTs, post.stateOpId)) {
          post.deletedAt = op.ts
          post.stateTs = op.ts
          post.stateOpId = op.opId
        }
      }

      VaultOpType.POST_SET_NOTE -> {
        if (isNewerStamp(op.ts, op.opId, post.noteTs, post.noteOpId)) {
          post.note = op.note?.takeIf { it.isNotBlank() }
          post.noteTs = op.ts
          post.noteOpId = op.opId
        }
      }

      VaultOpType.POST_TAG_ADD, VaultOpType.POST_TAG_REMOVE -> {
        val rawName = op.tagName ?: return
        val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
        val normalized = normalizeTagName(rawName)
        if (normalized.isEmpty()) return
        val tag = Tag(ns, normalized)
        val wantActive = op.type == VaultOpType.POST_TAG_ADD
        val existing = post.tags[tag]
        if (existing == null || isNewerStamp(op.ts, op.opId, existing.ts, existing.opId)) {
          post.tags[tag] = LwwElement(wantActive, op.ts, op.opId)
        }
      }

      VaultOpType.POST_SOURCE_ADD, VaultOpType.POST_SOURCE_REMOVE -> {
        val url = op.sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val wantActive = op.type == VaultOpType.POST_SOURCE_ADD
        val existing = post.sources[url]
        if (existing == null || isNewerStamp(op.ts, op.opId, existing.ts, existing.opId)) {
          post.sources[url] = LwwElement(wantActive, op.ts, op.opId)
        }
      }
    }
  }

  @Synchronized
  override fun searchPosts(query: SearchQuery): List<PostSummary> {
    val required = query.requiredTags.toSet()
    val matched = posts.values.filter { p ->
      if (p.deletedAt != null || p.stateTs == Long.MIN_VALUE) return@filter false
      if (required.isEmpty()) return@filter true
      required.all { req -> p.tags[req]?.isActive == true }
    }
    val sorted = when (query.sortOrder) {
      SortOrder.NEWEST -> matched.sortedWith(compareByDescending<MutablePost> { it.createdAt }.thenBy { it.sha256 })
      SortOrder.OLDEST -> matched.sortedWith(compareBy<MutablePost> { it.createdAt }.thenBy { it.sha256 })
    }
    return sorted.map { p ->
      PostSummary(
        sha256 = p.sha256,
        mimeType = p.mimeType,
        extension = p.extension,
        width = p.width,
        height = p.height,
        fileSize = p.fileSize,
        createdAt = p.createdAt,
        updatedAt = p.updatedAt,
      )
    }
  }

  @Synchronized
  override fun getPostDetail(sha256: String): PostDetail? {
    val p = posts[sha256] ?: return null
    if (p.deletedAt != null || p.stateTs == Long.MIN_VALUE) return null
    return p.toDetail()
  }

  @Synchronized
  override fun hasActivePost(sha256: String): Boolean {
    val p = posts[sha256] ?: return false
    return p.deletedAt == null && p.stateTs != Long.MIN_VALUE
  }

  @Synchronized
  override fun getAllTagsWithCounts(namespace: TagNamespace?, filterPrefix: String?): List<TagWithCount> {
    val counts = LinkedHashMap<Tag, Int>()
    for (p in posts.values) {
      if (p.deletedAt != null || p.stateTs == Long.MIN_VALUE) continue
      for ((tag, elem) in p.tags) {
        if (!elem.isActive) continue
        if (namespace != null && tag.namespace != namespace) continue
        counts[tag] = (counts[tag] ?: 0) + 1
      }
    }
    val needle = filterPrefix?.trim()?.lowercase().orEmpty()
    return counts.entries
      .filter { (tag, _) ->
        needle.isEmpty() || tag.name.contains(needle) || tag.qualified.contains(needle)
      }
      .map { (tag, count) -> TagWithCount(tag, count) }
      .sortedWith(compareByDescending<TagWithCount> { it.postCount }.thenBy { it.tag })
  }

  @Synchronized
  override fun suggestTags(rawPrefix: String, limit: Int): List<TagWithCount> {
    val trimmed = rawPrefix.trim().lowercase()
    if (trimmed.isEmpty()) {
      return getAllTagsWithCounts().take(limit)
    }
    val colonIdx = trimmed.indexOf(':')
    return if (colonIdx > 0) {
      val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
      val namePrefix = normalizeTagName(trimmed.substring(colonIdx + 1))
      if (ns != null) {
        getAllTagsWithCounts(namespace = ns, filterPrefix = namePrefix).take(limit)
      } else {
        getAllTagsWithCounts(filterPrefix = trimmed).take(limit)
      }
    } else {
      getAllTagsWithCounts(filterPrefix = trimmed).take(limit)
    }
  }

  @Synchronized
  override fun getAllActivePostsForExport(): List<PostDetail> {
    return posts.values
      .filter { it.deletedAt == null && it.stateTs != Long.MIN_VALUE }
      .sortedWith(compareByDescending<MutablePost> { it.createdAt }.thenBy { it.sha256 })
      .map { it.toDetail() }
  }

  @Synchronized
  override fun getStats(deviceId: String): VaultStats {
    val activePosts = posts.values.filter { it.deletedAt == null && it.stateTs != Long.MIN_VALUE }
    val uniqueTags = HashSet<Tag>()
    var totalBytes = 0L
    for (p in activePosts) {
      totalBytes += p.fileSize
      for ((tag, elem) in p.tags) {
        if (elem.isActive) uniqueTags.add(tag)
      }
    }
    return VaultStats(
      postCount = activePosts.size,
      tagCount = uniqueTags.size,
      totalMediaBytes = totalBytes,
      opCount = appliedOpIds.size,
      deviceId = deviceId,
    )
  }

  private fun MutablePost.toDetail(): PostDetail =
    PostDetail(
      sha256 = sha256,
      mimeType = mimeType,
      extension = extension,
      width = width,
      height = height,
      fileSize = fileSize,
      originalFilename = originalFilename,
      note = note,
      createdAt = createdAt,
      updatedAt = updatedAt,
      tags = tags.filterValues { it.isActive }.keys.sorted(),
      sources = sources.filterValues { it.isActive }.keys.sorted(),
    )
}
