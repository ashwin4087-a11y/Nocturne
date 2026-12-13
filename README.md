# NOCTURNE

### Your journey. Understood, not guessed.

NOCTURNE is an Android-first long-distance bus and train journey companion designed to help passengers understand their journey, monitor progress, and wake up before reaching their destination.

It combines GPS-based journey tracking, route-aware ETA estimation, deviation detection, and an ETA-driven destination alarm in one application.

Rather than relying on a fixed travel duration, NOCTURNE continuously evaluates the journey using available location updates and route information.

---

## The Problem

Long-distance passengers often have to repeatedly check their phones to understand how far they are from their destination.

Conventional alarms operate on fixed times. They cannot adapt when a journey is delayed, traffic changes, or the vehicle arrives earlier than expected.

NOCTURNE approaches this differently.

**The alarm should respond to the journey, not the clock.**

---

## Core Features

### 1. Journey Planning
- Select origin and destination.
- Search for locations and railway stations using online geocoding.
- Choose between bus and train journey modes.
- Retrieve route information and estimated travel distance.
- Preserve journey information locally.

### 2. Live Journey Tracking
- GPS-based location monitoring.
- Foreground location service for background tracking.
- Adaptive location polling based on movement and journey conditions.
- Fused Location Provider with Android LocationManager fallback.
- Route-aware remaining-distance calculations.
- Journey progress and location freshness indicators.

### 3. Intelligent ETA Estimation
- Continuously evaluate estimated arrival time.
- Use route geometry when verified geometry is available.
- Account for location freshness and GPS accuracy.
- Communicate prediction confidence rather than presenting every estimate as certain.
- Detect potential route deviations.

### 4. Destination Wake-Up Alarm

The destination alarm is one of NOCTURNE's central features.

Instead of setting an alarm for a fixed time, passengers select how early they want to be alerted before reaching their destination.

**Default wake-up buffer: 15 minutes.**

The alarm target is calculated as:

`Predicted Arrival Time − Selected Wake-up Buffer`

As the ETA changes, the alarm can be recalculated and rescheduled.

Alarm functionality includes:
- ETA-driven alarm scheduling.
- Exact alarm scheduling when Android permission is available.
- Inexact allow-while-idle fallback when exact alarm access is unavailable.
- Snooze functionality.
- Persistent snooze deadlines.
- Alarm recovery after process restart and device reboot.
- Separate actions for dismissing the alarm while continuing tracking and ending the journey.
- Sound and vibration lifecycle management.

### 5. Route Intelligence

NOCTURNE uses different route-data strategies for bus and train journeys.

| Journey mode | Route source | Behaviour |
|---|---|---|
| Bus | OSRM | Road-network route estimation |
| Train | OpenStreetMap / Overpass | Railway geometry when available |

The application does not substitute a road route or straight-line polyline for unavailable railway geometry.

Route deviation monitoring depends on verified route geometry.

---

## Technical Architecture

NOCTURNE is built using native Android technologies with a modular architecture.

| Layer | Technology |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose |
| Architecture | MVVM |
| Local database | Room |
| Mapping | MapLibre Native |
| Map styles | OpenFreeMap |
| Geocoding | Nominatim |
| Road routing | OSRM |
| Railway data | OpenStreetMap / Overpass |
| Location | Google Play Services Location + Android LocationManager |
| Background tracking | Android Foreground Service |
| Alarm scheduling | Android AlarmManager |
| Persistence | Room Database |

### Architecture Overview

```text
                NOCTURNE ANDROID APP
                         |
             Jetpack Compose UI
                         |
                    ViewModel
                         |
              Application Services
                         |
        +----------------+----------------+
        |                |                |
   Location Engine   Route Engine    Alarm Engine
        |                |                |
   GPS Providers     Route Providers   AlarmManager
        |                |                |
        +----------------+----------------+
                         |
                   Room Database
                         |
              Persistent Journey State
```

### Location and Tracking

The tracking engine uses location updates to evaluate:
- Current position.
- GPS accuracy.
- Location freshness.
- Movement and speed.
- Remaining route distance.
- ETA and confidence.
- Potential route deviation.

Adaptive polling helps balance location responsiveness and battery consumption.

The foreground service is designed to maintain tracking while the application is backgrounded or the screen is locked.

### Alarm Lifecycle

Alarm scheduling is separated from the UI lifecycle.

The application uses Android's AlarmManager to schedule destination alarms and snooze events. Snooze deadlines are persisted in Room so they can be reconciled after process termination or device reboot.

Exact alarm access is a separate Android special permission. When unavailable, NOCTURNE uses an inexact allow-while-idle scheduling fallback and communicates the scheduling mode to the user.

---

## Privacy, Reliability and API Philosophy

NOCTURNE is designed around a zero-paid-API requirement.

It uses publicly accessible mapping and routing services rather than requiring paid Google Maps, Google Routes, or generative AI API keys.

| Service | Purpose |
|---|---|
| Nominatim | Location search and geocoding |
| OSRM | Road route estimation |
| OpenStreetMap / Overpass | Railway data |
| OpenFreeMap | Map styles |
| MapLibre | Native map rendering |

**Important limitations**

- Public services are best-effort and do not provide a guaranteed SLA.
- OSRM routes represent road-network estimates, not verified bus-operator itineraries.
- Railway geometry depends on OpenStreetMap coverage and Overpass availability.
- Missing railway geometry is explicitly treated as unavailable.
- Offline journey persistence does not automatically mean offline map-tile availability.
- ETA predictions depend on location quality, route information and available updates.

NOCTURNE aims to communicate uncertainty instead of presenting estimates as guaranteed arrival times.

---

## Engineering Reliability

Recent engineering work focuses on three reliability areas.

### Background GPS Reliability
- Time-based location polling without displacement suppression.
- Profile-aware stale-location thresholds.
- Stationary detection based on actual location speed.
- Polling-profile switching with cooldown and hysteresis.
- Notification update deduplication.
- GPS loss and recovery handling.

### Alarm Lifecycle Reliability
- Consistent vibration cancellation across Android contexts.
- Idempotent alarm dismissal.
- Separate keep-tracking and end-journey behaviour.
- Snooze lifecycle handling.
- Alarm notification vibration separation.

### Snooze Scheduling and Recovery
- Exact and inexact scheduling paths.
- `setAndAllowWhileIdle()` fallback.
- Persisted snooze deadlines using Room.
- Database migration from schema version 6 to 7.
- Process-restart and reboot reconciliation.
- Duplicate pending-alarm cleanup.

---

## Testing and Validation

The latest engineering checkpoint reports:

| Verification | Result |
|---|---:|
| Automated unit tests | 98 passed |
| Failed tests | 0 |
| Build errors | 0 |
| Debug APK | Successfully generated |
| Physical alarm dismissal test | Passed |
| Physical End Journey test | Passed |

**Physical-device validation status**

Testing has been performed on a Samsung Galaxy S21 FE.

The following checks remain pending:
- Four-minute stationary background GPS polling test with the screen locked.
- Exact alarm delivery with exact alarm permission granted.
- Inexact snooze delivery when exact alarm access is unavailable.
- Snooze recovery after process termination and device reboot.

Automated tests and successful compilation do not replace these real-device checks.

---

## Project Structure

```text
Nocturne/
├── app/
│   └── src/
│       ├── main/
│       │   ├── java/com/example/
│       │   │   ├── data/
│       │   │   │   ├── db/
│       │   │   │   └── model/
│       │   │   ├── engine/
│       │   │   ├── location/
│       │   │   ├── receiver/
│       │   │   ├── service/
│       │   │   └── ui/
│       │   └── AndroidManifest.xml
│       └── test/
│           └── java/com/example/
├── build.gradle.kts
├── settings.gradle.kts
└── README.md
```

---

## Getting Started

### Requirements
- Android Studio.
- Android SDK.
- JDK compatible with the configured Gradle toolchain.
- Android device or emulator.

### Build

Clone the repository:

```bash
git clone https://github.com/ashwin4087-a11y/Nocturne.git
cd Nocturne
```

Run unit tests:

```bash
.\gradlew.bat :app:testDebugUnitTest
```

Build the debug APK:

```bash
.\gradlew.bat :app:assembleDebug
```

The generated APK is located at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## Roadmap

- [x] Native Android application foundation.
- [x] Journey planning and location search.
- [x] Bus road-routing integration.
- [x] Separate railway geometry provider.
- [x] Room-based journey and route persistence.
- [x] MapLibre integration.
- [x] Foreground GPS tracking.
- [x] Adaptive location polling.
- [x] Route-aware ETA and deviation intelligence.
- [x] Destination alarm lifecycle.
- [x] Persistent snooze scheduling and recovery.
- [ ] Complete physical-device GPS reliability validation.
- [ ] Complete exact and inexact alarm delivery validation.
- [ ] Complete reboot and process-death recovery validation.
- [ ] Refine application-wide UI/UX and accessibility.
- [ ] Improve offline journey experience.

---

## Project Philosophy

NOCTURNE is built around a simple idea:

**A journey is not a countdown. It is something that changes while you are travelling.**

The application should understand those changes, communicate them honestly, and help passengers arrive without constantly checking the clock.

---

**Built with Kotlin, Jetpack Compose, Room, MapLibre and OpenStreetMap-based services.**

GitHub: https://github.com/ashwin4087-a11y/Nocturne
