# NOCTURNE v1.0 — Release Notes (Private Distribution)

**Version:** `1.0` (`versionCode = 1`)  
**Package ID:** `com.aistudio.nocturne.trnsit`  
**Namespace:** `com.example`  
**Distribution Channel:** Private APK (Do not upload to public stores)  
**Target OS:** Android 7.0+ (`minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`)

---

## What's Included in v1.0

### Core Journey & Zero-Paid-API Architecture
- **Offline-first tracking:** Live GPS foreground service (`NocturneTrackingService`) with Google Play Services Fused Location (`FallbackLocationProvider`) and genuine Android `LocationManager` fallback (`AndroidLocationProvider`), adaptive polling (`HIGH_PRECISION_APPROACH`, `BALANCED_CRUISE`, `LOW_POWER_STATIONARY`), and monotonic stale-GPS watchdog.
- **MapLibre & OpenStreetMap stack:** Light/Dark Swiss-Utility vector maps via OpenFreeMap (`tiles.openfreemap.org`), rate-limited Nominatim place search with Room caching, OSRM estimated highway corridors, and isolated OSM Overpass rail geometry (`UNAVAILABLE_GEOMETRY` reported honestly whenever verified rail geometry cannot be established).
- **Uncertainty-aware ETA & Deviation Detection:** Polyline-aware remaining distance calculation (`EtaEngine`), stop-aware arrival windows, and hysteresis-guarded route deviation detection gated strictly on verified route geometry.
- **Local Room persistence (`v7`):** Automatic migrations 1→7 preserving active journeys, telemetry observations, cached places, persisted routes, and pending snooze deadlines across process recreation and device restarts (`BootReceiver`).

### Phase 10 Hardening Fixes (`DEF-P10-01` – `DEF-P10-11`)
- **Smart Ticket Import (`DEF-P10-01` – `DEF-P10-06`):**
  - Strips isolated OCR map-pin artifacts (`9 Tirunelveli` → `Tirunelveli`) on stacked `Boarding Point` / `Dropping Point` blocks while still rejecting numbered lists and passenger counts.
  - Filters Page-1 promotional banners (`redRail`, coupon codes) and stop-landmark references so bus tickets are never misclassified as rail.
  - Fixes multi-page OCR/native page-boundary isolation so Page 2 cancellation tables (`06:45 PM`, `05:50`) cannot contaminate arrival times.
  - Supports multi-letter berth/seat codes (`8UB`, `9UB`, etc.) while excluding passenger age/time tokens (`20Yrs`, `AM`, `PM`), and merges split coach descriptors (`A/C` + `Sleeper (2+1)`).
  - Strengthens OCR fallback triggers (`shouldTriggerPdfOcr`) and rejects non-place stopwords (`Until`, `Railway`, `Station`) in parser validation and station preset lookup.
- **TransitWake & Alarm Audio Reliability (`DEF-P10-08` – `DEF-P10-11`):**
  - Binds hardware volume buttons to `AudioManager.STREAM_ALARM` inside `AlarmActivity`.
  - Requests transient alarm `AudioFocus` (`AUDIOFOCUS_GAIN_TRANSIENT`, `USAGE_ALARM`) before ringtone playback and abandons focus across all stop, snooze, dismiss, and cleanup paths.
  - Uses silent high-priority alarm notification channel (`nocturne_alarm_silent_v2`, deleting legacy `nocturne_alarm_channel` on upgrade) with `.setSilent(true)` so notification chimes do not duck alarm playback, while keeping `setFullScreenIntent(..., true)` and lock-screen presentation intact.
  - Adds read-only `STREAM_ALARM` low-volume check (`ALARM_VOLUME`) and Android 14+ `canUseFullScreenIntent()` check (`FULL_SCREEN_INTENT`) to Pre-Flight Readiness.
  - Preserves the live snoozed countdown screen on tap, extends snooze deadlines cleanly via `Add 2 min` (`extendSnoozeByMinutes`), and routes back to **Home** (`EXTRA_NAVIGATE_HOME`) after completed journey dismissal.
- **Navigation & Inset Polish (`DEF-P10-07`):**
  - Adds `navigationBarsPadding()` / inset handling to scrollable Home, Readiness, and Settings screens to eliminate 3-button/gesture navigation-bar overlap and prevents the `"Selected"` corridor badge from wrapping.

### Release Engineering & Security Hardening
- **Release Optimization & Shrinking:** `isMinifyEnabled = true` and `isShrinkResources = true` enabled for `release` builds with verified Room, Moshi (`*JsonAdapter`), Retrofit interface, enum, font, and drawable retention, plus `Log.v/d/i/w` stripping via `proguard-rules.pro`.
- **Fail-Closed Release Signing:** Gradle `signingConfigs.release` accepts only an external keystore path (`nocturne-release.jks`, alias `nocturne`, stored outside the repository) via environment variables or Git-ignored properties, with zero fallback to debug signing.

---

## Verification Status (21 December 2026)
- **Automated unit & Robolectric tests (`:app:testDebugUnitTest`):** **`168/168` passed** (`25` test suites, `0` failed, `0` skipped — including `31/31` in `TicketPdfImportTest`).
- **Android Lint (`:app:lintDebug` & `:app:lintVitalRelease`):** Passed with `0` Fatal/Error findings (`intellij-core-32.1.1.jar` and `kotlin-compiler-32.1.1.jar` cached; AGP configuration-cache compatible).
- **Release Minification & Shrinking (`:app:minifyReleaseWithR8` & `:app:optimizeReleaseResources`):** Passed with zero missing R8 rules (including `@com.squareup.moshi.Json` field rules and ML Kit `ComponentRegistrar` retention).
- **Signed Production APK (`NOCTURNE-v1.0-release.apk`):** **Built, Signed & Verified** (`46,509,412` bytes, SHA-256 `A6AE944CA7F2756412E9202432D495EE677971F1F667083888720F0D39FECD76`, APK Signature Scheme v2, single RSA-4096 cert `fdfc11a8...`).
- **Physical Device QA (`Samsung Galaxy S21 FE / SM-G990B2`, Android 16, Stationary/UI/Ticket/Alarm):** **Passed** (`QA-01`–`QA-11`: install & non-debuggable check, Android 16 permissions, PDF `80%` + image `92%` ticket OCR under R8, MapLibre light/dark tiles & pan/recenter, simulated route deviation, TransitWake audio/vibration, exact `AlarmManager` snooze + `+2 min` extend, `I'm Awake`, and clean `End journey` teardown).
- **Live Moving-Journey Validation (`QA-12`, scheduled 23 December 2026):** **PENDING** — real outdoor highway/rail GPS velocity, multi-hour battery drain, live detour detection, and arrival wake-up while asleep must pass before final v1.0 release tagging/certification.
