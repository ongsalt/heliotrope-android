package lt.ongsa.heliotrope.android.domain.util

import java.net.URI
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

data class TweetRef(
  val tweetId: String,
  val username: String?,
  val rawUrl: String,
  /** Optional 1-based photo index (`1..4`) parsed from `.../status/<id>/photo/<N>`. */
  val photoIndex: Int? = null,
) {
  val canonicalUrl: String
    get() = "https://x.com/${username ?: "i"}/status/$tweetId"
}

private val urlRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
private val tweetUrlRegex = Regex(
  """https?://(?:(?:www|mobile|m)\.)?(?:twitter\.com|x\.com|fxtwitter\.com|fixupx\.com|vxtwitter\.com|fixvx\.com|twittpr\.com)/(?:([A-Za-z0-9_]{1,30})|i/web)/status(?:es)?/(\d+)(?:/photo/([1-4]))?""",
  RegexOption.IGNORE_CASE,
)
private val handleSanitizeRegex = Regex("""[^a-z0-9_]""")
private val trailingPunctuation = setOf('.', ',', ')', ']', '>', ';', '!', '?')
private val trackingParams = setOf(
  "s", "t", "ref_src", "ref_url", "fbclid", "igshid", "si", "feature",
)

fun extractUrlsFromText(text: String): List<String> {
  val seen = LinkedHashSet<String>()
  for (match in urlRegex.findAll(text)) {
    var candidate = match.value.trim()
    while (candidate.isNotEmpty() && candidate.last() in trailingPunctuation) {
      candidate = candidate.dropLast(1)
    }
    if (candidate.isNotEmpty()) {
      seen.add(normalizeUrl(candidate))
    }
  }
  return seen.toList()
}

fun parseTweetRef(textOrUrl: String): TweetRef? {
  val match = tweetUrlRegex.find(textOrUrl) ?: return null
  val rawUser = match.groupValues[1].ifBlank { null }
  val user = if (rawUser.equals("i", ignoreCase = true)) null else rawUser
  val id = match.groupValues[2]
  val photoIndex = match.groupValues.getOrNull(3)?.toIntOrNull()
  return TweetRef(tweetId = id, username = user, rawUrl = match.value, photoIndex = photoIndex)
}

fun normalizeUrl(rawUrl: String): String {
  val trimmed = rawUrl.trim()
  if (trimmed.isEmpty()) return ""

  parseTweetRef(trimmed)?.let { return it.canonicalUrl }

  return try {
    val uri = URI(trimmed)
    val scheme = uri.scheme?.lowercase() ?: return trimmed
    if (scheme != "http" && scheme != "https") return trimmed
    val host = uri.host?.lowercase() ?: return trimmed

    val cleanQuery = uri.rawQuery
      ?.takeIf { it.isNotBlank() }
      ?.split('&')
      ?.filter { pair ->
        val key = pair.substringBefore('=').lowercase()
        key.isNotEmpty() && !key.startsWith("utm_") && key !in trackingParams
      }
      ?.joinToString("&")
      ?.ifEmpty { null }

    URI(scheme, uri.userInfo, host, uri.port, uri.path, cleanQuery, uri.fragment).toASCIIString()
  } catch (_: Exception) {
    trimmed
  }
}

fun suggestArtistTagFromUrl(urlOrText: String): ParsedTagInput? =
  parseTweetRef(urlOrText)?.username?.let(::suggestArtistTagFromHandle)

fun suggestArtistTagFromHandle(handle: String?): ParsedTagInput? {
  if (handle.isNullOrBlank()) return null
  val clean = handle.trim().removePrefix("@").lowercase().replace(handleSanitizeRegex, "")
  return if (clean.isEmpty()) null else ParsedTagInput(TagNamespace.ARTIST, clean)
}

fun toOrigTwimgUrl(url: String): Pair<String, String> =
  try {
    val uri = URI(url)
    val host = uri.host?.lowercase().orEmpty()
    val path = uri.path.orEmpty()
    if (host == "pbs.twimg.com" && path.contains("/media/")) {
      var cleanPath = path
      var ext = "jpg"
      val dotIdx = path.lastIndexOf('.')
      val slashIdx = path.lastIndexOf('/')
      if (dotIdx > slashIdx && dotIdx < path.lastIndex) {
        ext = path.substring(dotIdx + 1).lowercase()
        cleanPath = path.substring(0, dotIdx)
      } else {
        val formatParam = uri.rawQuery
          ?.split('&')
          ?.firstOrNull { it.startsWith("format=", ignoreCase = true) }
          ?.substringAfter('=')
          ?.lowercase()
        if (!formatParam.isNullOrBlank()) ext = formatParam
      }
      if (ext == "jpeg") ext = "jpg"
      "https://pbs.twimg.com$cleanPath?format=$ext&name=orig" to ext
    } else {
      url to guessExtensionFromUrlPath(path)
    }
  } catch (_: Exception) {
    url to "jpg"
  }

private fun guessExtensionFromUrlPath(path: String): String =
  when (val ext = path.substringAfterLast('.', "").lowercase()) {
    "jpeg", "jpg" -> "jpg"
    "png", "webp", "avif", "heic" -> ext
    else -> "jpg"
  }
