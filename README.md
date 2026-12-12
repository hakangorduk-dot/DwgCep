# DwgCep

Lightweight, 100% offline Android viewer and DXF converter for **AutoCAD DWG**, **DXF**, **NetCAD (.NCZ)**, and **3D BIM (.IFC)** files — powered by **LibreDWG 0.15** and hardware-accelerated **OpenGL ES 2.0**.

## Features

- **Offline AutoCAD DWG & DXF Viewer**: Opens DWG (R2000–R2018) and DXF drawings completely offline via an isolated Android worker process (`:dwgworker`) with direct C geometry extraction fallback.
- **Native NetCAD (.NCZ) Support**: Pure-Kotlin memory-mapped parser for Turkish NetCAD `.NCZ` survey & zoning maps (v3–v5, ITRF96 / ED50 coordinates, Turkish CP1254 text) plus offline `.NCZ → .DXF` conversion.
- **3D BIM (.IFC) Viewer (New in v1.7.0)**: Hardware-accelerated OpenGL ES 2.0 3D viewer for IFC2x3 & IFC4 models (Revit, Tekla Structures, ArchiCAD, Allplan, IfcOpenShell):
  - Single-finger 3D orbit, two-finger pinch-zoom & pan, 90° rotate, fit-to-model, dark/light theme.
  - Storey (`IfcBuildingStorey`) & element category filter with a one-tap **"Sadece Taşıyıcı" (Structural Only)** mode.
  - Element search with full Turkish STEP Unicode (`\X2\...\X0\`) decoding.
  - Offline **3D `.IFC → .DXF` (`3DFACE`)** export & share.
- **Field Measurement & Search**: Vertex-snapping distance and polygon area measurement, layer visibility toggles, and Turkish-aware text search with auto-zoom.
- **Single & Batch DXF Conversion**: Convert individual or multiple `.DWG` / `.NCZ` files to DXF (R2000–R2018) directly on device.

## Download

Download the latest signed release APK (`arm64-v8a`, Android 8.0+) from the **[Releases](https://github.com/hakangorduk-dot/DwgCep/releases)** page.

## Build from Source

```bash
chmod +x scripts/build_libredwg_arm64.sh
./scripts/build_libredwg_arm64.sh
./gradlew assembleRelease
```

## License

Licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for details.
