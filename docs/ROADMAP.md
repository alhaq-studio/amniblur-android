# AmniGaze Content Blocker (`AmniGaze-Android`) Roadmap

Merged, gap-driven roadmap reflecting the exact state at `main` (`980b052`, pushed to `origin/main`) plus uncommitted `ErrorReportManager.kt` / `AmnGazeAccessibilityService.kt` logging edits.

- **Active Model:** `nsfw_mobilenet_v2_140_224_quantized.tflite` (~4.8 MB) + `nsfw.txt` (79,962 lines)
- **Target `applicationId`:** `com.alhaq.amni` (confirmed; must be applied **before** first Play Store upload or Device Admin rollout)
- **Current Tests:** 35/35 unit tests passing (`:app:testDebugUnitTest`, verified before `980b052`)

---

## Completed Baseline (`980b052`)

- [x] Single-model pivot: deleted `amn_gaze.tflite`, `model_lite_gender_q.tflite`, `HaramBlurProjectionService.kt` (`MediaProjection`), `RegionalBlurOverlayView.kt`, and `HaramBlurDashboardSection.kt`.
- [x] Unified 3-strike / 15-min lockout flow (`CURTAIN_SHIELD` & `HARD_EJECT`) with live `MM:SS` countdown (`lockoutCountdownRunnable`).
- [x] Restored in-app `WebView` browser (`Screen.IN_APP_BROWSER`) and added `@Volatile var isInAppBrowserVisible` so `AmnGazeAccessibilityService` protects the built-in browser without triggering on Dashboard/Settings.
- [x] Unlocked **Protection Mode** switching row (`InAppProtectionScreens.kt:318-324`) while keeping 3 core dashboard toggles (`urlFastPath`, `includeSexyScore`, `blockIncognito`) behind `runWithPinGate`.
- [x] Restored `skinRatio < 0.05f` guard and passed 35/35 unit tests.
- [x] Deleted stray JVM crash logs (`hs_err_pid11696.log`, `replay_pid11696.log`).

---

## Phase 0: Observability, Accuracy Fixes & Hygiene (Do First)

- [ ] **Finish 5-stream zero-knowledge diagnostic logging (`ErrorReportManager.kt`)**:
  - Streams already defined: `CRASH`, `AI_SCAN`, `ACCESSIBILITY`, `SYSTEM_PROTECTION`, `BLURRING`.
  - Offload writes/rotations from the caller/main thread to a single-threaded `Dispatchers.IO` queue.
  - Add regex PII sanitization (never log raw URLs, query strings, titles, DOM text, or screenshots).
  - Add rolling size cap / rotation to `logCrash()` and `logNonFatalError()` (currently `logEvent()` only).
  - Wire `LogCategory.ACCESSIBILITY` and `LogCategory.BLURRING`, and expand `AI_SCAN` to log numeric `porn`, `hentai`, `sexy`, `neutral`, `drawings`, `skinRatio`, and inference `ms`.
  - Add a minimal **Diagnostic Logs Viewer / Copy / Export / Clear** screen so multi-day field testing can begin immediately.
- [ ] **Fix immediate accuracy & state bugs**:
  - Remove deleted `GENDER_FILTER` fallback in `classifyCropForHaramBlur()` (`ContentModerationEngine.kt:1628-1687`) that inflates skin-ratio scores on close-up portraits/hands/faces.
  - Reconcile `computeFiveClassNsfwScore()` (L111-116, `sexyProb >= 0.45f` bypass, `0.05f` gate) with `computeFiveClassBreakdown()` (L168-179, no `sexyProb` bypass, `0.08f` gate, no `<5`-class skin check).
  - Fix `classifySingleCropInternal()` (L1106) `skinRatio < 0.045f` pre-inference short-circuit that defeats the blatant `pornProb >= 0.82f` override.
  - Replace in-memory `StrikeLockoutManager()` in `InAppProtectionScreens.kt:960` with a shared `prefs`-backed instance (persisting wall-clock expiry) and wire `recordViolation()` in `InAppBrowserScreen`.
  - Remove/fix the dead duplicate **Detection Sensitivity** row in System-Wide Settings (`InAppProtectionScreens.kt:338-348`, currently a no-op because `AmnGazeAccessibilityService.kt:578` only reads `PREFS_KEY_BLUR_SENSITIVITY`).
- [ ] **Purge dead model references & stale comments**:
  - Remove `ModerationModelType.DEFAULT_NSFW` (still the default at `AmnGazeState.kt:282`) and `GENDER_FILTER`; fix GPU delegate / `isCaffeBgr` branches (`ContentModerationEngine.kt:682-690, 920, 1127`).
  - Update stale comments: `AmnGazeAccessibilityService.kt:34` (`"Bulldog-Style"` -> Anti-Bypass), L44, L648-659 KDoc, `ContentModerationEngine.kt:43-47` KDoc, `AndroidManifest.xml:43` (`AmniHaze` -> `AmniGaze`), and `"HaramBlur detection"` in `InAppProtectionScreens.kt:1948`.
- [ ] **Repository hygiene**:
  - Untrack the 10 `.idea/*` files committed in `980b052`, prune stale `fix_real_device_blurring` worktree/branch (`ffe632e`), and remove leftover stub dirs `AmnHaze-Android` / `AmniHaze-Android`.

---

## Phase 1: Decoupled Scoring, Separate Warnings & SafeSearch

- [ ] Decouple fixed explicit (`porn`/`hentai`) floor from the user-tunable **Revealing / Swimwear** (`sexy`) slider.
- [ ] Display separate warning titles/reasons for **Explicit Content Blocked** vs **Revealing Content Blocked**.
- [ ] Enforce SafeSearch / Strict Mode URL parameters (Google `safe=active`, Bing `adlt=strict`, DuckDuckGo `kp=1`, Yahoo `vm=r`, YouTube Restricted Mode) inside the built-in `WebView` and best-effort URL-bar checks on supported browsers (clearly noting DNS-level enforcement belongs in `AmniGuard-FireWall`).
- [ ] Evaluate small-thumbnail / multi-crop scanning accuracy using Phase 0 field logs.

---

## Phase 2: In-App `WebView` Blur-First Parity & Lockout UX

- [ ] Implement `document_start` blur-first CSS in `WebViewModerationBridge.kt` without stripping live DOM blur during `webView.draw(canvas)`.
- [ ] Stamp scanned elements with `data-amn-checked` + `src` hash so recycled SPA nodes re-verify when `src` changes.
- [ ] Fix WebView layout/viewport issues (clipped buttons, YouTube formatting, default UI-hiding toggles).
- [ ] Wire 3-strike / 15-minute persisted lockout for the in-app `WebView` (redirect to System-Wide Protection and show a `"Blocked for 15 minutes"` countdown card).
- [ ] Optional: "What to Blur" modes (bodies / except face / whole image) and 15-second hidden-button cooldown ("Take Me Somewhere Safe" + "Block My Urge" slider defaulting to 15 min).

---

## Phase 3: Anti-Bypass & Anti-Uninstall (`com.alhaq.amni.security`)

- [ ] Adapt and compile the 5 staged reference files in `docs/security_port/` (`AdminReceiver`, `AntiUninstallDetector`, `AntiUninstallPasswordActivity`, `AntiUninstallPasswordComposeScreen`, `RestoreBypassProtection`) from `com.alhaq.amnishield.*` to AmniGaze.
- [ ] Register Device Admin receiver (`res/xml/device_admin_policies.xml`) and Anti-Uninstall password activity in `AndroidManifest.xml`; remove `docs/security_port/` once integrated.
- [ ] Split Parental Control UI into **Anti-Bypass** and **Anti-Uninstall** (keeping Protection Mode switching unlocked).
- [ ] Upgrade Parental PIN to custom alphanumeric password and add user-ordered multi-layer unlock (Password, Time Delay 15 min to 3-7 days, Keyword Phrase, NFC Tag, QR Code).
- [ ] Surface all 3 required permissions (Accessibility Service, Ignore Battery Optimizations, Display over other apps) in onboarding and dashboard.

---

## Phase 4: Ecosystem Alignment, Release Hardening & UI Polish

- [ ] **Finalize `applicationId` to `com.alhaq.amni`** (and update `FileProvider` authority `com.alhaq.amni.fileprovider`) **before** first Play Store upload or signing registration.
- [ ] **Add `playstore` and `fdroid` product flavors** (single-source ViewModels in `app/src/main/` only) and remove or isolate proprietary `com.google.mlkit:face-detection:16.1.7` (`app/build.gradle.kts:76`) from `fdroid`.
- [ ] **Android 15+ 16 KB page alignment & R8 hardening**: set `packaging { jniLibs { useLegacyPackaging = false } }`, enable `isMinifyEnabled = true` with tested ProGuard/R8 rules, and run `:app:lintVitalRelease`.
- [ ] **Align visual tokens with `amni-ecosystem/DESIGN.md`** (Amni Emerald Light `#22604E`/`#F3F1EB` & Dark `#8ED5BC`/`#0F1412`, `Inter` typography).
- [ ] **UI polish (scheduled for future)**: Unified Settings screen, dashboard declutter, and reuse existing launcher logo inside the app header.
- [ ] Rename test directories (`com/example/`, `com/AmnGaze/`) to match declared package, rename `Theme.MyApplication`, clean legacy `HaramBlur*` symbols, and run periodic (monthly/quarterly) model benchmark evaluations.
