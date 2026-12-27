# Heliotrope Navigation & Gesture State Machine

This document is the authoritative specification for Heliotrope's explicit navigation stack, animation phases, Back ownership, and gesture arbitration.

## 1. Core Invariants

1. **Logical Pop vs. Visual Flight Separation (1:1 Back Semantics):**
   - The synchronous instant any `NavLayer` or `DetailVisit` enters `Closing`, it is **logically popped** (`isInteractive = false`) on Frame 0 while staying mounted visually until its spring lands.
   - The next-highest non-closing entry underneath **immediately** becomes the active Back & gesture target on the exact same frame (zero `LaunchedEffect` delay).
   - **Exact 1:1 Back count:** Triggering *N* Android Back gestures pops *N* active screens/modals in order, even when spammed faster than animation durations. Once zero screens remain above root `Gallery[0]`, the next Back delegates to Android OS to exit/background the app.
2. **Strict Chronological Z-Order:**
   - `MainNavigation.stack` renders oldest → newest (`0 .. lastIndex`).
   - `GalleryLayerHost.detailVisits` renders oldest → newest (`0 .. lastIndex`), with each visit's `VisitHeroOverlay` clipped inside its own opaque card so Visit `k + 1` (both page and hero) is strictly above Visit `k`.
3. **Directional Mid-Air Drag Ownership:**
   - Touch-and-hold never grabs an animating page or image.
   - Mid-air gesture interception depends strictly on drag direction:
     - **`PushLayerContainer`:** only a deliberate rightward swipe (`dx > 0`, `|dx| > 1.2 * |dy|`) grabs `Entering` or `SnappingBack`. Vertical scrolling, leftward swipes, and touch-and-hold pass untouched to child content.
     - **`DetailVisit`:** only a deliberate downward pull from scroll top (`scroll == 0`, inside viewport, `dy > 0`, `|dy| > 1.15 * |dx|`) grabs `Opening` or `SnappingBack`. Horizontal swipes (`HorizontalPager`), upward scrolls, mid-page scrolls, and touch-and-hold pass untouched to child handlers.
4. **100% Opaque Symmetric Zoom Transition:**
   - Detail pages are always opaque (never cross-faded transparently over the Search/Gallery page).
   - `Opening`, `Dragging`, `SnappingBack`, and `Closing` share one unified `(heroRect, containerRect)` model with live 4-corner display/window radii (`WindowInsets.getRoundedCorner`), so the detail page moves and scales 1:1 with the hero everywhere.

---

## 2. Back Ownership Priority Stack

At every frame, the **single effective Back target** is the highest active (non-closing) item in this priority order:

```mermaid
flowchart TD
    A["1. Open Dialog / Modal (Delete confirm, Tag editor)"]
    B["2. Detail Sub-Mode (Fullscreen zoom, Metadata Edit form)"]
    C["3. Top Interactive DetailVisit on Top Active GalleryLayer"]
    D["4. Top Active Pushed NavLayer (Search Gallery / Import / Settings / AutoTagSettings / Tags / VaultPortability / StandalonePost)"]
    E["5. Android OS Default (Exit / Background App at Root Gallery)"]

    A --> B --> C --> D --> E
```

Because Compose runs `SideEffect`s in pre-order (outer/lower composables first, inner/higher composables second), when an upper item transitions synchronously to `Closing`, the lower item's `PredictiveBackHandler` enables **before** the upper item's disables — leaving zero dead window between consecutive Back gestures.

---

## 3. Primitive A: `PushLayer` State Machine (`PushLayerContainer`)

Applies to pushed Search `Gallery`, `Import`, `Settings`, `AutoTagSettings`, `Tags`, `VaultPortability`, and `StandalonePost`.

```mermaid
stateDiagram-v2
    [*] --> Entering : "stack.add(entry)"
    Entering --> Resting : "enter spring lands (x = 0)"
    Entering --> Dragging : "OS predictive back OR rightward swipe"
    Entering --> Closing : "toolbar Back OR instant Back"

    Resting --> Dragging : "OS predictive back OR rightward swipe"
    Resting --> Closing : "toolbar Back"

    Dragging --> Closing : "commit (predictive back commit OR release >= 40% / flick > 1100 px/s)"
    Dragging --> SnappingBack : "cancel (predictive back cancel OR release below threshold / left flick)"

    SnappingBack --> Resting : "snap spring lands (x = 0)"
    SnappingBack --> Dragging : "OS predictive back OR rightward swipe"
    SnappingBack --> Closing : "toolbar Back"

    Closing --> [*] : "exit spring lands (x = +/-width) -> remove entry from stack"
```

### `PushLayer` Interaction Matrix

| User Input | `Entering` | `Resting` | `Dragging` | `SnappingBack` | `Closing` (non-interactive) |
|---|---|---|---|---|---|
| **OS Predictive Back (start / move)** | Cancel enter spring → `Dragging` from exact `currentX` (1:1 finger tracking). | → `Dragging` (1:1 finger tracking). | Continue 1:1 tracking. | Cancel snap-back → `Dragging` from exact `currentX`. | **Bypassed** — handler disabled synchronously on Frame 0; Back routes straight to next active target underneath. |
| **OS Predictive Back (commit)** | *(via `Dragging`)* → `Closing` with velocity; layer below activates synchronously. | *(via `Dragging`)* → `Closing`; layer below activates synchronously. | → `Closing` (`±widthPx`) with velocity; layer below activates synchronously. | *(via `Dragging`)* → `Closing`. | **Bypassed** (routes underneath). |
| **OS Predictive Back (cancel)** | *(via `Dragging`)* → `SnappingBack` with velocity. | *(via `Dragging`)* → `SnappingBack` with velocity. | → `SnappingBack` (`0f`) with velocity. | *(via `Dragging`)* → `SnappingBack`. | **Bypassed**. |
| **Toolbar Back Button** | → `Closing` (`+widthPx`) from `currentX`; layer below activates synchronously. | → `Closing` (`+widthPx`); layer below activates synchronously. | → `Closing` (`+widthPx`). | → `Closing` from `currentX`. | **Ignored / pass-through**. |
| **In-Page Swipe Right (`dx > 0`, `|dx| > 1.2|dy|`)** | Catch mid-air → `Dragging` from `currentX`. | Lock → `Dragging` (1:1 rightward drag). | Continue 1:1 tracking. | Catch mid-air → `Dragging` from `currentX`. | **Pass-through** to active layer underneath. |
| **In-Page Swipe Left / Vertical Scroll / Touch & Hold** | **Ignored** — forwarded untouched to child content. | **Ignored** — forwarded untouched to child content. | Consumed by active horizontal drag until lift. | **Ignored** — forwarded untouched to child content. | **Pass-through** to active layer underneath. |
| **Tap Inside Page** | Allowed normally. | Allowed normally. | Ignored during drag. | Allowed normally. | **Pass-through** to active layer underneath. |

---

## 4. Primitive B: `DetailVisit` State Machine (`PostDetailPagerScreen` + `DetailVisitController`)

Applies to every image opened from a `GalleryLayerHost`. Multiple `DetailVisit`s may coexist in `detailVisits` (zero or more `Closing` underneath, at most one interactive visit on top).

```mermaid
stateDiagram-v2
    [*] --> Opening : "tap thumbnail (or catch same closing visit mid-air)"
    Opening --> Resting : "open spring lands"
    Opening --> Dragging : "OS predictive back OR pull down from top"
    Opening --> Closing : "toolbar Back"

    Resting --> Dragging : "OS predictive back OR pull down from scroll == 0"
    Resting --> Closing : "toolbar Back (when not Editing/Fullscreen)"

    Dragging --> Closing : "commit (predictive back commit OR pull >= 32% / flick > 950 px/s)"
    Dragging --> SnappingBack : "cancel (predictive back cancel OR release below threshold / upward flick)"

    SnappingBack --> Resting : "snap spring lands"
    SnappingBack --> Dragging : "OS predictive back OR pull down from top"
    SnappingBack --> Closing : "toolbar Back"

    Closing --> [*] : "close spring lands in cell -> remove visit"
    Closing --> Opening : "tap SAME thumbnail in Gallery -> transfer rect/corners/velocity to new top visit"
```

### `DetailVisit` Interaction Matrix

| User Input | `Opening` | `Resting` | `Dragging` | `SnappingBack` | `Closing` (non-interactive) |
|---|---|---|---|---|---|
| **OS Predictive Back (start / move)** | Cancel open spring → `Dragging` from current hero rect (2D rounded card follow). | If `Editing`/`Fullscreen`: handled by sub-mode `BackHandler`. Else → `Dragging`. | Continue 1:1 2D tracking. | Cancel snap-back → `Dragging` from current rect. | **Bypassed** — handler disabled synchronously on Frame 0; Back routes straight to Gallery / lower layer. |
| **OS Predictive Back (commit)** | *(via `Dragging`)* → `Closing` into cell with velocity; Gallery activates synchronously. | *(via `Dragging`)* → `Closing` into cell with velocity. | → `Closing` into cell with velocity; Gallery activates synchronously. | *(via `Dragging`)* → `Closing`. | **Bypassed**. |
| **OS Predictive Back (cancel)** | *(via `Dragging`)* → `SnappingBack` with velocity. | *(via `Dragging`)* → `SnappingBack` with velocity. | → `SnappingBack` with velocity. | *(via `Dragging`)* → `SnappingBack`. | **Bypassed**. |
| **Toolbar Back Button** | → `Closing` from current rects back into cell. | If `Editing`: exit edit mode. Else → `Closing` into cell. | → `Closing` into cell. | → `Closing` from current rects. | **Ignored / pass-through**. |
| **Touch & Hold (movement < slop)** | **Do nothing** (opening continues). | **Do nothing** (clean tap on hero enters `Fullscreen`). | *(N/A)* | **Do nothing** (snap-back continues). | **Pass-through** to Gallery underneath. |
| **Pull Down (`scroll == 0`, in viewport, `dy > 0`, `|dy| > 1.15|dx|`)** | Catch mid-air → `Dragging` from current rect. | Lock → `Dragging` on `Initial` pass (consumes before `verticalScroll` / `HorizontalPager`). | Continue 1:1 2D tracking. | Catch mid-air → `Dragging` from current rect. | **Pass-through** to Gallery underneath. |
| **Swipe Left / Right (`HorizontalPager`)** | **Ignored by pull-down** — forwarded to `HorizontalPager` (`syncActiveHero` snaps cleanly on page change). | **Ignored by pull-down** — pages smoothly through query. | Consumed by active 2D drag until lift. | **Ignored by pull-down** — forwarded to `HorizontalPager`. | **Pass-through** to Gallery underneath. |
| **Swipe Up / Scroll Down (or Pull Down when `scroll > 0`)** | **Ignored by pull-down** — forwarded to `verticalScroll`. | **Ignored by pull-down** — normal `verticalScroll`. | Consumed by active 2D drag until lift. | **Ignored by pull-down** — normal `verticalScroll`. | **Pass-through** to Gallery underneath. |
| **Tap Tag Chip** | Push new `NavLayer.Gallery(ByTag)` on top of `stack` (this visit stays preserved underneath). | Push new `NavLayer.Gallery(ByTag)` on top of `stack`. | Ignored during drag. | Push new `NavLayer.Gallery(ByTag)`. | **Ignored / pass-through** (never opens tag from a closing card). |
| **Tap Gallery Thumbnail Underneath** | *(blocked — opaque interactive visit)* | *(blocked — opaque interactive visit)* | *(blocked — active drag)* | *(blocked — snapping back)* | **Allowed on Frame 0!** Opens new `DetailVisit` at **higher z-index** above this closing visit (or catches this visit mid-air if tapping the same thumbnail). |

---

## 5. Rapid Back-Spam Walkthrough (5 Back Gestures)

Stack: `[Gallery0 → DetailA → Gallery1(Search) → DetailB → Gallery2(Search)]` (4 items above root `Gallery0`)

```mermaid
sequenceDiagram
    participant User
    participant Dispatcher as "Back Ownership"
    participant Stack as "Visual Stack (bottom -> top)"

    Note over Dispatcher,Stack: "Active target: Gallery2"
    User->>Dispatcher: "Back #1 (t = 0 ms)"
    Dispatcher->>Stack: "Gallery2 -> Closing (slides out); Active target synchronously = DetailB"

    User->>Dispatcher: "Back #2 (t = 70 ms, Gallery2 still sliding)"
    Dispatcher->>Stack: "DetailB -> Closing (shrinks into Gallery1); Active target synchronously = Gallery1"

    User->>Dispatcher: "Back #3 (t = 140 ms, Gallery2 + DetailB still closing)"
    Dispatcher->>Stack: "Gallery1 -> Closing (slides out); Active target synchronously = DetailA"

    User->>Dispatcher: "Back #4 (t = 210 ms)"
    Dispatcher->>Stack: "DetailA -> Closing (shrinks into Gallery0); Active target = Root Gallery0 (no handler)"

    User->>Dispatcher: "Back #5 (t = 280 ms)"
    Dispatcher->>Stack: "5th Back -> Android OS backgrounds/exits app cleanly (exact 1:1 count)"
```
