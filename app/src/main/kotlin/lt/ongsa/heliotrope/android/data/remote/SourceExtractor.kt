package lt.ongsa.heliotrope.android.data.remote

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput

private const val DEFAULT_USER_AGENT = "HeliotropeAndroid/1.0"
private const val DEFAULT_TIMEOUT_MS = 15_000

enum class ExtractionStatus {
  OK,
  NO_IMAGES,
  NEEDS_AUTH,
  NOT_FOUND,
  RATE_LIMITED,
  ERROR,
}

data class RemoteImageCandidate(
  val index: Int,
  val url: String,
  val ext: String,
  val width: Int? = null,
  val height: Int? = null,
  val altText: String? = null,
  /** Optional provider-specific headers needed to download the image (e.g. Referer for Pixiv). */
  val headers: Map<String, String> = emptyMap(),
)

data class SourceExtractionResult(
  val extractorId: String,
  val backendName: String,
  val status: ExtractionStatus,
  val canonicalSources: List<String>,
  val suggestedTags: List<ParsedTagInput> = emptyList(),
  val note: String? = null,
  val images: List<RemoteImageCandidate> = emptyList(),
  val hasUnsupportedMedia: Boolean = false,
  val possiblySensitive: Boolean? = null,
  val error: String? = null,
)

/**
 * Pluggable remote source extractor contract.
 * To add a new site (e.g. Pixiv, Danbooru, Bluesky, Gelbooru), implement this interface
 * and register it in [SourceExtractorRegistry].
 */
interface SourceExtractor {
  val id: String
  val displayName: String

  fun canHandle(input: String): Boolean

  suspend fun extract(input: String): SourceExtractionResult
}

/**
 * Routes shared/pasted URLs to the first matching [SourceExtractor] and downloads candidate media.
 */
class SourceExtractorRegistry(
  val extractors: List<SourceExtractor>,
) {
  fun findExtractor(input: String): SourceExtractor? =
    extractors.firstOrNull { it.canHandle(input) }

  fun canExtract(input: String): Boolean = findExtractor(input) != null

  suspend fun extract(input: String): SourceExtractionResult? {
    val extractor = findExtractor(input) ?: return null
    return extractor.extract(input)
  }

  suspend fun downloadImage(
    candidate: RemoteImageCandidate,
    targetFile: File,
  ): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
      targetFile.parentFile?.mkdirs()
      val conn = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = DEFAULT_TIMEOUT_MS
        readTimeout = DEFAULT_TIMEOUT_MS
        setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
        for ((k, v) in candidate.headers) {
          setRequestProperty(k, v)
        }
        instanceFollowRedirects = true
      }
      try {
        val code = conn.responseCode
        if (code !in 200..299) {
          error("Image download failed with HTTP $code")
        }
        val tmp = File(targetFile.parentFile, "${targetFile.name}.part")
        conn.inputStream.use { input ->
          tmp.outputStream().use { out -> input.copyTo(out) }
        }
        if (!tmp.renameTo(targetFile)) {
          tmp.copyTo(targetFile, overwrite = true)
          tmp.delete()
        }
        targetFile
      } finally {
        conn.disconnect()
      }
    }
  }
}

internal data class HttpTextResponse(
  val statusCode: Int,
  val body: String?,
  val error: String?,
)

internal fun httpGetJsonText(
  url: String,
  extraHeaders: Map<String, String> = emptyMap(),
): HttpTextResponse =
  try {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = DEFAULT_TIMEOUT_MS
      readTimeout = DEFAULT_TIMEOUT_MS
      setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
      setRequestProperty("Accept", "application/json")
      for ((k, v) in extraHeaders) {
        setRequestProperty(k, v)
      }
      instanceFollowRedirects = true
    }
    try {
      val code = conn.responseCode
      val stream = if (code in 200..299) conn.inputStream else conn.errorStream
      val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
      HttpTextResponse(
        statusCode = code,
        body = body,
        error = if (code in 200..299) null else "HTTP $code",
      )
    } finally {
      conn.disconnect()
    }
  } catch (e: Exception) {
    HttpTextResponse(0, null, e.message ?: e::class.java.simpleName)
  }

internal fun classifyRemoteError(message: String?, httpStatus: Int): ExtractionStatus {
  val msg = message.orEmpty().lowercase()
  return when {
    httpStatus == 429 || "rate limit" in msg -> ExtractionStatus.RATE_LIMITED
    httpStatus == 401 || httpStatus == 403 ||
      listOf("nsfw", "sensitive", "age", "protected", "private", "login", "suspended").any { it in msg } ->
      ExtractionStatus.NEEDS_AUTH
    httpStatus == 404 || "not_found" in msg || "not found" in msg || "deleted" in msg ->
      ExtractionStatus.NOT_FOUND
    else -> ExtractionStatus.ERROR
  }
}

fun defaultSourceExtractorRegistry(): SourceExtractorRegistry =
  SourceExtractorRegistry(
    extractors = listOf(
      TwitterSourceExtractor(),
      // Future providers plug in cleanly here: PixivSourceExtractor(), DanbooruSourceExtractor(), ...
    ),
  )
