# DwgCep

Lightweight, 100% offline Android viewer and DXF converter for **AutoCAD DWG**, **DXF**, **NetCAD (.NCZ)**, and **3D BIM (.IFC)** files — powered by **LibreDWG 0.15** and hardware-accelerated **OpenGL ES 2.0**.

## Features

- **Offline AutoCAD DWG & DXF Viewer**: Opens DWG (R2000–R2018) and DXF drawings completely offline via an isolated Android worker process (`:dwgworker`) with direct C geometry extraction fallback.
- **Native NetCAD (.NCZ) Support**: Pure-Kotlin memory-mapped parser for Turkish NetCAD `.NCZ` survey & zoning maps (v3–v5, ITRF96 / ED50 coordinates, Turkish CP1254 text) plus offline `.NCZ → .DXF` conversion.
- **3D BIM (.IFC) Viewer (Enhanced in v2.0.0)**: Ultra-lightweight pure-Kotlin + OpenGL ES 2.0 3D viewer for IFC2x3 & IFC4 models (Tekla Structures, Revit, ArchiCAD, Allplan, IfcOpenShell):
  - **Tekla & Revit Geometry Engine**: Ear-clipping triangulation for concave steel sections (`I`, `H`, `U`, `L`, `T`, `Z`, `C`, asymmetric I-girders) and L/U slabs, hollow RHS/SHS/CHS steel profiles, `IfcSweptDiskSolid` rebar & pipes, `IfcRelAggregates` assembly storey inheritance, and `IfcFaceOuterBound` plate filtering.
  - **Interactive BIM Inspection**: Tap any 3D element to highlight and view its dimensions, material, profile, and `Pset` / Quantity attributes; search & fly directly to any element.
  - **3-Axis Live GPU Section Cut (`X / Y / Z`), Hide/Isolate & 3D Measurement**: Real-time X/Y/Z fragment-shader slicing, tap-to-hide/isolate elements, 3D point-to-point distance & ΔZ clearance measurement, plus one-tap `3D / Plan / Front / Side` views, storey & **"Sadece Taşıyıcı" (Structural Only)** filter, and offline **3D `.IFC → .DXF` (`3DFACE`)** export.
- **Field Measurement, Coordinates & Snapshots (New in v2.0.0)**: Vertex-snapping distance, polygon area, and 2D coordinate readout (with one-tap clipboard copy); one-tap **PNG & titled PDF snapshot** sharing for both 2D CAD and 3D OpenGL IFC views; and **Recent Files** quick history.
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
