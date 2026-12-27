package lt.ongsa.heliotrope.android.domain

import java.nio.ByteBuffer
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.detectMimeFromBytes
import lt.ongsa.heliotrope.android.domain.util.extractUrlsFromText
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInput
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.domain.util.parseTweetRef
import lt.ongsa.heliotrope.android.domain.util.probeImageDimensions
import lt.ongsa.heliotrope.android.domain.util.suggestArtistTagFromUrl
import lt.ongsa.heliotrope.android.domain.util.toOrigTwimgUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainUtilsTest {
  @Test
  fun parseTagInputPreservesExplicitVsImplicitNamespace() {
    assertEquals(ParsedTagInput(TagNamespace.ARTIST, "mika_pikazo"), parseTagInput("Artist:Mika Pikazo"))
    assertEquals(ParsedTagInput(TagNamespace.ARTIST, "mika_pikazo"), parseTagInput("art:mika__pikazo"))
    assertEquals(ParsedTagInput(TagNamespace.CHARACTER, "hatsune_miku"), parseTagInput("char:Hatsune Miku"))
    assertEquals(ParsedTagInput(TagNamespace.COPYRIGHT, "vocaloid"), parseTagInput("copy:Vocaloid"))
    assertEquals(ParsedTagInput(TagNamespace.META, "highres"), parseTagInput("meta:HIGHRES"))

    val bare = parseTagInput("Blue_Eyes")
    assertNotNull(bare)
    assertNull(bare!!.explicitNamespace)
    assertEquals("blue_eyes", bare.name)
    assertEquals(TagNamespace.GENERAL, bare.effectiveNamespace)
  }

  @Test
  fun parseTagInputsDeduplicatesAndPreservesOrder() {
    val parsed = parseTagInputs("art:alice, blue_eyes   artist:alice   char:bob")
    assertEquals(
      listOf(
        ParsedTagInput(TagNamespace.ARTIST, "alice"),
        ParsedTagInput(null, "blue_eyes"),
        ParsedTagInput(TagNamespace.CHARACTER, "bob"),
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
    assertEquals(ParsedTagInput(TagNamespace.ARTIST, "some_artist"), suggestArtistTagFromUrl(shareText))

    val pixiv = normalizeUrl("https://www.pixiv.net/en/artworks/12345?utm_source=twitter&p=2")
    assertEquals("https://www.pixiv.net/en/artworks/12345?p=2", pixiv)

    val photoUrl = "https://x.com/Some_Artist/status/1842123456789/photo/3?s=20"
    val photoRef = parseTweetRef(photoUrl)
    assertNotNull(photoRef)
    assertEquals(3, photoRef!!.photoIndex)
    assertEquals("https://x.com/Some_Artist/status/1842123456789", photoRef.canonicalUrl)
    assertEquals("https://x.com/Some_Artist/status/1842123456789", normalizeUrl(photoUrl))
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
      .putShort(9)
      .put(8)
      .putShort(720)
      .putShort(1280)
      .put(1)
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
