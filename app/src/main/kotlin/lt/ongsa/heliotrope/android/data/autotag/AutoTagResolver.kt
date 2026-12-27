package lt.ongsa.heliotrope.android.data.autotag

import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

/**
 * Pure vault-aware resolver & aggregator for ML auto-tag predictions.
 * Operates on an in-memory snapshot of [TagWithCount] from `VaultRepository.getAllTagsWithCounts()`
 * so threshold slider drags and filtering take <1 ms with zero SQLite queries or re-inference.
 */
class VaultTagLookupIndex(tagsWithCounts: List<TagWithCount>) {
  private val byExact = HashMap<Pair<TagNamespace, String>, TagWithCount>(tagsWithCounts.size)
  private val byName = HashMap<String, TagWithCount>(tagsWithCounts.size)
  private val byAlias = HashMap<String, Pair<TagWithCount, String>>()

  init {
    // Prefer higher-post-count tags when multiple namespaces share a bare name or alias.
    val sorted = tagsWithCounts.sortedWith(
      compareByDescending<TagWithCount> { it.postCount }.thenBy { it.tag },
    )
    for (entry in sorted) {
      val normName = normalizeTagName(entry.tag.name)
      byExact.putIfAbsent(entry.tag.namespace to normName, entry)
      byName.putIfAbsent(normName, entry)
      for (alias in entry.tag.aliases) {
        val normAlias = normalizeTagName(alias)
        if (normAlias.isNotEmpty()) {
          byAlias.putIfAbsent(normAlias, entry to normAlias)
        }
      }
    }
  }

  fun match(
    rawName: String,
    predictedNamespace: TagNamespace,
    matchAliases: Boolean,
  ): Triple<TagEntity, Int, String?>? {
    val norm = normalizeTagName(rawName)
    if (norm.isEmpty()) return null
    byExact[predictedNamespace to norm]?.let {
      return Triple(it.tag, it.postCount, null)
    }
    byName[norm]?.let {
      return Triple(it.tag, it.postCount, null)
    }
    if (matchAliases) {
      byAlias[norm]?.let { (entry, alias) ->
        return Triple(entry.tag, entry.postCount, alias)
      }
    }
    return null
  }
}

fun isNamespaceEnabled(namespace: TagNamespace, settings: AutoTagSettings): Boolean =
  when (namespace) {
    TagNamespace.CHARACTER -> settings.includeCharacter
    TagNamespace.COPYRIGHT -> settings.includeCopyright
    TagNamespace.GENERAL -> settings.includeGeneral
    TagNamespace.META -> settings.includeRatingAsMeta
    TagNamespace.ARTIST -> settings.includeArtist
  }

/**
 * Resolves, filters, deduplicates, and sorts raw ML predictions against [vaultLookup],
 * [settings], [threshold], [excludedTagKeys], and [dismissedKeys].
 */
fun resolveAutoTagSuggestions(
  predictionSet: AutoTagPredictionSet,
  settings: AutoTagSettings,
  vaultLookup: VaultTagLookupIndex,
  threshold: Float = settings.suggestThreshold,
  vaultOnly: Boolean = false,
  excludedTagKeys: Set<String> = emptySet(),
  dismissedKeys: Set<String> = emptySet(),
): List<ResolvedAutoTagSuggestion> {
  val bestByStableKey = LinkedHashMap<String, ResolvedAutoTagSuggestion>()

  for (pred in predictionSet.predictions) {
    if (pred.confidence < threshold) continue
    if (!isNamespaceEnabled(pred.namespace, settings)) continue
    val normRaw = normalizeTagName(pred.rawName)
    if (normRaw.isEmpty() || normRaw in settings.blockedTags) continue

    val matched = vaultLookup.match(
      rawName = normRaw,
      predictedNamespace = pred.namespace,
      matchAliases = settings.matchVaultAliases,
    )
    val resolved = ResolvedAutoTagSuggestion(
      rawName = normRaw,
      namespace = pred.namespace,
      confidence = pred.confidence,
      matchedTag = matched?.first,
      matchedPostCount = matched?.second ?: 0,
      matchedViaAlias = matched?.third,
    )
    if (vaultOnly && !resolved.isInVault) continue
    if (resolved.effectiveName in settings.blockedTags) continue
    if (resolved.stableKey in excludedTagKeys || resolved.stableKey in dismissedKeys) continue

    val existing = bestByStableKey[resolved.stableKey]
    if (existing == null || resolved.confidence > existing.confidence) {
      bestByStableKey[resolved.stableKey] = resolved
    }
  }

  return bestByStableKey.values.sortedWith(
    compareBy<ResolvedAutoTagSuggestion> { it.effectiveNamespace.sortOrder }
      .thenByDescending { it.isInVault }
      .thenByDescending { it.confidence }
      .thenBy { it.effectiveName },
  )
}

/**
 * Picks up to [maxSamples] evenly spaced indices from `0 until totalCount` so batch Add Tag
 * sampling represents the full selection without linear latency spikes on large selections.
 */
fun selectEvenlySpacedIndices(totalCount: Int, maxSamples: Int): List<Int> {
  if (totalCount <= 0 || maxSamples <= 0) return emptyList()
  if (totalCount <= maxSamples) return (0 until totalCount).toList()
  if (maxSamples == 1) return listOf(0)
  val step = (totalCount - 1).toDouble() / (maxSamples - 1).toDouble()
  return (0 until maxSamples).map { i -> kotlin.math.round(i * step).toInt().coerceIn(0, totalCount - 1) }.distinct()
}

/**
 * Aggregates predictions across multiple analyzed posts for `BatchAddTagsDialog`, surfacing tags
 * that recur across the selection and excluding tags already present on every selected post.
 */
fun aggregateBatchSharedSuggestions(
  predictionSets: List<AutoTagPredictionSet>,
  settings: AutoTagSettings,
  vaultLookup: VaultTagLookupIndex,
  threshold: Float = settings.suggestThreshold.coerceAtLeast(0.50f),
  alreadyOnAllPostsKeys: Set<String> = emptySet(),
  currentlySelectedKeys: Set<String> = emptySet(),
  maxResults: Int = 16,
): List<BatchSharedTagSuggestion> {
  val analyzedCount = predictionSets.size
  if (analyzedCount == 0) return emptyList()

  val excluded = alreadyOnAllPostsKeys + currentlySelectedKeys
  val minMatches = when {
    analyzedCount <= 1 -> 1
    analyzedCount <= 3 -> 2
    else -> kotlin.math.ceil(analyzedCount * 0.40).toInt().coerceAtLeast(2)
  }

  val counts = HashMap<String, Int>()
  val confidenceSum = HashMap<String, Float>()
  val exemplar = HashMap<String, ResolvedAutoTagSuggestion>()

  for (set in predictionSets) {
    val resolved = resolveAutoTagSuggestions(
      predictionSet = set,
      settings = settings,
      vaultLookup = vaultLookup,
      threshold = threshold,
      excludedTagKeys = excluded,
    )
    for (item in resolved) {
      val key = item.stableKey
      counts[key] = (counts[key] ?: 0) + 1
      confidenceSum[key] = (confidenceSum[key] ?: 0f) + item.confidence
      val prev = exemplar[key]
      if (prev == null || item.confidence > prev.confidence) {
        exemplar[key] = item
      }
    }
  }

  return counts.entries
    .filter { (key, count) ->
      val item = exemplar[key] ?: return@filter false
      count >= minMatches || (item.effectiveNamespace == TagNamespace.CHARACTER && item.confidence >= 0.80f)
    }
    .map { (key, count) ->
      val item = exemplar[key]!!
      val avgConfidence = (confidenceSum[key] ?: item.confidence) / count.toFloat()
      BatchSharedTagSuggestion(
        suggestion = item.copy(confidence = avgConfidence),
        matchCount = count,
        analyzedCount = analyzedCount,
      )
    }
    .sortedWith(
      compareByDescending<BatchSharedTagSuggestion> { it.matchCount }
        .thenBy { it.suggestion.effectiveNamespace.sortOrder }
        .thenByDescending { it.suggestion.isInVault }
        .thenByDescending { it.suggestion.confidence },
    )
    .take(maxResults)
}

/**
 * Selects up to [limit] initial suggestions across all present namespaces using round-robin
 * sampling (preserving original display order), so one high-volume category (e.g. many artist
 * guesses) never hides character, copyright, or general tags before expanding "Show more".
 */
fun selectBalancedInitialSuggestions(
  suggestions: List<ResolvedAutoTagSuggestion>,
  limit: Int,
): List<ResolvedAutoTagSuggestion> {
  if (limit <= 0) return emptyList()
  if (suggestions.size <= limit) return suggestions

  val buckets = LinkedHashMap<TagNamespace, ArrayDeque<Int>>()
  for (ns in TagNamespace.entries) {
    buckets[ns] = ArrayDeque()
  }
  suggestions.forEachIndexed { idx, item ->
    buckets.getOrPut(item.effectiveNamespace) { ArrayDeque() }.addLast(idx)
  }
  val activeBuckets = buckets.values.filter { it.isNotEmpty() }
  val chosenIndices = HashSet<Int>(limit)

  while (chosenIndices.size < limit) {
    var pickedAny = false
    for (bucket in activeBuckets) {
      val nextIdx = bucket.removeFirstOrNull() ?: continue
      chosenIndices.add(nextIdx)
      pickedAny = true
      if (chosenIndices.size >= limit) break
    }
    if (!pickedAny) break
  }

  return suggestions.filterIndexed { idx, _ -> idx in chosenIndices }
}
