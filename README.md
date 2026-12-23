<p align="center">
  <img src="docs/logo.png" alt="OpenDroidCam Logo" width="128"/>
</p>

# OpenDroidCam (v1.1.1)

Open-source Android camera & microphone streaming app + Windows Virtual Webcam client. Turn your Android phone into an ultra-low-latency Wi-Fi or USB webcam for OBS Studio, Zoom, Google Meet, Discord, VLC, FFplay, OpenCV, and web browsers.

Licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).

## Features
- **All Options Unlocked, No Watermark**: Full 1080p Full HD and 4K UHD streaming with zero watermarks or paywalls.
- **English & Vietnamese Localization (v1.0.2)**:
  - Native Android support for `System`, `English`, and `Tiếng Việt` with instant in-app switcher
  - Bilingual Web Dashboard (`EN | VI`) and Windows CLI (`--lang en|vi`)
- **Security & Network Hardening (v1.0.2 / v1.0.3)**:
  - Optional **6-digit PIN / Token Authentication** (`X-Auth-Token`, HTTP `Basic`, `Bearer`, or `?token=`) with **per-IP brute-force rate limiting** (`429 Too Many Requests` + `Retry-After`)
  - **USB-Only Mode** (binds server strictly to `127.0.0.1` so Wi-Fi peers cannot connect)
  - Hardened HTTP server: removed wildcard CORS (`Access-Control-Allow-Origin: *`), blocked cross-site requests (`Sec-Fetch-Site` / `Origin` check → `403 Forbidden`), added `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, connection cap (`16`), header/line size limits, socket read timeouts, `supervisorScope` + malformed-query handling, image-bomb bounds validation, debug-only `autostart` intent, and `allowBackup="false"`
  - Security settings (PIN, USB-Only mode, language) are preserved across `preset_load` and `reset`
  - Rust client disables HTTP redirects (prevents `X-Auth-Token` leak), bounds MJPEG header lines and H.264 buffer dimensions, validates host/token inputs, and passes H.264 token via `-headers`
- **AI Background Removal & Virtual Backgrounds**:
  - On-device **Google ML Kit Selfie Segmentation** (`STREAM_MODE`) for real-time person cutout
  - Modes: `Off`, `Blur`, `Green` (chroma key), `Office`, `Studio`, `Sunset`, and `Custom` (pick from phone gallery or upload via `POST /v1/bg_image`)
- **Ultra-Low Latency H.264 + MJPEG Streaming**:
  - `GET /h264`: Hardware-accelerated `MediaCodec` H.264 Annex-B video stream (2–25 Mbps configurable bitrate)
  - `GET /video` and `GET /mjpegfeed` (supports `?WxH`, e.g. `/video?1280x720`): Standard MJPEG stream
  - `GET /shot.jpg` & `GET /cam/1/frame.jpg`: Instant JPEG snapshot
  - `GET /audio.wav`: 44.1 kHz 16-bit mono PCM WAV audio stream
- **Full Camera & PC Remote Controls** (`GET /` Web Dashboard & `/v1/ctl`) + **Save/Restore Presets** + **OLED Blackout Mode**.
- **Non-Intrusive Floating Ad Banner**: Positioned above the bottom control bar (~4/5 down) so camera controls remain unobstructed. Configure `ADMOB_APP_ID` and `ADMOB_BANNER_ID` via Gradle properties, environment variables, or GitHub Actions secrets for production builds.

## Desktop Client (Rust — Windows & macOS)
Located in `client/` (`opendroidcam-client`). Turns any OpenDroidCam stream into a native Windows Virtual Webcam (without needing OBS Studio open) or a low-latency macOS FFmpeg/`ffplay` output window.

### Install / Build
- Download `OpenDroidCam-Client-v1.1.1-x64.msi`, `OpenDroidCam-Client-v1.1.1-macos-arm64.dmg` / `.pkg`, `OpenDroidCam-v1.1.1-android.apk`, and `OpenDroidCam-v1.1.1-android.aab` from [GitHub Releases](https://github.com/toanbbpro/OpenDroidCam/releases).
- Or build from source:
  ```bash
  cd client
  cargo test
  cargo build --release
  ```

### Run
- **Wi-Fi**: `opendroidcam-client.exe --ip 192.168.1.50`
- **USB (ADB)**: `opendroidcam-client.exe --usb`
- **With PIN Auth & Vietnamese**: `opendroidcam-client.exe --usb --token 482915 --lang vi`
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
