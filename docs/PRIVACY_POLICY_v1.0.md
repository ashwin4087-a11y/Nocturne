# NOCTURNE v1.0 — Privacy Policy (Private Distribution)

**Effective Date:** 21 December 2026  
**Application:** NOCTURNE (`com.aistudio.nocturne.trnsit`, v1.0)

NOCTURNE is a local-first bus and train companion built without advertising SDKs, behavioral analytics, user accounts, or paid third-party tracking APIs.

---

## 1. Data Processed on Your Device

- **Location & Telemetry:** While a journey is active, NOCTURNE reads GPS/Fused location updates (latitude, longitude, speed, bearing, horizontal accuracy, timestamp) solely to calculate remaining distance, ETA confidence windows, route deviation, and wake-up alarms. Background location tracking stops automatically when you end or complete a journey.
- **Local Journey History & Caches:** Active journeys, recent telemetry observations, geocoding search cache entries, verified route polylines, and theme/wake-buffer preferences are stored locally in Android Room/SharedPreferences on your device.
- **Ticket Import (PDF, SMS, Images):** Selected PDFs, images, or pasted ticket text are processed **on-device** (`TicketImportManager`, `TicketParser`, Android `PdfRenderer`, and on-device Google ML Kit Latin text recognition). Temporary PDF copies created inside app `cacheDir` are deleted immediately after extraction completes, fails, or is cancelled.
- **Cloud Backup Exclusion:** `android:allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml` explicitly exclude NOCTURNE databases, SharedPreferences, and local files from automated Android cloud backups and device-to-device transfers.

---

## 2. Network Communications (HTTPS Only)

All cleartext (`http://`) traffic is blocked by `network_security_config.xml` (`cleartextTrafficPermitted="false"`), and remote API clients reject non-`https://` base URLs. Network calls occur only for user-initiated map, search, or route lookup using zero-paid-API public services:

1. **OpenStreetMap Nominatim** (`https://nominatim.openstreetmap.org/`): Sends submitted destination/origin search queries (never keystroke-by-keystroke) to resolve place coordinates.
2. **OSRM Public Demo Router** (`https://router.project-osrm.org/`): Sends origin and destination coordinates to fetch an estimated road corridor for bus/car journeys.
3. **OSM Overpass API** (`https://overpass-api.de/`): Sends origin and destination station coordinates to check for verified OSM `route=train` geometry.
4. **OpenFreeMap** (`https://tiles.openfreemap.org/`): Fetches public OpenMapTiles vector tiles, glyphs, sprites, and style resources for rendering the interactive MapLibre basemap.

NOCTURNE does **not** upload live GPS breadcrumbs, ticket contents, passenger names, PNR numbers, or alarm schedules to any NOCTURNE server or third-party analytics endpoint.

---

## 3. Diagnostic Logs & Redaction

NOCTURNE avoids logging passenger names, PNR numbers, phone numbers, raw ticket text, or live GPS coordinates, and HTTP request body logging (`HttpLoggingInterceptor`) is not attached to any network client. Release builds enable R8 minification (`isMinifyEnabled = true`) with `-assumenosideeffects` rules in `proguard-rules.pro` stripping `Log.v`, `Log.d`, `Log.i`, and `Log.w` calls.

---

## 4. User Control & Data Deletion

- You can stop location tracking at any time via **End journey** in the persistent notification or inside Active Journey.
- You can permanently delete all local journey records and telemetry observations in **Settings → Delete all journey history** without uninstalling the app.
