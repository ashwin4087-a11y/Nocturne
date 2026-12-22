# NOCTURNE v1.0 — Release Notes (Private Distribution)

**Version:** `1.0` (`versionCode = 1`)  
**Package ID:** `com.aistudio.nocturne.trnsit`  
**Target OS:** Android 7.0+ (`minSdk = 24`, `targetSdk = 36`)

---

## Highlights
- **Offline-first GPS foreground tracking** (`NocturneTrackingService`) with Fused Location and Android `LocationManager` fallback, adaptive polling (`HIGH_PRECISION_APPROACH`, `BALANCED_CRUISE`, `LOW_POWER_STATIONARY`), and monotonic stale-GPS watchdog.
- **Zero-paid-API OpenStreetMap stack** using MapLibre + OpenFreeMap styles, throttled Nominatim search with Room caching, OSRM estimated road corridors, and isolated OSM Overpass rail corridors (`UNAVAILABLE_GEOMETRY` shown honestly whenever verified rail geometry is unavailable).
- **Smart Ticket Import (`DEF-P10-01` – `DEF-P10-06`):** Improved multi-page PDF/OCR isolation, OCR map-pin prefix cleanup, bus-vs-rail promo/landmark filtering, multi-letter seat/berth extraction, split coach handling, and stopword validation.
- **TransitWake Alarm & Audio Hardening (`DEF-P10-08` – `DEF-P10-11`):** Hardware volume bound to `STREAM_ALARM`, transient `AudioFocus` (`USAGE_ALARM`), silent notification channel (`nocturne_alarm_silent_v2`), read-only volume and Android 14+ `USE_FULL_SCREEN_INTENT` readiness checks, persistent snoozed countdown with `Add 2 min`, and automatic Home return after completion dismissal.
- **UI & Inset Fixes (`DEF-P10-07`):** System navigation-bar padding across Home, Readiness, and Settings screens plus non-wrapping `"Selected"` corridor badge.

*(Signed `NOCTURNE-v1.0-release.apk` verified — SHA-256 `22DD39BEC5CBB8D6697A876D31D53A99CA3EFE88EBD9D11E04F2BC4BFC20F641`; `179/179` automated tests and Samsung Galaxy S21 FE stationary + offline Airplane Mode + refined Readiness & Alarm UI QA passed. **Live 23 December 2026 moving-journey validation (`QA-12`): PENDING.**)*
