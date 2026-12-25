package lt.ongsa.heliotrope.android.domain

import java.nio.ByteBuffer
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.detectMimeFromBytes
import lt.ongsa.heliotrope.android.domain.util.extractUrlsFromText
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTag
import lt.ongsa.heliotrope.android.domain.util.parseTags
import lt.ongsa.heliotrope.android.domain.util.parseTweetRef
import lt.ongsa.heliotrope.android.domain.util.probeImageDimensions
import lt.ongsa.heliotrope.android.domain.util.suggestArtistTagFromUrl
import lt.ongsa.heliotrope.android.domain.util.toOrigTwimgUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainUtilsTest {
  @Test
  fun parseTagSupportsNamespacesShorthandsAndNormalization() {
    assertEquals(Tag(TagNamespace.ARTIST, "mika_pikazo"), parseTag("Artist:Mika Pikazo"))
    assertEquals(Tag(TagNamespace.ARTIST, "mika_pikazo"), parseTag("art:mika__pikazo"))
    assertEquals(Tag(TagNamespace.CHARACTER, "hatsune_miku"), parseTag("char:Hatsune Miku"))
    assertEquals(Tag(TagNamespace.COPYRIGHT, "vocaloid"), parseTag("copy:Vocaloid"))
    assertEquals(Tag(TagNamespace.META, "highres"), parseTag("meta:HIGHRES"))
    assertEquals(Tag(TagNamespace.GENERAL, "blue_eyes"), parseTag("Blue_Eyes"))
  }

  @Test
  fun parseTagsDeduplicatesAndPreservesOrder() {
    val parsed = parseTags("art:alice, blue_eyes   artist:alice   char:bob")
    assertEquals(
      listOf(
        Tag(TagNamespace.ARTIST, "alice"),
        Tag(TagNamespace.GENERAL, "blue_eyes"),
        Tag(TagNamespace.CHARACTER, "bob"),
      ),
      parsed,
    )
  }

  @Test
  fun urlNormalizerCleansTwitterAndTrackingParams() {
    val shareText = "Check this out! https://twitter.com/Some_Artist/status/1842123456789?s=20&t=abc)."
    val urls = extractUrlsFromText(shareText)
    assertEquals(listOf("https://x.com/Some_Artist/status/1842123456789"), urls)

    val ref = parseTweetRef(shareText)
    assertNotNull(ref)
    assertEquals("1842123456789", ref!!.tweetId)
    assertEquals("Some_Artist", ref.username)
    assertEquals(Tag(TagNamespace.ARTIST, "some_artist"), suggestArtistTagFromUrl(shareText))

    val pixiv = normalizeUrl("https://www.pixiv.net/en/artworks/12345?utm_source=twitter&p=2")
    assertEquals("https://www.pixiv.net/en/artworks/12345?p=2", pixiv)
  }

  @Test
  fun toOrigTwimgUrlPreservesFormatAndUpgradesName() {
    assertEquals(
      "https://pbs.twimg.com/media/Abc123?format=png&name=orig" to "png",
      toOrigTwimgUrl("https://pbs.twimg.com/media/Abc123.png?name=large"),
    )
    assertEquals(
      "https://pbs.twimg.com/media/Xyz999?format=jpg&name=orig" to "jpg",
      toOrigTwimgUrl("https://pbs.twimg.com/media/Xyz999?format=jpg&name=900x900"),
    )
  }

  @Test
  fun probeImageDimensionsReadsPngAndJpegHeaders() {
    val pngBuf = ByteBuffer.allocate(24)
      .put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
      .putInt(13)
      .put("IHDR".toByteArray(Charsets.US_ASCII))
      .putInt(2048)
      .putInt(1536)
      .array()

    assertEquals("image/png", detectMimeFromBytes(pngBuf))
    assertEquals(ImageDimensions(2048, 1536), probeImageDimensions(pngBuf))

    val jpgBuf = ByteBuffer.allocate(15)
      .put(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte()))
      .putShort(9) // segment length
      .put(8) // precision
      .putShort(720) // height
      .putShort(1280) // width
      .put(1) // components
      .put(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
      .array()

    assertEquals("image/jpeg", detectMimeFromBytes(jpgBuf))
    assertEquals(ImageDimensions(1280, 720), probeImageDimensions(jpgBuf))
  }

  @Test
  fun ulidIsMonotonicWithinSameMillisecond() {
    val a = nextUlid(1_700_000_000_000L)
    val b = nextUlid(1_700_000_000_000L)
    val c = nextUlid(1_700_000_000_000L)
    assertEquals(26, a.length)
    assertTrue(a < b)
    assertTrue(b < c)
  }
}
