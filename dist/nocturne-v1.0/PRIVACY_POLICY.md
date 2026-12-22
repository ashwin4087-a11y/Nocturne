# NOCTURNE v1.0 — Privacy Policy (Private Distribution)

**Effective Date:** 21 December 2026  
**Application:** NOCTURNE (`com.aistudio.nocturne.trnsit`, v1.0)

NOCTURNE is a local-first bus and train companion built without advertising SDKs, behavioral analytics, user accounts, or paid third-party tracking APIs.

- **Local Processing & Storage:** Active GPS telemetry (latitude, longitude, speed, bearing, accuracy, timestamp), journey history, cached searches/routes, and wake preferences remain on your device in Room (`v7`) / SharedPreferences. `android:allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml` exclude app databases and preferences from automated cloud backups and device transfers.
- **On-Device Ticket Parsing:** PDFs, images, and pasted SMS text are processed locally (`PdfRenderer` + on-device Google ML Kit Latin text recognition); temporary `cacheDir` PDF copies are deleted immediately after import finishes, fails, or is cancelled.
- **HTTPS-Only Zero-Paid-API Lookups:** Cleartext `http://` traffic is blocked by `network_security_config.xml`. Outbound HTTPS calls are sent only on user-initiated search/route/map actions to OpenStreetMap Nominatim (`https://nominatim.openstreetmap.org/`), OSRM (`https://router.project-osrm.org/`), OSM Overpass (`https://overpass-api.de/`), and OpenFreeMap (`https://tiles.openfreemap.org/`).
- **Logging & User Control:** `HttpLoggingInterceptor` is not wired into network clients, PII/GPS coordinates are omitted from logs, and release R8 rules (`proguard-rules.pro`) strip `Log.v`/`Log.d`/`Log.i`/`Log.w`. You can stop tracking anytime via **End journey** and erase local history anytime in **Settings → Delete all journey history**.
