# NOCTURNE v1.0 — Private APK Distribution Packet

**Distribution Status:** Signed Release Package Built & Verified (`NOCTURNE-v1.0-release.apk`, APK Signature Scheme v2, RSA 4096 production key). Samsung Galaxy S21 FE (`SM-G990B2`, Android 16) stationary/UI/ticket/alarm QA (`QA-01`–`QA-11`) passed; **23 December 2026 moving-journey validation (`QA-12`): PENDING** before final v1.0 certification.

This folder contains the standalone private release package for NOCTURNE v1.0.

## Contents

| File | Purpose |
|---|---|
| `NOCTURNE-v1.0-release.apk` | Signed production APK (`46,544,332` bytes, Git-ignored) |
| `README.md` | Package overview and release status |
| `VERSION_INFO.md` | Exact version, SDK, package ID, R8, and verified signing certificate metadata |
| `CHECKSUMS.md` | SHA-256 checksum manifest and `apksigner` / `Get-FileHash` verification commands |
| `INSTALL.md` | Private sideload / ADB installation instructions and Android 16 permissions setup |
| `RELEASE_NOTES.md` | v1.0 feature summary and Phase 10 defect fixes |
| `PRIVACY_POLICY.md` | Local-first privacy guarantees and HTTPS endpoint inventory |

> **Security Note:** `.apk`, `.idsig`, `.jks`, and `keystore.properties` remain excluded from Git tracking via `.gitignore`.
