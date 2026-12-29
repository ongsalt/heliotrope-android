package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchQueryUtilsTest {

  @Test
  fun formatFiltersToQuery_formatsTagsAndTerms() {
    val artist = TagEntity(id = "t1", namespace = TagNamespace.ARTIST, name = "mika_pikazo")
    val general = TagEntity(id = "t2", namespace = TagNamespace.GENERAL, name = "blue_hair")
    val term = SearchFilter.ByTerm(term = "miku", namespace = TagNamespace.CHARACTER)

    val formatted = formatFiltersToQuery(
      listOf(
        SearchFilter.ByTag(artist),
        SearchFilter.ByTag(general),
        term,
      ),
    )

    assertEquals("artist:mika_pikazo blue_hair character:miku", formatted)
  }

  @Test
  fun extractActiveTokenAtCursor_returnsNullWhenEmptyOrOnWhitespace() {
    assertNull(extractActiveTokenAtCursor("", 0))
    assertNull(extractActiveTokenAtCursor("   ", 1))
    assertNull(extractActiveTokenAtCursor("artist:mika ", 12))
    assertNull(extractActiveTokenAtCursor("artist:mika  blue", 12))
  }

  @Test
  fun extractActiveTokenAtCursor_extractsTokenInMiddleOrEnd() {
    val endTok = extractActiveTokenAtCursor("artist:mika char:mi", 19)
    assertEquals(ActiveSearchToken(raw = "char:mi", start = 12, end = 19), endTok)

    val midTok = extractActiveTokenAtCursor("artist:mika blue_hair", 5)
    assertEquals(ActiveSearchToken(raw = "artist:mika", start = 0, end = 11), midTok)

    val nsOnly = extractActiveTokenAtCursor("artist:", 7)
    assertEquals(ActiveSearchToken(raw = "artist:", start = 0, end = 7), nsOnly)
  }

  @Test
  fun replaceActiveToken_replacesPartialTagAndAppendsSpace() {
    val initial = TextFieldValue("artist:mika ch", selection = TextRange(14))
    val next = replaceActiveToken(initial, replacement = "character:hatsune_miku", appendSpace = true)
    assertEquals("artist:mika character:hatsune_miku ", next.text)
    assertEquals(TextRange(next.text.length), next.selection)
  }

  @Test
  fun replaceActiveToken_preservesFollowingTokensWithoutDuplicateSpaces() {
    val initial = TextFieldValue("art:mi blue_hair", selection = TextRange(6))
    val next = replaceActiveToken(initial, replacement = "artist:mika_pikazo", appendSpace = true)
    assertEquals("artist:mika_pikazo blue_hair", next.text)
    assertEquals(TextRange("artist:mika_pikazo ".length), next.selection)
  }

  @Test
  fun insertNamespacePrefix_replacesPartialPrefixOrAddsSpaceAfterTag() {
    val partial = TextFieldValue("ar", selection = TextRange(2))
    val replaced = insertNamespacePrefix(partial, TagNamespace.ARTIST)
    assertEquals("artist:", replaced.text)
    assertEquals(TextRange(7), replaced.selection)

    val afterTag = TextFieldValue("blue_hair", selection = TextRange(9))
    val appended = insertNamespacePrefix(afterTag, TagNamespace.CHARACTER)
    assertEquals("blue_hair character:", appended.text)
    assertEquals(TextRange(20), appended.selection)

    val swapEmptyPrefix = TextFieldValue("artist:", selection = TextRange(7))
    val swapped = insertNamespacePrefix(swapEmptyPrefix, TagNamespace.COPYRIGHT)
    assertEquals("copyright:", swapped.text)
    assertEquals(TextRange(10), swapped.selection)
  }

  @Test
  fun matchingNamespacePrefixes_onlyMatchesPartialUnqualifiedTokens() {
    assertEquals(listOf(TagNamespace.ARTIST), matchingNamespacePrefixes("ar"))
    assertEquals(listOf(TagNamespace.CHARACTER, TagNamespace.COPYRIGHT), matchingNamespacePrefixes("c"))
    assertEquals(emptyList<TagNamespace>(), matchingNamespacePrefixes("artist:"))
    assertEquals(emptyList<TagNamespace>(), matchingNamespacePrefixes(""))
  }
}
