package lt.ongsa.heliotrope.android.domain.util

import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

private val multiWhitespaceRegex = Regex("\\s+")
private val multiUnderscoreRegex = Regex("_+")
private val splitTokensRegex = Regex("[\\s,]+")

fun parseTagInput(raw: String): ParsedTagInput? {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return null

  val colonIdx = trimmed.indexOf(':')
  if (colonIdx > 0 && colonIdx < trimmed.lastIndex) {
    val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
    if (ns != null) {
      val name = normalizeTagName(trimmed.substring(colonIdx + 1))
      return if (name.isEmpty()) null else ParsedTagInput(explicitNamespace = ns, name = name)
    }
  }

  val name = normalizeTagName(trimmed)
  return if (name.isEmpty()) null else ParsedTagInput(explicitNamespace = null, name = name)
}

fun parseTagInputs(raw: String): List<ParsedTagInput> {
  if (raw.isBlank()) return emptyList()
  val seen = LinkedHashSet<ParsedTagInput>()
  for (token in raw.trim().split(splitTokensRegex)) {
    parseTagInput(token)?.let(seen::add)
  }
  return seen.toList()
}

fun normalizeTagName(raw: String): String =
  raw
    .trim()
    .lowercase()
    .replace(multiWhitespaceRegex, "_")
    .replace(multiUnderscoreRegex, "_")
    .trim('_')

/**
 * Deterministic legacy tag ID used only when replaying v1 op-log records that lacked a `tagId`.
 */
fun legacyTagId(namespace: TagNamespace, normalizedName: String): String =
  "legacy:${namespace.key}:$normalizedName"

fun formatTagsForInput(tags: Collection<TagEntity>): String =
  tags.sorted().joinToString(" ") { it.displayText }
