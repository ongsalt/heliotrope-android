# Heliotrope Image Import Flow & On-Device Auto-Tagging UI Design

This document is the architectural and UI specification for Heliotrope's redesigned **Image Import Flow** and **On-Device Auto-Tagging UI**. It builds directly on Heliotrope's append-only op-log storage (`ops/*.jsonl`), derived SQLite index, first-class `TagEntity` model, navigation state machine ([navigation-state-machine.md](navigation-state-machine.md)), and performance rules ([performance-notes.md](performance-notes.md)).

---

## 1. Problems with the Current Import Flow

Reviewing the current [ImportScreen.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/importer/ImportScreen.kt), [ImportStaging.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/importer/ImportStaging.kt), and [Navigation.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/Navigation.kt) highlights seven structural limitations that block both clean multi-image imports and on-device auto-tagging:

1. **Single flat metadata bucket for all images:** Tags, sources, and notes apply identically to every staged image. You cannot import a 4-image tweet or camera-roll selection where images depict different characters or styles — and per-image auto-tagging cannot fit into a flat list at all.
2. **Eager op-log pollution before Save:** `resolveAndAppendTags()` calls `VaultRepository.resolveOrCreateTag()` immediately when typing a tag or extracting a URL, writing `TAG_UPSERT` ops to `ops/*.jsonl` even if the user removes the tag or discards the import.
3. **No full-aspect inspection:** `StagedImageCard` renders a fixed `156×156` center crop, hiding fine details, character faces, watermarks, and aspect ratio needed to tag accurately.
4. **Passive duplicate handling:** Exact SHA-256 matches only show a small `"IN VAULT (MERGE)"` pill and stay selected without showing the existing post's tags, sources, or resolution, and there is no slot for perceptual near-duplicates (`pHash`/`PDQ`).
5. **Dropped metadata on mixed shares:** `parseIncomingShareIntent()` ignores `Intent.EXTRA_TEXT` whenever `type.startsWith("image/")`, dropping source URLs or captions attached by browsers, X, or messaging apps.
6. **Silent session clobbering & no discard guard:** Sharing a new image while `NavLayer.Import` is open silently deletes the active import session (`Navigation.kt`), and pressing Back immediately discards unsaved staged work.
7. **No auto-tagging architecture or UI:** No engine contract, inference queue, suggestion review UX, confidence controls, model manager, or reuse across Detail Edit and Gallery batch selection.

---

## 2. Core Design Invariants

1. **Zero Op-Log Writes Before Save:**
   - Staging operates exclusively on in-memory `DraftTag` values (`Existing(TagEntity)` or `Pending(ParsedTagInput)`).
   - No `TAG_UPSERT`, `POST_UPSERT`, or `POST_TAG_ADD` ops are written until the user taps **Save**, which commits the entire batch in **one** op-log append, **one** SQLite transaction, and **one** `VaultRepository.revision` increment.
2. **Adaptive Single vs. Batch Ergonomics:**
   - **1-image imports** (~80% of real booru workflows: Share from X/Pixiv/browser → glance at tags → Save) optimize for speed and immediate full-aspect preview with zero batch chrome.
   - **N-image imports** (2–25 images) scale smoothly into a **Shared + Per-Image** layered model (`This image` vs `All selected`) with a swipeable preview pager and compact filmstrip.
3. **Explicit Tag Provenance & Zero Silent ML Pollution:**
   - Auto-tagger outputs are **suggestions first** (default `Suggest only` mode). Even if the user opts into `Auto-accept ≥ threshold`, ML-added tags carry a subtle visual indicator until saved so nothing enters the curated vault unseen.
   - Once saved, accepted tags are ordinary first-class `TagEntity` references — no ML noise or extra fields are added to `VaultOp` / `ops/*.jsonl`.
4. **Vault-First Canonical & Alias Resolution:**
   - Every raw model prediction (e.g. `hatsune_miku`, `long_hair`) is resolved against `VaultIndex` (canonical name + aliases across namespaces) before rendering.
   - If the vault already has `character:hatsune_miku` (or an alias `miku` pointing to it), the suggestion chip links to that exact `TagEntity` (with its existing post count) instead of creating a duplicate tag.
5. **Non-Blocking, Priority-Scheduled On-Device Inference:**
   - **Save is never blocked on ML.** Users can save immediately while inference is still running, or wait for suggestions.
   - A single-worker priority queue runs inference on the **currently focused image first**, then opportunistically processes remaining staged images in the background so mid-range SoCs (e.g. Snapdragon 732G) stay responsive at 60/120 Hz.
6. **Derived Local ML Assets:**
   - Model weights live under `filesDir/models/<modelId>/`, prediction caches live under `cacheDir/autotag_cache/`, and neither is bundled in the APK (~2.7 MB base size preserved) nor exported into portable vault backups (`vault.json` / `ops/*.jsonl`).
7. **UI Performance & Back Ownership Compliance:**
   - Follow [performance-notes.md](performance-notes.md): no platform Material `Ripple` (`indication = null`) on elements launching Compose hero/fullscreen transitions; keep bitmap decode and tensor preprocessing strictly off the UI thread with reusable buffers.
   - Follow [navigation-state-machine.md](navigation-state-machine.md): `ImportScreen` owns Back (`childHandlesBack = true`) only when fullscreen preview, a bottom sheet, or unsaved work is present; an empty Import screen passes predictive Back straight to `PushLayerContainer`.

---

## 3. Entry Points & Ingestion Pipeline

### Entry Matrix

| Entry Point | Input Payload | Initial Screen Mode | Default Post-Save Target |
|---|---|---|---|
| **Gallery `+` FAB** | None | Empty Picker + URL Bar | 1 saved → `StandalonePost`; N saved → pop to Gallery + snackbar |
| **Android `ACTION_SEND` (`image/*`)** | 1 image URI + optional `EXTRA_TEXT` (URL / caption) | Single-Image Fast Path (auto-parses URL & artist hint from `EXTRA_TEXT` if present!) | 1 saved → `StandalonePost` (or optional quick-finish back to caller) |
| **Android `ACTION_SEND_MULTIPLE` (`image/*`)** | 2–25 image URIs + optional `EXTRA_TEXT` | Multi-Image Batch Path | Pop to Gallery + `"Saved N images"` snackbar |
| **Android `ACTION_SEND` (`text/plain`)** | URL(s) or plain text (e.g. Twitter/X 1–4 image tweet, optional `/photo/N`) | Remote extractor auto-runs → progressively populates Single (1 image) or Multi-Image Batch (2–4 images); falls back cleanly on `NEEDS_AUTH` / `NO_IMAGES` with URL + artist pre-filled | Depends on final saved count (1 vs N) and user's `"After saving shared image"` preference |
| **In-Session `+ Add`** | Photo Picker / Raw Files / Pasted URL | Appends deduplicated items into current session (automatically promoting Single → Batch when count ≥ 2) | Same as above |
| **Incoming Share While Import Already Open** | Any share intent while `NavLayer.Import` is active & non-empty | Prompts: **"Add to current import"** vs **"Replace (discard current)"** (if current import is empty, replaces immediately without prompt) | Same as above |

### Ingestion & Enrichment Pipeline

```mermaid
flowchart TD
    IN["Entry: Share Intent / Photo Picker / Raw Files / Remote URL"] --> PARSE["Parse payload (extract URIs + EXTRA_TEXT URLs + artist hint)"]
    PARSE --> REMOTE{"Extractable URL\n& no local image yet?"}
    REMOTE -->|Yes| EXT["SourceExtractorRegistry.extract() + parallel download"]
    REMOTE -->|No| STAGE
    EXT -->|OK| STAGE["Stage to cacheDir/import_staging/sessionId\n(Stream copy, SHA-256, MIME sniff, Exif/bounds probe)"]
    EXT -->|NEEDS_AUTH / ERROR| PREFILL["Pre-fill canonical source + artist DraftTag\nShow inline fallback banner to pick local file"]

    STAGE --> DEDUP["Check VaultIndex\n1. Exact SHA-256 match\n2. Optional pHash/PDQ near-duplicate (Phase 4)"]
    DEDUP --> ENQUEUE["Add StagedItemState to session\n(Default selected = !exactDuplicate)"]
    ENQUEUE --> ML{"Auto-tag model installed\n& mode != Manual?"}
    ML -->|Yes| QUEUE["Enqueue in AutoTagInferenceQueue\n(Active focused item = Priority 0)"]
    ML -->|No| UI["Render Import UI immediately"]
    QUEUE --> RESOLVE["Resolve raw logits against VaultIndex\n(canonical + aliases) & user blocklist"]
    RESOLVE --> UI
```

### Multi-Image Remote Posts (Twitter/X 1–4 Images, Pixiv Multi-Page, etc.)

A single Twitter/X post can contain up to **4 images** (and future extractors like Pixiv can return multi-page sets), where the user often wants either all images with shared artist/source + distinct per-image tags, or only 1–2 specific images (e.g., skipping crops, WIPs, or announcement cards):

1. **Progressive per-slot staging (no blocking on slowest download):**
   - As soon as `SourceExtractor.extract()` returns `SourceExtractionResult`, immediately populate `SharedBatchMetadata` (canonical tweet URL, `artist:<handle>`, tweet caption) and materialize all `RemoteImageCandidate` slots in the preview pager & filmstrip (`DownloadState.Downloading` → `Staged` / `Failed(retry)`).
   - Each image displays and enters `AutoTagInferenceQueue` the moment its own download completes, rather than waiting for all 4 `orig` PNGs to finish.
2. **`/photo/N` focus & fast selective picking:**
   - Extend `TweetRef` ([Urls.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/domain/util/Urls.kt)) with optional `photoIndex: Int?` (`1..4` from `.../status/<id>/photo/<N>`).
   - **Plain tweet URL (`photoIndex == null`):** all non-duplicate images start `selected = true`, focused on `#1`.
   - **Direct photo URL (`photoIndex != null`):** focuses directly on `#N` and defaults only `#N` to `selected = true`, keeping sibling photos in the filmstrip 1 tap away (`☐`) alongside quick **`Select all`** / **`Only this`** actions.
3. **Per-image `altText` preservation:**
   - `TwitterSourceExtractor` already parses per-image `RemoteImageCandidate.altText`. Store it on `StagedItemState.altText` and surface it on that specific image (with 1-tap append/copy into `localNoteOverride`), rather than discarding it or leaking it across sibling photos.
4. **Skip ML on deselected images:**
   - `AutoTagInferenceQueue` only runs inference for `selected == true` items. Unchecking an unwanted photo cancels its queued inference immediately; re-checking enqueues it on demand.
5. **Cross-source isolation when adding a second tweet/URL:**
   - When extracting into an **empty** session, the tweet's canonical URL, artist tag, and caption populate `SharedBatchMetadata` (one place to edit for all images of that tweet).
   - When extracting into a **non-empty** session that already holds items from another source, attach the new extraction's URL, artist tag, and caption directly to the new items' `localSources` / `localTags` / `localNoteOverride` so two different tweets never cross-contaminate each other.
6. **Preserving tweet photo order in the Gallery:**
   - `VaultRepository.importBatch()` assigns deterministic monotonic `createdAt` offsets (`baseNow + (count - 1 - index)` so image `#1` sorts first under `SortOrder.NEWEST`, never scrambled by SHA-256 tie-breakers).

### Staging I/O Improvement
Current `ImportStaging.kt` reads entire files into a `ByteArray` (`openInputStream(uri).readBytes()`), which spikes heap memory on 25-image raw PNG batches. The redesigned staging pipeline streams directly from `ContentResolver` to the temp staging file via a `DigestOutputStream` (`SHA-256` computed in one pass, zero full-file heap allocation), sniffing magic bytes from the first 64 KB buffer and probing dimensions from file header.

---

## 4. Import Session State Model

### Layered Metadata Model (Shared + Per-Image)

To make both single-image imports and multi-image batches effortless, session state separates **shared batch metadata** from **per-image overrides**, computed deterministically at Save time:

```kotlin
enum class ImportEditScope {
  /** Single-image session: edits directly mutate the only item (no scope tabs shown). */
  SINGLE,
  /** Multi-image session inspecting/editing the currently active image. */
  PER_IMAGE,
  /** Multi-image session editing metadata applied across all selected images. */
  ALL_SELECTED,
}

sealed interface TagProvenance {
  data object Manual : TagProvenance
  data class SourceExtractor(val extractorId: String) : TagProvenance
  data class AutoTagger(val modelId: String, val confidence: Float) : TagProvenance
}

/** In-memory draft tag; zero op-log writes until Save. */
sealed interface DraftTag {
  val namespace: TagNamespace
  val name: String
  val displayText: String
  val provenance: TagProvenance
  /** Deduplication key across drafts: existing entity ID or canonical `ns:name`. */
  val stableKey: String

  data class Existing(
    val entity: TagEntity,
    override val provenance: TagProvenance,
  ) : DraftTag {
    override val namespace get() = entity.namespace
    override val name get() = entity.name
    override val displayText get() = entity.displayText
    override val stableKey get() = "id:${entity.id}"
  }

  data class Pending(
    val input: ParsedTagInput,
    override val provenance: TagProvenance,
  ) : DraftTag {
    override val namespace get() = input.effectiveNamespace
    override val name get() = input.name
    override val displayText get() = input.displayText
    override val stableKey get() = "new:${namespace.key}:$name"
  }
}

enum class DuplicateAction {
  /** Import as a new post (only option for unique or near-duplicate Keep Both). */
  IMPORT_NEW,
  /** Exact SHA-256 match: skip writing any ops for this item. */
  SKIP,
  /** Exact SHA-256 match: merge newly added tags, sources, and non-blank note into existing post. */
  MERGE_METADATA,
}

data class DuplicateMatch(
  val existingSha256: String,
  val existingDetail: PostDetail,
  val isExactSha: Boolean,
  /** Non-null for perceptual hash near-duplicates (Phase 4). */
  val hammingDistance: Int? = null,
)
```

### Per-Item State & Effective Resolution

```kotlin
data class StagedItemState(
  val id: String,
  val localFile: File,
  val sha256: String,
  val mimeType: String,
  val ext: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val originalFilename: String?,
  val originLabel: String?,
  val altText: String? = null,
  val importMethod: String?,
  val selected: Boolean,

  // Duplicate resolution
  val duplicate: DuplicateMatch? = null,
  val duplicateAction: DuplicateAction = DuplicateAction.IMPORT_NEW,

  // Per-image metadata (layered over SharedBatchMetadata)
  val localTags: List<DraftTag> = emptyList(),
  val excludedSharedTagKeys: Set<String> = emptySet(),
  val localSources: List<String> = emptyList(),
  val excludedSharedSources: Set<String> = emptySet(),
  val localNoteOverride: String? = null,

  // Auto-tagging state for this specific image
  val autoTagState: AutoTagJobState = AutoTagJobState.Idle,
  val autoTagThresholdOverride: Float? = null,
  val dismissedSuggestionKeys: Set<String> = emptySet(),
)

data class SharedBatchMetadata(
  val tags: List<DraftTag> = emptyList(),
  val sources: List<String> = emptyList(),
  val note: String = "",
)
```

**Effective metadata saved for item `i`:**
- **Tags:** `(shared.tags.filterNot { it.stableKey in i.excludedSharedTagKeys } + i.localTags).distinctBy { it.stableKey }`
- **Sources:** `(shared.sources.filterNot { it in i.excludedSharedSources } + i.localSources).distinct()`
- **Note:** `i.localNoteOverride ?: shared.note`

**Promotion rule (Single → Batch and Batch → Single):**
- When a 1-image session gains a 2nd image via `+ Add`, the 1st image's `SourceExtractor` sources/artist tags remain in `shared` while any manual/ML tags stay on image #1 as `localTags` — nothing is lost or unexpectedly copied onto an unrelated 2nd image.
- When a multi-image remote extraction (e.g. a 4-image tweet) downloads images, the tweet URL, artist tag, and tweet text go into `shared`, while each downloaded image gets its own independent `autoTagState` and `localTags`.

---

## 5. Import Screen UI Architecture

### Layout A: Empty Entry State (Opened from Gallery `+`)

```text
┌──────────────────────────────────────────────┐
│ ←  Import to Vault                           │
├──────────────────────────────────────────────┤
│                                              │
│   ┌──────────────────┐ ┌──────────────────┐  │
│   │  [🖼] Photos     │ │ [📁] Raw Files   │  │
│   └──────────────────┘ └──────────────────┘  │
│                                              │
│   Or paste a source URL                      │
│   ┌──────────────────────────────────┬────┐  │
│   │ 🔗 https://x.com/...             │ ⬇  │  │
│   └──────────────────────────────────┴────┘  │
│   Supported extractors: X / Twitter          │
│                                              │
│   (Optional: "Auto-tagger: WD-ConvNeXt v3"   │
│    or "No auto-tag model installed · Setup") │
└──────────────────────────────────────────────┘
```

### Layout B: Single-Image Fast Path (1 Staged Image)

No filmstrip or scope switcher clutter. Full-aspect preview up top, auto-tag tray immediately underneath, tags + sources + note below, sticky Save CTA at bottom:

```text
┌──────────────────────────────────────────────┐
│ ←  Import                       [+ Add] [⋮]  │
├──────────────────────────────────────────────┤
│ ┌──────────────────────────────────────────┐ │
│ │                                          │ │
│ │         Hero Preview (aspect-fit,        │ │
│ │         maxHeight = 36% viewport)        │ │
│ │         Tap → Fullscreen Zoomable        │ │
│ │                                          │ │
│ │ [1440×2048 · PNG · 2.4 MB]    [× Remove] │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ (If exact/near duplicate → Compact Match     │
│  Card: existing thumb + [Skip|Merge|Keep])   │
│                                              │
│ ┌─ ✨ Auto-tag · WD-ConvNeXt v3 ─── [⚙] [✓≥80%] ─┐
│ │ [✦ character:hatsune_miku 96% · 42]      │ │
│ │ [✦ copyright:vocaloid 91% · 18]          │ │
│ │ [+ twin_tails 94%] [+ aqua_eyes 87%]     │ │
│ │ [+ headphones 62%] [Show 9 more ≥35% ▾]  │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ Tags (4)                                     │
│ [+artist:] [+copyright:] [+character:] [+meta:]
│ ┌──────────────────────────────────────┬───┐ │
│ │ Tag name, alias, or artist:name      │ + │ │
│ └──────────────────────────────────────┴───┘ │
│ [artist:mika_pikazo ×] [✦ character:miku ×]  │
│                                              │
│ Source URLs                                  │
│ ┌──────────────────────────────────────┬───┐ │
│ │ 🔗 https://x.com/...                 │ + │ │
│ └──────────────────────────────────────┴───┘ │
│ [ https://x.com/MikaPikaZo/status/...   × ]  │
│                                              │
│ Note (optional)                              │
│ ┌──────────────────────────────────────────┐ │
│ │ Caption, alt text, or personal notes...  │ │
│ └──────────────────────────────────────────┘ │
├──────────────────────────────────────────────┤
│           [ 💾 Save to Vault ]               │
└──────────────────────────────────────────────┘
```

### Layout C: Multi-Image Batch Path (2–25 Staged Images)

```text
┌──────────────────────────────────────────────┐
│ ←  Import (3/4 selected)      [✨ All] [+ Add]│
├──────────────────────────────────────────────┤
│ ┌──────────────────────────────────────────┐ │
│ │  ◄   HorizontalPager Active Preview   ►  │ │
│ │      (Swipe left/right between items)    │ │
│ │ [2/4] [2048×1536 · JPG]  [☑ Include] [×] │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ Filmstrip (scrolls to keep active centered): │
│ ┌────┐ ┌════┐ ┌────┐ ┌────┐ ┌────┐           │
│ │ 1  │ ║ 2  ║ │ 3  │ │ 4  │ │ +  │           │
│ │☑✨5│ ║☑ ⏳ ║ │☑✨8│ │☐DUP│ │Add │           │
│ └────┘ └════┘ └────┘ └────┘ └────┘           │
│ [Select all] [Only #2]                       │
│                                              │
│ ┌─────────────────────┬────────────────────┐ │
│ │  ● This image (#2)  │  All selected (3)  │ │
│ └─────────────────────┴────────────────────┘ │
│                                              │
│ ── When "This image (#2)" is selected: ────  │
│ • Duplicate card (if #2 matches vault)       │
│ • Auto-tag Suggestions Tray for image #2     │
│ • Tags:                                      │
│   - Inherited shared chips (soft badge "all",│
│     tapping × excludes from #2 only)         │
│   - Local chips for #2 (solid booru chips)   │
│ • Sources & Note for #2 (inherits shared     │
│   unless overridden)                         │
│                                              │
│ ── When "All selected (3)" is selected: ───  │
│ • Batch Auto-Tag Card:                       │
│   "3/3 tagged · 14 high-confidence tags"     │
│   [Accept ≥ 80% on all] [Dismiss all]        │
│ • Shared Tags (applied to all selected)      │
│ • Shared Sources (e.g. multi-image tweet URL)│
│ • Shared Note                                │
├──────────────────────────────────────────────┤
│       [ 💾 Save 3 Images to Vault ]          │
└──────────────────────────────────────────────┘
```

### Duplicate Resolution Card (Exact & Near-Duplicate)

When the active staged item matches an existing vault post:
- **Exact SHA-256 match:**
  - Item defaults to `selected = true`, `duplicateAction = MERGE_METADATA` if new tags/sources/note exist, or `selected = false`, `duplicateAction = SKIP` when staging with zero extra metadata (prevents accidental no-op re-imports).
  - Compact warning card shows: existing post thumbnail + `"Exact duplicate in vault"` + existing tag/source count + segmented toggle **`Skip` | `Merge metadata`**.
  - Tapping the card opens a lightweight bottom sheet showing the existing post's current tags & sources vs the incoming diff.
- **Perceptual near-duplicate (Phase 4 hook, `pHash`/`PDQ`):**
  - Item defaults to `selected = true`, `duplicateAction = IMPORT_NEW` with an amber badge `"Similar image in vault"`.
  - Tapping opens a side-by-side comparison sheet: Incoming (`W×H · EXT · Size`) vs Existing (`W×H · EXT · Size`), letting the user choose **`Keep both`** or **`Skip incoming`** (and optionally **`Copy tags from existing`** into the incoming draft!).

---

## 6. Auto-Tagging UI Specification

### 6.1 Visual Language of Tag Chips (5 Unambiguous States)

Every chip uses Heliotrope's namespace color palette ([Color.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/theme/Color.kt): Artist red, Copyright purple, Character green, General blue, Meta amber) plus distinct border/icon affordances so users can tell at a glance what will be saved vs what is only a suggestion:

| Chip State | Container & Border | Leading / Trailing Indicators | Tap Action | Long-Press Action |
|---|---|---|---|---|
| **1. Accepted (Manual / Extractor)** | Solid `tagContainerColor(ns)`, `1.5dp` solid `accent` border | None / `×` remove | None (or inspect) | Change namespace / edit draft (if `Pending`) |
| **2. Accepted (From Auto-Tag)** | Solid `tagContainerColor(ns)`, `1.5dp` solid `accent` border | Subtle leading `✦` icon (until saved) / `×` remove | None | Demote back to suggestion / blocklist tag |
| **3. Inherited Shared (in `This image`)** | `tagContainerColor(ns)` at 50% alpha, `1dp` dashed `accent` border | Leading `all` micro-label / `×` exclude from this image | None | Promote to local / view in `All selected` |
| **4. Suggested ML (Matches Vault Tag)** | Transparent / `surface`, `1dp` solid `accent` border | Leading colored dot (or existing post count `· 42`), trailing confidence `96%` | **1-tap → Accept** (promotes to `DraftTag.Existing`) | Open Suggestion Action Sheet (edit namespace, remap to existing tag, or **Never suggest**) |
| **5. Suggested ML (New Tag)** | Transparent / `surface`, `1dp` dashed `outline`/muted `accent` border | Leading `+`, trailing confidence `87%` | **1-tap → Accept** (promotes to `DraftTag.Pending`) | Open Suggestion Action Sheet (edit namespace, alias-link to existing vault tag, or **Never suggest**) |

> **Why distinguish Vault-Matched vs New suggestions?** Booru taggers predict from ~9,000–11,000 Danbooru tags, many of which the user may not want polluting their personal tag vocabulary. Highlighting tags that **already exist in the vault** makes it trivial to keep tag taxonomy tight and consistent while still allowing 1-tap creation of new tags.

### 6.2 `AutoTagSuggestionsTray` Component

Reusable composable shared identically across **Import**, **Post Detail Edit**, and **Gallery Batch Review**:

1. **Compact Header Row:**
   - Leading `✦` icon + `"Auto-tag"` + active model badge (e.g. `WD-ConvNeXt v3`) + status (`Queued`, `Analyzing…`, `14 suggestions`, `Failed · Retry`, or `No model installed · Install`).
   - Trailing actions:
     - **`⚙` Threshold popover/collapse toggle:** reveals an inline horizontal slider (`25% .. 95%`, step `5%`) + `"Vault tags only"` filter pill. Sliding filters the **already-computed prediction vector in memory (<1 ms)** with zero re-inference!
     - **`Accept ≥ 80%`** (or dynamic `"Accept N"`) button: 1-tap accepts all visible suggestions above the high-confidence mark (or all currently displayed if threshold was manually adjusted).
     - **`Re-run` / `Clear`** overflow when needed.
2. **Chip Ordering & Progressive Disclosure:**
   - Suggestions already present in the item's accepted tags or the user's **Blocklist** are automatically filtered out.
   - Sorted by: **Namespace priority** (`Character` → `Copyright` → `General` → `Meta/Rating`) → **Vault-match tiebreak** → **Confidence descending**.
   - Displays the first **12 chips** inline in a `FlowRow`. If more predictions exist above `minDisplayThreshold` (default `0.35`), shows a compact `"Show N more (≥ 35%) ▾"` pill that expands in place.
3. **Long-Press Suggestion Action Sheet:**
   - Shows raw model tag name, model confidence (`0.914`), and resolved vault match (if any).
   - Actions:
     - **Accept with different namespace** (e.g. change `general` → `character` or `copyright`).
     - **Map to existing vault tag…** (opens quick search over `VaultIndex`, optionally offering *"Also save `<raw_tag>` as an alias on `<existing_tag>`"* so future predictions auto-map!).
     - **Dismiss for this image** (adds to `dismissedSuggestionKeys`).
     - **Never suggest `<tag>`** (adds to persistent local `AutoTagBlocklist`, e.g., to permanently silence `1girl`, `solo`, `highres`, `absurdres`, or `commentary_request`).

### 6.3 Auto-Tagging Lifecycle State Machine (Per Item)

```mermaid
stateDiagram-v2
    [*] --> Unavailable : "No model pack installed"
    [*] --> Idle : "Model installed & mode == MANUAL"
    [*] --> Queued : "Model installed & mode != MANUAL"

    Unavailable --> Queued : "User installs model in Settings & returns"
    Idle --> Queued : "User taps 'Auto-tag'"

    Queued --> Running : "Single-worker queue picks highest-priority item"
    Queued --> Idle : "Item removed or session disposed"

    Running --> Ready : "Logits decoded & resolved against VaultIndex"
    Running --> Failed : "Decode / delegate error"

    Ready --> Running : "User switches active model or taps Re-run"
    Failed --> Queued : "User taps Retry"
```

### 6.4 Auto-Accept Modes (User-Configurable)

| Mode | Behavior When Inference Finishes | Best For |
|---|---|---|
| **`Suggest only` (Default)** | All predictions `>= suggestThreshold` (default `0.35`) land in `AutoTagSuggestionsTray`. Zero tags auto-added until tapped or `"Accept ≥ X%"` is pressed. | Curated vaults where every tag should be human-approved. |
| **`Auto-accept high confidence`** | Predictions `>= autoAcceptThreshold` (default `0.85`, excluding blocklist) auto-promote into `localTags` with `TagProvenance.AutoTagger` (`✦` badge); predictions in `[suggestThreshold, autoAcceptThreshold)` appear in the tray. | Fast bulk importing with minimal tapping. |
| **`Manual trigger`** | No automatic inference on staging; `"Auto-tag"` button runs inference on demand. | Battery-conscious or older devices when importing large batches. |

### 6.5 Reuse Across Other App Surfaces

1. **Post Detail Edit Mode ([PostMetadataSections.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/detail/PostMetadataSections.kt)):**
   - Inside `PostMetadataEditForm`, add an `"Auto-tag"` trigger row directly above `TagEditorSection`.
   - Tapping runs inference via the same `AutoTagInferenceQueue` (instant cache hit if recently tagged!) and renders `AutoTagSuggestionsTray` right inside the edit form, excluding tags already on the post.
   - Accepted suggestions enter the edit form's draft list and commit normally via `VaultRepository.updatePostMetadata()` when the user taps **Save**.
2. **Gallery Multi-Select ([GalleryScreen.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/gallery/GalleryScreen.kt)):**
   Two complementary batch surfaces serve distinct workflows:
   - **Shared `Add tag` Dialog (`BatchAddTagsDialog`) — Toggleable Shared Suggestions (Zero Layout Shift):**
     - Applies chosen tags to **all** `N` selected posts. When a classifier model is installed and `"Auto-suggest in batch Add Tag"` is enabled (Settings toggle + inline cancel/off toggle in the dialog), shows a compact **`Suggested for selection`** tray **strictly below** the tag input field and accepted chips (so typing/editing never shifts vertically).
     - **Zero incremental layout shift:** Never streams or re-sorts chips while the user is looking/tapping!
       - **Cache-first:** Checks `(sha256, modelId)` prediction cache for all `N` posts first (`< 10 ms`). If all are cached, renders the aggregated suggestions immediately in one stable pass.
       - **Single-pass reveal for uncached posts:** While uncached posts run, shows only a fixed-height 1-line progress bar (`"Analyzing 3 / 6…"` + `Cancel`). Chips reveal **once** when analysis completes. If cached chips were already visible while remaining posts finish, shows a non-shifting header pill (`"8 more analyzed · Refresh"`) so the chip grid never jumps under the user's finger.
     - **Latency cap via representative sampling:** Automatically infers at most **`6` uncached posts** (evenly spaced across the selection) so suggestions arrive in ~1 s on flagship / ~4 s on mid-range SoCs, labeled `"Based on 6 / 24 posts · Analyze all"` if the user wants full coverage.
     - **Shared-relevance filtering:** Surfaces tags recurring across the analyzed posts (e.g. `character:hatsune_miku · 5/6`) and hides tags already present on every selected post.
   - **Per-Post `✦ Auto-tag` Batch Sheet (Individualized ML Tagging):**
     - Add a `✦ Auto-tag` action to the floating selection action pill alongside `Add`, `Remove`, and `Delete` (using compact labels or icon+short-label layout so all 4 fit cleanly on 360–392dp widths like `courbet`).
     - Unlike `Add tag` (which stamps the same tags onto all posts), this tags **each post with its own predictions** in 3 clean steps:
       1. **Configure:** Shows selected count (`N posts`), active model, threshold slider (default `0.75`), and option `"Skip posts that already have ≥ K tags"`.
       2. **Running:** Cancelable progress bar (`7 / 24 · ~11s remaining`), running on the bounded single-worker queue.
       3. **Aggregated Review before Commit:** Shows every predicted tag with how many selected posts matched (`character:hatsune_miku · 12 posts`, `blue_eyes · 19 posts`), checked by default — user can uncheck any unwanted/noisy tag across the whole batch (or switch to a per-post stepper) and tap **`Apply X tags to N posts`** (single atomic `VaultRepository.batchAddTags` / per-post batch op-log commit!).

---

## 7. On-Device ML Engine & Model Management

### 7.1 Pluggable Engine Architecture

Keep ML inference completely decoupled from UI and storage via a clean interface in `data/autotag/`:

```kotlin
enum class AcceleratorBackend { NPU, GPU, CPU }

data class RawTagPrediction(
  val rawName: String,
  val namespace: TagNamespace,
  val confidence: Float,
)

data class AutoTagPredictionSet(
  val modelId: String,
  val accelerator: AcceleratorBackend,
  val inferenceTimeMs: Long,
  /** Predictions above storage cutoff (e.g. >= 0.20), sorted descending by confidence. */
  val predictions: List<RawTagPrediction>,
)

interface AutoTagger {
  val modelId: String
  val displayName: String
  val inputSizePx: Int
  val activeBackend: AcceleratorBackend

  /** Runs inference on a local image file. Thread-safe / serialized by caller queue. */
  suspend fun tagImage(imageFile: File): AutoTagPredictionSet

  fun close()
}
```

### 7.2 Preprocessing & Inference Queue Rules
- **Canonical booru tagger preprocessing** (matching SmilingWolf WD v3 / Haruka models):
  - Decode downsampled bitmap (`ImageDecoder` / `BitmapFactory` `inSampleSize`) → pad to square with white background (`#FFFFFF`) preserving aspect ratio → resize to `448×448` → convert to model channel order (`BGR` float32 `0..255` for WD v3, or model-manifest-declared color order & normalization!).
  - Reuse a single pre-allocated `FloatBuffer` / `ByteBuffer` on the single-worker ML thread so batch tagging 25 images allocates **zero** large transient arrays per image.
- **Priority Queue (`AutoTagInferenceQueue`):**
  - Runs on `Dispatchers.Default.limitedParallelism(1)` (1 active inference at a time so GPU/NPU memory and thermals stay bounded).
  - Supports `prioritize(sha256)`: when the user swipes to image #4 in the batch pager, image #4 jumps to the front of the pending queue immediately.
  - Persists an ephemeral LRU JSON cache keyed by `(sha256, modelId)` in `cacheDir/autotag_cache/` (storing predictions `>= 0.20`, ~2 KB/image) so reopening an image or adjusting the threshold slider never re-runs the model.
- **Delegate Fallback Chain:**
  - `NPU` (LiteRT CompiledModel / QNN / NNAPI where supported) → `GPU` (OpenCL / Vulkan delegate) → `CPU` (XNNPACK multi-threaded).
  - If a hardware delegate throws or produces `NaN` logits on a specific device driver, catch, persist a device-level fallback flag for that `(modelId, backend)`, and retry cleanly on the next delegate.

### 7.3 Classifier Model Management Page (`AutoTagSettingsScreen`)

Model packs and inference settings live on their own dedicated **`Classifier Models & Auto-Tagging`** page (`NavLayer.AutoTagSettings`), reachable from the **Settings Hub** (Section 8) or directly via the `"Setup auto-tagging"` link inside `ImportScreen` (never bundled in the APK):

- **Model Packs Catalog** (static manifest with pinned URLs + SHA-256 checksums, plus `"Import local model pack (.zip)"` for offline/power-user custom models):
  - **WD ConvNeXt v3 (Recommended Balanced):** ~100–190 MB (quantized/FP16), fast ConvNeXt ops that accelerate cleanly across both mid-range (`courbet`) and flagship (`SM_S931B`) Android GPUs/NPUs.
  - **WD EVA02 v3 / Haruka Tagger (High Accuracy):** optional larger pack for flagship devices.
  - Each pack ships `model.<tflite|onnx>` + `selected_tags.csv` + `manifest.json` (input size, RGB/BGR order, normalization, category-id → `TagNamespace` mapping).
  - Download uses atomic `.part` file + progress bar + SHA-256 verification + radio-select Active model + one-tap Delete.
- **Auto-Tagging Preferences** (stored in local `SharedPreferences` / DataStore, never in portable vault op-log):
  - Mode: `Suggest only` (default) / `Auto-accept ≥ threshold` / `Manual trigger`.
  - Default display threshold (`0.35`) & auto-accept threshold (`0.85`).
  - Per-namespace toggles: `Character`, `Copyright` (if supported by pack), `General`, `Rating as meta:` (off by default).
  - **Vault alias & canonical matching** (on by default).
  - **Auto-suggest in batch Add Tag** toggle (on by default when a model is installed; controls whether `BatchAddTagsDialog` runs cache-first + sampled suggestions automatically).
  - **Blocked ML Tags** editor (quick chip list of tags the auto-tagger will never suggest).
  - **Diagnostics card:** active delegate (`NPU` / `GPU` / `CPU`), last observed inference time (`e.g. 165 ms`), and `"Clear prediction cache"`.

---

## 8. Settings Hub & Top-Bar Navigation Architecture

The Gallery `TopAppBar` currently holds three management/action icons (`Sort`, `Tags`, `Vault Export/Import`), which cannot scale as Classifier Model Management and preferences are added.

### 8.1 Decluttered Gallery Top Bar

Reduce the Gallery `TopAppBar` to **two** focused actions:
- **`SwapVert`** — Sort order toggle (Newest / Oldest), kept one tap away for active browsing.
- **`Settings`** (`Icons.Default.Settings`) — Opens the new **`SettingsScreen` hub** (`NavLayer.Settings`).

`Tags` and `Import / Export` move out of the top bar into the Settings hub, keeping the top bar clean and giving every management area room for status subtitles and sub-pages.

### 8.2 Settings Hub Hierarchy (`SettingsScreen`)

```text
┌──────────────────────────────────────────────┐
│ ←  Settings                                  │
├──────────────────────────────────────────────┤
│ LIBRARY & VAULT                              │
│ ┌──────────────────────────────────────────┐ │
│ │ 🏷  Tags                              ›  │ │
│ │     428 tags · Browse, rename & merge    │ │
│ ├──────────────────────────────────────────┤ │
│ │ 📦  Import & Export                   ›  │ │
│ │     1,240 posts · 3.8 GB · Backup & ops  │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ AUTO-TAGGING                                 │
│ ┌──────────────────────────────────────────┐ │
│ │ ✨  Classifier Models & Auto-Tagging  ›  │ │
│ │     WD-ConvNeXt v3 · Suggest only · GPU  │ │
│ │     (or: No model installed · Tap setup) │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ IMPORT BEHAVIOR                              │
│ ┌──────────────────────────────────────────┐ │
│ │ After saving from Share Sheet            │ │
│ │ [Open in Heliotrope]  [Return to app]    │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ VAULT INFO                                   │
│   Device ID · Op-Log Events · Extractors     │
└──────────────────────────────────────────────┘
```

### 8.3 Sub-Pages & `NavLayer` Routes

Every Settings sub-page is a standard `PushLayerContainer` route in [Navigation.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/Navigation.kt) (inheriting the exact 1:1 predictive Back and mid-air swipe rules from [navigation-state-machine.md](navigation-state-machine.md)):

| Route (`NavLayer`) | Title | Responsibilities |
|---|---|---|
| `NavLayer.Settings` | **Settings** | Hub with live status subtitles (`tagCount`, `postCount`/`totalMediaBytes`, active classifier model/mode), inline import-behavior preferences, and compact vault diagnostics footer. |
| `NavLayer.AutoTagSettings` | **Classifier Models** | Model pack catalog (download/verify/select/delete/import `.zip`), auto-tag mode, thresholds, namespace toggles, tag blocklist, delegate diagnostics, and prediction cache clearing. |
| `NavLayer.Tags` | **Tags** | Existing [TagsScreen.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/tags/TagsScreen.kt) — browse by namespace, search, create, rename, re-namespace, edit aliases, merge, delete, or tap a tag to push a filtered `Gallery`. |
| `NavLayer.VaultPortability` | **Import & Export** | Focused refactor of [VaultSettingsScreen.kt](../app/src/main/kotlin/lt/ongsa/heliotrope/android/ui/vault/VaultSettingsScreen.kt) — Export `.zip` / Folder, Import & Merge `.zip` / Folder, Rebuild SQLite index from op-log, Clear thumbnail cache, and Vault storage breakdown. |

### 8.4 Deep-Link Flow from Import

When the user taps `"No model installed · Setup"` inside `ImportScreen`, Heliotrope pushes `NavLayer.AutoTagSettings` directly on top of `NavLayer.Import` (preserving all staged images and draft tags underneath). Once the user installs a model pack and navigates Back, `ImportScreen` observes the newly active model and automatically enqueues the staged images.

```mermaid
flowchart LR
    GAL["Gallery\n(TopBar: Sort + Settings)"] -->|Settings icon| SET["NavLayer.Settings\n(Settings Hub)"]
    SET --> TAGS["NavLayer.Tags\n(Tags Manager)"]
    SET --> ML["NavLayer.AutoTagSettings\n(Classifier Models)"]
    SET --> PORT["NavLayer.VaultPortability\n(Import & Export)"]

    GAL -->|"+ FAB / Share"| IMP["NavLayer.Import"]
    IMP -->|"Setup auto-tagging\n(preserves session)"| ML
    TAGS -->|"Tap tag"| SEARCH["NavLayer.Gallery\n(Filtered Search)"]
```

---

## 9. Navigation, Back Ownership & Edge Cases

### Back Ownership Integration ([navigation-state-machine.md](navigation-state-machine.md))

Inside `NavLayer.Import`, `childHandlesBack` is `true` iff any of these is active (highest priority first):
1. **Modal / Sheet open** (Discard confirm, Duplicate comparison sheet, Suggestion action sheet) → Back closes modal.
2. **Fullscreen staged image preview open** → Back closes fullscreen preview.
3. **Unsaved work exists** (`stagedImages.isNotEmpty() || hasDraftMetadata`) → Back opens **Discard Import?** dialog (`Keep editing` / `Discard`), preventing accidental swipe-back data loss.
4. **Empty Import screen** → `childHandlesBack = false`; OS predictive Back slides `NavLayer.Import` off immediately via `PushLayerContainer`.

### Atomic Batch Save (`VaultRepository.importBatch`)

Replace the per-item loop in `ImportScreen.kt` (`chosen.map { repository.importFile(...) }`) with a single `VaultRepository.importBatch(requests: List<BatchImportItem>)`:
1. Resolve/create all `DraftTag.Pending` tags once (deduplicating across the batch so two images creating `character:new_char` produce **one** `TAG_UPSERT` op, not two!).
2. Store blobs via `BlobStore.storeFile()` (content-addressed, SHA-256 verified) and generate `POST_UPSERT` / `POST_SET_NOTE` / `POST_TAG_ADD` / `POST_SOURCE_ADD` ops according to each item's `DuplicateAction` (`IMPORT_NEW`, `MERGE_METADATA`, or skip `SKIP`), assigning deterministic monotonic `createdAt` offsets so multi-image tweets and batch imports preserve their exact visual order under `SortOrder.NEWEST`.
3. Append all ops in **one** `opLogStore.appendLocalOps(ops)`, apply in **one** SQLite transaction `index.applyOps(ops)`, and bump `_revision.value++` **once**.
4. Kick off non-blocking thumbnail pre-warming on `Dispatchers.IO` after returning saved SHAs so the UI transitions immediately.

### Edge Cases Covered

| Scenario | Behavior |
|---|---|
| **User taps Save while ML is still running** | Allowed immediately! Saves currently accepted tags; cancels remaining inference jobs for the session cleanly on dispose. |
| **Mixed Share (`ACTION_SEND` `image/*` + `EXTRA_TEXT`)** | Stages the image AND parses URLs / artist hints from `EXTRA_TEXT` into `sources` / `tags` (does NOT trigger redundant remote image download since the image is already attached!). |
| **Remote extraction `NEEDS_AUTH` (NSFW / protected tweet)** | Preserves canonical source URL + suggested `artist:` tag, shows inline banner, and lets user tap `Photos` / `Raw Files` to drop the saved image right into the same session without losing metadata. |
| **Partial remote download (e.g. 3/4 images succeeded, 1 video skipped)** | Stages the 3 images, shows non-blocking info banner (`"Fetched 3 images · 1 video skipped"`), and lets user proceed. |
| **Exact duplicate staged alongside unique images** | Exact duplicate defaults to `SKIP` (or `MERGE_METADATA` if new metadata was attached) with clear badge; unique images stay selected; Save button accurately reflects `Save 3 new, merge 1`. |
| **Unsupported / corrupt file or OOM** | Caught per-file during streaming stage; valid files still stage; inline dismissible warning lists skipped filenames. |
| **No auto-tag model installed** | Import screen works 100% offline with zero clutter — shows only a subtle, dismissible 1-line `"Enable on-device auto-tagging →"` chip/link that pushes `NavLayer.AutoTagSettings` directly over the session. |
| **Session cleanup** | `import_staging/<sessionId>` is deleted on `ImportScreen` dispose AND stale directories older than 24h are swept at `HeliotropeApp.onCreate()` in case of process death. |

---

## 10. Phased Implementation Roadmap

Each phase is self-contained, unit-tested, and verifiable on real devices (`courbet` + `SM_S931B`):

1. **Phase 1 — Settings Hub + Import Flow Redesign (No ML dependency):**
   - Introduce `NavLayer.Settings` (`SettingsScreen`), rename/focus `VaultSettingsScreen` into **Import & Export** (`NavLayer.VaultPortability`), add placeholder/preferences shell for **Classifier Models** (`NavLayer.AutoTagSettings`), and declutter Gallery `TopAppBar` to `Sort` + `Settings`.
   - Introduce `DraftTag`, `ImportSessionState` (`SharedBatchMetadata` + `StagedItemState`), streaming `stageContentUriToTempFile` (`DigestOutputStream`), mixed `EXTRA_STREAM + EXTRA_TEXT` share parsing, and `VaultRepository.importBatch()`.
   - Build adaptive Single-Image Fast Path vs Multi-Image Batch Path (`HorizontalPager` preview + filmstrip + `This image / All selected` scope toggle), fullscreen staged preview, exact-duplicate resolution card, discard guard, and incoming-share-while-open prompt.
2. **Phase 2 — Auto-Tagging UI & Engine Contract:**
   - Define `AutoTagger`, `AutoTagInferenceQueue`, `AutoTagResolver` (Vault canonical + alias matching + blocklist), and `AutoTagSuggestionsTray` (5 chip states, live threshold slider, long-press namespace/alias/blocklist sheet).
   - Wire into Import, `PostMetadataEditForm`, `AutoTagSettingsScreen` preferences/blocklist, and Gallery multi-select batch sheet; unit-test resolution, layering, and queue priority with a deterministic fake tagger.
3. **Phase 3 — On-Device Model Runtime & Pack Manager:**
   - Integrate LiteRT (or ONNX Runtime Mobile) backend with `NPU → GPU → CPU` delegate fallback and reusable tensor buffers.
   - Complete downloadable model pack catalog + local `.zip` model import + SHA-256 verification + delegate latency diagnostics in `AutoTagSettingsScreen`, verified on both `courbet` (Snapdragon 732G) and `SM_S931B` (Snapdragon 8 Elite).
4. **Phase 4 — Perceptual Near-Duplicate Integration:**
   - Plug Backlog #3 (`pHash` / `PDQ` derived index) into `DuplicateMatch` and the side-by-side comparison sheet inside Import.
