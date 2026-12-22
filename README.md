# NOCTURNE

### Someone ought to know when you get there.

**A journey companion for the parts of travel that don't follow a timetable.**

NOCTURNE is an Android-first companion for long-distance bus and train journeys. It uses live location, route information and an uncertainty-aware ETA to help passengers understand how a journey is progressing—and to wake them before they reach their destination.

A timetable can tell you when a vehicle was expected. A conventional alarm can tell you when a clock reaches a number. Neither necessarily knows that the road has slowed, the train is running late, or the stop you meant to reach is getting close.

NOCTURNE tries to pay attention to the journey itself.

It is built around a modest promise: make travel easier to understand, be honest when information is uncertain, and help people arrive without having to check their phones every few minutes.

---

## At a glance

| | |
|---|---|
| Platform | Native Android |
| Language | Kotlin |
| UI | Jetpack Compose |
| Architecture | MVVM |
| Local persistence | Room |
| Maps | MapLibre Native |
| Map styles and tiles | OpenFreeMap |
| Geocoding | OpenStreetMap Nominatim |
| Road routing | OSRM |
| Railway geometry | OpenStreetMap / Overpass |
| Location | Google Play Services Location with Android LocationManager fallback |
| Background tracking | Android foreground service |
| Arrival and snooze scheduling | Android AlarmManager |
| Distribution | Private APK; not published to app stores |

**Project status (22 December 2026):** Production release candidate built and signed; two engineering checkpoints pushed to `main`; 177/177 automated tests passing; controlled device and offline checks QA-01–QA-11 completed. Real-world moving-journey validation (QA-12), scheduled for 23 December 2026, remains pending. Final v1.0 release certification and tagging are intentionally on hold until that test is complete.

---

## Why NOCTURNE exists

Long journeys have a particular way of making time feel unreliable. You look at the clock, then at the window, then at the clock again. You wonder whether the next stop is yours. You set an alarm, but the vehicle doesn't know about it. The road changes; the alarm doesn't.

NOCTURNE is an attempt to close that gap.

**The alarm should respond to the journey, not just the clock.**

The app follows available location and route information, estimates the time remaining, communicates the confidence of that estimate, and schedules an arrival-aware wake-up alert. It is not a replacement for operator information or a guarantee of arrival. It is another useful source of context for the passenger.

## What it does

### 1. Plan a journey

- Choose an origin and destination.
- Search for places and stations using OpenStreetMap-based geocoding.
- Select bus or train as the journey mode.
- Retrieve available route information and geometry.
- Preserve journey details locally for continued use.

### 2. Follow the journey

- Track device location using GPS.
- Keep tracking through an Android foreground service when the app is backgrounded or the screen is locked, subject to Android permissions and device behaviour.
- Use Google Play Services Fused Location with Android LocationManager fallback.
- Adapt location polling to journey conditions, including approach and stationary states.
- Show a human-readable current area when reverse geocoding is available.
- Retain the last successfully resolved area for offline display, clearly identified as last known.

Coordinates remain the source of truth for tracking and calculations. An address is a helpful description for a person; it is not a substitute for GPS.

### 3. Estimate arrival, without pretending to know

NOCTURNE calculates an estimated arrival using current location, remaining route distance and available journey information.

- Use route geometry when suitable geometry is available.
- Account for GPS accuracy and location freshness.
- Update ETA as new location information arrives.
- Communicate confidence and uncertainty.
- Detect potential route deviations only when a usable reference route exists.

An estimate is not a promise. When information is missing, NOCTURNE should say so.

### 4. Wake up near the destination

The destination alarm is one of the central ideas in NOCTURNE.

Passengers choose how early they want to be alerted. The target is based on the predicted arrival time:

`Alarm target = Predicted arrival time − Selected wake-up buffer`

The default wake-up buffer is **15 minutes**.

When the ETA changes, the alarm can be recalculated and rescheduled. The alarm lifecycle includes:

- ETA-driven scheduling.
- Exact alarm scheduling when Android permission is available.
- An inexact allow-while-idle fallback when exact-alarm access is unavailable.
- Snooze and a short arrival-window extension.
- Persisted snooze deadlines.
- Recovery and reconciliation after process recreation or device reboot.
- Separate actions to dismiss the alert while continuing the journey or to end the journey.
- Managed alarm audio, audio focus and vibration behaviour.

Alarm delivery still depends on Android permissions, operating-system policy, device configuration and the quality of location information. The app surfaces relevant readiness checks rather than treating every device as identical.

### 5. Understand the route

Bus and train journeys are not interchangeable map lines. NOCTURNE keeps their route-data paths distinct.

| Journey mode | Data source | What the geometry means |
|---|---|---|
| Bus | OSRM | An estimated road-network corridor; not a verified bus-operator itinerary |
| Train | OpenStreetMap / Overpass | Railway geometry when suitable mapped data is available |

If railway geometry cannot be established, the app reports `UNAVAILABLE_GEOMETRY`. It does not quietly substitute a road route or a straight line and call it a railway route.

Route-deviation monitoring is meaningful only when a valid reference geometry is available.

---

## Offline behaviour

Journeys do not always happen where the network is reliable. NOCTURNE is designed so that important parts of an already configured journey can continue without an internet connection.

### Verified offline capabilities

Controlled physical testing on a Samsung Galaxy S21 FE (SM-G990B2, Android 16) has verified:

- GPS foreground tracking continuing with mobile data and Wi-Fi disabled, when the device can obtain a GPS fix.
- Display of a cached, last-known human-readable area while offline.
- Use of cached MapLibre vector tiles and a cached route corridor in the tested journey area.
- Screen-locked foreground tracking during the controlled test.
- Offline alarm operation, snooze, extension, dismissal and journey cleanup.
- Local journey persistence.

### Important boundaries

Offline does not mean every online service becomes available locally.

- A new Nominatim address lookup requires connectivity; offline display uses the last successfully cached address.
- New place searches and fresh OSRM or Overpass requests require connectivity.
- Map display is limited to tiles that have actually been cached for the relevant area and zoom levels.
- Route geometry must be available locally before it can be reused offline.
- Missing geometry remains unavailable; NOCTURNE does not invent it.
- Imported ticket information is designed to be stored locally, but physical offline reopening of a confirmed saved ticket remains to be verified.
- Cold-start offline GPS-to-route reuse and offline rail-corridor reuse have automated coverage but remain untested on the physical device.

Before departure, prepare the journey while online: resolve the destination, obtain available route geometry, allow the relevant map area to be cached, and import the ticket. The readiness screen provides guidance, but an advisory about missing map coverage should not be mistaken for proof that a region is available offline.

---

## Technical architecture

NOCTURNE uses a native Android architecture with UI, state, data and system services kept separate.

| Layer | Implementation |
|---|---|
| Language and build | Kotlin, Gradle |
| UI | Jetpack Compose |
| Application architecture | MVVM |
| State and asynchronous work | ViewModel and Kotlin coroutines/flows |
| Local persistence | Room |
| Mapping | MapLibre Native |
| Map styles and tiles | OpenFreeMap |
| Place search and reverse geocoding | Nominatim |
| Road routing | OSRM |
| Railway data | OpenStreetMap / Overpass |
| Location | Fused Location Provider and Android LocationManager |
| Background work | Android foreground location service |
| Alarm scheduling | Android AlarmManager |
| Ticket extraction | On-device document/image processing and OCR |

### High-level data flow

```text
                    NOCTURNE ANDROID APP
                             |
                    Jetpack Compose UI
                             |
                         ViewModels
                             |
             +---------------+----------------+
             |               |                |
        Location         Route / ETA        Alarm
        pipeline         intelligence       lifecycle
             |               |                |
       GPS providers    OSRM / OSM       AlarmManager
             |          route geometry        |
             +---------------+----------------+
                             |
                       Repositories
                             |
                         Room DB
                             |
                  Persistent journey state
```

Reverse geocoding runs as a separate, asynchronous presentation/data concern. It must not block location updates or become a dependency for ETA, deviation detection or alarm scheduling.

### Location and tracking

The tracking pipeline evaluates position, accuracy, freshness, speed, movement, remaining route distance, ETA and potential deviation. A foreground service supports continued tracking when the UI is not visible. A stale-location watchdog helps distinguish an old fix from a current one.

### Route and ETA

The ETA engine uses remaining route distance when suitable geometry is available. Route circuity estimates are not represented as verified route geometry. Confidence is affected by the quality and freshness of location and route data.

### Persistence and recovery

Room stores journey and route-related state. The current database schema is version 7, with migrations maintained from earlier versions. Alarm and snooze state is persisted so it can be reconciled after process recreation and device restart.

### Ticket import

Ticket import extracts journey details from supported PDF and image inputs using local processing/OCR. Extracted information is presented for review rather than silently treated as authoritative. Offline reopening of saved ticket details is implemented; physical-device verification remains outstanding.

---

## Privacy and service philosophy

NOCTURNE is designed without a paid API requirement for its essential journey features.

It uses OpenStreetMap-based services and other publicly accessible infrastructure. Those services have their own usage policies, coverage limits and availability characteristics.

| Service | Purpose |
|---|---|
| Nominatim | Place search, geocoding and reverse geocoding |
| OSRM | Estimated road-network routing |
| OpenStreetMap / Overpass | Railway geometry and mapped geographic data |
| OpenFreeMap | Map styles and vector tiles |
| MapLibre Native | Map rendering |

Public services are best-effort and do not provide a guaranteed service-level agreement. Requests must respect provider usage policies and rate limits.

Location is sensitive journey information. The app's local persistence and Android permission model should be treated accordingly. This README does not claim that every network operation is offline or that every map region is pre-cached.

---

## Design principles

NOCTURNE follows an editorial travel-instrument direction: calm surfaces, clear hierarchy, readable type and restrained use of colour.

Its design principles are:

- **Honest uncertainty:** distinguish a live fix, a cached address and unavailable information.
- **Quiet confidence:** make important actions obvious without making every screen shout.
- **Useful at a glance:** destination, arrival estimate and alarm state should be easy to understand.
- **Respect the journey:** avoid unnecessary interaction while a passenger is travelling.
- **Offline resilience:** preserve the capabilities that can genuinely work without a network.

The interface continues to receive visual refinement. The TransitWake alarm screen and Pre-Flight Readiness icon are the next planned polish items; this work is separate from the completed engineering checkpoints.

---

## Testing and current release status

### Automated verification

Latest reported run on 22 December 2026:

| Check | Result |
|---|---:|
| Unit and Robolectric tests | **177 passed** |
| Test suites | 26 |
| Failed / errors / skipped | 0 / 0 / 0 |
| Release Kotlin compilation | Passed |
| Release lint vital checks | Passed |
| Release APK assembly | Passed |
| APK signature verification | Passed |

### Production APK

| Property | Value |
|---|---|
| Artifact | `NOCTURNE-v1.0-release.apk` |
| Version | `1.0` (`versionCode = 1`) |
| Package ID | `com.aistudio.nocturne.trnsit` |
| Minimum Android | Android 7.0 (API 24) |
| Target Android | API 36 |
| Size | 46,544,332 bytes |
| Signature | APK Signature Scheme v2 |
| Signing key | RSA 4096-bit production certificate |
| SHA-256 | `AC09427E78BF7510D37B4409EBEA99B7E7DE7C62543E35D7931E04A143864AE3` |

The APK is intended for **private distribution**, not public app-store release. Keep the production keystore and its passwords backed up in two separate encrypted locations. Never commit signing credentials, keystores, local configuration, device databases or personal journey data.

### Physical validation

Device used: **Samsung Galaxy S21 FE (SM-G990B2), Android 16 / API 36**.

The reported QA-01–QA-11 checks and controlled airplane-mode testing passed. These included release installation, permissions and readiness, human-readable location display, cached address fallback, cached map/route display in the tested area, screen-locked tracking, ETA presentation, alarm audio/vibration, snooze, dismissal and cleanup.

The following are still explicitly outstanding:

| Scenario | Status |
|---|---|
| Cold-start offline GPS and persisted route reuse on device | Not tested |
| Offline reopening of a confirmed saved ticket on device | Not tested |
| Offline rail corridor reuse on device | Not tested |
| Real moving-journey validation (QA-12) | Pending — 23 December 2026 |

QA-12 is intended to validate real movement, GPS speed and bearing, ETA behaviour, route deviation, connectivity loss/recovery, multi-hour battery behaviour, background tracking and arrival alarm reliability. A stationary indoor test is not a substitute for this journey.

**Release position:** engineering release candidate prepared; final v1.0 certification and Git tag remain pending successful moving-journey validation and final approval.

---

## Repository and engineering checkpoints

Repository: [ashwin4087-a11y/Nocturne](https://github.com/ashwin4087-a11y/Nocturne)

Branch: `main`

Latest reported engineering checkpoints:

| Commit | Purpose |
|---|---|
| `dd8edc5ff9845ef1c44aa3b54c05ae84469ade8b` | Release engineering and production checkpoint |
| `64ff97738e9dbc2b15497ef4939e16216c2e5b47` | Offline readiness and location intelligence |

The two commits were reported as pushed and verified on `origin/main`. The final v1.0 tag and GitHub Release have deliberately not been created while QA-12 remains pending.

---

## Getting started

### Requirements

- Android Studio.
- Android SDK compatible with the project configuration.
- JDK compatible with the configured Gradle version/toolchain.
- Android device or emulator.

### Clone

```bash
git clone https://github.com/ashwin4087-a11y/Nocturne.git
cd Nocturne
```

### Run tests

On Windows:

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

### Build a debug APK

```powershell
.\gradlew.bat :app:assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

A production build requires the separately configured production signing credentials. Do not place the keystore or passwords in the repository.

---

## What remains

- [x] Native Android application foundation.
- [x] Journey planning and destination search.
- [x] Bus road-routing integration.
- [x] Separate railway geometry provider.
- [x] Room-based journey and route persistence.
- [x] MapLibre map integration.
- [x] Foreground GPS tracking and stale-location handling.
- [x] Adaptive location polling.
- [x] Route-aware ETA and deviation intelligence.
- [x] ETA-driven destination alarm, snooze and recovery.
- [x] Smart Ticket Import and on-device extraction.
- [x] Human-readable reverse-geocoded location and last-known offline display.
- [x] Controlled offline tracking, cached map/route display and offline alarm validation.
- [x] Release hardening, signed APK and two GitHub engineering commits.
- [ ] Physical cold-start offline route-reuse validation.
- [ ] Physical offline saved-ticket reopening validation.
- [ ] Physical offline rail-corridor validation.
- [ ] TransitWake visual refinement and Pre-Flight Readiness icon polish.
- [ ] Real moving-journey validation (QA-12).
- [ ] Two-location encrypted production keystore backup confirmation.
- [ ] Final v1.0 release certification and tag.

---

## A note on the name

A nocturne is a composition often associated with the night. The app is not limited to night travel. The name is about the quieter hours of a journey: the stretch when the lights outside blur, the carriage settles, and you would rather trust a thoughtful reminder than keep waking up to check the time.

Someone ought to know when you get there.

That is the small idea behind NOCTURNE.

---

**Built with Kotlin, Jetpack Compose, Room, MapLibre and OpenStreetMap-based services.**

[GitHub repository](https://github.com/ashwin4087-a11y/Nocturne)
