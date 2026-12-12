# DwgCep — Offline DWG, DXF & NetCAD NCZ Viewer for Android

**DwgCep** is a lightweight, fully offline, ad-free open-source Android app for viewing **AutoCAD DWG**, **DXF**, and **NetCAD (.NCZ)** drawings and converting them to **DXF** directly on your device — no cloud uploads, subscriptions, or internet connection required.

## Features

- **Multi-Format Offline CAD & GIS Support:** Opens AutoCAD **DWG** (R2000–R2018), **DXF**, and **NetCAD (.NCZ)** files directly on the device.
- **Crash-Safe LibreDWG 0.15 Engine:** Native `arm64-v8a` C engine runs in an isolated Android process (`:dwgworker`) with automatic safe-fallback extraction, keeping the app stable even on large or complex drawings.
- **Single & Batch DXF Conversion:** Export DWG and NCZ drawings to R2000 / R2004 / R2010 / R2013 / R2018 ASCII DXF and share them directly from the app.
- **Field Measurement Tools:** Vertex-snapping **Distance** and multi-point polygon **Area & Perimeter** calculation.
- **Unicode & Turkish Text Search:** Search labels, parcel/lot numbers, or annotations with Turkish locale support and jump straight to the match, with accurate rendering for engineering symbols (`Ø`, `Φ`, `±`, `°`).
- **Smooth 2D CAD Canvas:** Single-finger pan, two-finger pinch-zoom & free rotation, 90° rotate buttons, per-layer visibility toggles, and dark/light background themes.

## Download & Installation (Android 8.0+ / 64-bit `arm64-v8a`)

1. Open the **[Releases](../../releases)** page and download the latest **`DwgCep-vX.X.X-arm64.apk`**.
2. Tap the downloaded APK to install (enable *"Install unknown apps"* if prompted).
3. When upgrading from an older build, uninstall the previous version first to avoid signing key conflicts. If Google Play Protect takes too long scanning the APK, temporarily toggling Airplane Mode during installation completes setup in seconds.

## Building from Source

Builds are automated via **GitHub Actions** (`.github/workflows/build-apk.yml`). To build locally with Android NDK and JDK 17:

```bash
chmod +x scripts/build_libredwg_arm64.sh
./scripts/build_libredwg_arm64.sh
./gradlew assembleRelease
