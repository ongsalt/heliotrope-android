package lt.ongsa.heliotrope.android.data.oplog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity

const val CURRENT_VAULT_SCHEMA_VERSION = 2

@Serializable
enum class VaultOpType {
  // Post operations
  @SerialName("post_upsert") POST_UPSERT,
  @SerialName("post_delete") POST_DELETE,
  @SerialName("post_set_note") POST_SET_NOTE,
  @SerialName("post_tag_add") POST_TAG_ADD,
  @SerialName("post_tag_remove") POST_TAG_REMOVE,
  @SerialName("post_source_add") POST_SOURCE_ADD,
  @SerialName("post_source_remove") POST_SOURCE_REMOVE,
  // First-class Tag entity operations
  @SerialName("tag_upsert") TAG_UPSERT,
  @SerialName("tag_delete") TAG_DELETE,
  @SerialName("tag_alias_add") TAG_ALIAS_ADD,
  @SerialName("tag_alias_remove") TAG_ALIAS_REMOVE,
}

/**
 * Single append-only NDJSON operation record in `vault/ops/<deviceId>.jsonl`.
 * Designed for deterministic, conflict-free CRDT replay across devices (LWW + LWW-Element-Set).
 */
@Serializable
data class VaultOp(
  val opId: String,
  val ts: Long,
  val deviceId: String,
  val type: VaultOpType,
  /** Target post SHA-256 (empty string for standalone tag-entity operations). */
  val postSha256: String = "",
  // POST_UPSERT fields
  val mimeType: String? = null,
  val ext: String? = null,
  val width: Int? = null,
  val height: Int? = null,
  val fileSize: Long? = null,
  val originalFilename: String? = null,
  val importMethod: String? = null,
  val createdAt: Long? = null,
  // POST_SET_NOTE field (null note clears the note)
  val note: String? = null,
  // Tag entity & post-tag fields (tagId is canonical in v2; tagNamespace+tagName also supported for v1 compat)
  val tagId: String? = null,
  val tagNamespace: String? = null,
  val tagName: String? = null,
  val alias: String? = null,
  // POST_SOURCE_ADD / POST_SOURCE_REMOVE field
  val sourceUrl: String? = null,
)

@Serializable
data class VaultManifest(
  val schemaVersion: Int = CURRENT_VAULT_SCHEMA_VERSION,
  val deviceId: String,
  val createdAt: Long,
  val exportedAt: Long? = null,
)

@Serializable
data class SnapshotTagRef(
  val id: String? = null,
  val namespace: String,
  val name: String,
)

@Serializable
data class SnapshotTagEntity(
  val id: String,
  val namespace: String,
  val name: String,
  val aliases: List<String> = emptyList(),
)

@Serializable
data class SnapshotPost(
  val sha256: String,
  val mediaPath: String,
  val mimeType: String,
  val ext: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val originalFilename: String? = null,
  val importMethod: String? = null,
  val note: String? = null,
  val createdAt: Long,
  val updatedAt: Long,
  val tags: List<SnapshotTagRef>,
  val sources: List<String>,
)

@Serializable
data class VaultSnapshot(
  val schemaVersion: Int = CURRENT_VAULT_SCHEMA_VERSION,
  val exportedAt: Long,
  val deviceId: String,
  val tags: List<SnapshotTagEntity> = emptyList(),
  val posts: List<SnapshotPost>,
)

fun snapshotFromVault(
  deviceId: String,
  exportedAt: Long,
  allTags: List<TagEntity>,
  posts: List<PostDetail>,
): VaultSnapshot =
  VaultSnapshot(
    exportedAt = exportedAt,
    deviceId = deviceId,
    tags = allTags.sorted().map { t ->
      SnapshotTagEntity(
        id = t.id,
        namespace = t.namespace.key,
        name = t.name,
        aliases = t.aliases.sorted(),
      )
    },
    posts = posts.map { p ->
      SnapshotPost(
        sha256 = p.sha256,
        mediaPath = p.mediaRelativePath,
        mimeType = p.mimeType,
        ext = p.extension,
        width = p.width,
        height = p.height,
        fileSize = p.fileSize,
        originalFilename = p.originalFilename,
        importMethod = p.importMethod,
        note = p.note,
        createdAt = p.createdAt,
        updatedAt = p.updatedAt,
        tags = p.tags.sorted().map { SnapshotTagRef(it.id, it.namespace.key, it.name) },
        sources = p.sources.sorted(),
      )
    },
  )

private val compactJson = Json {
  ignoreUnknownKeys = true
  encodeDefaults = false
  explicitNulls = false
}

private val prettyJson = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
  prettyPrint = true
}

fun encodeOpLine(op: VaultOp): String = compactJson.encodeToString(VaultOp.serializer(), op)

fun decodeOpLine(line: String): VaultOp = compactJson.decodeFromString(VaultOp.serializer(), line)

fun encodeManifest(manifest: VaultManifest): String =
  prettyJson.encodeToString(VaultManifest.serializer(), manifest)

fun decodeManifest(text: String): VaultManifest =
  prettyJson.decodeFromString(VaultManifest.serializer(), text)

fun encodeSnapshot(snapshot: VaultSnapshot): String =
  prettyJson.encodeToString(VaultSnapshot.serializer(), snapshot)

fun decodeSnapshot(text: String): VaultSnapshot =
  prettyJson.decodeFromString(VaultSnapshot.serializer(), text)

/**
 * Deterministic LWW ordering: higher timestamp wins; ties break lexicographically by ULID opId.
 */
fun isNewerStamp(newTs: Long, newOpId: String, currentTs: Long, currentOpId: String): Boolean =
  when {
    newTs > currentTs -> true
    newTs < currentTs -> false
    else -> newOpId > currentOpId
  }
