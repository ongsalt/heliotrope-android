package lt.ongsa.heliotrope.android.data

import kotlinx.coroutines.test.runTest
import lt.ongsa.heliotrope.android.data.remote.ExtractionStatus
import lt.ongsa.heliotrope.android.data.remote.RemoteImageCandidate
import lt.ongsa.heliotrope.android.data.remote.SourceExtractionResult
import lt.ongsa.heliotrope.android.data.remote.SourceExtractor
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.remote.TweetBackend
import lt.ongsa.heliotrope.android.data.remote.TwitterSourceExtractor
import lt.ongsa.heliotrope.android.data.remote.parseFxTwitterResponse
import lt.ongsa.heliotrope.android.data.remote.parseVxTwitterResponse
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.TweetRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceExtractorTest {
  @Test
  fun parseVxTwitterExtractsOrigImagesAndCleansTrailingTcoNote() {
    val ref = TweetRef("555", "maker", "https://x.com/maker/status/555")
    val body = """
      {
        "tweetID": "555",
        "user_screen_name": "Maker_Art",
        "text": "New sketch! https://t.co/AbCd123",
        "possibly_sensitive": false,
        "media_extended": [
          {"type": "video", "url": "https://video.twimg.com/x.mp4"},
          {"type": "image", "url": "https://pbs.twimg.com/media/AAA.png", "size": {"width": 1200, "height": 1600}, "altText": "sketch"}
        ]
      }
    """.trimIndent()

    val res = parseVxTwitterResponse(ref, 200, body, null)
    assertEquals(ExtractionStatus.OK, res.status)
    assertEquals("vxtwitter", res.backendName)
    assertEquals(listOf("https://x.com/Maker_Art/status/555"), res.canonicalSources)
    assertEquals(listOf(ParsedTagInput(TagNamespace.ARTIST, "maker_art")), res.suggestedTags)
    assertEquals("New sketch!", res.note)
    assertTrue(res.hasUnsupportedMedia)
    assertEquals(1, res.images.size)
    assertEquals("https://pbs.twimg.com/media/AAA?format=png&name=orig", res.images[0].url)
    assertEquals("sketch", res.images[0].altText)
  }

  @Test
  fun parseFxTwitterHandlesNotFoundAndMultiImage() {
    val ref = TweetRef("777", "artist", "https://x.com/artist/status/777")
    val missing = parseFxTwitterResponse(ref, 404, """{"code":404,"message":"NOT_FOUND"}""", "HTTP 404")
    assertEquals(ExtractionStatus.NOT_FOUND, missing.status)

    val okBody = """
      {
        "code": 200,
        "tweet": {
          "id": "777",
          "text": "Set of two",
          "author": {"screen_name": "artist"},
          "media": {
            "photos": [
              {"url": "https://pbs.twimg.com/media/One.jpg", "width": 800, "height": 800},
              {"url": "https://pbs.twimg.com/media/Two.png", "width": 1000, "height": 1500}
            ]
          }
        }
      }
    """.trimIndent()
    val ok = parseFxTwitterResponse(ref, 200, okBody, null)
    assertEquals(ExtractionStatus.OK, ok.status)
    assertEquals(2, ok.images.size)
    assertEquals("png", ok.images[1].ext)
  }

  @Test
  fun twitterExtractorFallsBackFromPrimaryToSecondaryBackend() = runTest {
    val failingPrimary = object : TweetBackend {
      override val name = "vxtwitter"
      override fun fetch(ref: TweetRef) = SourceExtractionResult(
        extractorId = "twitter",
        backendName = name,
        status = ExtractionStatus.ERROR,
        canonicalSources = listOf(ref.canonicalUrl),
        error = "timeout",
      )
    }
    val workingSecondary = object : TweetBackend {
      override val name = "fxtwitter"
      override fun fetch(ref: TweetRef) = SourceExtractionResult(
        extractorId = "twitter",
        backendName = name,
        status = ExtractionStatus.OK,
        canonicalSources = listOf(ref.canonicalUrl),
        images = listOf(RemoteImageCandidate(0, "https://pbs.twimg.com/media/Fallback?format=jpg&name=orig", "jpg")),
      )
    }

    val extractor = TwitterSourceExtractor(listOf(failingPrimary, workingSecondary))
    val result = extractor.extract("https://x.com/someone/status/123456")
    assertEquals(ExtractionStatus.OK, result.status)
    assertEquals("fxtwitter", result.backendName)
  }

  @Test
  fun registryRoutesToMultiplePluggableProviders() = runTest {
    val fakePixiv = object : SourceExtractor {
      override val id = "pixiv"
      override val displayName = "Pixiv"
      override fun canHandle(input: String) = input.contains("pixiv.net/artworks/")
      override suspend fun extract(input: String) = SourceExtractionResult(
        extractorId = id,
        backendName = "pixiv_stub",
        status = ExtractionStatus.OK,
        canonicalSources = listOf(input),
        suggestedTags = listOf(ParsedTagInput(TagNamespace.ARTIST, "pixiv_user")),
        images = listOf(
          RemoteImageCandidate(
            index = 0,
            url = "https://i.pximg.net/img-original/img/123_p0.png",
            ext = "png",
            headers = mapOf("Referer" to "https://www.pixiv.net/"),
          ),
        ),
      )
    }

    val registry = SourceExtractorRegistry(listOf(TwitterSourceExtractor(), fakePixiv))
    assertEquals("twitter", registry.findExtractor("https://x.com/a/status/1")?.id)
    assertEquals("pixiv", registry.findExtractor("https://www.pixiv.net/artworks/42")?.id)

    val extracted = registry.extract("https://www.pixiv.net/artworks/42")
    assertNotNull(extracted)
    assertEquals("https://www.pixiv.net/", extracted!!.images.first().headers["Referer"])
  }
}
