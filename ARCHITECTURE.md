# AmnGaze — System Architecture & Technical Reference (`ARCHITECTURE.md`)

AmnGaze is an on-device, zero-knowledge Android visual content moderation and screen protection application powered by Android's `AccessibilityService` API, `MediaProjection` API, `WebView` DOM Moderation Bridge, and Google AI Edge LiteRT (`.tflite`). All inference, pixel sampling, and diagnostic logging execute 100% locally on-device with zero network transmission of screen frames or personal data.

---

## 1. High-Level System Architecture

```mermaid
flowchart TD
    subgraph UI["Presentation Layer (Jetpack Compose + Material 3)"]
        Welcome["Welcome & Onboarding Screens"]
        ModeSelect["Protection Mode Selector (System-Wide vs In-App)"]
        Dashboard["MainDashboardScreen (Module 1 + Module 2 Master Toggles)"]
        InAppHub["InAppProtectionScreens (Protected WebView Social & Browser Hub)"]
    end

    subgraph State["State & Persistence Layer"]
        VM["AmnGazeViewModel (Single-Source ViewModel)"]
        Prefs["SharedPreferences & Runtime StateFlow (AmnGazeState)"]
        Bus["HaramBlurRuntimeBus (Live Region & Scroll Telemetry)"]
    end

    subgraph Module1["Module 1: 3-Layer Accessibility Explicit & Adult Blocker"]
        A11y["AmnGazeAccessibilityService"]
        FastPath["Layer 1: FastPathUrlAndKeywordScanner (<5ms URL/Keyword Gate)"]
        HWCapture["Layer 2: Scroll-Debounced takeScreenshot() HardwareBuffer"]
        Shield["Layer 3: BlurOverlayManager (App-Scoped Curtain & 3-Strike Lockout)"]
    end

    subgraph Module2["Module 2: HaramBlur Real-Time Regional Blurring"]
        Proj["HaramBlurProjectionService (MediaProjection Frame Pipeline)"]
        Tracker["AntiFlickerRegionTracker (Exterior Luma + Perimeter Lock + Patch Retention)"]
        RegOverlay["RegionalBlurOverlayView (100% Opaque Pixelate/Blur/Solid Renderer)"]
    end

    subgraph WebEngine["In-App WebView Moderation Engine"]
        Bridge["WebViewModerationBridge (Mutation/Intersection Observer + Batch Queue)"]
    end

    subgraph AI["On-Device LiteRT Vision Engine (ContentModerationEngine)"]
        QuantNSFW["QUANTIZED_NSFW (nsfw_mobilenet_v2_140_224_quantized.tflite)"]
        FaceDet["ML Kit + Legacy FaceDetector + GENDER_FILTER (model_lite_gender_q.tflite)"]
        SkinGrid["16x16 YCbCr Skin Locus & Tight Contour Refiner"]
    end

    UI --> VM
    VM --> Prefs
    A11y --> FastPath
    A11y --> HWCapture
    HWCapture --> AI
    A11y --> Shield
    Proj --> AI
    Proj --> Tracker
    Tracker --> RegOverlay
    Tracker --> Bus
    InAppHub --> Bridge
    Bridge --> AI
```

---

## 2. Core Modules & File Responsibilities

| File | Responsibility |
| :--- | :--- |
| [MainActivity.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/MainActivity.kt) | Application entry point; registers `CrashLogger` and mounts Jetpack Compose shell (`AmnGazeApp`). |
| [AmnGazeApp.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/AmnGazeApp.kt) | Main Compose navigation host, onboarding flow, Module 1 dashboard settings, and theme integration. |
| [HaramBlurDashboardSection.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/HaramBlurDashboardSection.kt) | Module 2 (HaramBlur) collapsible dashboard controls: 3-step permission strip, Target Gender (`Female`, `Male`, `Both`), Sensitivity (`Low`, `Medium`, `High`), Overlay Style (`Blur`, `Pixelate`, `Black`, `Gray`, `Skin`), and Effect Strength (`1..10`). |
| [InAppProtectionScreens.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/InAppProtectionScreens.kt) | Dual protection mode selector, Connected Platforms manager, 4-digit Parental PIN gate, daily usage timers, and Protected In-App `WebView` Browser Hub. |
| [AmnGazeViewModel.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/AmnGazeViewModel.kt) | Unified single-source `ViewModel` managing `StateFlow<AmnGazeState>` and synchronizing `SharedPreferences`. |
| [ContentModerationEngine.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/ContentModerationEngine.kt) | On-device LiteRT inference engine, 3-crop whole-screen classifier, YCbCr skin-ratio estimator, ML Kit Face Detection (`minFaceSize = 0.035f`, `PERFORMANCE_MODE_FAST`) with legacy `android.media.FaceDetector` fallback, head+hair (+22%) and upper-torso (+110%) bounding box expansion, horizontal photo-card face merger, and row-isolated adjacent person box merger. |
| [ProtectionPipelineLogic.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/ProtectionPipelineLogic.kt) | Layer 1 `FastPathUrlAndKeywordScanner` (80k adult domain `HashSet`), `StrikeLockoutManager` (rolling 5-minute 3-strike window), `FalsePositiveWhitelistManager` (child-safe 30s keyword-only snooze), and `ScrollDebounceController`. |
| [AmnGazeAccessibilityService.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/AmnGazeAccessibilityService.kt) | Accessibility Service orchestrating Layer 1 fast-path URL/keyword checks, Layer 2 debounced `takeScreenshot()` captures (`180ms` settle + `900ms` lazy-load follow-up + `1,500ms` video heartbeat), and Layer 3 shield triggers. |
| [BlurOverlayManager.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/BlurOverlayManager.kt) | App-scoped (`shieldedPackage`) whole-screen Curtain Shield (`TYPE_ACCESSIBILITY_OVERLAY`) with non-freezing touch flags and automatic launcher immunity dismissal. |
| [HaramBlurEngineLogic.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/HaramBlurEngineLogic.kt) | Pure policy logic for HaramBlur candidate filtering (`shouldBlurCandidate`), bounding box expansion, horizontal face card merging, spatial NMS merging, 100% opaque style/color math, 2-pass fast box blur (`applyFastBoxBlur`), and `AntiFlickerRegionTracker` with calibrated perimeter diff (`0.065f`), exterior diff (`0.055f`), and 900ms TTL. |
| [HaramBlurProjectionService.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/HaramBlurProjectionService.kt) | Foreground `MediaProjection` service capturing screen frames with decoupled `processFrameBitmap`, latest settled frame buffering (`pendingLatestBitmap`) with atomic drain, +250ms debounced stationary verification runnable, clean reference patch extraction, 12x12 fast box-blurred `previewPatch` bitmaps, and driving `RegionalBlurWindowManager`. |
| [RegionalBlurOverlayView.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/RegionalBlurOverlayView.kt) | Non-touch-blocking (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`) custom `View` rendering 100% solid opaque (`alpha = 255`, `params.alpha = 1.0f`, `overlayView.alpha = 1.0f`) regional blur, gapless desaturated mosaic pixelation, and solid color shields with safe `previewPatch` lifecycle recycling. |
| [WebViewModerationBridge.kt](file:///home/habib/PROJECTS/Amni/AmnHaze-Android/app/src/main/java/com/amngaze/WebViewModerationBridge.kt) | JavaScript `MutationObserver` + `IntersectionObserver` bridge for In-App `WebView` moderation, synchronous clean-capture preparation, queued batch evaluation, and 100% opaque CSS backdrop filtering. |

---

## 3. On-Device AI Models & Inference Invariants

### 3.1 Model Routing & Preprocessing (`ContentModerationEngine.kt`)
1. **`ModerationModelType.QUANTIZED_NSFW` (`nsfw_mobilenet_v2_140_224_quantized.tflite`)**:
   - **Exclusive 5-Class Adult/NSFW Classifier**: `resolveAdultBlockerModelType()`, `classifyScreenMultiCrop()`, and `evaluateNsfwAndSkinBreakdown()` route exclusively to `QUANTIZED_NSFW` (`[0]=drawings, [1]=hentai, [2]=neutral, [3]=porn, [4]=sexy`).
   - **Elimination of `DEFAULT_NSFW` (`amn_gaze.tflite`) RGB Mismatch**: `amn_gaze.tflite` expects Caffe BGR `0..255` with VGG mean subtraction (`B - 104f, G - 117f, R - 123f`). It is never invoked with `[0, 1]` RGB normalization, and the secondary `DEFAULT_NSFW` fallback pass is removed from `classifyScreenMultiCrop()`. If `DEFAULT_NSFW` is ever invoked directly, `preprocessBitmapInternal()` applies Caffe BGR mean subtraction.
2. **`ModerationModelType.GENDER_FILTER` (`model_lite_gender_q.tflite`)**:
   - **Localized Face Gender Classifier (`128x128`)**: Used strictly for localized faces (`isFaceAnchor == true`) discovered by Google ML Kit Face Detection (or fallback legacy `FaceDetector`).
   - **Never Invoked on Unanchored Grid Cells**: When `isGridCell == true` (no localized face inside the grid cell), `classifyCropForHaramBlur()` never calls `GENDER_FILTER` and never crops `headCrop`. Instead, it evaluates the full grid cell using `QUANTIZED_NSFW` and `estimateSkinPixelRatio()`, assigning `gender = inheritedGender ?: DetectedGender.UNKNOWN`.

### 3.2 Zero False-Positive UI & Text Guards (Module 1)
To guarantee that dark/light app UI, text pages, settings screens, and vector icons never false-trigger Module 1:
1. **Pre-Inference Skin Short-Circuit (`classifySingleCropInternal`)**:
   - Computes `val skinRatio = estimateSkinPixelRatio(cropBitmap)` on a `16x16` RGB + YCbCr human skin locus before running LiteRT inference.
   - If `skinRatio < 0.045f`, short-circuits immediately and returns `SAFE (confidence = 0f)` without invoking LiteRT.
2. **5-Class NSFW Scoring Gates (`computeFiveClassNsfwScore`)**:
   - **Skin & Media Presence Gate**: If `skinRatio < 0.05f` and `pornProb < 0.82f`, returns `0.0f` (`SAFE`).
   - **Safe UI / Text Guard**: If `(neutralProb + drawingsProb) >= 0.50f` and `pornProb < 0.82f`, returns `0.0f` (`SAFE`).
   - **False Hentai Spike Suppression**: Includes `hentaiProb` only when `hentaiProb >= 0.65f && neutralProb < 0.20f && skinRatio >= 0.08f`; otherwise `explicitScore = pornProb`.
   - **Optional Sexy Weight (`0.85x`)**: When `includeSexyScore == false`, returns `explicitScore` only (requiring `skinRatio >= 0.08f`).
3. **Sensitivity Slider Threshold Curve (`confidenceThresholdForSensitivity`)**:
   - `20%` (Maximum Strict): `0.78f`
   - `25%` (Strict): `0.74f`
   - `50%` (Balanced / Default): `0.60f`
   - `75%` (Aggressive): `0.48f`
   - `95%` (Maximum): `0.38f`

---

## 4. Module 2: HaramBlur Regional Detection & 100% Opaque Rendering

### 4.1 Dual-Case Candidate Filtering (`HaramBlurFilterLogic.shouldBlurCandidate`)
1. **Mandatory Explicit Rule**: Always blurs any candidate where `explicitPornNudityConfidence >= max(0.55f, sensitivity.threshold)`.
2. **Case 1 — Localized Face Anchor (`candidate.gender != DetectedGender.UNKNOWN`)**:
   - `Target == FEMALE`: Blurs if `gender == FEMALE` and `effectiveConf >= max(0.62f, sensitivity.threshold)`. Strictly never blurs `DetectedGender.MALE`.
   - `Target == MALE`: Blurs if `gender == MALE` and `effectiveConf >= max(0.62f, sensitivity.threshold)`. Strictly never blurs `DetectedGender.FEMALE`.
   - `Target == BOTH`: Blurs if `effectiveConf >= max(0.58f, sensitivity.threshold)`.
3. **Case 2 — Unanchored Grid Cell or Body Region (`candidate.gender == DetectedGender.UNKNOWN`)**:
   - Evaluates `bodyVisualScore = explicitPornNudityConfidence + revealingSkinConfidence`.
   - Blurs when `bodyVisualScore >= max(0.42f, sensitivity.threshold)` **AND** (`revealingSkinConfidence >= 0.25f || explicitPornNudityConfidence >= 0.35f`).
   - Ensures lingerie/body tiles without a visible frontal face are blurred immediately while walls, curtains, doors, and background tiles (`bodyVisualScore ~ 0.0f`) are never blurred.

### 4.2 ML Kit Face Detection, Head/Torso Expansion & Bounding Box Unification
- **Bundled Google ML Kit Face Detection (`com.google.mlkit:face-detection:16.1.7`)**:
  - Uses `PERFORMANCE_MODE_FAST` with `minFaceSize = 0.035f` to detect small thumbnail faces and angled/tilted faces (roll/yaw) that legacy detectors miss.
  - Wrapped in a graceful `try ... catch (t: Throwable)` fallback to `android.media.FaceDetector` to guarantee Robolectric headless JVM unit tests pass without native link errors.
- **Head, Hair & Torso Bounding Box Expansion**:
  - Bounding box is expanded left, right, and top by `+22%` of face width/height to cover complete hair, hijab, headwear, and neck.
  - Bounding box bottom is expanded downward by `+110%` of face height to cover the upper torso and shoulders.
- **Horizontal Photo-Card Face Merging (`mergeHorizontalCardFaces`)**:
  - Automatically merges adjacent faces appearing on the same horizontal media card (horizontal distance `< 1.8 * faceWidth` and vertical overlap `> 0.3f`) into a single unified card blur box.
- **Row-Isolated Adjacent Merging (`mergeAdjacentPersonBoxes`)**:
  - Merges vertically or horizontally adjacent skin/body/face boxes (`IoU >= 0.15f` or shared edge overlap `>= 0.50f`) when one has an anchored face.
  - **Prohibition of Vertical Row Merging for Face-Free Grid Cells**: Two face-free grid cells (`a.isGridCell && b.isGridCell`) must **never** merge vertically across rows, eliminating giant screen-height column strips on multi-row search layouts.
- **Tight Contour Bounding Box (`computeTightSkinBoundingBox`)**:
  - Computes the tight `[minX, minY, maxX, maxY]` bounding box of skin/foreground samples on the `16x16` sample grid inside the triggered cell, padded by `+8%`.

### 4.3 100% Solid Opaque Rendering & Decoupled Stationary Frame Pipeline
- **Decoupled Frame Acquisition & Settled Frame Pipeline (`HaramBlurProjectionService`)**:
  - Decouples frame extraction from inference via `processFrameBitmap(Bitmap, Boolean)`.
  - When new frames arrive while busy or rate-limited, pixels are copied to `pendingLatestBitmap` under lock with `hasPendingSettledFrame.set(true)`.
  - In `finally`, `hasPendingSettledFrame` triggers an immediate drain.
  - A debounced `stationaryVerificationRunnable` runs at `+250ms` on `workerHandler` to ensure that when scrolling abruptly halts and `VirtualDisplay` ceases frame emissions, the settled stationary viewport is fully scanned and blurred.
- **100% Solid Opaque Styles (`AmnGazeState.kt` & `RegionalBlurOverlayView.kt`)**:
  - All `HaramBlurOverlayStyle` color hexes enforce `0xFF` alpha:
    - `BLUR`: `0xFF1E293B`
    - `PIXELATE`: `0xFF0F172A`
    - `BLACK`: `0xFF000000`
    - `GRAY`: `0xFF64748B`
    - `SKIN`: `0xFFD4A373`
  - `RegionalBlurWindowManager` enforces `params.alpha = 1.0f` and `overlayView.alpha = 1.0f`.
  - `onDraw(canvas)` enforces `xfermode = null` and explicit `paint.alpha = 255` across all draw routines (`boxFillPaint`, `mosaicBlockPaint`, `filterBitmapPaint`, `borderPaint`), eliminating dark translucent sunglasses tinting and see-through gaps.
- **12x12 Preview Patch Fast Box Blur (`applyFastBoxBlur`)**:
  - `previewPatch` resolution is elevated from `8x8` to `12x12`.
  - A 2-pass horizontal and vertical box blur is applied to patch pixels, forcing every pixel alpha to `0xFF`. The blurred patch is rendered with bilinear filtering clipped to the region's rounded rect, completely obscuring high-contrast sharp text and facial features beneath.
- **Calibrated Anti-Flicker Retention & Perimeter Protection (`AntiFlickerRegionTracker`)**:
  - `PERIMETER_STATIONARY_DIFF_THRESHOLD = 0.065f` prevents the overlay view's own 2dp antialiased border ring from inflating perimeter difference above threshold.
  - `EXTERIOR_STATIONARY_DIFF_THRESHOLD = 0.055f` and `DEFAULT_REGION_TTL_MS = 900L`.
  - Stationary locked regions (`reg.id in lockedRegionIds`) are unconditionally retained across empty detection frames with refreshed timestamps, permanently fixing blur box flickering and 350-400ms disappearances on stationary screens.
- **In-App `WebView` DOM Overlay (`WebViewModerationBridge.kt`)**:
  - Applies `filter: blur(28px) brightness(0.22) contrast(0.4)` paired with an opaque `[data-amngaze-verdict="BLURRED"]::before` backdrop (`#1E293B`).

