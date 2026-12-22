# NOCTURNE v1.0 — Private Deployment, Signing & Operations Guide

## 1. Version & Identity Summary

- **Application Name:** `NOCTURNE`
- **Application ID:** `com.aistudio.nocturne.trnsit`
- **Kotlin Namespace:** `com.example`
- **Version:** `1.0` (`versionCode = 1`)
- **Min / Target / Compile SDK:** `24` / `36` / `36.1` (`compileSdk { version = release(36) { minorApiLevel = 1 } }`)
- **Release R8 / Resource Shrinking:** `isMinifyEnabled = true`, `isShrinkResources = true` (`proguard-rules.pro`)

---

## 2. Production Signing Workflow (External Keystore Only)

NOCTURNE uses a dedicated release keystore (`nocturne-release.jks`) stored **outside the repository tree** (for example `C:\secure\nocturne-keys\nocturne-release.jks`).  
Gradle **never falls back to `debug.keystore`**, rejects any release keystore located inside the project root directory, and fails `packageRelease` / `validateSigningRelease` if credentials are absent.

### Step 1 — Generate Dedicated Release Keystore (Run Manually Outside Repository)
Use RSA 4096-bit with `SHA256withRSA` and validity of at least 25 years (`10000` days ≈ 27.4 years):

```powershell
New-Item -ItemType Directory -Force -Path "C:\secure\nocturne-keys" | Out-Null
keytool -genkeypair -v `
  -keystore "C:\secure\nocturne-keys\nocturne-release.jks" `
  -alias nocturne `
  -keyalg RSA `
  -keysize 4096 `
  -sigalg SHA256withRSA `
  -validity 10000 `
  -storetype PKCS12
```

Verify the generated keystore certificate fingerprint (no passwords printed):
```powershell
keytool -list -v -keystore "C:\secure\nocturne-keys\nocturne-release.jks" -alias nocturne
```

### Step 2 — Provide Credentials via Environment Variables OR Git-Ignored Properties

**Option A — Environment Variables (Recommended for Build Sessions):**
```powershell
$env:NOCTURNE_KEYSTORE_PATH = "C:\secure\nocturne-keys\nocturne-release.jks"
$env:NOCTURNE_KEY_ALIAS = "nocturne"
$env:NOCTURNE_STORE_PASSWORD = "<prompted-store-password>"
$env:NOCTURNE_KEY_PASSWORD = "<prompted-key-password>"
```
*(Legacy names `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` are also supported.)*

**Option B — Git-Ignored `keystore.properties` or `local.properties` (Project Root):**
```properties
nocturne.release.storeFile=C:\\secure\\nocturne-keys\\nocturne-release.jks
nocturne.release.keyAlias=nocturne
nocturne.release.storePassword=<store-password>
nocturne.release.keyPassword=<key-password>
```
Both `keystore.properties` and `local.properties` are excluded in `.gitignore`. **Never commit `.jks`, `.keystore`, `.p12`, `.pem`, `.key`, `.idsig`, or credential `.properties` files to Git.**

### Step 3 — Build, Verify Signature & Record SHA-256
```powershell
.\gradlew.bat :app:assembleRelease --no-daemon --console=plain
Copy-Item app\build\outputs\apk\release\app-release.apk dist\nocturne-v1.0\NOCTURNE-v1.0-release.apk
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --verbose --print-certs dist\nocturne-v1.0\NOCTURNE-v1.0-release.apk
Get-FileHash dist\nocturne-v1.0\NOCTURNE-v1.0-release.apk -Algorithm SHA256
```

---

## 3. Keystore Backup, Recovery & Loss Consequences

### Mandatory Two-Location Encrypted Backup Policy
1. **Primary Backup (Offline Hardware Vault):** Copy `nocturne-release.jks` plus an encrypted credential file onto a hardware-encrypted or BitLocker/VeraCrypt-encrypted offline USB drive stored separately from the workstation.
2. **Secondary Backup (Encrypted Cloud / Password Manager Vault):** Attach `nocturne-release.jks` inside an encrypted password manager (1Password / Bitwarden secure attachment) or GPG/age-encrypted archive stored in a second independent cloud/off-site account, keeping the store/key passwords recorded in the vault.

*(Verify recovery immediately after creation by downloading one backup onto a temporary secure path and running `keytool -list -v -keystore <backup-path> -alias nocturne`.)*

### Recovery Procedure
1. Retrieve `nocturne-release.jks` from either encrypted vault onto a clean local directory **outside the Git repository** (e.g. `C:\secure\nocturne-keys\nocturne-release.jks`).
2. Restore `$env:NOCTURNE_KEYSTORE_PATH`, `$env:NOCTURNE_STORE_PASSWORD`, `$env:NOCTURNE_KEY_ALIAS="nocturne"`, `$env:NOCTURNE_KEY_PASSWORD` (or write them to Git-ignored `keystore.properties`).
3. Confirm fingerprint match against `CHECKSUMS.md` before shipping any upgrade APK.

### Consequences of Losing the Keystore
- Android enforces strict signing-certificate equality per `applicationId` (`com.aistudio.nocturne.trnsit`).
- **If `nocturne-release.jks` or its passwords are lost permanently**, you can **no longer issue in-place upgrade APKs** (`adb install -r` or standard APK updates will fail with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
- Every installed device would have to **uninstall the old app** (destroying local Room journey history, telemetry observations, cached OpenStreetMap places/routes, and preferences) or change `applicationId` altogether.

---

## 4. Artifact Status & Checksums

- **Current Signed Production APK (`NOCTURNE-v1.0-release.apk`):** **Built, Signed & Verified (`2026-12-22`)** (`46,544,332` bytes, SHA-256 `AC09427E78BF7510D37B4409EBEA99B7E7DE7C62543E35D7931E04A143864AE3`). Stationary, UI, ticket OCR, alarm, and controlled Airplane Mode offline QA passed on Samsung Galaxy S21 FE; **live moving-journey validation (`23 December 2026`) remains PENDING** before final release certification.
- **Verified Debug Test APK (`app\build\outputs\apk\debug\app-debug.apk`):** Available for local ADB QA only (signed with `debug.keystore`; never distribute externally). See `dist/nocturne-v1.0/CHECKSUMS.md` for exact file sizes and SHA-256 hashes.

---

## 5. Installation & Upgrade Instructions (Preserving Journey Data)

### Updating Existing Debug Test Install via ADB (QA Only)
Always use `-r` so Room database history (`v1`–`v7`), preferences, and permissions remain intact. **Never run `adb uninstall` or `adb shell pm clear`.**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s RZCX71GW92Z install -r --user 0 C:\Users\USER\Downloads\Nocturne\app\build\outputs\apk\debug\app-debug.apk
```

### Installing Signed Private Release APK (After Step 3 Above)
*(Note: switching an existing device from a `debug.keystore` build to a `nocturne-release.jks` build requires an intentional one-time migration because Android blocks in-place signature changes across different signing keys.)*

1. Transfer `NOCTURNE-v1.0-release.apk` alongside `dist/nocturne-v1.0/` documentation and verify its SHA-256 checksum matches `CHECKSUMS.md`.
2. On Android, allow **Install unknown apps** temporarily for your file manager/browser only for this installation.
3. Launch NOCTURNE and open **Pre-flight readiness** (shield icon) before starting an overnight trip.

---

## 6. Required Permissions & Samsung / Android 16 Setup Guide

| Permission / Setting | Requirement | Why It Matters |
|---|---|---|
| **Precise Location** (`ACCESS_FINE_LOCATION`) | Required | Computes speed, route progress, ETA windows, and arrival threshold (`<= 100 m` accuracy required to confirm arrival). |
| **Background Location** (`Allow all the time`) | Strongly recommended | Allows GPS tracking to continue reliably while the screen is locked during overnight travel on Android 10–16. |
| **Notifications** (`POST_NOTIFICATIONS`) | Required (Android 13+) | Required by Android to run the persistent GPS foreground tracking notification (`nocturne_tracking_channel`). |
| **Alarms & Reminders** (`SCHEDULE_EXACT_ALARM`) | Strongly recommended | Enables exact `AlarmManager.setExactAndAllowWhileIdle()` arrival & snooze timing instead of deferred inexact batching. |
| **Full-Screen Alerts** (`USE_FULL_SCREEN_INTENT`) | Strongly recommended (Android 14+) | Allows **TransitWake** (`AlarmActivity`) to display directly over the lock screen when an alarm triggers. |
| **Alarm Sound Volume** (`STREAM_ALARM`) | Required before sleep | Must be raised above minimum in device **Sounds & vibration → Volume → Alarm**; NOCTURNE never modifies system alarm volume. |
| **Battery Usage → Unrestricted** | Recommended (Samsung / OEMs) | Prevents One UI / Doze / Battery Saver from throttling GPS updates during long trips. |

---

## 7. Troubleshooting Guide

- **No audible alarm sound despite vibration:** Open **Pre-flight readiness** to inspect **Alarm Sound Volume**, and raise the device **Alarm** slider (not just Media/Ringtone). Inside the active alarm screen, hardware volume buttons control `STREAM_ALARM`.
- **Alarm appears only as a compact banner on the lock screen:** Grant **Full-screen alerts** in **Pre-flight readiness** (Android 14+ restricts `USE_FULL_SCREEN_INTENT` AppOp by default).
- **Train route shows no line / `UNAVAILABLE_GEOMETRY`:** Public Overpass OSM railway relations can time out or lack verified geometry on regional segments. NOCTURNE intentionally disables route deviation and uses conservative `1.15x` rail circuity rather than fabricating a highway path as rail.
- **`GPS STALE` while stationary indoors or inside a metal coach:** Satellite lock degrades inside shielded interiors. Move near a window or verify device Location is enabled. Do not infer outdoor highway/rail moving performance from stationary indoor tests.
- **Ticket PDF shows partial match:** Review highlighted fields on **Verify extracted ticket**. Use **Look up coordinates (cache / OSM)** or enter destination latitude/longitude manually when a stop name is ambiguous.
