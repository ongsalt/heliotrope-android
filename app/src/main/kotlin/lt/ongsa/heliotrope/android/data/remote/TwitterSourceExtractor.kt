package lt.ongsa.heliotrope.android.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lt.ongsa.heliotrope.android.domain.util.TweetRef
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTweetRef
import lt.ongsa.heliotrope.android.domain.util.suggestArtistTagFromHandle
import lt.ongsa.heliotrope.android.domain.util.toOrigTwimgUrl

private val twitterJson = Json { ignoreUnknownKeys = true }
private val trailingTcoRegex = Regex("""(?:\s+https?://t\.co/[A-Za-z0-9]+)+\s*$""")

/**
 * Individual backend strategy for Twitter/X extraction (e.g. vxtwitter, fxtwitter).
 */
interface TweetBackend {
  val name: String
  fun fetch(ref: TweetRef): SourceExtractionResult
}

/**
 * Twitter/X [SourceExtractor] using `vxtwitter` primary -> `fxtwitter` secondary fallback.
 */
class TwitterSourceExtractor(
  private val backends: List<TweetBackend> = listOf(VxTwitterBackend(), FxTwitterBackend()),
) : SourceExtractor {
  override val id: String = "twitter"
  override val displayName: String = "Twitter / X"

  override fun canHandle(input: String): Boolean = parseTweetRef(input) != null

  override suspend fun extract(input: String): SourceExtractionResult = withContext(Dispatchers.IO) {
    val ref = parseTweetRef(input)
      ?: return@withContext SourceExtractionResult(
        extractorId = id,
        backendName = "none",
        status = ExtractionStatus.ERROR,
        canonicalSources = listOf(normalizeUrl(input)).filter { it.isNotEmpty() },
        error = "Not a recognized Twitter/X status URL",
      )

    val attempts = ArrayList<SourceExtractionResult>(backends.size)
    for (backend in backends) {
      val result = backend.fetch(ref)
      if (result.status == ExtractionStatus.OK) return@withContext result
      attempts.add(result)
    }

    val best = attempts.firstOrNull {
      it.status == ExtractionStatus.NEEDS_AUTH ||
        it.status == ExtractionStatus.NO_IMAGES ||
        it.status == ExtractionStatus.NOT_FOUND
    } ?: attempts.first()

    best.copy(
      error = attempts.joinToString(" | ") { "${it.backendName}: ${it.error ?: it.status}" },
    )
  }
}

class VxTwitterBackend : TweetBackend {
  override val name: String = "vxtwitter"

  override fun fetch(ref: TweetRef): SourceExtractionResult {
    val user = ref.username ?: "i"
    val resp = httpGetJsonText("https://api.vxtwitter.com/$user/status/${ref.tweetId}")
    return parseVxTwitterResponse(ref, resp.statusCode, resp.body, resp.error)
  }
}

class FxTwitterBackend : TweetBackend {
  override val name: String = "fxtwitter"

  override fun fetch(ref: TweetRef): SourceExtractionResult {
    val user = ref.username ?: "i"
    val resp = httpGetJsonText("https://api.fxtwitter.com/$user/status/${ref.tweetId}")
    return parseFxTwitterResponse(ref, resp.statusCode, resp.body, resp.error)
  }
}

internal fun parseVxTwitterResponse(
  ref: TweetRef,
  httpStatus: Int,
  rawBody: String?,
  transportError: String?,
): SourceExtractionResult {
  val root = rawBody?.let { runCatching { twitterJson.parseToJsonElement(it).jsonObject }.getOrNull() }
  if (root == null || !root.containsKey("tweetID")) {
    val msg = root?.stringOrNull("error") ?: transportError ?: "HTTP $httpStatus (invalid vxtwitter response)"
    return SourceExtractionResult(
      extractorId = "twitter",
      backendName = "vxtwitter",
      status = classifyRemoteError(msg, httpStatus),
      canonicalSources = listOf(ref.canonicalUrl),
      suggestedTags = listOfNotNull(suggestArtistTagFromHandle(ref.username)),
      error = msg,
    )
  }

  val handle = root.stringOrNull("user_screen_name") ?: ref.username
  val tweetId = root.stringOrNull("tweetID") ?: ref.tweetId
  val canonical = "https://x.com/${handle ?: "i"}/status/$tweetId"
  val note = cleanTweetNote(root.stringOrNull("text"))
  val sensitive = root.booleanOrNull("possibly_sensitive")

  val mediaArray = root["media_extended"] as? JsonArray
  val images = ArrayList<RemoteImageCandidate>()
  var hasUnsupported = false

  mediaArray?.forEach { elem ->
    val obj = elem as? JsonObject ?: return@forEach
    val type = obj.stringOrNull("type")?.lowercase()
    if (type == "video" || type == "gif") {
      hasUnsupported = true
      return@forEach
    }
    if (type != "image") return@forEach
    val rawUrl = obj.stringOrNull("url") ?: return@forEach
    val (origUrl, ext) = toOrigTwimgUrl(rawUrl)
    val sizeObj = obj["size"] as? JsonObject
    images.add(
      RemoteImageCandidate(
        index = images.size,
        url = origUrl,
        ext = ext,
        width = sizeObj?.intOrNull("width"),
        height = sizeObj?.intOrNull("height"),
        altText = obj.stringOrNull("altText")?.takeIf { it.isNotBlank() },
      ),
    )
  }

  return SourceExtractionResult(
    extractorId = "twitter",
    backendName = "vxtwitter",
    status = if (images.isNotEmpty()) ExtractionStatus.OK else ExtractionStatus.NO_IMAGES,
    canonicalSources = listOf(canonical),
    suggestedTags = listOfNotNull(suggestArtistTagFromHandle(handle)),
    note = note,
    images = images,
    hasUnsupportedMedia = hasUnsupported,
    possiblySensitive = sensitive,
  )
}

internal fun parseFxTwitterResponse(
  ref: TweetRef,
  httpStatus: Int,
  rawBody: String?,
  transportError: String?,
): SourceExtractionResult {
  val root = rawBody?.let { runCatching { twitterJson.parseToJsonElement(it).jsonObject }.getOrNull() }
  val tweet = root?.get("tweet") as? JsonObject
  if (tweet == null) {
    val code = root?.intOrNull("code") ?: httpStatus
    val msg = root?.stringOrNull("message") ?: transportError ?: "HTTP $httpStatus (invalid fxtwitter response)"
    return SourceExtractionResult(
      extractorId = "twitter",
      backendName = "fxtwitter",
      status = classifyRemoteError(msg, code),
      canonicalSources = listOf(ref.canonicalUrl),
      suggestedTags = listOfNotNull(suggestArtistTagFromHandle(ref.username)),
      error = msg,
    )
  }

  val author = tweet["author"] as? JsonObject
  val handle = author?.stringOrNull("screen_name") ?: ref.username
  val tweetId = tweet.stringOrNull("id") ?: ref.tweetId
  val canonical = "https://x.com/${handle ?: "i"}/status/$tweetId"
  val note = cleanTweetNote(tweet.stringOrNull("text"))
  val sensitive = tweet.booleanOrNull("possibly_sensitive")

  val media = tweet["media"] as? JsonObject
  val photos = media?.get("photos") as? JsonArray
  val videos = media?.get("videos") as? JsonArray
  val images = ArrayList<RemoteImageCandidate>()

  photos?.forEach { elem ->
    val obj = elem as? JsonObject ?: return@forEach
    val rawUrl = obj.stringOrNull("url") ?: return@forEach
    val (origUrl, ext) = toOrigTwimgUrl(rawUrl)
    images.add(
      RemoteImageCandidate(
        index = images.size,
        url = origUrl,
        ext = ext,
        width = obj.intOrNull("width"),
        height = obj.intOrNull("height"),
        altText = obj.stringOrNull("altText")?.takeIf { it.isNotBlank() },
      ),
    )
  }

  return SourceExtractionResult(
    extractorId = "twitter",
    backendName = "fxtwitter",
    status = if (images.isNotEmpty()) ExtractionStatus.OK else ExtractionStatus.NO_IMAGES,
    canonicalSources = listOf(canonical),
    suggestedTags = listOfNotNull(suggestArtistTagFromHandle(handle)),
    note = note,
    images = images,
    hasUnsupportedMedia = !videos.isNullOrEmpty(),
    possiblySensitive = sensitive,
  )
}

internal fun cleanTweetNote(text: String?): String? {
  if (text.isNullOrBlank()) return null
  return text.replace(trailingTcoRegex, "").trim().ifEmpty { null }
}

private fun JsonObject.stringOrNull(key: String): String? =
  this[key]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }

private fun JsonObject.intOrNull(key: String): Int? =
  this[key]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }

private fun JsonObject.booleanOrNull(key: String): Boolean? =
  this[key]?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() }
