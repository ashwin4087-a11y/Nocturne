# NOCTURNE v1.0 — APK Checksum Manifest

> **Signed Production APK Verified:** `dist/nocturne-v1.0/NOCTURNE-v1.0-release.apk` was built with `:app:assembleRelease` (`isMinifyEnabled = true`, `isShrinkResources = true`) and verified with Android `apksigner` (`APK Signature Scheme v2: true`, single RSA 4096 production signer, zero debug certificate).

## Artifact Inventory

| Artifact | Signing Certificate | Status | Size (Bytes) | SHA-256 |
|---|---|---|---|---|
| `dist/nocturne-v1.0/NOCTURNE-v1.0-release.apk` | Production `nocturne-release.jks` (`alias = nocturne`, RSA 4096, SHA-256 cert `fdfc11a824345e2bdf3725fc596996aa0535e0164160c6755b4bc8c83e50001c`) | **Built, Signed & Verified (`2026-12-22`)** | `46,544,332` | `22DD39BEC5CBB8D6697A876D31D53A99CA3EFE88EBD9D11E04F2BC4BFC20F641` |
| `app/build/outputs/apk/debug/app-debug.apk` | Local `debug.keystore` (`androiddebugkey`) — **QA / ADB ONLY** | Built & Verified (`2026-12-21`) | `65,811,673` | `B57957BC7362E98983802C02FE57F71CFE3258DC7AEDEDA6DD11C3F881F12A28` |

## Verified Signing Certificate (`apksigner verify --verbose --print-certs`)

- **Scheme:** APK Signature Scheme v2 (`true`; v1: `false`, v3: `false`)
- **Number of signers:** `1`
- **Certificate DN:** `CN=ashwin perumal, OU=student, O=sairam, L=chennai, ST=tamil nadu, C=in`
- **Key Algorithm & Size:** `RSA`, `4096` bits
- **Certificate SHA-256 Digest:** `fdfc11a824345e2bdf3725fc596996aa0535e0164160c6755b4bc8c83e50001c`
- **Certificate SHA-1 Digest:** `c3d058f1df4f53031d81c58d9e2744423a9a5417`
- **Public Key SHA-256 Digest:** `78f242514cb1296164f900a2cadbb81c78c123d82e0691fa62adcaebeef3c6ff`

## Recipient Verification Commands

PowerShell:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --verbose --print-certs dist\nocturne-v1.0\NOCTURNE-v1.0-release.apk
Get-FileHash dist\nocturne-v1.0\NOCTURNE-v1.0-release.apk -Algorithm SHA256
```

Linux/macOS:
```bash
sha256sum NOCTURNE-v1.0-release.apk
```
