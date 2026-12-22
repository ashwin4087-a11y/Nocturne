# NOCTURNE v1.0 — Installation & Setup Instructions

## 1. Prerequisites
- Android 7.0+ (API 24 or higher); verified design/platform target Android 16 (API 36).
- Confirm whether you are installing the signed production APK (`NOCTURNE-v1.0-release.apk`) or a local ADB debug QA build (`app-debug.apk`). Android rejects in-place upgrades across mismatched signing certificates.

## 2. Installing via Private Sideload (Signed Release APK)
1. Verify the SHA-256 digest of `NOCTURNE-v1.0-release.apk` against `CHECKSUMS.md`.
2. Open `NOCTURNE-v1.0-release.apk` on your Android device and allow **Install unknown apps** only for the file manager/browser performing the install.
3. Launch **NOCTURNE** and open **Pre-flight readiness** before starting your first journey.

## 3. Installing / Upgrading QA Debug Build via ADB (Preserving Data)
Use `-r --user 0` to preserve existing Room journeys, observations, cached places, and preferences. **Never run `adb uninstall` or `adb shell pm clear`.**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s RZCX71GW92Z install -r --user 0 C:\Users\USER\Downloads\Nocturne\app\build\outputs\apk\debug\app-debug.apk
```

## 4. Recommended Android 16 / Samsung Setup (Overnight Reliability)
1. **Precise Location:** Allow precise location (`ACCESS_FINE_LOCATION`).
2. **Background Location:** Select **Allow all the time** (`ACCESS_BACKGROUND_LOCATION`) so tracking continues with screen locked.
3. **Notifications:** Allow **Notifications** (`POST_NOTIFICATIONS`) for the ongoing tracking status indicator.
4. **Alarms & Reminders:** Allow **Alarms & reminders** (`SCHEDULE_EXACT_ALARM`) in **Pre-flight readiness** for exact wake-up and snooze timing.
5. **Full-Screen Alerts:** Allow **Full-screen alerts** (`USE_FULL_SCREEN_INTENT`) so TransitWake can open cleanly over the lock screen.
6. **Alarm Volume:** Check **Sounds & vibration → Volume → Alarm** and ensure Alarm volume is raised above minimum before sleeping.
7. **Battery Usage:** Set NOCTURNE to **Unrestricted** battery usage on Samsung One UI / OEM battery managers.
