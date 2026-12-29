package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor

/**
 * Searchable namespace prefixes surfaced in the search editor strip and prefix autocomplete.
 * General tags need no explicit prefix.
 */
val SearchableNamespaces: List<TagNamespace> = listOf(
  TagNamespace.ARTIST,
  TagNamespace.CHARACTER,
  TagNamespace.COPYRIGHT,
  TagNamespace.META,
)

data class ActiveSearchToken(
  val raw: String,
  val start: Int,
  val end: Int,
)

/**
 * Formats active [SearchFilter]s back into a whitespace-separated query string suitable for
 * editing in the Search Editor.
 */
fun formatFiltersToQuery(filters: List<SearchFilter>): String =
  filters.joinToString(" ") { filter ->
    when (filter) {
      is SearchFilter.ByTag -> filter.tag.displayText
      is SearchFilter.ByTerm -> filter.displayText
    }
  }

/**
 * Returns the hidden-namespace label and semantic [TagNamespace] for a single [SearchFilter]
 * (used by the compact Search Results pill).
 */
fun searchFilterHiddenNamespaceLabel(filter: SearchFilter): Pair<String, TagNamespace?> =
  when (filter) {
    is SearchFilter.ByTag -> filter.tag.name to filter.tag.namespace
    is SearchFilter.ByTerm -> filter.term to filter.namespace
  }

/**
 * Extracts the non-whitespace token currently touching [cursor] (inclusive of start and end).
 *
 * Returns `null` when the text is empty, when a selection range is non-empty, or when the cursor
 * sits on whitespace between tokens — ensuring autocomplete stays hidden when idle/empty.
 */
fun extractActiveTokenAtCursor(
  text: String,
  cursor: Int,
  selectionLength: Int = 0,
): ActiveSearchToken? {
  if (text.isEmpty() || selectionLength != 0) return null
  val pos = cursor.coerceIn(0, text.length)

  val onLeftToken = pos > 0 && !isTokenDelimiter(text[pos - 1])
  val onRightToken = pos < text.length && !isTokenDelimiter(text[pos])
  if (!onLeftToken && !onRightToken) return null

  var start = pos
  while (start > 0 && !isTokenDelimiter(text[start - 1])) {
    start--
  }
  var end = pos
  while (end < text.length && !isTokenDelimiter(text[end])) {
    end++
  }

  val raw = text.substring(start, end)
  return if (raw.isEmpty()) null else ActiveSearchToken(raw = raw, start = start, end = end)
}

/**
 * Replaces the active token at the cursor (or inserts at the cursor/selection) with [replacement].
 * When [appendSpace] is `true`, ensures a single trailing space after [replacement] so the user
 * can immediately start typing the next tag.
 */
fun replaceActiveToken(
  value: TextFieldValue,
  replacement: String,
  appendSpace: Boolean,
): TextFieldValue {
  val text = value.text
  val selStart = minOf(value.selection.start, value.selection.end).coerceIn(0, text.length)
  val selEnd = maxOf(value.selection.start, value.selection.end).coerceIn(0, text.length)

  val active = if (selStart == selEnd) extractActiveTokenAtCursor(text, selStart) else null
  val replaceStart = active?.start ?: selStart
  val replaceEnd = active?.end ?: selEnd

  val before = text.substring(0, replaceStart)
  val after = text.substring(replaceEnd)
  val needsLeadingSpace = active == null && before.isNotEmpty() && !isTokenDelimiter(before.last())
  val needsTrailingSpace = appendSpace && (after.isEmpty() || !isTokenDelimiter(after.first()))

  val prefix = if (needsLeadingSpace) " " else ""
  val suffix = if (needsTrailingSpace) " " else ""
  val inserted = prefix + replacement + suffix
  val nextText = before + inserted + after

  // If after already starts with whitespace and appendSpace is true, step cursor past that space.
  val cursorPos = if (appendSpace && !needsTrailingSpace && after.isNotEmpty() && isTokenDelimiter(after.first())) {
    before.length + inserted.length + 1
  } else {
    before.length + inserted.length
  }

  return TextFieldValue(
    text = nextText,
    selection = TextRange(cursorPos.coerceIn(0, nextText.length)),
  )
}

/**
 * Inserts a namespace prefix like `"artist:"` at the cursor.
 * - If the active token is already a partial namespace prefix (without `:`) matching [namespace],
 *   replaces it with `"${namespace.key}:"`.
 * - Otherwise inserts `"${namespace.key}:"` at the cursor, adding a leading space if the cursor
 *   touches another token so the existing tag is preserved.
 */
fun insertNamespacePrefix(
  value: TextFieldValue,
  namespace: TagNamespace,
): TextFieldValue {
  val prefixText = "${namespace.key}:"
  val text = value.text
  val selStart = minOf(value.selection.start, value.selection.end).coerceIn(0, text.length)
  val selEnd = maxOf(value.selection.start, value.selection.end).coerceIn(0, text.length)
  val active = if (selStart == selEnd) extractActiveTokenAtCursor(text, selStart) else null

  if (active != null) {
    val lowered = active.raw.lowercase()
    val colonIdx = lowered.indexOf(':')
    // Replace partial prefix (e.g. "ar" -> "artist:") or swap an empty prefix (e.g. "char:" -> "artist:").
    val isPartialPrefix = colonIdx == -1 && namespace.key.startsWith(lowered)
    val isEmptyPrefix = colonIdx == lowered.lastIndex &&
      TagNamespace.fromKeyOrShorthand(lowered.substring(0, colonIdx)) != null
    if (isPartialPrefix || isEmptyPrefix) {
      return replaceActiveToken(value, replacement = prefixText, appendSpace = false)
    }
  }

  val before = text.substring(0, selStart)
  val after = text.substring(selEnd)
  val needsLeadingSpace = before.isNotEmpty() && !isTokenDelimiter(before.last())
  val inserted = (if (needsLeadingSpace) " " else "") + prefixText
  val nextText = before + inserted + after
  val cursorPos = before.length + inserted.length
  return TextFieldValue(
    text = nextText,
    selection = TextRange(cursorPos.coerceIn(0, nextText.length)),
  )
}

/**
 * Returns searchable namespaces whose key starts with [rawToken] (only when [rawToken] does not
 * already contain `:` and is non-blank).
 */
fun matchingNamespacePrefixes(rawToken: String): List<TagNamespace> {
  val trimmed = rawToken.trim().lowercase()
  if (trimmed.isEmpty() || ':' in trimmed) return emptyList()
  return SearchableNamespaces.filter { it.key.startsWith(trimmed) }
}

@Immutable
data class SearchQueryPalette(
  val artist: Color,
  val copyright: Color,
  val character: Color,
  val general: Color,
  val meta: Color,
  val neutral: Color,
) {
  fun colorFor(namespace: TagNamespace?): Color =
    when (namespace) {
      TagNamespace.ARTIST -> artist
      TagNamespace.COPYRIGHT -> copyright
      TagNamespace.CHARACTER -> character
      TagNamespace.GENERAL -> general
      TagNamespace.META -> meta
      null -> general
    }
}

@Composable
fun rememberSearchQueryPalette(): SearchQueryPalette {
  val darkTheme = isSystemInDarkTheme()
  val artist = tagAccentColor(TagNamespace.ARTIST, darkTheme)
  val copyright = tagAccentColor(TagNamespace.COPYRIGHT, darkTheme)
  val character = tagAccentColor(TagNamespace.CHARACTER, darkTheme)
  val general = tagAccentColor(TagNamespace.GENERAL, darkTheme)
  val meta = tagAccentColor(TagNamespace.META, darkTheme)
  val neutral = MaterialTheme.colorScheme.onSurface
  return remember(artist, copyright, character, general, meta, neutral) {
    SearchQueryPalette(
      artist = artist,
      copyright = copyright,
      character = character,
      general = general,
      meta = meta,
      neutral = neutral,
    )
  }
}

/**
 * Highlights a booru query string by namespace prefix (`artist:`, `character:`, `copyright:`,
 * `meta:`) and colors bare tags with the general tag accent. Preserves exact character length
 * so [OffsetMapping.Identity] is always safe for [SearchQueryVisualTransformation].
 */
fun buildHighlightedQueryString(
  text: String,
  palette: SearchQueryPalette,
): AnnotatedString = buildAnnotatedString {
  append(text)
  var i = 0
  val n = text.length
  while (i < n) {
    if (isTokenDelimiter(text[i])) {
      i++
      continue
    }
    val start = i
    while (i < n && !isTokenDelimiter(text[i])) {
      i++
    }
    val end = i
    val token = text.substring(start, end)
    val colonIdx = token.indexOf(':')
    val ns = if (colonIdx > 0) {
      TagNamespace.fromKeyOrShorthand(token.substring(0, colonIdx))
    } else {
      null
    }
    if (ns != null) {
      val color = palette.colorFor(ns)
      // Slightly muted prefix (`artist:`), bold vivid tag body (`mika_pikazo`).
      addStyle(
        style = SpanStyle(color = color.copy(alpha = 0.72f), fontWeight = FontWeight.Medium),
        start = start,
        end = start + colonIdx + 1,
      )
      if (start + colonIdx + 1 < end) {
        addStyle(
          style = SpanStyle(color = color, fontWeight = FontWeight.SemiBold),
          start = start + colonIdx + 1,
          end = end,
        )
      }
    } else {
      addStyle(
        style = SpanStyle(color = palette.general, fontWeight = FontWeight.Medium),
        start = start,
        end = end,
      )
    }
  }
}

class SearchQueryVisualTransformation(
  private val palette: SearchQueryPalette,
) : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText =
    TransformedText(
      text = buildHighlightedQueryString(text.text, palette),
      offsetMapping = OffsetMapping.Identity,
    )
}

private fun isTokenDelimiter(ch: Char): Boolean = ch.isWhitespace() || ch == ','
