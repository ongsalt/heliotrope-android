package lt.ongsa.heliotrope.android.data

import java.io.File
import java.util.Collections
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
import lt.ongsa.heliotrope.android.data.autotag.RawTagPrediction
import lt.ongsa.heliotrope.android.data.autotag.VaultTagLookupIndex
import lt.ongsa.heliotrope.android.data.autotag.aggregateBatchSharedSuggestions
import lt.ongsa.heliotrope.android.data.autotag.resolveAutoTagSuggestions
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
}
