# OpenDroidCam (v1.0.1)

Open-source Android camera & microphone streaming app + Windows Virtual Webcam client inspired by **DroidCam OBS** (`com.dev47apps.obsdroidcam`). Turn your Android phone into an ultra-low-latency Wi-Fi or USB webcam for OBS Studio, Zoom, Google Meet, Discord, VLC, FFplay, OpenCV, and web browsers.

Licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).

## Features
- **All Options Unlocked, No Watermark**: Full 1080p Full HD and 4K UHD streaming with zero watermarks or paywalls.
- **AI Background Removal & Virtual Backgrounds (v1.0.1)**:
  - On-device **Google ML Kit Selfie Segmentation** (`STREAM_MODE`) for real-time person cutout
  - Modes: `Off`, `Blur`, `Green` (chroma key), `Office`, `Studio`, `Sunset`, and `Custom` (pick from phone gallery or upload via `POST /v1/bg_image`)
  - Works seamlessly on live preview, MJPEG (`/video`), and H.264 (`/h264`)
- **Ultra-Low Latency H.264 + MJPEG Streaming**:
  - `GET /h264`: Hardware-accelerated `MediaCodec` H.264 Annex-B video stream (2–25 Mbps configurable bitrate)
  - `GET /video` and `GET /mjpegfeed` (supports `?WxH`, e.g. `/video?1280x720`): Standard MJPEG stream for browsers, OpenCV, and VLC
  - `GET /shot.jpg` & `GET /cam/1/frame.jpg`: Instant JPEG snapshot
  - `GET /audio.wav`: 44.1 kHz 16-bit mono PCM WAV audio stream
- **Full Camera & PC Remote Controls** (`GET /` Web Dashboard & `/v1/ctl`):
  - Multi-lens Camera2/CameraX switching (Front, Back Main, Wide, Telephoto)
  - Resolution (`480p`, `720p`, `1080p`, `4K`), FPS (`15`, `24`, `30`, `60`), JPEG quality, H.264 bitrate, Orientation (`landscape`, `portrait`)
  - White Balance, AE Lock, AWB Lock, Video Stabilization, Manual Focus / Tap-to-Focus, Zoom, Exposure, Flash/Torch, Mic, Blackout Mode
- **Save / Restore Camera Parameters**:
  - Automatic save & restore across app restarts (`SharedPreferences`)
  - 3 Quick Preset Slots (`Save` / `Load`) + `Reset to defaults`
- **Optimized Power & CPU Usage**:
  - CameraX native rotation (no Bitmap re-encoding), lazy H.264/JPEG encoding only when clients are connected, buffer reuse, `WifiLock` low-latency mode, and OLED Blackout Mode.
- **Non-Intrusive Floating Ad Banner**:
  - Pre-integrated AdMob banner positioned above the bottom control bar (~4/5 down) so camera controls remain unobstructed. Defaults to Google's test AdMob IDs; configure `ADMOB_APP_ID` and `ADMOB_BANNER_ID` via Gradle properties, environment variables, or GitHub Actions secrets for production builds.

## HTTP Endpoints (Default Port `4747`)
| Endpoint | Description |
|---|---|
| `GET /` | Web Remote Control Dashboard |
| `GET /h264` | Raw H.264 Annex-B ultra-low-latency video stream |
| `GET /video`, `GET /mjpegfeed` | MJPEG video stream (`?1280x720` supported) |
| `GET /shot.jpg`, `GET /cam/1/frame.jpg` | Single JPEG frame snapshot |
| `GET /audio.wav` | Live 44.1 kHz 16-bit mono WAV stream |
| `GET /v1/status` | JSON status & capabilities |
| `GET /v1/ctl?cmd=...&value=...` | Remote control API |
| `POST /v1/bg_image` | Upload a custom JPG/PNG image for virtual background |

### `/v1/ctl` Commands
- `switch_camera` (`id` optional)
- `torch`, `mic`, `ae_lock`, `awb_lock`, `stabilization`, `blackout` (`on`/`off`/toggle)
- `resolution` (`480p`, `720p`, `1080p`, `4K`)
- `bg` (`off`, `blur`, `green`, `office`, `studio`, `sunset`, `custom`)
- `fps` (`15`, `24`, `30`, `60`), `quality` (`30`–`98`), `bitrate` (`1`–`50` Mbps)
- `orientation` (`landscape`, `portrait`)
- `wb` (`auto`, `incandescent`, `fluorescent`, `daylight`, `cloudy`, `shade`)
- `focus` (`auto` or `0.0`–`1.0`), `zoom` (`float`), `exposure` (`int`)
- `preset_save` (`1`–`3`), `preset_load` (`1`–`3`), `reset`

## Windows Virtual Webcam Client (Rust)
Located in `windows-client/` (`opendroidcam-client`). Turns any OpenDroidCam stream into a native Windows Virtual Webcam (for Zoom, Google Meet, Discord, Microsoft Teams, etc.) without needing OBS Studio open.

### Install / Build
- Download the `.msi` installer (`OpenDroidCam-Client-v1.0.1-x64.msi`) and `.apk` from [GitHub Releases](https://github.com/toanbbpro/OpenDroidCam/releases).
- Or build from source:
  ```bash
  cd windows-client
  cargo test
  cargo build --release
  ```

### Run
- **Wi-Fi**: `opendroidcam-client.exe --ip 192.168.1.50`
- **USB (ADB)**: `opendroidcam-client.exe --usb`
- **Phone Virtual Background**: `opendroidcam-client.exe --usb --bg office`
- **Upload Custom Background Photo**: `opendroidcam-client.exe --usb --bg-image C:\path\to\room.jpg`
- **PC Chroma-Key Virtual Background**: `opendroidcam-client.exe --usb --chroma-bg C:\path\to\room.jpg`
- **Ultra-low-latency H.264 mode** (requires `ffmpeg` on `PATH`): `opendroidcam-client.exe --ip 192.168.1.50 --h264`

## Android Build & Test
```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

## License
OpenDroidCam is free software licensed under the [GNU General Public License v3.0](LICENSE).
