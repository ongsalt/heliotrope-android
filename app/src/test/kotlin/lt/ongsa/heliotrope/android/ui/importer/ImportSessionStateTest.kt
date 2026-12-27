package lt.ongsa.heliotrope.android.ui.importer

import java.io.File
import lt.ongsa.heliotrope.android.data.remote.ExtractionStatus
import lt.ongsa.heliotrope.android.data.remote.RemoteImageCandidate
import lt.ongsa.heliotrope.android.data.remote.SourceExtractionResult
import lt.ongsa.heliotrope.android.data.repository.ImportDuplicateAction
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportSessionStateTest {

  private fun readyItem(id: String, sha: String, duplicate: DuplicateMatch? = null): StagedItemState =
    StagedItemState(
      id = id,
      media = StagedMediaState.Ready(
        localFile = File("/tmp/$id.png"),
        sha256 = sha,
        mimeType = "image/png",
        ext = "png",
        width = 1000,
        height = 1200,
        fileSize = 12345L,
        originalFilename = "$id.png",
      ),
      duplicate = duplicate,
    )

  private fun tweetResult(
    handle: String,
    tweetId: String,
    imageCount: Int,
    note: String? = "Tweet caption",
  ): SourceExtractionResult = SourceExtractionResult(
    extractorId = "twitter",
    backendName = "vxtwitter",
    status = ExtractionStatus.OK,
    canonicalSources = listOf("https://x.com/$handle/status/$tweetId"),
    suggestedTags = listOf(ParsedTagInput(TagNamespace.ARTIST, handle)),
    note = note,
    images = (0 until imageCount).map { idx ->
      RemoteImageCandidate(
        index = idx,
        url = "https://pbs.twimg.com/media/${tweetId}_$idx?format=png&name=orig",
        ext = "png",
        altText = if (idx == 1) "Close-up of character B" else null,
      )
    },
  )

  @Test
  fun layeredMetadataSupportsSharedExclusionAndLocalOverrides() {
    val artist = DraftTag.Existing(TagEntity("tag_1", TagNamespace.ARTIST, "alice"))
    val charA = DraftTag.Pending(ParsedTagInput(TagNamespace.CHARACTER, "char_a"))
    val charB = DraftTag.Pending(ParsedTagInput(TagNamespace.CHARACTER, "char_b"))

    var state = ImportSessionState(
      items = listOf(readyItem("i1", "sha1"), readyItem("i2", "sha2")),
      shared = SharedBatchMetadata(
        tags = listOf(artist),
        sources = listOf("https://x.com/alice/status/1"),
        note = "Shared caption",
      ),
      activeItemIndex = 0,
      batchScope = ImportEditScope.PER_IMAGE,
    )

    // Add charA to image #1 only
    state = addTagsToScope(state, listOf(charA))
    // Switch to image #2, add charB, and exclude shared artist tag from #2 only
    state = state.copy(activeItemIndex = 1)
    state = addTagsToScope(state, listOf(charB))
    state = removeTagFromScope(state, artist.stableKey)
    state = updateNoteInScope(state, "Custom note for #2")

    val eff1 = effectiveTagsFor(state.items[0], state.shared).map { it.displayText }
    val eff2 = effectiveTagsFor(state.items[1], state.shared).map { it.displayText }

    assertEquals(listOf("artist:alice", "character:char_a"), eff1)
    assertEquals(listOf("character:char_b"), eff2)
    assertEquals("Shared caption", effectiveNoteFor(state.items[0], state.shared))
    assertEquals("Custom note for #2", effectiveNoteFor(state.items[1], state.shared))
  }

  @Test
  fun multiImageTweetWithPhotoIndexFocusesAndPreselectsTargetPhoto() {
    val res = tweetResult("mika", "1001", imageCount = 4)
    val artistDraft = listOf(DraftTag.Pending(ParsedTagInput(TagNamespace.ARTIST, "mika")))

    val (state, slots) = beginRemoteExtractionSlots(
      state = ImportSessionState(),
      result = res,
      resolvedSuggestedTags = artistDraft,
      photoIndex = 3,
      fromShareSheet = true,
    )

    assertEquals(4, slots.size)
    assertEquals(2, state.activeItemIndex) // 0-based index for /photo/3
    assertEquals(listOf(false, false, true, false), state.items.map { it.selected })
    assertEquals(listOf("https://x.com/mika/status/1001"), state.shared.sources)
    assertEquals("Close-up of character B", state.items[1].altText)

    // Select all enables all 4; Only #2 restricts to #2
    val all = selectAllItems(state)
    assertEquals(listOf(true, true, true, true), all.items.map { it.selected })
    val only2 = selectOnlyItem(all, all.items[1].id)
    assertEquals(listOf(false, true, false, false), only2.items.map { it.selected })
  }

  @Test
  fun secondTweetAddedToNonEmptySessionDoesNotPolluteFirstTweet() {
    val resA = tweetResult("alice", "111", imageCount = 2, note = "Tweet A")
    val artistA = listOf(DraftTag.Pending(ParsedTagInput(TagNamespace.ARTIST, "alice")))
    val (afterA, _) = beginRemoteExtractionSlots(
      state = ImportSessionState(),
      result = resA,
      resolvedSuggestedTags = artistA,
      photoIndex = null,
      fromShareSheet = true,
    )

    val resB = tweetResult("bob", "222", imageCount = 2, note = "Tweet B")
    val artistB = listOf(DraftTag.Pending(ParsedTagInput(TagNamespace.ARTIST, "bob")))
    val (afterB, _) = beginRemoteExtractionSlots(
      state = afterA,
      result = resB,
      resolvedSuggestedTags = artistB,
      photoIndex = null,
      fromShareSheet = false,
    )

    assertEquals(4, afterB.items.size)
    // First tweet items MUST NOT inherit Bob's tag/source/note!
    assertEquals(listOf("artist:alice"), effectiveTagsFor(afterB.items[0], afterB.shared).map { it.displayText })
    assertEquals(listOf("https://x.com/alice/status/111"), effectiveSourcesFor(afterB.items[0], afterB.shared))
    assertEquals("Tweet A", effectiveNoteFor(afterB.items[0], afterB.shared))

    // Second tweet items carry Bob's metadata locally
    assertTrue(effectiveTagsFor(afterB.items[2], afterB.shared).any { it.displayText == "artist:bob" })
    assertTrue("https://x.com/bob/status/222" in effectiveSourcesFor(afterB.items[2], afterB.shared))
    assertEquals("Tweet B", effectiveNoteFor(afterB.items[2], afterB.shared))
  }

  @Test
  fun exactDuplicatesDefaultToSkipWithoutMetadataAndMergeWithMetadata() {
    val existingPost = PostDetail(
      sha256 = "dup_sha",
      mimeType = "image/png",
      extension = "png",
      width = 1000,
      height = 1200,
      fileSize = 12345L,
      originalFilename = "old.png",
      note = null,
      createdAt = 1000L,
      updatedAt = 1000L,
      tags = emptyList(),
      sources = emptyList(),
    )
    val dupMatch = DuplicateMatch("dup_sha", existingPost, isExactSha = true)

    val noMetaState = appendReadyItems(
      state = ImportSessionState(),
      incoming = listOf(readyItem("d1", "dup_sha", dupMatch), readyItem("u1", "uniq_sha")),
      hasAttachedMetadata = false,
    )
    assertFalse(noMetaState.items[0].selected)
    assertEquals(ImportDuplicateAction.SKIP, noMetaState.items[0].duplicateAction)
    assertTrue(noMetaState.items[1].selected)
    assertEquals(SavePlanSummary(newCount = 1, mergeCount = 0, downloadingSelectedCount = 0), computeSavePlanSummary(noMetaState))

    val withMetaState = appendReadyItems(
      state = ImportSessionState(shared = SharedBatchMetadata(sources = listOf("https://x.com/a/status/1"))),
      incoming = listOf(readyItem("d1", "dup_sha", dupMatch)),
      hasAttachedMetadata = true,
    )
    assertTrue(withMetaState.items[0].selected)
    assertEquals(ImportDuplicateAction.MERGE_METADATA, withMetaState.items[0].duplicateAction)
    assertEquals(SavePlanSummary(newCount = 0, mergeCount = 1, downloadingSelectedCount = 0), computeSavePlanSummary(withMetaState))
  }
}
