package lt.ongsa.heliotrope.android.domain.model

import kotlinx.serialization.Serializable

/**
 * Booru tag namespaces. `ARTIST` behaves identically to every other tag in storage and search,
 * distinguished only by namespace key, sort order, and UI color.
 */
@Serializable
enum class TagNamespace(val key: String, val label: String, val sortOrder: Int) {
  ARTIST("artist", "Artist", 0),
  COPYRIGHT("copyright", "Copyright", 1),
  CHARACTER("character", "Character", 2),
  GENERAL("general", "General", 3),
  META("meta", "Meta", 4);

  companion object {
    fun fromKeyOrShorthand(raw: String): TagNamespace? =
      when (raw.trim().lowercase()) {
        "artist", "art" -> ARTIST
        "copyright", "copy", "series" -> COPYRIGHT
        "character", "char" -> CHARACTER
        "general", "gen" -> GENERAL
        "meta" -> META
        else -> null
      }

    fun fromExactKey(key: String): TagNamespace =
      entries.firstOrNull { it.key == key } ?: GENERAL
  }
}

@Serializable
data class Tag(
  val namespace: TagNamespace,
  val name: String,
) : Comparable<Tag> {
  val qualified: String
    get() = "${namespace.key}:$name"

  val displayText: String
    get() = if (namespace == TagNamespace.GENERAL) name else qualified

  override fun compareTo(other: Tag): Int {
    val nsCmp = namespace.sortOrder.compareTo(other.namespace.sortOrder)
    return if (nsCmp != 0) nsCmp else name.compareTo(other.name)
  }
}

data class TagWithCount(
  val tag: Tag,
  val postCount: Int,
)

enum class SortOrder {
  NEWEST,
  OLDEST,
}

/**
 * Search query abstraction. v1 evaluates [requiredTags] as an AND query; v2 can extend this
 * into a full booru AST (OR, negation, wildcards, meta-filters) without changing UI contracts.
 */
data class SearchQuery(
  val requiredTags: List<Tag> = emptyList(),
  val sortOrder: SortOrder = SortOrder.NEWEST,
)

data class PostSummary(
  val sha256: String,
  val mimeType: String,
  val extension: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val createdAt: Long,
  val updatedAt: Long,
) {
  val mediaRelativePath: String
    get() = "media/${sha256.take(2)}/$sha256.$extension"
}

data class PostDetail(
  val sha256: String,
  val mimeType: String,
  val extension: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val originalFilename: String?,
  val note: String?,
  val createdAt: Long,
  val updatedAt: Long,
  val tags: List<Tag>,
  val sources: List<String>,
) {
  val mediaRelativePath: String
    get() = "media/${sha256.take(2)}/$sha256.$extension"
}

data class VaultStats(
  val postCount: Int,
  val tagCount: Int,
  val totalMediaBytes: Long,
  val opCount: Int,
  val deviceId: String,
)
