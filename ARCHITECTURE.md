# AmniGaze Content Blocker (`AmniGaze-Android`) Architecture

> **Status:** Reflects `main` (**`980b052`**, `versionName = "3.0"`, `versionCode = 3`) after committing the pivot from dual-mode `MediaProjection` + `AccessibilityService` to single-model `AccessibilityService.takeScreenshot()` (API 30+) + in-app `WebView` moderation, plus uncommitted logging edits in `ErrorReportManager.kt` and `AmnGazeAccessibilityService.kt`. Earlier `MediaProjection` details are archived in [walkthrough.md](walkthrough.md).

---

## 1. High-Level Pipeline

```mermaid
flowchart TD
    subgraph Entry["Protection Modes (AppProtectionMode)"]
        SW["SYSTEM_WIDE_PROTECTION\nAmnGazeAccessibilityService"]
        IA["IN_APP_PROTECTION\nInAppBrowserScreen + WebViewModerationBridge"]
    end

    subgraph FastPath["P0 Fast-Path Checks"]
        LOCK["StrikeLockoutManager.isPackageLocked()\n(unconditional for both modes)"]
        URL["FastPathUrlAndKeywordScanner\nnsfw.txt (79,962 lines)"]
    end

    subgraph Vision["On-Device LiteRT Inference"]
        SHOT["AccessibilityService.takeScreenshot()\n(API 30+, no MediaProjection)"]
        PRE["Skin-Ratio Pre-Gate\nclassifySingleCropInternal() (< 0.045f -> SAFE)"]
        MODEL["nsfw_mobilenet_v2_140_224_quantized.tflite\n(QUANTIZED_NSFW, 5-class)"]
        SCORE["computeFiveClassNsfwScore()\n& sensitivity threshold"]
    end

    subgraph Enforce["Unified Enforcement (enforceViolation)"]
        STRIKE["StrikeLockoutManager.recordViolation()\n(3 strikes / 5 min -> 15-min lockout)"]
        CURTAIN["BlurOverlayManager\nCurtainBackdropCanvasView + 1s countdown"]
        EJECT["HARD_EJECT only:\nGLOBAL_ACTION_BACK + hide after 350 ms"]
    end

    SW --> LOCK
    LOCK -- "Locked" --> CURTAIN
    LOCK -- "Not locked" --> URL
    URL -- "Match" --> STRIKE
    URL -- "No match" --> SHOT
    SHOT --> PRE
    PRE -- "Pass" --> MODEL
    MODEL --> SCORE
    SCORE -- "Violation" --> STRIKE
    STRIKE --> CURTAIN
    CURTAIN -. "If HARD_EJECT" .-> EJECT
    IA --> MODEL
```

---

## 2. Core Runtime Components

| Component | File | Responsibility |
| :--- | :--- | :--- |
| Accessibility Blocker Service | `AmnGazeAccessibilityService.kt` | Exclusively handles `AccessibilityEvent`, lockout checks, `takeScreenshot()` capture (API 30+), `enforceViolation()`, and 1-second `lockoutCountdownRunnable` ticker. |
| Overlay Renderer | `BlurOverlayManager.kt` | Manages full-screen `CurtainBackdropCanvasView` overlay, strike status text (`COOLDOWN ACTIVE - REMAINING: MM:SS`), and "Return to Safe Home" controls. |
| AI Moderation Engine | `ContentModerationEngine.kt` | Loads `nsfw_mobilenet_v2_140_224_quantized.tflite` via LiteRT, runs skin-ratio pre-gates, 5-class scoring, and crop classification. |
| Pipeline & Debounce Logic | `ProtectionPipelineLogic.kt` | Defines `ViolationTriggerSource`, `ViolationMatch`, `StrikeDecision`, `StrikeLockoutManager`, `FastPathUrlAndKeywordScanner`, `ScrollScheduleAction`, and `ScrollSettleDebounceController`. |
| In-App WebView Bridge | `WebViewModerationBridge.kt` | Defines `ViewportMediaItem`, `MediaVerdict`, `PlatformUsageTracker`, `ShortcutHelper`, and bridges DOM media checks to `ContentModerationEngine`. |
| Legacy Regional Blur Helpers | `HaramBlurEngineLogic.kt` | Retained shared types/helpers (`DetectedGender`, `CandidateBlurBox`, `TrackedBlurRegion`, `HaramBlurFilterLogic`, `AntiFlickerRegionTracker`, `AutoRunReminderController`, `HaramBlurRuntimeBus`). |
| State & ViewModel | `AmnGazeState.kt`, `AmnGazeViewModel.kt` | Holds `AppProtectionMode`, `EnforcementMode`, `ModerationModelType`, and UI/settings state. |
| Navigation & Theme | `AmnGazeApp.kt`, `InAppProtectionScreens.kt`, `ui/` | 7-screen Compose shell (`Screen` enum) and `runWithPinGate` toggles. |
| Local Diagnostics | `CrashLogger.kt`, `ErrorReportManager.kt` | Uncaught exception handler and singleton local error report manager (zero remote upload). |

---

## 3. Removed Components (Committed in `980b052`)

The following components were removed from `app/src/main/` in commit `980b052`:
- `HaramBlurProjectionService.kt` (MediaProjection foreground capture service)
- `RegionalBlurOverlayView.kt` (floating regional mosaic/blur overlay)
- `HaramBlurDashboardSection.kt` (dual-mode dashboard controls)
- `app/src/main/assets/amn_gaze.tflite` (~5.96 MB)
- `app/src/main/assets/model_lite_gender_q.tflite` (~669 KB)
- `FOREGROUND_SERVICE_MEDIA_PROJECTION` permission and social deep-link `<intent-filter>` from `AndroidManifest.xml`

---

## 4. On-Device AI Engine & Thresholds

### Bundled Model & Blocklist (`app/src/main/assets/`)
- **`nsfw_mobilenet_v2_140_224_quantized.tflite`** (4,991,160 bytes) — single active classifier (`ModerationModelType.QUANTIZED_NSFW`).
- **`nsfw.txt`** (1,296,885 bytes, 79,962 lines) — offline adult domain list used by `FastPathUrlAndKeywordScanner`.

`ContentModerationEngine.resolveAdultBlockerModelType()` (lines 465-466) unconditionally routes adult detection to `ModerationModelType.QUANTIZED_NSFW`.

### Active Skin-Ratio Pre-Gates (`ContentModerationEngine.kt`)
Multiple skin-ratio thresholds currently coexist in `ContentModerationEngine.kt` and are tracked for consolidation in [docs/ROADMAP.md](docs/ROADMAP.md):

| Location | Threshold / Logic | Notes |
| :--- | :--- | :--- |
| `classifySingleCropInternal()` (L1106) | `skinRatio < 0.045f` | Pre-inference short-circuit to `SAFE (0f)` (defeats `pornProb >= 0.82f` override below; tracked in Phase 0). |
| `computeFiveClassNsfwScore()` (L105, L111-116) | `skinRatio < 0.05f && pornProb < 0.82f`; safe-UI guard bypassed if `includeSexyScore && sexyProb >= 0.45f` | Restored to `0.05f` / `0.45f`. KDoc at L43-47 & L77-80 is stale. |
| `computeFiveClassNsfwScore()` (L119) | `hentaiProb >= 0.65f && neutralProb < 0.20f && skinRatio >= 0.08f` | Suppresses false hentai spikes on 2D UI/icons. |
| `computeFiveClassNsfwScore()` (L127) | `skinRatio >= 0.08f` (when `!includeSexyScore`, unless `pornProb >= 0.82f`) | Stricter modesty gate when `includeSexyScore` is off. |
| `computeFiveClassNsfwScore()` (L134) | `skinRatio >= 0.05f` | Gates `sexyScore` contribution. |
| `computeFiveClassBreakdown()` (L168, L174, L179) | `0.05f` early return (no `sexyProb` carve-out); `0.08f` hentai & `revealingSkin` gates | Inconsistent with `computeFiveClassNsfwScore()`; tracked in Phase 0. |

---

## 5. Unified Strike Lockout & Enforcement Behaviour

Both `EnforcementMode` values (`CURTAIN_SHIELD` and `HARD_EJECT`) share the same strike and lockout pipeline in `AmnGazeAccessibilityService.kt`:

- **`onAccessibilityEvent` (L375-379):** Calls `strikeLockoutManager.isPackageLocked(pkg, now)` unconditionally (no mode check). Locked packages immediately trigger `showLockoutCurtainAndRedirectHome(...)`.
- **`enforceViolation()` (L680-685):** Unconditionally calls `strikeLockoutManager.recordViolation(packageName, now, triggerSource)`. On the 3rd strike within a 5-minute window, a **15-minute cooldown** activates.
- **Overlay (L689-700):** Both modes display `overlayManager.showCurtainShield(...)` with strike count and live 1-second countdown (`lockoutCountdownRunnable`). A 30-second snooze (`allowFalsePositiveUnblur`) is allowed only when `!parentalPinEnabled && StrikeLockoutManager.canSnoozeViolationFor30s(triggerSource)` (`TEXT_KEYWORD_MATCH` only).
- **Mode Difference (L702-707):** Only `HARD_EJECT` additionally executes `performGlobalAction(GLOBAL_ACTION_BACK)` and hides the overlay after `350L` ms.

> **Stale Code Comments:** `AmnGazeAccessibilityService.kt:381` is updated for unified lockouts, while L34 (`"Bulldog-Style"`), L44, and KDoc L648-659 remain stale and are scheduled for cleanup in [docs/ROADMAP.md](docs/ROADMAP.md).

---

## 6. Parental Control PIN Gating

- **`AmnGazeApp.kt` (`MainDashboardScreen`):** Turning OFF three core toggles requires `runWithPinGate`:
  - `viewModel.toggleUrlFastPath()` (L1377-1381)
  - `viewModel.toggleIncludeSexyScore()` (L1393-1397)
  - `viewModel.toggleBlockIncognito()` (L1409-1413)
- **`InAppProtectionScreens.kt` (L322, `SettingsScreen`):** The `runWithPinGate` wrapper was removed from the **Protection Mode** row (`onClick = { onOpenProtectionModeChooser() }`) so users can switch between `SYSTEM_WIDE_PROTECTION` and `IN_APP_PROTECTION`.

---

## 7. Known Gaps & Dead Code (Honest State)

1. **Deleted model enum entries:** `ModerationModelType.DEFAULT_NSFW` and `GENDER_FILTER` remain in `AmnGazeState.kt:50-54` (`amnGazeModelType` defaults to `DEFAULT_NSFW` at L282, while `AmnGazeViewModel.kt:51-52` defaults pref read to `QUANTIZED_NSFW`).
2. **Dead GPU delegate & Caffe BGR branches:** `ContentModerationEngine.kt:682-684` maps the deleted filenames; L690 gates GPU delegate on `DEFAULT_NSFW` (so `QUANTIZED_NSFW` never enables GPU delegate); L920 defaults to `DEFAULT_NSFW`; L1127 checks `isCaffeBgr` against `DEFAULT_NSFW`.
3. **Unused ML Kit dependency:** `com.google.mlkit:face-detection:16.1.7` (`app/build.gradle.kts:76`) is initialised at `ContentModerationEngine.kt:648-661` and only called inside `detectRegionalBlurCandidates()` (L1308-1344), which has **zero callers** in `app/src/main/java/` (only called by unit test `AmnGazeLogicTest.kt:829`).
4. **No product flavors yet:** Neither `playstore` nor `fdroid` flavors exist yet in `app/build.gradle.kts`.
5. **Release & Android 15+ hardening missing:** `isMinifyEnabled = false` and `packaging { jniLibs { useLegacyPackaging = false } }` is not yet configured.
6. **Staged security port:** Five Anti-Uninstall / Anti-Bypass files in `docs/security_port/` are uncompiled `com.alhaq.amnishield.*` references and are **not** active protection.
7. **Legacy comments/names & uncommitted logging:** `AndroidManifest.xml:43` still has comment `AmniHaze`; legacy `HaramBlur*` symbol names remain in Kotlin files; `themes.xml` still references `Theme.MyApplication`; unit tests live under `app/src/test/java/com/example/`. `ErrorReportManager.kt` defines 5 `LogCategory` streams (`CRASH`, `AI_SCAN`, `ACCESSIBILITY`, `SYSTEM_PROTECTION`, `BLURRING`), but only `AI_SCAN` and `SYSTEM_PROTECTION` are called, writes are synchronous, PII sanitisation is missing, and there is no Logs Viewer screen yet.
8. **Deleted `GENDER_FILTER` fallback in WebView:** `classifyCropForHaramBlur()` (`ContentModerationEngine.kt:1628-1687`) falls back to `skinRatio >= 0.24f` / `>= 0.30f` when `GENDER_FILTER` is `null`, inflating false positives on close-up portraits/hands.
9. **Dead duplicate `Detection Sensitivity` row & in-memory WebView lockout:** `InAppProtectionScreens.kt:338-348` renders `haramBlurSensitivity` in System-Wide Settings (a no-op since `AmnGazeAccessibilityService.kt:578` reads `PREFS_KEY_BLUR_SENSITIVITY`), and `InAppProtectionScreens.kt:960` uses an in-memory `StrikeLockoutManager()`.

---

## 8. Zero-Knowledge Guarantees

- All LiteRT classification and `nsfw.txt` lookups execute 100% locally on-device.
- No screenshots, frames, URLs, or usage telemetry are transmitted off-device.
- `CrashLogger.kt` and `ErrorReportManager.kt` store diagnostics strictly on-device.
