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

/**
 * Parsed tag draft from user input (before resolving to an existing or newly created [TagEntity]).
 * When [explicitNamespace] is null, callers can match existing tags across ANY namespace or alias
 * before defaulting to [TagNamespace.GENERAL].
 */
data class ParsedTagInput(
  val explicitNamespace: TagNamespace?,
  val name: String,
) {
  val effectiveNamespace: TagNamespace
    get() = explicitNamespace ?: TagNamespace.GENERAL

  val displayText: String
    get() = if (explicitNamespace == null || explicitNamespace == TagNamespace.GENERAL) {
      name
    } else {
      "${explicitNamespace.key}:$name"
    }
}

/**
 * First-class Tag entity with a stable immutable [id], mutable [namespace] & [name] (for lossless
 * renames and re-namespacing across all tagged posts), and normalized [aliases].
 */
@Serializable
data class TagEntity(
  val id: String,
  val namespace: TagNamespace,
  val name: String,
  val aliases: List<String> = emptyList(),
) : Comparable<TagEntity> {
  val qualified: String
    get() = "${namespace.key}:$name"

  val displayText: String
    get() = if (namespace == TagNamespace.GENERAL) name else qualified

  override fun compareTo(other: TagEntity): Int {
    val nsCmp = namespace.sortOrder.compareTo(other.namespace.sortOrder)
    if (nsCmp != 0) return nsCmp
    val nameCmp = name.compareTo(other.name)
    return if (nameCmp != 0) nameCmp else id.compareTo(other.id)
  }
}

data class TagWithCount(
  val tag: TagEntity,
  val postCount: Int,
  /** Non-null when this suggestion matched via one of the tag's aliases. */
  val matchedAlias: String? = null,
)

enum class SortOrder {
  NEWEST,
  OLDEST,
}

/**
 * Individual search criterion in a booru query.
 */
sealed interface SearchFilter {
  /** Matches posts tagged with this exact [TagEntity] by stable `tag.id`. */
  data class ByTag(val tag: TagEntity) : SearchFilter

  /**
   * Matches posts having ANY active tag (across all namespaces, or [namespace] if explicitly given)
   * whose canonical name or alias equals [term]. Lets users search `miku` or `mika_pikazo`
   * without typing `character:` or `artist:` every time.
   */
  data class ByTerm(
    val term: String,
    val namespace: TagNamespace? = null,
  ) : SearchFilter {
    val displayText: String
      get() = if (namespace == null) term else "${namespace.key}:$term"
  }
}

/**
 * Search query abstraction. v1 evaluates [filters] as an AND query; v2 can extend this into a full
 * booru AST (OR, negation, wildcards, meta-filters) without changing UI contracts.
 */
data class SearchQuery(
  val filters: List<SearchFilter> = emptyList(),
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
  val importMethod: String? = null,
  val note: String?,
  val createdAt: Long,
  val updatedAt: Long,
  val tags: List<TagEntity>,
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
