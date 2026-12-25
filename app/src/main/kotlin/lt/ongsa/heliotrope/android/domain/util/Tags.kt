package lt.ongsa.heliotrope.android.domain.util

import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

private val multiWhitespaceRegex = Regex("\\s+")
private val multiUnderscoreRegex = Regex("_+")
private val splitTokensRegex = Regex("[\\s,]+")

fun parseTag(raw: String): Tag? {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return null

  val colonIdx = trimmed.indexOf(':')
  if (colonIdx > 0 && colonIdx < trimmed.lastIndex) {
    val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
    if (ns != null) {
      val name = normalizeTagName(trimmed.substring(colonIdx + 1))
      return if (name.isEmpty()) null else Tag(ns, name)
    }
  }

  val name = normalizeTagName(trimmed)
  return if (name.isEmpty()) null else Tag(TagNamespace.GENERAL, name)
}

fun parseTags(raw: String): List<Tag> {
  if (raw.isBlank()) return emptyList()
  val seen = LinkedHashSet<Tag>()
  for (token in raw.trim().split(splitTokensRegex)) {
    parseTag(token)?.let(seen::add)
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

fun formatTagsForInput(tags: Collection<Tag>): String =
  tags.sorted().joinToString(" ") { it.displayText }
