# Heliotrope Android — Performance Notes & Profiling Playbook

Notes measured on real hardware (`SM_S931B` / Snapdragon 8 Elite, 120Hz = `8.33 ms` frame budget, Skia Vulkan). Findings are separated by evidence strength: only the first section is a hard **never** rule backed by controlled A/B Perfetto traces.

---

## Hard Rule (Perfetto A/B Proven)

### Never put platform Material 3 `Ripple` on elements that launch Compose transitions

#### What happens (Perfetto signature)
On Android, Material 3's default `LocalIndication` (`ripple()`) delegates to Android's platform `RippleDrawable`, whose ~380 ms expand/fade animation runs as a native C++ **`RenderNodeAnimator` on `RenderThread`**.

Meanwhile, Compose's own animations (`Animatable`, `HeroOpenSpring`, `PageSlideEnterSpring`) run on the **UI thread**.

While *any* `RenderNodeAnimator` is active on `RenderThread`:
1. Android HWUI's `CanvasContext` arms an independent `RenderThread` vsync callback (`AChoreographer_vsyncCallback` → `queue mFrameCallbackTask to run after 0.5–1.8 ms`).
2. Whenever the UI thread takes longer than `0.5–1.8 ms` (e.g. `3.4 ms` on Frame 1 of an image click while `PostMetadataView` hydrates from SQLite — well inside the `8.33 ms` budget), `RenderThread`'s timer fires **before** the UI thread calls `postAndWait`, executes `prepareAndDraw`, and submits a **stale copy of the previous frame** just to advance the invisible ripple.
3. When the UI thread finishes `1–2 ms` later and submits the real transition frame, `RenderThread` aborts `DrawFrames` with **`Frame skipped: AlreadyDrawn`** — dropping Frame 1 of the zoom animation and desyncing the `BLASTBufferQueue` swapchain (causing cascading `waiting for HWC release` GPU fence stalls).

#### Controlled A/B Perfetto result (`SM_S931B`, identical 9 tap/close loop, ~1,300 frames at 120Hz)

| Metric | With `Ripple` on `GalleryGrid` | With `indication = null` |
|---|---:|---:|
| `Dropped Frame` (`Frame skipped: AlreadyDrawn`) | `13` (and `30` on `v0.1.2`) | **`0`** |
| `queue mFrameCallbackTask` / `prepareAndDraw` | Every vsync for ~380 ms | **`0`** |
| `waiting for HWC release` stalls | `874` (`avg 4.92 ms`) | **`0`** |
| `waiting for GPU completion` avg / max | `5.99 ms` / `14.19 ms` | **`3.57 ms` / `7.64 ms`** |
| On-time frames (`avg actual_ms`) | `9.95 ms` | **`6.79 ms` (`100%` on-time)** |

#### Rule
- **Platform Material 3 ripples are disabled app-wide** inside `HeliotropeTheme` (`ui/theme/Theme.kt`) via `LocalRippleConfiguration provides null` (prevents Material 3 `DelegatingThemeAwareRippleNode` from ever creating `AndroidRippleNode` / `RippleDrawable` / `RenderNodeAnimator`) and `LocalIndication provides PressHighlightIndication` (pure-Compose UI-thread highlight in `ui/theme/PressFeedback.kt`).
- Keep explicit **`indication = null`** (with `remember { MutableInteractionSource() }`) on `GalleryGrid` cells (`GalleryGrid.kt`) and staged-import preview taps (`ImportComponents.kt`) so hero/fullscreen transitions have zero tap flash.
- For tactile feedback on Material 3 buttons (`IconButton`, `TextButton`, `FloatingActionButton`), use `Modifier.pressScaleFeedback(interactionSource)` / `TactileIconButton` / `TactileTextButton` (`ui/theme/PressFeedback.kt`), which animate strictly in Compose's graphics-layer phase with zero `RenderNodeAnimator`.

---

## Observations & Guidelines (Not Strict Rules — Verify in Perfetto Before Acting)

The notes below came from `dumpsys gfxinfo`, `logcat`, and `simpleperf` before controlled Perfetto A/B testing. Treat them as useful defaults and hypotheses to check in Perfetto rather than rigid rules.

### 1. `CompositingStrategy.Offscreen` on full-screen animating containers
- In `simpleperf`, scaling `Layer B` (`PostDetailScreen.kt`) under `CompositingStrategy.Auto` caused FreeType (`libft2.so`) to re-rasterize glyphs across fractional scales (`Glyph Count` > `1,000`).
- Setting `CompositingStrategy.Offscreen` on `Layer B` cut `Glyph Count` from `1,329 → 30`, **but** in `dumpsys gfxinfo` (not isolated in Perfetto) `99th` GPU time jumped from `6 ms → 15 ms` (`75` GPU frames at `13–18 ms`), likely due to full-screen `1080×2340` offscreen render-target bandwidth on Adreno whenever children invalidate.
- Default to `CompositingStrategy.Auto` unless a controlled Perfetto A/B trace shows `Offscreen` wins for a specific static layer.
- Side observation from Perfetto: `ShadowCircularRRectOp` on `Layer A` took only `0.020 ms`/frame on Snapdragon 8 Elite, so rounded-rect shadow tessellation is not a concern there.

### 2. General Compose hygiene on transition hot paths
Reasonable defaults (not individually isolated in Perfetto):
- Avoid passing fast-flipping transition state into underlying screens when not needed (e.g. `GalleryScreen` takes `allowSelectionBack = isTopLayer && hasGallerySelection && topInteractiveVisitId == null` in `Navigation.kt` so it stays `false` during normal browsing).
- Gate selection-only modifiers (`animateDpAsState`, `RoundedCornerShape`, `.clip`) inside `if (selectionMode)` in `GalleryGrid.kt`.
- Guard `dismissKeyboard()` with `onFocusChanged` (`GalleryScreen.kt`) to avoid `InsetsController.hide(ime())` / `ImeTracker` logcat/IPC noise when the search bar isn't focused.
- Read animated scroll/transition values in layout/draw/`graphicsLayer` phases instead of composition, and keep per-page `ScrollState` in a plain `HashMap` rather than `mutableStateMapOf`.

### 3. Local-only image pipeline (`VaultImageCache`)
Because all vault images are local `java.io.File`s on `minSdk = 35`, `ui/components/VaultImageCache.kt` replaces Coil with `ImageDecoder` (`ALLOCATOR_HARDWARE`) + `LruCache` + ref-counted `SingleflightDecoder`:
- Synchronous `LruCache` hits on Frame 0 (`LocalThumbnailImage`, `LocalHeroImage`).
- Singleflight coalescing between `VisitHeroOverlay` and `PostDetailHeroImage` so cold clicks decode once instead of twice in parallel, with ref-counted cancellation when off-screen cells dispose.
- Bounded IO decode dispatchers + sequential `N ± 2` prefetch in `PostDetailScreen.kt`.

---

## Profiling Playbook

### Avoid cold-JIT skew when comparing builds
Every fresh `adb install -r` resets ART to `status=verify` and wipes the in-memory JIT cache (`simpleperf` showed heavy `nterp` interpreter + `Jit thread pool` CPU right after install compared to a long-lived process with a hot JIT cache).
- For fair A/B comparisons on `localRelease`, AOT-compile before tracing:
  ```bash
  adb shell cmd package compile -m speed -f lt.ongsa.heliotrope.android.debug
  ```
- `app/src/localRelease/AndroidManifest.xml` enables `<profileable android:enabled="true" android:shell="true" />` (zero runtime overhead, not shipped in production `release`) so both `Perfetto` and `simpleperf` can attach on non-rooted `user` devices.

### Standard workflow
1. **Perfetto system trace first (`android-profiler` skill):**
   ```bash
   android profiler systemtrace start --preset=graphics --package=lt.ongsa.heliotrope.android.debug --output=trace.perfetto-trace
   # reproduce interaction
   android profiler systemtrace stop
   ```
   Check with `trace_processor`:
   - `android_frames` joined with `actual_frame_timeline_slice` grouped by `jank_type` (`*App Deadline Missed*` and `Dropped Frame`; `Buffer Stuffing` with `On-time Present` is pipeline depth, not a dropped frame).
   - `RenderThread`: `Frame skipped: AlreadyDrawn`, `prepareAndDraw`, `queue mFrameCallbackTask`.
   - `GPU completion` (`waiting for GPU completion *`) and `HWC release` (`waiting for HWC release *`).
   - UI thread Compose phases (`Recomposer:recompose`, `AndroidOwner:measureAndLayout`, `AndroidOwner:draw`, `postAndWait`).
2. **`simpleperf` for CPU callstacks (when Perfetto shows CPU-bound `Running` time):**
   ```bash
   adb shell simpleperf record -e cpu-clock -f 4000 --call-graph dwarf --duration 12 \
     --app lt.ongsa.heliotrope.android.debug -o /data/local/tmp/perf.data
   ```
   Deobfuscate against `app/build/outputs/mapping/localRelease/mapping.txt`.

---

## Future Performance Backlog
- **Smaller thumbnail variant:** Add a lightweight smaller grid thumbnail tier (for zoomed-out / small-cell grid views) while keeping the 512px variant for normal cells and hero placeholders.
- **Baseline Profile:** Generate a `baseline-prof.txt` covering Gallery scroll, Detail hero open/close, and HorizontalPager swipes so fresh release installs start AOT-fast without waiting for background dexopt.
