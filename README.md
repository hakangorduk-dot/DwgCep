# DwgCep

**Lightweight, 100% offline Android CAD, GIS & 3D BIM viewer and DXF converter** — supporting **AutoCAD DWG**, **DXF**, **NetCAD (.NCZ)**, and **3D BIM (.IFC)** files with zero cloud uploads, zero ads, and hardware-accelerated **OpenGL ES 2.0** rendering.

## Screenshots

<table>
  <tr>
    <td align="center">
      <img src="docs/screenshots/ifc-apartment-3d.jpg" width="210" alt="3D IFC Apartment Viewer" /><br />
      <sub><b>3D IFC BIM Model</b></sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/ifc-apartment-section-cut.jpg" width="210" alt="Live GPU Z-Section Cut and Element Inspection" /><br />
      <sub><b>Live GPU Section Cut &amp; Inspect</b></sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/ifc-villa-structural.jpg" width="210" alt="Structural Only Filter" /><br />
      <sub><b>Structural-Only Filter</b></sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/ifc-steel-hangar-section.jpg" width="210" alt="Steel Hangar Z-Cut" /><br />
      <sub><b>Steel Hangar Z-Section Cut</b></sub>
    </td>
  </tr>
</table>

## Supported Formats

| Format | Capabilities | Engine |
| :--- | :--- | :--- |
| **AutoCAD `.DWG` (R2000–R2018)** | Offline viewing, single & batch `.DWG → .DXF` conversion, direct C fallback | LibreDWG 0.15 (isolated `:dwgworker` process) |
| **AutoCAD `.DXF`** | Full 2D viewing, layer control, measurement, coordinate readout, Turkish text search | Pure Kotlin |
| **NetCAD `.NCZ` (v3–v5)** | Memory-mapped survey & zoning maps (ITRF96 / ED50, CP1254 Turkish text) + `.NCZ → .DXF` export | Pure Kotlin (`MappedByteBuffer`) |
| **BIM `.IFC` (IFC2x3 & IFC4)** | Interactive 3D OpenGL viewing, X/Y/Z live section cuts, BIM `Pset` inspection, 3D measurement & `.IFC → .DXF` export | Pure Kotlin + OpenGL ES 2.0 |

## Key Features

### 3D BIM (`.IFC`) Viewer
- **Tekla Structures, Revit & ArchiCAD Ready**: Pure-Kotlin STEP parser with Ear-Clipping triangulation for concave steel profiles (`I`, `H`, `U`, `L`, `T`, `Z`, `C`, asymmetric I-girders) and L/U slabs, hollow steel sections (`RHS`/`SHS`/`CHS`), `IfcSweptDiskSolid` rebar & pipes, `IfcRelAggregates` assembly storey inheritance, and `IfcFaceOuterBound` plate filtering.
- **3-Axis Live GPU Section Cut (`Z / X / Y`)**: Real-time horizontal, longitudinal, and transverse slicing directly in the OpenGL ES 2.0 fragment shader at 60 FPS.
- **Tap-to-Inspect, Hide & Isolate**: Tap any column, beam, wall, or slab to highlight it, inspect its dimensions, material, profile, and `Pset` / Quantity attributes, or **Hide / Isolate** elements on the spot.
- **3D Point-to-Point Measurement**: Measure 3D distance, horizontal distance, and vertical clearance (`ΔZ`) between any two 3D surfaces.
- **Storey & Structural Filter**: Toggle individual storeys (`IfcBuildingStorey`) or categories, including a one-tap **"Sadece Taşıyıcı" (Structural Only)** mode, plus `3D / Plan / Front / Side` camera presets and Turkish STEP Unicode (`\X2\...\X0\`) element search with camera fly-to.

### 2D CAD & GIS (`.DWG`, `.DXF`, `.NCZ`)
- **Isolated Native Stability**: Runs LibreDWG inside a dedicated Android worker process (`:dwgworker`) so corrupt or complex R2018 drawings never crash the UI.
- **Field Measurement & Coordinates**: Vertex-snapping **Distance**, **Polygon Area**, and **2D Coordinate Readout** (with one-tap clipboard copy).
- **Turkish-Aware Search & Layer Control**: Search parcel numbers, axis labels, or annotations with auto-zoom and toggle any layer on/off.
- **Single & Batch DXF Conversion**: Convert `.DWG`, `.NCZ`, or `.IFC` files to `.DXF` (R2000–R2018) completely offline.

### Field Workflow
- **One-Tap PNG & Titled PDF Export**: Capture any 2D drawing or 3D OpenGL IFC section cut (via `PixelCopy`) with an automatic title block (filename, timestamp, active measurement or element info) and share straight to WhatsApp or email.
- **Recent Files History**: Reopen your last 8 drawings in one tap without browsing folders.

## Download

Download the latest signed Android APK (`arm64-v8a`, Android 8.0+) from the **[Releases](https://github.com/hakangorduk-dot/DwgCep/releases)** page.

## Build from Source

```bash
chmod +x scripts/build_libredwg_arm64.sh
./scripts/build_libredwg_arm64.sh
./gradlew assembleRelease
```

## License

Licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for details.
