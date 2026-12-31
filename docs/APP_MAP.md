# AmniGaze Content Blocker (`AmniGaze-Android`) App & Source Map

Complete inventory of screens, source files, assets, tests, and staged reference files as of `main` (**`980b052`**, `versionName = "3.0"`, `versionCode = 3`).

---

## 1. Navigation & Screen Map (`Screen` enum in `AmnGazeApp.kt:58-66`)

```mermaid
flowchart LR
    WELCOME["WELCOME"] --> MODE["PROTECTION_MODE_SELECT"]
    MODE --> SETUP["QUICK_SETUP"]
    SETUP --> DASH["MAIN_DASHBOARD"]
    DASH --> BROWSER["IN_APP_BROWSER"]
    DASH --> SETTINGS["SETTINGS"]
    DASH --> PLATFORMS["CONNECTED_PLATFORMS"]
    SETTINGS --> MODE
```

| Route | Role | Key File |
| :--- | :--- | :--- |
| `WELCOME` | First-launch introduction and privacy disclosure | `AmnGazeApp.kt` |
| `PROTECTION_MODE_SELECT` | Choose `SYSTEM_WIDE_PROTECTION` or `IN_APP_PROTECTION` | `AmnGazeApp.kt` |
| `QUICK_SETUP` | Permission onboarding (Accessibility, Overlay, Notifications, Battery) | `AmnGazeApp.kt` |
| `MAIN_DASHBOARD` | Status hub, PIN-gated toggles (`urlFastPath`, `includeSexyScore`, `blockIncognito`), strike/enforcement controls | `AmnGazeApp.kt` |
| `IN_APP_BROWSER` | Moderated `WebView` browser with DOM blur overlays | `InAppProtectionScreens.kt`, `WebViewModerationBridge.kt` |
| `SETTINGS` | Protection Mode switcher (unlocked at L322), sensitivity, enforcement mode, PIN controls | `InAppProtectionScreens.kt` |
| `CONNECTED_PLATFORMS` | Platform shortcuts and usage tracking (`PlatformsBottomSheet` / list) | `InAppProtectionScreens.kt`, `WebViewModerationBridge.kt` |

---

## 2. Source Inventory (`app/src/main/java/com/amngaze/`)

| File | Status | Role |
| :--- | :--- | :--- |
| `MainActivity.kt` | Active | Single-activity Compose entry point |
| `AmnGazeApp.kt` | Active | Root Compose navigation (`Screen` enum), onboarding, `MainDashboardScreen`, `runWithPinGate` toggles |
| `AmnGazeState.kt` | Active (contains dead enum entries) | `AppProtectionMode`, `EnforcementMode`, `ModerationModelType` (still lists deleted `DEFAULT_NSFW` & `GENDER_FILTER`) |
| `AmnGazeViewModel.kt` | Active | State management and SharedPreferences persistence (defaults model pref to `QUANTIZED_NSFW`) |
| `AmnGazeAccessibilityService.kt` | Active (stale comments) | `AccessibilityService.takeScreenshot()` (API 30+), unconditional lockout check, unified `enforceViolation()`, 1s `lockoutCountdownRunnable` |
| `BlurOverlayManager.kt` | Active | `CurtainBackdropCanvasView` and full-screen overlay lifecycle + live cooldown timer |
| `ContentModerationEngine.kt` | Active (dead ML Kit / GPU paths) | LiteRT inference (`QUANTIZED_NSFW`), skin-ratio pre-gates, 5-class scoring, unused `detectRegionalBlurCandidates()` |
| `ProtectionPipelineLogic.kt` | Active | `ViolationTriggerSource`, `ViolationMatch`, `StrikeDecision`, `StrikeLockoutManager`, `FastPathUrlAndKeywordScanner`, `ScrollScheduleAction`, `ScrollSettleDebounceController` |
| `WebViewModerationBridge.kt` | Active | `ViewportMediaItem`, `MediaVerdict`, `PlatformUsageTracker`, `ShortcutHelper`, `WebViewModerationBridge` |
| `InAppProtectionScreens.kt` | Active | `SettingsScreen`, `InAppBrowserScreen`, `PlatformsBottomSheet`, `AutoRunAppPickerDialog` |
| `HaramBlurEngineLogic.kt` | Legacy / Shared | `DetectedGender`, `CandidateBlurBox`, `TrackedBlurRegion`, `HaramBlurFilterLogic`, `AntiFlickerRegionTracker`, `AutoRunReminderController`, `HaramBlurRuntimeBus` |
| `CrashLogger.kt` | Active | Local `Thread.UncaughtExceptionHandler` crash logger |
| `ErrorReportManager.kt` | Active | Singleton local error report manager |
| `ui/components/AmnGazeComponents.kt` | Active | Shared Compose UI primitives |
| `ui/theme/Color.kt`, `Theme.kt`, `Type.kt` | Active | Material 3 colour scheme and typography |

### Deleted Files (Committed in `980b052`)
- `HaramBlurProjectionService.kt`
- `RegionalBlurOverlayView.kt`
- `HaramBlurDashboardSection.kt`
- `app/src/main/assets/amn_gaze.tflite`
- `app/src/main/assets/model_lite_gender_q.tflite`

---

## 3. Assets & Manifest

### `app/src/main/assets/`
- `nsfw_mobilenet_v2_140_224_quantized.tflite` (4,991,160 bytes)
- `nsfw.txt` (1,296,885 bytes, 79,962 lines)

### `app/src/main/AndroidManifest.xml`
- **Activities:** `.MainActivity` (social deep-link `<intent-filter>` removed)
- **Services:** `.AmnGazeAccessibilityService` (note: line 43 still has stale comment `AmniHaze`)
- **Providers:** `FileProvider` (`authorities="com.amngaze.fileprovider"`)
- **Permissions:** `INTERNET`, `SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `VIBRATE`, `FOREGROUND_SERVICE`

---

## 4. Test Suite Inventory

All test files declare `package com.amngaze` even though their directories still use legacy template names (`com/example/` and `com/AmnGaze/`):

| File | Framework | Notes |
| :--- | :--- | :--- |
| `app/src/test/java/com/example/AmnGazeLogicTest.kt` | Robolectric / JUnit | Core logic tests (contains the only caller of `detectRegionalBlurCandidates()` at L829) |
| `app/src/test/java/com/example/ExampleRobolectricTest.kt` | Robolectric (SDK 34) | Template smoke test |
| `app/src/test/java/com/example/ExampleUnitTest.kt` | JUnit | Template `2 + 2 == 4` test |
| `app/src/test/java/com/example/GreetingScreenshotTest.kt` | Roborazzi | Compose screenshot test (`app/src/test/screenshots/greeting.png`) |
| `app/src/androidTest/java/com/AmnGaze/ExampleInstrumentedTest.kt` | AndroidJUnit4 | Template instrumented test |

---

## 5. Staged Uncompiled Security Port (`docs/security_port/`)

Copied from `AmniShield-Android` as reference material only. **Not compiled, not registered in `AndroidManifest.xml`:**

1. `AdminReceiver.kt` (`package com.alhaq.amnishield.receivers`)
2. `AntiUninstallDetector.kt` (AmniShield Blocker Pipeline header)
3. `AntiUninstallPasswordActivity.kt` (`package com.alhaq.amnishield.ui.activity`)
4. `AntiUninstallPasswordComposeScreen.kt` (`package com.alhaq.amnishield.ui.screens`)
5. `RestoreBypassProtection.kt` (`package com.alhaq.amnishield.security`, imports `AlwaysOnShieldsConfig`)

---

## 6. Working-Tree & Git Hygiene Items

- `hs_err_pid11696.log` and `replay_pid11696.log`: **deleted** from disk.
- `debug.keystore`: local binary on disk (2,618 bytes).
- `.idea/*`: 10 IDE files were accidentally committed in `980b052` (pending untracking).
- `fix_real_device_blurring` branch (`ffe632e`) and stale `.git/worktrees/fix_real_device_blurring` entry still present locally (pending cleanup).
- Leftover stub directories `AmnHaze-Android` and `AmniHaze-Android` (pending removal).
