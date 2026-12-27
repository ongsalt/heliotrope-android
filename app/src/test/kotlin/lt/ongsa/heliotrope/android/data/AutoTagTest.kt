package lt.ongsa.heliotrope.android.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lt.ongsa.heliotrope.android.data.autotag.AcceleratorBackend
import lt.ongsa.heliotrope.android.data.autotag.AutoTagInferenceQueue
import lt.ongsa.heliotrope.android.data.autotag.AutoTagPredictionCache
import lt.ongsa.heliotrope.android.data.autotag.AutoTagPredictionSet
import lt.ongsa.heliotrope.android.data.autotag.AutoTagSettings
import lt.ongsa.heliotrope.android.data.autotag.AutoTagger
import lt.ongsa.heliotrope.android.data.autotag.LiteRtModelPackStore
import lt.ongsa.heliotrope.android.data.autotag.RawTagPrediction
import lt.ongsa.heliotrope.android.data.autotag.VaultTagLookupIndex
import lt.ongsa.heliotrope.android.data.autotag.aggregateBatchSharedSuggestions
import lt.ongsa.heliotrope.android.data.autotag.argbPixelsToNhwcFloat
import lt.ongsa.heliotrope.android.data.autotag.computeLetterboxPlacement
import lt.ongsa.heliotrope.android.data.autotag.extractTopPredictions
import lt.ongsa.heliotrope.android.data.autotag.parseTagsCsv
import lt.ongsa.heliotrope.android.data.autotag.resolveAutoTagSuggestions
import lt.ongsa.heliotrope.android.data.autotag.selectBalancedInitialSuggestions
import lt.ongsa.heliotrope.android.data.autotag.selectEvenlySpacedIndices
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoTagTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun resolverMatchesVaultCanonicalsAndAliasesAndRespectsBlocklist() {
    val mikuTag = TagEntity("tag_miku", TagNamespace.CHARACTER, "hatsune_miku", aliases = listOf("miku"))
    val blueHairTag = TagEntity("tag_blue", TagNamespace.GENERAL, "blue_hair")
    val lookup = VaultTagLookupIndex(
      listOf(
        TagWithCount(mikuTag, postCount = 42),
        TagWithCount(blueHairTag, postCount = 15),
      ),
    )

    val predSet = AutoTagPredictionSet(
      modelId = "test_model",
      accelerator = AcceleratorBackend.CPU,
      inferenceTimeMs = 12L,
      predictions = listOf(
        RawTagPrediction("1girl", TagNamespace.GENERAL, 0.99f),
        RawTagPrediction("miku", TagNamespace.CHARACTER, 0.91f),
        RawTagPrediction("blue_hair", TagNamespace.GENERAL, 0.85f),
        RawTagPrediction("twin_tails", TagNamespace.GENERAL, 0.93f),
        RawTagPrediction("rating_general", TagNamespace.META, 0.98f),
        RawTagPrediction("low_conf_tag", TagNamespace.GENERAL, 0.25f),
      ),
    )

    val settings = AutoTagSettings(
      suggestThreshold = 0.35f,
      includeRatingAsMeta = false,
      matchVaultAliases = true,
      blockedTags = setOf("1girl"),
    )

    val resolved = resolveAutoTagSuggestions(
      predictionSet = predSet,
      settings = settings,
      vaultLookup = lookup,
    )

    // 1girl is blocked, rating_general excluded (includeRatingAsMeta=false), low_conf_tag below 0.35.
    // Order: Character (hatsune_miku via alias) -> General vault-matched (blue_hair) -> General new (twin_tails).
    assertEquals(listOf("character:hatsune_miku", "blue_hair", "twin_tails"), resolved.map { it.displayText })
    assertEquals("tag_miku", resolved[0].matchedTag?.id)
    assertEquals("miku", resolved[0].matchedViaAlias)
    assertEquals(42, resolved[0].matchedPostCount)
    assertTrue(resolved[1].isInVault)
    assertFalse(resolved[2].isInVault)

    // vaultOnly hides twin_tails
    val vaultOnly = resolveAutoTagSuggestions(
      predictionSet = predSet,
      settings = settings,
      vaultLookup = lookup,
      vaultOnly = true,
    )
    assertEquals(listOf("character:hatsune_miku", "blue_hair"), vaultOnly.map { it.displayText })
  }

  @Test
  fun batchSamplingAndSharedAggregationSurfaceRecurringTags() {
    assertEquals(listOf(0, 1, 2), selectEvenlySpacedIndices(3, 6))
    assertEquals(listOf(0, 5, 9, 14, 18, 23), selectEvenlySpacedIndices(24, 6))

    val lookup = VaultTagLookupIndex(emptyList())
    val settings = AutoTagSettings(suggestThreshold = 0.40f)

    fun setOf(vararg tags: Pair<String, Float>) = AutoTagPredictionSet(
      modelId = "m",
      accelerator = AcceleratorBackend.CPU,
      inferenceTimeMs = 10L,
      predictions = tags.map { (name, conf) -> RawTagPrediction(name, TagNamespace.GENERAL, conf) },
    )

    val sets = listOf(
      setOf("portrait" to 0.90f, "blue_theme" to 0.82f, "rare_a" to 0.85f),
      setOf("portrait" to 0.88f, "blue_theme" to 0.78f, "rare_b" to 0.85f),
      setOf("portrait" to 0.92f, "warm_colors" to 0.75f),
      setOf("portrait" to 0.85f, "blue_theme" to 0.79f),
    )

    val shared = aggregateBatchSharedSuggestions(
      predictionSets = sets,
      settings = settings,
      vaultLookup = lookup,
      alreadyOnAllPostsKeys = setOf("new:general:portrait"),
    )

    // portrait excluded (already on all posts), blue_theme matches 3/4, rare_a/rare_b/warm_colors only 1/4!
    assertEquals(listOf("blue_theme"), shared.map { it.suggestion.displayText })
    assertEquals(3, shared.first().matchCount)
    assertEquals(4, shared.first().analyzedCount)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun inferenceQueueCachesResultsAndHonorsPriority() = runTest {
    val cache = AutoTagPredictionCache(tempFolder.newFolder("autotag_cache"))
    val firstStarted = CompletableDeferred<Unit>()
    val releaseFirst = CompletableDeferred<Unit>()
    val runOrder = Collections.synchronizedList(ArrayList<String>())

    val fakeTagger = object : AutoTagger {
      override val modelId = "fake_v1"
      override val displayName = "Fake"
      override val shortName = "Fake"
      override val inputSizePx = 64
      override val activeBackend = AcceleratorBackend.CPU

      override suspend fun tagImage(imageFile: File): AutoTagPredictionSet {
        val name = imageFile.nameWithoutExtension
        runOrder.add(name)
        if (name == "a") {
          firstStarted.complete(Unit)
          releaseFirst.await()
        }
        return AutoTagPredictionSet(
          modelId = modelId,
          accelerator = activeBackend,
          inferenceTimeMs = 5L,
          predictions = listOf(RawTagPrediction("tag_$name", TagNamespace.GENERAL, 0.9f)),
        )
      }
    }

    val queue = AutoTagInferenceQueue(predictionCache = cache)
    val fA = tempFolder.newFile("a.png")
    val fB = tempFolder.newFile("b.png")
    val fC = tempFolder.newFile("c.png")

    val jobA = async { queue.runOrGetCached("sha_a", fA, fakeTagger, priority = 10) }
    runCurrent()
    firstStarted.await()
    val jobB = async { queue.runOrGetCached("sha_b", fB, fakeTagger, priority = 10) }
    val jobC = async { queue.runOrGetCached("sha_c", fC, fakeTagger, priority = 10) }
    runCurrent()

    // Promote C ahead of B while A is still running!
    queue.prioritize("sha_c", "fake_v1", newPriority = 0)
    releaseFirst.complete(Unit)

    assertTrue(jobA.await().isSuccess)
    assertTrue(jobB.await().isSuccess)
    assertTrue(jobC.await().isSuccess)
    assertEquals(listOf("a", "c", "b"), runOrder)

    // Subsequent call for sha_a hits cache with zero extra tagImage() invocation!
    val cached = queue.runOrGetCached("sha_a", fA, fakeTagger, priority = 0)
    assertTrue(cached.isSuccess)
    assertEquals(3, runOrder.size)
  }

  @Test
  fun liteRtPackStoreParsesTagsCsvAndValidatesSizes() {
    val root = tempFolder.newFolder("models")
    val packDir = File(root, "haruka-tagger-fp16").apply { mkdirs() }
    val modelFile = File(packDir, "model.tflite").apply { writeBytes(ByteArray(128) { 7 }) }
    val tagsCsv = File(packDir, "tags.csv").apply {
      writeText(
        """
        index,name,category
        0,1girl,0
        1,wlop,1
        2,vocaloid,3
        3,hatsune_miku,4
        4,rating_s,9
        5,"foo,_bar",0
        """.trimIndent() + "\n",
      )
    }
    File(packDir, "manifest.json").writeText(
      """
      {
        "schemaVersion": 1,
        "modelId": "haruka-tagger-fp16",
        "displayName": "Haruka Tagger (FP16)",
        "shortName": "Haruka FP16",
        "inputSizePx": 448,
        "tagCount": 6,
        "files": {
          "model": { "name": "model.tflite", "sha256": "", "bytes": ${modelFile.length()} },
          "tags": { "name": "tags.csv", "sha256": "", "bytes": ${tagsCsv.length()} }
        }
      }
      """.trimIndent(),
    )

    val store = LiteRtModelPackStore(listOf(root))
    val scanned = store.scanInstalled()
    assertEquals(1, scanned.size)
    assertEquals("haruka-tagger-fp16", scanned.first().modelId)

    val vocab = parseTagsCsv(tagsCsv, expectedCount = 6)
    assertEquals(6, vocab.size)
    assertEquals("1girl", vocab.names[0])
    assertEquals(TagNamespace.GENERAL, vocab.namespaces[0])
    assertEquals(TagNamespace.ARTIST, vocab.namespaces[1])
    assertEquals(TagNamespace.COPYRIGHT, vocab.namespaces[2])
    assertEquals(TagNamespace.CHARACTER, vocab.namespaces[3])
    assertEquals(TagNamespace.META, vocab.namespaces[4])
    assertEquals("foo,_bar", vocab.names[5])

    val extracted = extractTopPredictions(
      probabilities = floatArrayOf(0.95f, 0.42f, Float.NaN, 0.88f, 0.10f, 0.50f),
      vocabulary = vocab,
      minConfidence = 0.25f,
      maxResults = 3,
    )
    assertEquals(listOf("1girl", "hatsune_miku", "foo,_bar"), extracted.map { it.rawName })

    // Truncated file fails byte-size validation
    modelFile.writeBytes(ByteArray(16))
    assertEquals(0, store.scanInstalled().size)
  }

  @Test
  fun letterboxAndRgbConversionMatchHarukaContract() {
    val landscape = computeLetterboxPlacement(1920, 1080, 448)
    assertEquals(448, landscape.scaledWidth)
    assertEquals(252, landscape.scaledHeight)
    assertEquals(0, landscape.padLeft)
    assertEquals(98, landscape.padTop)

    val portrait = computeLetterboxPlacement(1000, 2000, 448)
    assertEquals(224, portrait.scaledWidth)
    assertEquals(448, portrait.scaledHeight)
    assertEquals(112, portrait.padLeft)
    assertEquals(0, portrait.padTop)

    // White pixel + pure red pixel
    val pixels = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFF0000.toInt())
    val rgb = FloatArray(6)
    argbPixelsToNhwcFloat(pixels, rgb, bgr = false, normalize01 = true)
    assertEquals(1f, rgb[0], 1e-5f)
    assertEquals(1f, rgb[1], 1e-5f)
    assertEquals(1f, rgb[2], 1e-5f)
    assertEquals(1f, rgb[3], 1e-5f)
    assertEquals(0f, rgb[4], 1e-5f)
    assertEquals(0f, rgb[5], 1e-5f)
  }

  @Test
  fun importFromZipAndNamedStreamsVerifyIntegrity() {
    val root = kotlin.io.path.createTempDirectory("heliotrope-import-test").toFile()
    val store = LiteRtModelPackStore(listOf(root))

    val modelBytes = ByteArray(1024) { (it % 251).toByte() }
    val tagsBytes = "index,name,category\n0,1girl,0\n1,hatsune_miku,4\n".toByteArray(Charsets.UTF_8)
    fun sha256(bytes: ByteArray): String =
      MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    val validManifest = """
      {
        "schemaVersion": 1,
        "modelId": "haruka-tagger-fp16",
        "displayName": "Haruka Tagger (FP16)",
        "shortName": "Haruka FP16",
        "inputSizePx": 448,
        "tagCount": 2,
        "files": {
          "model": { "name": "model.tflite", "bytes": ${modelBytes.size}, "sha256": "${sha256(modelBytes)}" },
          "tags": { "name": "tags.csv", "bytes": ${tagsBytes.size}, "sha256": "${sha256(tagsBytes)}" }
        }
      }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    // 1. Nested-folder .zip import succeeds and is discovered by scanInstalled()
    val zipBytes = ByteArrayOutputStream().apply {
      ZipOutputStream(this).use { zip ->
        zip.putNextEntry(ZipEntry("haruka-tagger-fp16/model.tflite"))
        zip.write(modelBytes)
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("haruka-tagger-fp16/tags.csv"))
        zip.write(tagsBytes)
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("haruka-tagger-fp16/manifest.json"))
        zip.write(validManifest)
        zip.closeEntry()
      }
    }.toByteArray()

    val importedZip = store.importFromZipStream(ByteArrayInputStream(zipBytes), totalHintBytes = zipBytes.size.toLong())
    assertEquals("haruka-tagger-fp16", importedZip.modelId)
    assertEquals(1, store.scanInstalled().size)

    // 2. Named-stream (folder) import succeeds and replaces cleanly
    val files = mapOf(
      "manifest.json" to validManifest,
      "model.tflite" to modelBytes,
      "tags.csv" to tagsBytes,
    )
    val importedFolder = store.importFromNamedStreams(
      openStream = { name -> files[name]?.let { ByteArrayInputStream(it) } },
    )
    assertEquals("haruka-tagger-fp16", importedFolder.modelId)
    assertEquals(1, store.scanInstalled().size)

    // 3. Corrupted checksum is rejected and leaves no staging leftovers
    val badModel = modelBytes.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
    val badFiles = mapOf(
      "manifest.json" to validManifest,
      "model.tflite" to badModel,
      "tags.csv" to tagsBytes,
    )
    var failed = false
    try {
      store.importFromNamedStreams(openStream = { name -> badFiles[name]?.let { ByteArrayInputStream(it) } })
    } catch (_: IllegalArgumentException) {
      failed = true
    }
    assertTrue(failed)
    assertTrue(root.listFiles().orEmpty().none { it.name.startsWith(".import-") })
  }

  @Test
  fun scansHarukaVulkanPack() {
    val root = java.nio.file.Files.createTempDirectory("haruka-vk-scan-test").toFile()
    try {
      val dir = File(root, "haruka-compressed-vulkan").apply { mkdirs() }
      val realCfg = File("/tmp/opencode/haruka-compressed/config.json")
      if (realCfg.isFile) {
        realCfg.copyTo(File(dir, "config.json"), overwrite = true)
      } else {
        File(dir, "config.json").writeText(
          """{"model":{"architecture":"haruka-eva02-tree","img_size":448},"quantization":{"format":"foidfinder-haruka-rowstep1"},"tags":["1girl","solo"]}""",
        )
      }
      File(dir, "model.safetensors").writeBytes(ByteArray(32))
      val store = LiteRtModelPackStore(listOf(root))
      val scanned = store.scanInstalled()
      assertEquals(1, scanned.size)
      assertEquals("haruka-compressed-vulkan", scanned.first().modelId)
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun selectBalancedInitialSuggestionsMixesCategoriesWhenTruncated() {
    val manyArtists = (1..15).map { i ->
      lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion(
        rawName = "artist_$i",
        namespace = TagNamespace.ARTIST,
        confidence = 0.9f - i * 0.01f,
      )
    }
    val characters = (1..3).map { i ->
      lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion(
        rawName = "char_$i",
        namespace = TagNamespace.CHARACTER,
        confidence = 0.85f - i * 0.01f,
      )
    }
    val copyrights = (1..2).map { i ->
      lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion(
        rawName = "copy_$i",
        namespace = TagNamespace.COPYRIGHT,
        confidence = 0.80f - i * 0.01f,
      )
    }
    val generals = (1..10).map { i ->
      lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion(
        rawName = "gen_$i",
        namespace = TagNamespace.GENERAL,
        confidence = 0.75f - i * 0.01f,
      )
    }
    val all = manyArtists + characters + copyrights + generals
    val initial = selectBalancedInitialSuggestions(all, limit = 12)
    assertEquals(12, initial.size)
    // All 4 categories must be represented instead of 12 artists
    assertEquals(4, initial.count { it.effectiveNamespace == TagNamespace.ARTIST })
    assertEquals(3, initial.count { it.effectiveNamespace == TagNamespace.CHARACTER })
    assertEquals(2, initial.count { it.effectiveNamespace == TagNamespace.COPYRIGHT })
    assertEquals(3, initial.count { it.effectiveNamespace == TagNamespace.GENERAL })
  }
}
