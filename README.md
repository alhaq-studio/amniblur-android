# AmniGaze Content Blocker (`AmniGaze-Android`)

**Zero-knowledge, 100% on-device Android content blocker and in-app moderated browser powered by LiteRT (TensorFlow Lite) and Accessibility screenshot inspection.**

> **Current Repository State:** Branch `main` at **`980b052`** (single-model `AccessibilityService.takeScreenshot()` API 30+ + in-app `WebView` pivot, `versionName = "3.0"`, `versionCode = 3`, 35/35 unit tests). Root `LICENSE` (`GPL-3.0-or-later`) and `NOTICE` (flagging proprietary ML Kit removal prior to F-Droid) are present; follow-up logging and FOSS-hardening work is tracked in [docs/ROADMAP.md](docs/ROADMAP.md).

---

## Documentation Index

| Document | Purpose |
| :--- | :--- |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Current system architecture, Mermaid pipeline diagram, LiteRT inference & skin-ratio gates, unified 3-strike lockout, PIN gating, and honest code/build gaps. |
| [docs/APP_MAP.md](docs/APP_MAP.md) | Complete 7-screen UI map, source file inventory, assets, tests, and staged `docs/security_port/` reference files. |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Gap-driven P0/P1/P2 roadmap covering stabilization, Anti-Bypass / Anti-Uninstall integration, FOSS flavors, and 16 KB page alignment. |
| [walkthrough.md](walkthrough.md) | Historical archive of the earlier `MediaProjection` + dual-model era (`c4f7a8a` / `7d1b904`). |

---

## Canonical Naming Matrix

Across the visual moderation suite, historical renames have left different names across folders, remotes, and source files. Use this matrix as the source of truth:

| Surface | Actual Value | Notes |
| :--- | :--- | :--- |
| Repository Directory | `AmniGaze-Android` | Local workspace path `/home/habib/PROJECTS/Amni/AmniGaze-Android` (renamed from `AmnGaze-Android`) |
| Product Display Name | `AmniGaze Content blocker` | Defined in `settings.gradle.kts` and `res/values/strings.xml` |
| Android `namespace` / `applicationId` | `com.amngaze` (target: **`com.alhaq.amni`**) | Must rename before first Play Store upload |
| Git Remote | `alhaq-studio/amniblur-android` | Legacy remote name |
| Sibling Browser Extension | `AmniHaze-Extention` | Manifest name `AmniHaze - AI Visual Blur & Mask` (`v0.2.1`; pinned remote `alhaq-studio/amniblur-extention`); source scripts `amngaze-content.js` / `amngaze-background.js` |

**Terminology Standard:** Do not use `"Bulldog mode"` or `"Bulldog Hard Eject"` in docs or new UI copy. Use **Anti-Bypass**, **Anti-Uninstall**, **Curtain Shield** (`CURTAIN_SHIELD`), and **Hard Eject** (`HARD_EJECT`).

---

## Core Architecture Summary

1. **System-Wide Protection (`SYSTEM_WIDE_PROTECTION`)**:
   - Uses `AmnGazeAccessibilityService` with `AccessibilityService.takeScreenshot()` (Android 11 / API 30+).
   - No `MediaProjection` prompt or foreground media-projection service is used.
   - Runs fast-path URL and keyword scanning (`FastPathUrlAndKeywordScanner` against `nsfw.txt`, 79,962 lines) alongside on-device LiteRT inference (`nsfw_mobilenet_v2_140_224_quantized.tflite`, ~4.8 MB).
   - Displays a full-screen opaque overlay via `BlurOverlayManager` (`CurtainBackdropCanvasView`).
2. **In-App Protected Browser (`IN_APP_PROTECTION`)**:
   - Restored Compose `WebView` browser (`Screen.IN_APP_BROWSER`) using `WebViewModerationBridge` and `InAppProtectionScreens.kt` to inspect and blur DOM images/videos locally.
3. **Unified 3-Strike Lockout & Cooldown**:
   - Both `CURTAIN_SHIELD` and `HARD_EJECT` call `strikeLockoutManager.recordViolation()` inside `AmnGazeAccessibilityService.enforceViolation()` and escalate to a 15-minute cooldown after 3 strikes in the 5-minute window, with a live 1-second countdown (`lockoutCountdownRunnable`).
   - Only `HARD_EJECT` additionally invokes `performGlobalAction(GLOBAL_ACTION_BACK)` and hides the overlay after 350 ms.
   - Note: `AmnGazeAccessibilityService.kt:381` was updated for unified lockout enforcement, while legacy comments/KDoc (L34 `"Bulldog-Style"` and L648-659) are tracked for cleanup in [docs/ROADMAP.md](docs/ROADMAP.md).
4. **Parental Control PIN Gating**:
   - Turning off `urlFastPath`, `includeSexyScore`, and `blockIncognito` is gated via `runWithPinGate` in `AmnGazeApp.kt`.
   - The **Protection Mode** switcher row in `InAppProtectionScreens.kt:322` is intentionally unlocked so users can switch between `SYSTEM_WIDE_PROTECTION` and `IN_APP_PROTECTION`.
5. **100% On-Device Zero-Knowledge Privacy**:
   - Zero telemetry, zero analytics, zero remote image/frame uploads, and local crash logging (`CrashLogger.kt` / `ErrorReportManager.kt`).

---

## Bundled Assets (`app/src/main/assets/`)

| File | Size | Purpose |
| :--- | :--- | :--- |
| `nsfw_mobilenet_v2_140_224_quantized.tflite` | ~4.8 MB (4,991,160 bytes) | Quantized MobileNetV2 5-class NSFW classifier (`QUANTIZED_NSFW`) |
| `nsfw.txt` | ~1.3 MB (1,296,885 bytes, 79,962 lines) | Offline adult domain blocklist for fast-path scanning |

> **Honest Code Status:** `ModerationModelType` in `AmnGazeState.kt` still declares `DEFAULT_NSFW` and `GENDER_FILTER`, and `com.google.mlkit:face-detection:16.1.7` is still declared in `app/build.gradle.kts` (its only caller, `detectRegionalBlurCandidates()`, is unused in `app/src/main/java/`). Both are tracked as P0/P1 cleanup items in [docs/ROADMAP.md](docs/ROADMAP.md).

---

## Tech Stack & Build Configuration

| Property | Value |
| :--- | :--- |
| `compileSdk` / `targetSdk` / `minSdk` | `36` / `36` / `24` |
| `versionCode` / `versionName` | `3` / `3.0` |
| `abiFilters` | `arm64-v8a`, `x86_64` |
| Java Compatibility | Java 11 |
| Gradle / AGP / Kotlin | `9.6.0` / `9.5.3` / `2.2.10` (Compose BOM `2024.09.00`, KSP `2.3.6`) |
| AI Runtime | `litert:1.0.1`, `litert-gpu:1.0.1` (`mlkit:face-detection:16.1.7` pending removal) |
| Release Hardening | `isMinifyEnabled = false`; `jniLibs.useLegacyPackaging = false` (16 KB page alignment) and `playstore`/`fdroid` product flavors are tracked in [docs/ROADMAP.md](docs/ROADMAP.md) before first store release |

---

## Quick Start

```bash
# Build debug APK
./gradlew :app:assembleDebug

# Run unit & Robolectric tests
./gradlew :app:testDebugUnitTest
```

### Android Permissions Declared (`app/src/main/AndroidManifest.xml`)
- `INTERNET` (used by the in-app `WebView` browser; zero telemetry)
- `SYSTEM_ALERT_WINDOW` (draws Curtain Shield overlay via `BlurOverlayManager`)
- `POST_NOTIFICATIONS` (service status notifications)
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (keeps accessibility service alive)
- `VIBRATE` (haptic feedback)
- `FOREGROUND_SERVICE` (`FOREGROUND_SERVICE_MEDIA_PROJECTION` has been removed)

---

## Staged Security Port (`docs/security_port/`)

Five reference files copied from `AmniShield-Android` (`AdminReceiver.kt`, `AntiUninstallDetector.kt`, `AntiUninstallPasswordActivity.kt`, `AntiUninstallPasswordComposeScreen.kt`, `RestoreBypassProtection.kt`) are staged under `docs/security_port/`. They still declare `package com.alhaq.amnishield.*`, are **not compiled**, and are **not registered** in `AndroidManifest.xml`. Porting and wiring them is tracked as **P1** in [docs/ROADMAP.md](docs/ROADMAP.md).

---

## License & Ecosystem

Part of the **Amni Product Family** (`AmniShield`, `AmniGaze` / `AmniBlur`, `AmniQuest`).
- **Scope Boundary:** App/URL distraction blocking lives in `AmniShield-Android`; VPN DNS firewall lives in `AmniGuard-FireWall`; browser visual blurring lives in `AmniHaze-Extention`.
