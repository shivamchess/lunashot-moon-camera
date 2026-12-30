# LunaShot — Native Android Moon Camera

A 100% offline native Android camera app styled after Samsung One UI / Android native cameras, built with **Kotlin**, **Jetpack Compose (Material 3)**, **CameraX 1.5.3 + Camera2 Interop**, **Google LiteRT 2.4.1 (GPU/CPU)**, **Real-ESRGAN (`realesr-general-x4v3`)**, and real **NASA SVS CGI Moon Kit** data (**LROC** color mosaic + **LOLA** elevation normal map).

## Features
- **Live Moon Detection & Auto-Exposure**: Detects full, gibbous, quarter, and crescent moons in real time (~15 fps), with yellow lock brackets, phase/confidence pill, border-sky estimation for tight 30×–100× zooms, branch/powerline gap bridging, and automatic EV drop when blown out.
- **Live Enhanced Crater Preview (`LIVE ON/OFF`)**: Lightweight real-time aligned NASA LROC/LOLA crater preview blended inside the yellow Moon Lock brackets as you zoom in — before pressing the shutter. Toggleable via the `LIVE` pill on the viewfinder or in Settings.
- **Shutter Capture Pipeline**:
  1. **Burst Lucky Stacking**: Sharpness-ranked sub-pixel NCC alignment & sigma-clipped stacking to reduce noise.
  2. **3D NASA Crater Restoration**: Automatic phase & 360° roll alignment via ZNCC, Lommel-Seeliger regolith shading, atmospheric color tint preservation (white/silver/golden/blood moon), and foreground tree/cloud occlusion guarding.
  3. **On-Device AI 4× Super-Resolution**: Overlapped tiled `128×128 → 512×512` Real-ESRGAN inference via Google LiteRT (GPU OpenCL with CPU fallback).
- **Native Android Camera UI**: `0.6×–100×` zoom pills + expandable logarithmic ruler, Samsung-style Space Zoom corner minimap (`≥10×`), modes (`PRO · NIGHT · PHOTO · MOON · DEMO LAB`), tap-to-focus reticle, rule-of-thirds/crosshair grid, horizon tilt indicator, PRO ISO/Shutter/EV/WB strip + histogram, gallery import, and a draggable **Before / After** split-curtain review screen.
- **Zero Internet Permission**: Runs completely on-device.

## Download APK
Prebuilt APKs are automatically compiled and published via **GitHub Actions** on the **Releases** page and **Actions** workflow artifacts.

## Build & Test Locally
```bash
# 1. Generate test PPM fixtures from bundled NASA assets (one-time)
python3 -c "
import os
from PIL import Image
os.makedirs('app/src/test/resources/baked', exist_ok=True)
for name, ext in [('moon_near_albedo', 'jpg'), ('moon_near_normal', 'webp'), ('demo_moon_blurry', 'jpg')]:
    Image.open(f'app/src/main/assets/{name}.{ext}').convert('RGB').save(f'app/src/test/resources/baked/{name}.ppm')
"

# 2. Run all unit tests and build APKs
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

## Credits
- **Lunar Maps**: NASA Scientific Visualization Studio CGI Moon Kit (SVS 4720) — LROC color mosaic & LOLA laser altimetry.
- **AI Upscaling Model**: `Real-ESRGAN realesr-general-x4v3` (BSD-3-Clause) packaged via `litert-community/real-esrgan-x4v3-litert`.
