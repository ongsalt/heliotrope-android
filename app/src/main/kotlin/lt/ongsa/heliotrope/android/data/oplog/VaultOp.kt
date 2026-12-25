package lt.ongsa.heliotrope.android.data.oplog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import lt.ongsa.heliotrope.android.domain.model.PostDetail

const val CURRENT_VAULT_SCHEMA_VERSION = 1

@Serializable
enum class VaultOpType {
  @SerialName("post_upsert") POST_UPSERT,
  @SerialName("post_delete") POST_DELETE,
  @SerialName("post_set_note") POST_SET_NOTE,
  @SerialName("post_tag_add") POST_TAG_ADD,
  @SerialName("post_tag_remove") POST_TAG_REMOVE,
  @SerialName("post_source_add") POST_SOURCE_ADD,
  @SerialName("post_source_remove") POST_SOURCE_REMOVE,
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
  val postSha256: String,
  // POST_UPSERT fields
  val mimeType: String? = null,
  val ext: String? = null,
  val width: Int? = null,
  val height: Int? = null,
  val fileSize: Long? = null,
  val originalFilename: String? = null,
  val createdAt: Long? = null,
  // POST_SET_NOTE field (null note clears the note)
  val note: String? = null,
  // POST_TAG_ADD / POST_TAG_REMOVE fields
  val tagNamespace: String? = null,
  val tagName: String? = null,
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
data class SnapshotTag(
  val namespace: String,
  val name: String,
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
  val note: String? = null,
  val createdAt: Long,
  val updatedAt: Long,
  val tags: List<SnapshotTag>,
  val sources: List<String>,
)

@Serializable
data class VaultSnapshot(
  val schemaVersion: Int = CURRENT_VAULT_SCHEMA_VERSION,
  val exportedAt: Long,
  val deviceId: String,
  val posts: List<SnapshotPost>,
)

fun snapshotFromPosts(deviceId: String, exportedAt: Long, posts: List<PostDetail>): VaultSnapshot =
  VaultSnapshot(
    exportedAt = exportedAt,
    deviceId = deviceId,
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
        note = p.note,
        createdAt = p.createdAt,
        updatedAt = p.updatedAt,
        tags = p.tags.sorted().map { SnapshotTag(it.namespace.key, it.name) },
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
