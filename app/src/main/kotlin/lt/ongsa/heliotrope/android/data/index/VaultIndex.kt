package lt.ongsa.heliotrope.android.data.index

import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.oplog.isNewerStamp
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.legacyTagId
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

  fun getTagById(tagId: String): TagEntity?
  fun findTagByExact(namespace: TagNamespace, name: String): TagEntity?
  fun findTagsMatchingTerm(term: String, namespace: TagNamespace? = null): List<TagEntity>
  fun getPostShasForTag(tagId: String): List<String>

  fun getAllTagsWithCounts(
    namespace: TagNamespace? = null,
    filterQuery: String? = null,
    includeUnused: Boolean = true,
  ): List<TagWithCount>

  fun suggestTags(rawPrefix: String, limit: Int = 20): List<TagWithCount>
  fun getAllActiveTagsForExport(): List<TagEntity>
  fun getAllActivePostsForExport(): List<PostDetail>
  fun getStats(deviceId: String): VaultStats
}

/**
 * Pure Kotlin reference implementation of the CRDT LWW / LWW-Element-Set index semantics,
 * including first-class [TagEntity] rename/re-namespace/alias support and v1 legacy op compat.
 */
class InMemoryVaultIndex : VaultIndex {
  private data class LwwElement(
    var isActive: Boolean,
    var ts: Long,
    var opId: String,
  )

  private data class MutableTag(
    val id: String,
    var namespace: TagNamespace = TagNamespace.GENERAL,
    var name: String = "",
    var metaTs: Long = Long.MIN_VALUE,
    var metaOpId: String = "",
    var deletedAt: Long? = null,
    var stateTs: Long = Long.MIN_VALUE,
    var stateOpId: String = "",
    val aliases: MutableMap<String, LwwElement> = LinkedHashMap(),
  ) {
    fun isActive(): Boolean = deletedAt == null && stateTs != Long.MIN_VALUE && name.isNotEmpty()

    fun toEntity(): TagEntity =
      TagEntity(
        id = id,
        namespace = namespace,
        name = name,
        aliases = aliases.filterValues { it.isActive }.keys.sorted(),
      )
  }

  private data class MutablePost(
    val sha256: String,
    var mimeType: String = "image/jpeg",
    var extension: String = "jpg",
    var width: Int = 0,
    var height: Int = 0,
    var fileSize: Long = 0L,
    var originalFilename: String? = null,
    var importMethod: String? = null,
    var note: String? = null,
    var noteTs: Long = Long.MIN_VALUE,
    var noteOpId: String = "",
    var createdAt: Long = 0L,
    var updatedAt: Long = 0L,
    var deletedAt: Long? = null,
    var stateTs: Long = Long.MIN_VALUE,
    var stateOpId: String = "",
    val tagLinks: MutableMap<String, LwwElement> = LinkedHashMap(),
    val sources: MutableMap<String, LwwElement> = LinkedHashMap(),
  ) {
    fun isActive(): Boolean = deletedAt == null && stateTs != Long.MIN_VALUE
  }

  private val appliedOpIds = HashSet<String>()
  private val posts = LinkedHashMap<String, MutablePost>()
  private val tags = LinkedHashMap<String, MutableTag>()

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
    tags.clear()
    applyOps(ops)
  }

  private fun applySingleOp(op: VaultOp) {
    when (op.type) {
      VaultOpType.TAG_UPSERT -> applyTagUpsert(op)
      VaultOpType.TAG_DELETE -> applyTagDelete(op)
      VaultOpType.TAG_ALIAS_ADD -> applyTagAlias(op, wantActive = true)
      VaultOpType.TAG_ALIAS_REMOVE -> applyTagAlias(op, wantActive = false)
      VaultOpType.POST_UPSERT,
      VaultOpType.POST_DELETE,
      VaultOpType.POST_SET_NOTE,
      VaultOpType.POST_TAG_ADD,
      VaultOpType.POST_TAG_REMOVE,
      VaultOpType.POST_SOURCE_ADD,
      VaultOpType.POST_SOURCE_REMOVE,
      -> applyPostOp(op)
    }
  }

  private fun applyTagUpsert(op: VaultOp) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    val name = op.tagName?.let(::normalizeTagName)?.takeIf { it.isNotEmpty() } ?: return
    val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)

    val tag = tags.getOrPut(id) { MutableTag(id = id) }
    if (isNewerStamp(op.ts, op.opId, tag.metaTs, tag.metaOpId)) {
      tag.namespace = ns
      tag.name = name
      tag.metaTs = op.ts
      tag.metaOpId = op.opId
    }
    if (isNewerStamp(op.ts, op.opId, tag.stateTs, tag.stateOpId)) {
      tag.deletedAt = null
      tag.stateTs = op.ts
      tag.stateOpId = op.opId
    }
  }

  private fun applyTagDelete(op: VaultOp) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    val tag = tags.getOrPut(id) { MutableTag(id = id) }
    if (isNewerStamp(op.ts, op.opId, tag.stateTs, tag.stateOpId)) {
      tag.deletedAt = op.ts
      tag.stateTs = op.ts
      tag.stateOpId = op.opId
    }
  }

  private fun applyTagAlias(op: VaultOp, wantActive: Boolean) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    val normalizedAlias = op.alias?.let(::normalizeTagName)?.takeIf { it.isNotEmpty() } ?: return
    val tag = tags.getOrPut(id) { MutableTag(id = id) }
    val existing = tag.aliases[normalizedAlias]
    if (existing == null || isNewerStamp(op.ts, op.opId, existing.ts, existing.opId)) {
      tag.aliases[normalizedAlias] = LwwElement(wantActive, op.ts, op.opId)
    }
  }

  private fun applyPostOp(op: VaultOp) {
    if (op.postSha256.isBlank()) return
    val post = posts.getOrPut(op.postSha256) {
      MutablePost(
        sha256 = op.postSha256,
        createdAt = op.createdAt ?: op.ts,
        updatedAt = op.ts,
      )
    }
    if (op.ts > post.updatedAt) post.updatedAt = op.ts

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
        if (op.importMethod != null && post.importMethod == null) {
          post.importMethod = op.importMethod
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
        val resolvedTagId = resolveTagIdFromPostOp(op) ?: return
        val wantActive = op.type == VaultOpType.POST_TAG_ADD
        val existing = post.tagLinks[resolvedTagId]
        if (existing == null || isNewerStamp(op.ts, op.opId, existing.ts, existing.opId)) {
          post.tagLinks[resolvedTagId] = LwwElement(wantActive, op.ts, op.opId)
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

      else -> Unit
    }
  }

  private fun resolveTagIdFromPostOp(op: VaultOp): String? {
    val explicitId = op.tagId?.takeIf { it.isNotBlank() }
    if (explicitId != null) {
      // Ensure placeholder tag row exists if POST_TAG_ADD arrives before TAG_UPSERT out-of-order.
      val existing = tags.getOrPut(explicitId) { MutableTag(id = explicitId) }
      if (existing.name.isEmpty() && !op.tagName.isNullOrBlank()) {
        val norm = normalizeTagName(op.tagName)
        if (norm.isNotEmpty()) {
          existing.namespace = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
          existing.name = norm
          if (existing.stateTs == Long.MIN_VALUE) {
            existing.stateTs = op.ts
            existing.stateOpId = op.opId
            existing.metaTs = op.ts
            existing.metaOpId = op.opId
          }
        }
      }
      return explicitId
    }

    // Backwards compatibility for v1 ops that only carried (tagNamespace, tagName)
    val rawName = op.tagName ?: return null
    val norm = normalizeTagName(rawName).takeIf { it.isNotEmpty() } ?: return null
    val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
    val legId = legacyTagId(ns, norm)
    val tag = tags.getOrPut(legId) {
      MutableTag(
        id = legId,
        namespace = ns,
        name = norm,
        metaTs = Long.MIN_VALUE + 1,
        metaOpId = "",
        deletedAt = null,
        stateTs = Long.MIN_VALUE + 1,
        stateOpId = "",
      )
    }
    if (tag.name.isEmpty()) {
      tag.namespace = ns
      tag.name = norm
    }
    return legId
  }

  @Synchronized
  override fun searchPosts(query: SearchQuery): List<PostSummary> {
    val filterTagIdSets: List<Set<String>> = query.filters.map { filter ->
      when (filter) {
        is SearchFilter.ByTag -> {
          val t = tags[filter.tag.id]
          if (t != null && t.isActive()) setOf(t.id) else emptySet()
        }
        is SearchFilter.ByTerm -> {
          findTagsMatchingTerm(filter.term, filter.namespace).map { it.id }.toSet()
        }
      }
    }

    if (filterTagIdSets.any { it.isEmpty() }) return emptyList()

    val matched = posts.values.filter { p ->
      if (!p.isActive()) return@filter false
      filterTagIdSets.all { allowedIds ->
        allowedIds.any { tagId -> p.tagLinks[tagId]?.isActive == true }
      }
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
    if (!p.isActive()) return null
    return p.toDetail()
  }

  @Synchronized
  override fun hasActivePost(sha256: String): Boolean = posts[sha256]?.isActive() == true

  @Synchronized
  override fun getTagById(tagId: String): TagEntity? =
    tags[tagId]?.takeIf { it.isActive() }?.toEntity()

  @Synchronized
  override fun findTagByExact(namespace: TagNamespace, name: String): TagEntity? {
    val norm = normalizeTagName(name)
    return tags.values
      .firstOrNull { it.isActive() && it.namespace == namespace && it.name == norm }
      ?.toEntity()
  }

  @Synchronized
  override fun findTagsMatchingTerm(term: String, namespace: TagNamespace?): List<TagEntity> {
    val norm = normalizeTagName(term)
    if (norm.isEmpty()) return emptyList()
    val postCounts = computePostCountsByTagId()

    return tags.values
      .filter { t ->
        if (!t.isActive()) return@filter false
        if (namespace != null && t.namespace != namespace) return@filter false
        t.name == norm || t.aliases[norm]?.isActive == true
      }
      .sortedWith(
        compareByDescending<MutableTag> { it.name == norm }
          .thenByDescending { postCounts[it.id] ?: 0 }
          .thenBy { it.toEntity() },
      )
      .map { it.toEntity() }
  }

  @Synchronized
  override fun getPostShasForTag(tagId: String): List<String> =
    posts.values
      .filter { it.isActive() && it.tagLinks[tagId]?.isActive == true }
      .map { it.sha256 }

  @Synchronized
  override fun getAllTagsWithCounts(
    namespace: TagNamespace?,
    filterQuery: String?,
    includeUnused: Boolean,
  ): List<TagWithCount> {
    val postCounts = computePostCountsByTagId()
    val needle = filterQuery?.trim()?.lowercase().orEmpty()

    return tags.values
      .filter { t ->
        if (!t.isActive()) return@filter false
        if (namespace != null && t.namespace != namespace) return@filter false
        if (!includeUnused && (postCounts[t.id] ?: 0) == 0) return@filter false
        true
      }
      .mapNotNull { t ->
        val entity = t.toEntity()
        if (needle.isEmpty()) {
          TagWithCount(entity, postCounts[t.id] ?: 0, matchedAlias = null)
        } else {
          val exactName = entity.name == needle || entity.qualified == needle
          val exactAlias = entity.aliases.firstOrNull { it == needle }
          val partialName = entity.name.contains(needle) || entity.qualified.contains(needle)
          val partialAlias = entity.aliases.firstOrNull { it.contains(needle) }
          when {
            exactName -> TagWithCount(entity, postCounts[t.id] ?: 0, matchedAlias = null)
            exactAlias != null -> TagWithCount(entity, postCounts[t.id] ?: 0, matchedAlias = exactAlias)
            partialName -> TagWithCount(entity, postCounts[t.id] ?: 0, matchedAlias = null)
            partialAlias != null -> TagWithCount(entity, postCounts[t.id] ?: 0, matchedAlias = partialAlias)
            else -> null
          }
        }
      }
      .sortedWith(
        compareByDescending<TagWithCount> { it.postCount }
          .thenByDescending { needle.isNotEmpty() && (it.tag.name == needle || it.matchedAlias == needle) }
          .thenByDescending { needle.isNotEmpty() && (it.tag.name.startsWith(needle) || it.matchedAlias?.startsWith(needle) == true) }
          .thenBy { it.tag },
      )
  }

  @Synchronized
  override fun suggestTags(rawPrefix: String, limit: Int): List<TagWithCount> {
    val trimmed = rawPrefix.trim().lowercase()
    if (trimmed.isEmpty()) {
      return getAllTagsWithCounts(includeUnused = true).take(limit)
    }
    val colonIdx = trimmed.indexOf(':')
    return if (colonIdx > 0) {
      val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
      val namePart = normalizeTagName(trimmed.substring(colonIdx + 1))
      if (ns != null) {
        getAllTagsWithCounts(namespace = ns, filterQuery = namePart, includeUnused = true).take(limit)
      } else {
        getAllTagsWithCounts(filterQuery = trimmed, includeUnused = true).take(limit)
      }
    } else {
      getAllTagsWithCounts(filterQuery = normalizeTagName(trimmed), includeUnused = true).take(limit)
    }
  }

  @Synchronized
  override fun getAllActiveTagsForExport(): List<TagEntity> =
    tags.values.filter { it.isActive() }.map { it.toEntity() }.sorted()

  @Synchronized
  override fun getAllActivePostsForExport(): List<PostDetail> =
    posts.values
      .filter { it.isActive() }
      .sortedWith(compareByDescending<MutablePost> { it.createdAt }.thenBy { it.sha256 })
      .map { it.toDetail() }

  @Synchronized
  override fun getStats(deviceId: String): VaultStats {
    val activePosts = posts.values.filter { it.isActive() }
    val activeTagsCount = tags.values.count { it.isActive() }
    var totalBytes = 0L
    for (p in activePosts) totalBytes += p.fileSize
    return VaultStats(
      postCount = activePosts.size,
      tagCount = activeTagsCount,
      totalMediaBytes = totalBytes,
      opCount = appliedOpIds.size,
      deviceId = deviceId,
    )
  }

  private fun computePostCountsByTagId(): Map<String, Int> {
    val counts = HashMap<String, Int>()
    for (p in posts.values) {
      if (!p.isActive()) continue
      for ((tagId, link) in p.tagLinks) {
        if (link.isActive) {
          counts[tagId] = (counts[tagId] ?: 0) + 1
        }
      }
    }
    return counts
  }

  private fun MutablePost.toDetail(): PostDetail {
    val activeTags = tagLinks
      .filterValues { it.isActive }
      .keys
      .mapNotNull { id -> tags[id]?.takeIf { it.isActive() }?.toEntity() }
      .sorted()
    return PostDetail(
      sha256 = sha256,
      mimeType = mimeType,
      extension = extension,
      width = width,
      height = height,
      fileSize = fileSize,
      originalFilename = originalFilename,
      importMethod = importMethod,
      note = note,
      createdAt = createdAt,
      updatedAt = updatedAt,
      tags = activeTags,
      sources = sources.filterValues { it.isActive }.keys.sorted(),
    )
  }
}
