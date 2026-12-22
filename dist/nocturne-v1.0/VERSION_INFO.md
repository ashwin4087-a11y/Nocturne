# NOCTURNE v1.0 — Version & Build Metadata

| Property | Value |
|---|---|
| **Application Name** | `NOCTURNE` |
| **Application ID** | `com.aistudio.nocturne.trnsit` |
| **Namespace** | `com.example` |
| **Version Name** | `1.0` |
| **Version Code** | `1` |
| **Minimum SDK** | `24` (Android 7.0) |
| **Target SDK** | `36` (Android 16) |
| **Compile SDK** | `36.1` (`compileSdk { version = release(36) { minorApiLevel = 1 } }`) |
| **Database Schema** | Room `v7` (migrations `1`→`7` preserved) |
| **Release Code Minification** | `isMinifyEnabled = true` (`proguard-rules.pro`) |
| **Release Resource Shrinking** | `isShrinkResources = true` |
| **Cleartext Traffic** | Blocked (`cleartextTrafficPermitted="false"`) |
| **Automated Backup (`allowBackup`)** | Disabled (`false`) with explicit `backup_rules.xml` & `data_extraction_rules.xml` exclusions |
| **Production Signing Spec** | Dedicated external `nocturne-release.jks`, alias `nocturne`, `RSA 4096`, `SHA256withRSA`, `10000`-day validity |
| **Verified Certificate SHA-256** | `fdfc11a824345e2bdf3725fc596996aa0535e0164160c6755b4bc8c83e50001c` |
| **Signed Release APK Status** | **Built & Verified (`2026-12-22`)** — `46,544,332` bytes (`177/177` automated tests passing) |
