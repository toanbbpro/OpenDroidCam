# OpenDroidCam

Open-source Android camera & microphone streaming app inspired by **DroidCam OBS** (`com.dev47apps.obsdroidcam`). Turn your Android phone into an ultra-low-latency Wi-Fi or USB webcam for OBS Studio, VLC, FFplay, OpenCV, and web browsers.

## Features
- **All Options Unlocked, No Ads, No Watermark**: Full 1080p Full HD and 4K UHD streaming with zero watermarks or paywalls.
- **Ultra-Low Latency H.264 + MJPEG Streaming**:
  - `GET /h264`: Hardware-accelerated `MediaCodec` H.264 Annex-B video stream (2–25 Mbps configurable bitrate)
  - `GET /video` and `GET /mjpegfeed` (supports `?WxH`, e.g. `/video?1280x720`): Standard MJPEG stream for browsers, OpenCV, and VLC
  - `GET /shot.jpg` & `GET /cam/1/frame.jpg`: Instant JPEG snapshot
  - `GET /audio.wav`: 44.1 kHz 16-bit mono PCM WAV audio stream
- **Full Camera & PC Remote Controls** (`GET /` Web Dashboard & `/v1/ctl`):
  - Multi-lens Camera2/CameraX switching (Front, Back Main, Wide, Telephoto)
  - Resolution (`480p`, `720p`, `1080p`, `4K`), FPS (`15`, `24`, `30`, `60`), JPEG quality, H.264 bitrate, Orientation (`landscape`, `portrait`)
  - White Balance (`auto`, `incandescent`, `fluorescent`, `daylight`, `cloudy`, `shade`), AE Lock, AWB Lock, Video Stabilization, Manual Focus / Tap-to-Focus, Zoom, Exposure, Flash/Torch, Mic, Blackout Mode
- **Save / Restore Camera Parameters**:
  - Automatic save & restore across app restarts (`SharedPreferences`)
  - 3 Quick Preset Slots (`Save` / `Load`) + `Reset to defaults`
- **Optimized Power & CPU Usage**:
  - CameraX native rotation (no Bitmap re-encoding), lazy H.264/JPEG encoding only when clients are connected, buffer reuse, `WifiLock` low-latency mode, and OLED Blackout Mode (detaches preview + dims screen).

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

### `/v1/ctl` Commands
- `switch_camera` (`id` optional)
- `torch` (`on`/`off`/toggle)
- `mic` (`on`/`off`/toggle)
- `resolution` (`480p`, `720p`, `1080p`, `4K`)
- `fps` (`15`, `24`, `30`, `60`)
- `quality` (`30`–`98`)
- `bitrate` (`1`–`50` Mbps)
- `orientation` (`landscape`, `portrait`)
- `wb` (`auto`, `incandescent`, `fluorescent`, `daylight`, `cloudy`, `shade`)
- `focus` (`auto` or `0.0`–`1.0`)
- `ae_lock`, `awb_lock`, `stabilization`, `blackout` (`on`/`off`/toggle)
- `zoom` (`float`), `exposure` (`int`)
- `preset_save` (`1`–`3`), `preset_load` (`1`–`3`), `reset`

## Using with OBS Studio & FFplay

### Low-Latency H.264 in OBS Studio
1. Start streaming in **OpenDroidCam**.
2. In **OBS Studio**, add a **Media Source**:
   - Uncheck **Local File**
   - **Input**: `http://<PHONE_IP>:4747/h264` (or `http://127.0.0.1:4747/h264` over USB ADB)
   - **Input Format**: `h264`
   - **Network Buffering**: `0 MB`

### Low-Latency Preview with FFplay
```bash
ffplay -fflags nobuffer -flags low_delay -framedrop -f h264 http://<PHONE_IP>:4747/h264
```

### USB Mode (via ADB)
```bash
adb forward tcp:4747 tcp:4747
```
Then connect to `http://127.0.0.1:4747/h264` or `http://127.0.0.1:4747/video`.

## Build & Test
```bash
./gradlew testDebugUnitTest assembleDebug
```

## Windows Virtual Webcam Client (Rust)
Located in `windows-client/` (`opendroidcam-client`). Turns any OpenDroidCam stream into a native Windows Virtual Webcam (for Zoom, Google Meet, Discord, Microsoft Teams, etc.) without needing OBS Studio open.

### Build
```bash
cd windows-client
cargo build --release
```
Binary output: `windows-client/target/release/opendroidcam-client.exe`

### Run
- **Wi-Fi**:
  ```bash
  opendroidcam-client.exe --ip 192.168.1.50
  ```
- **USB (ADB)**:
  ```bash
  opendroidcam-client.exe --usb
  ```
- **Ultra-low-latency H.264 mode** (requires `ffmpeg` on `PATH`):
  ```bash
  opendroidcam-client.exe --ip 192.168.1.50 --h264
  ```
- **Auto-detect**: Running `opendroidcam-client.exe` with no arguments auto-detects a connected USB Android device or prompts for the phone's Wi-Fi IP.
- **Backends**: `--backend auto` (default), `--backend obs` (uses the OBS Virtual Camera DirectShow filter), `--backend mf` (Windows 11 Media Foundation Virtual Camera).

