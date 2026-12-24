#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod chroma;
mod discovery;
mod gui;
mod mjpeg;
mod updater;
mod vcam;

use chroma::{apply_chroma_key, ChromaBackground};
use clap::{Parser, ValueEnum};
use mjpeg::MjpegReader;
use serde::Deserialize;
use std::fs;
use std::io::{self, Read, Write};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use vcam::{BackendChoice, VirtualCamOutput};
use zune_jpeg::zune_core::colorspace::ColorSpace;
use zune_jpeg::zune_core::options::DecoderOptions;
use zune_jpeg::JpegDecoder;

#[derive(Debug, Clone, Copy, ValueEnum, PartialEq, Eq)]
pub(crate) enum ClientLang {
    En,
    Vi,
}

#[derive(Parser, Debug)]
#[command(
    name = "opendroidcam-client",
    version,
    about = "OpenDroidCam Desktop Client (Windows Virtual Webcam & macOS FFmpeg)"
)]
pub(crate) struct Args {
    /// Run in headless console CLI mode without opening the GUI
    #[arg(long)]
    nogui: bool,
    /// Phone Wi-Fi IP address (omit if using --usb or interactive prompt)
    #[arg(long)]
    ip: Option<String>,

    /// OpenDroidCam HTTP port
    #[arg(long, default_value_t = 4747)]
    port: u16,

    /// Connect over USB via `adb forward tcp:<port> tcp:<port>`
    #[arg(long)]
    usb: bool,

    /// Output backend (auto, obs, mf, ffplay)
    #[arg(long, value_enum, default_value_t = BackendChoice::Auto)]
    backend: BackendChoice,

    /// Use H.264 stream via `ffmpeg` on PATH for ultra-low latency
    #[arg(long)]
    h264: bool,

    /// Override camera resolution before streaming (480p, 720p, 1080p, 4K)
    #[arg(long)]
    resolution: Option<String>,

    /// Set phone virtual background mode (off, blur, green, office, studio, sunset, custom)
    #[arg(long)]
    bg: Option<String>,

    /// Upload a local JPG/PNG image as the phone's custom virtual background
    #[arg(long)]
    bg_image: Option<PathBuf>,

    /// Enable phone green screen and replace background locally on PC with this JPG/PNG image
    #[arg(long)]
    chroma_bg: Option<PathBuf>,

    /// Stream PIN / Auth token when PIN protection is enabled on the phone
    #[arg(long)]
    token: Option<String>,

    /// Console language (en, vi)
    #[arg(long, value_enum, default_value_t = ClientLang::En)]
    lang: ClientLang,

    /// Virtual camera output FPS
    #[arg(long, default_value_t = 30.0)]
    fps: f64,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PhoneStatus {
    #[serde(default)]
    pub app: String,
    #[serde(default)]
    pub device_name: String,
    #[serde(default)]
    #[allow(dead_code)]
    pub streaming: bool,
    #[serde(default)]
    pub resolution: String,
    #[serde(default)]
    pub actual_width: u32,
    #[serde(default)]
    pub actual_height: u32,
    #[serde(default)]
    #[allow(dead_code)]
    pub fps: f32,
    #[serde(default)]
    pub target_fps: u32,
    #[serde(default)]
    pub quality: u32,
    #[serde(default)]
    pub torch: bool,
    #[serde(default)]
    pub mic: bool,
    #[serde(default = "default_zoom")]
    pub zoom: f32,
    #[serde(default = "default_zoom")]
    pub min_zoom: f32,
    #[serde(default = "default_zoom")]
    pub max_zoom: f32,
    #[serde(default)]
    pub exposure: i32,
    #[serde(default)]
    pub min_exposure: i32,
    #[serde(default)]
    pub max_exposure: i32,
    #[serde(default)]
    pub wb: String,
    #[serde(default)]
    pub ae_lock: bool,
    #[serde(default)]
    pub awb_lock: bool,
    #[serde(default)]
    pub stabilization: bool,
    #[serde(default)]
    pub supports_stabilization: bool,
    #[serde(default)]
    pub orientation: String,
    #[serde(default)]
    pub bitrate: u32,
    #[serde(default)]
    pub blackout: bool,
    #[serde(default = "default_true")]
    pub noise_suppression: bool,
    #[serde(default)]
    pub mirror_h: bool,
    #[serde(default)]
    pub mirror_v: bool,
    #[serde(default)]
    pub brightness: f32,
    #[serde(default = "default_zoom")]
    pub contrast: f32,
    #[serde(default)]
    pub privacy_paused: bool,
    #[serde(default)]
    pub battery: u32,
    #[serde(default)]
    pub bg_mode: String,
}

fn default_zoom() -> f32 {
    1.0
}

fn default_true() -> bool {
    true
}

const MAX_WIDTH: u32 = 7680;
const MAX_HEIGHT: u32 = 4320;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub(crate) fn hidden_command(program: impl AsRef<std::ffi::OsStr>) -> Command {
    let mut cmd = Command::new(program);
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

pub(crate) fn resolve_bundled_tool_in_dir(dir: Option<&std::path::Path>, name: &str) -> PathBuf {
    let bin_name = if cfg!(target_os = "windows") && !name.ends_with(".exe") {
        format!("{name}.exe")
    } else {
        name.to_string()
    };
    if let Some(d) = dir {
        let candidate = d.join(&bin_name);
        if candidate.is_file() {
            return candidate;
        }
    }
    PathBuf::from(name)
}

pub(crate) fn resolve_bundled_tool(name: &str) -> PathBuf {
    let exe_dir = std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.to_path_buf()));
    resolve_bundled_tool_in_dir(exe_dir.as_deref(), name)
}

pub(crate) fn build_http_agent() -> ureq::Agent {
    ureq::AgentBuilder::new().redirects(0).build()
}

pub(crate) fn http_get_stream(
    url: &str,
    token: Option<&str>,
    io_timeout_secs: u64,
) -> Result<ureq::Response, ureq::Error> {
    // Use per-I/O timeouts instead of Request::timeout(), which caps total body read duration.
    let timeout = Duration::from_secs(io_timeout_secs);
    let agent = ureq::AgentBuilder::new()
        .redirects(0)
        .timeout_connect(timeout)
        .timeout_read(timeout)
        .timeout_write(timeout)
        .build();
    let mut req = agent.get(url);
    if let Some(t) = token {
        if !t.is_empty() {
            req = req.set("X-Auth-Token", t);
        }
    }
    req.call()
}

pub(crate) fn validate_host(host: &str) -> Result<String, String> {
    let trimmed = host.trim();
    if trimmed.is_empty() {
        return Err("Host cannot be empty".to_string());
    }
    if trimmed.chars().any(|c| {
        c.is_whitespace()
            || c.is_control()
            || matches!(c, '@' | '/' | '?' | '#' | '\\')
    }) {
        return Err(format!("Invalid host: {trimmed}"));
    }
    Ok(trimmed.to_string())
}

pub(crate) fn validate_token(token: Option<&str>) -> Result<Option<String>, String> {
    let Some(t) = token else {
        return Ok(None);
    };
    if t.chars().any(|c| c == '\r' || c == '\n' || c.is_control()) {
        return Err("Token must not contain control characters".to_string());
    }
    Ok(Some(t.to_string()))
}

pub(crate) fn percent_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for b in input.as_bytes() {
        let ch = *b as char;
        if ch.is_ascii_alphanumeric() || matches!(ch, '-' | '_' | '.' | '~') {
            out.push(ch);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

pub(crate) fn build_base_url(host: &str, port: u16) -> String {
    format!("http://{host}:{port}")
}

pub(crate) fn http_get(
    agent: &ureq::Agent,
    url: &str,
    token: Option<&str>,
    timeout_secs: u64,
) -> Result<ureq::Response, ureq::Error> {
    let mut req = agent.get(url).timeout(Duration::from_secs(timeout_secs));
    if let Some(t) = token {
        if !t.is_empty() {
            req = req.set("X-Auth-Token", t);
        }
    }
    req.call()
}

fn format_ureq_err(err: ureq::Error, lang: ClientLang) -> String {
    match err {
        ureq::Error::Status(401, _) => match lang {
            ClientLang::Vi => {
                "HTTP 401 Unauthorized: Điện thoại đang bật mã PIN. Hãy truyền thêm --token <PIN>."
                    .to_string()
            }
            ClientLang::En => {
                "HTTP 401 Unauthorized: Phone requires a PIN. Pass --token <PIN>.".to_string()
            }
        },
        other => format!("HTTP error: {other}"),
    }
}

pub(crate) fn fetch_status(
    agent: &ureq::Agent,
    base_url: &str,
    token: Option<&str>,
) -> Result<PhoneStatus, String> {
    let url = format!("{base_url}/v1/status");
    let resp = http_get(agent, &url, token, 3).map_err(|e| format!("HTTP error: {e}"))?;
    resp.into_json::<PhoneStatus>()
        .map_err(|e| format!("Invalid status JSON: {e}"))
}

pub(crate) fn send_control(
    agent: &ureq::Agent,
    base_url: &str,
    token: Option<&str>,
    cmd: &str,
    value: &str,
) -> Result<ureq::Response, String> {
    let url = format!(
        "{base_url}/v1/ctl?cmd={}&value={}",
        percent_encode(cmd),
        percent_encode(value)
    );
    http_get(agent, &url, token, 5).map_err(|e| format!("HTTP error: {e}"))
}

pub(crate) struct H264StreamReader {
    child: std::process::Child,
    pub stdout: std::process::ChildStdout,
    stderr_buf: std::sync::Arc<std::sync::Mutex<String>>,
}

impl H264StreamReader {
    pub fn spawn(
        base_url: &str,
        token: Option<&str>,
        width: u32,
        height: u32,
    ) -> Result<Self, String> {
        if width < 16 || height < 16 || width > MAX_WIDTH || height > MAX_HEIGHT {
            return Err(format!("Unsupported H.264 stream dimensions: {width}x{height}"));
        }
        let url = format!("{base_url}/h264");
        let mut cmd = hidden_command(resolve_bundled_tool("ffmpeg"));
        cmd.args([
            "-probesize",
            "32768",
            "-analyzeduration",
            "500000",
            "-fflags",
            "+nobuffer+discardcorrupt",
            "-flags",
            "low_delay",
        ]);
        if let Some(t) = token {
            if !t.is_empty() {
                cmd.args(["-headers", &format!("X-Auth-Token: {t}\r\n")]);
            }
        }
        let scale_arg = format!("scale={width}:{height}");
        let mut child = cmd
            .args([
                "-f",
                "h264",
                "-i",
                &url,
                "-fps_mode",
                "passthrough",
                "-vf",
                &scale_arg,
                "-f",
                "rawvideo",
                "-pix_fmt",
                "rgb24",
                "-",
            ])
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| format!("Failed to spawn ffmpeg (is ffmpeg in PATH?): {e}"))?;
        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| "Missing ffmpeg stdout".to_string())?;
        let stderr_buf = std::sync::Arc::new(std::sync::Mutex::new(String::new()));
        if let Some(mut err_pipe) = child.stderr.take() {
            let buf_clone = std::sync::Arc::clone(&stderr_buf);
            std::thread::spawn(move || {
                let mut text = String::new();
                let _ = err_pipe.read_to_string(&mut text);
                if let Ok(mut g) = buf_clone.lock() {
                    let tail: Vec<&str> = text.lines().rev().take(4).collect();
                    *g = tail.into_iter().rev().collect::<Vec<_>>().join(" | ");
                }
            });
        }
        Ok(Self {
            child,
            stdout,
            stderr_buf,
        })
    }

    pub fn stderr_summary(&self) -> String {
        self.stderr_buf
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default()
    }
}

impl Drop for H264StreamReader {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

pub(crate) fn setup_adb_forward(port: u16) -> Result<(), String> {
    let spec = format!("tcp:{port}");
    let out = hidden_command("adb")
        .args(["forward", &spec, &spec])
        .output()
        .map_err(|e| format!("Failed to run adb: {e}"))?;

    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        return Err(format!("adb forward failed: {}", err.trim()));
    }
    Ok(())
}

pub(crate) fn detect_usb_device() -> bool {
    hidden_command("adb")
        .arg("devices")
        .output()
        .map(|out| {
            let text = String::from_utf8_lossy(&out.stdout);
            text.lines()
                .skip(1)
                .any(|line| line.trim().ends_with("device"))
        })
        .unwrap_or(false)
}

fn resolve_host(args: &Args) -> Result<String, String> {
    if args.usb {
        setup_adb_forward(args.port)?;
        match args.lang {
            ClientLang::Vi => println!("Đã chuyển tiếp cổng USB ADB tại 127.0.0.1:{}", args.port),
            ClientLang::En => println!("USB ADB forward active on 127.0.0.1:{}", args.port),
        }
        return Ok("127.0.0.1".to_string());
    }
    if let Some(ip) = &args.ip {
        return validate_host(ip);
    }
    if detect_usb_device() {
        match args.lang {
            ClientLang::Vi => println!("Phát hiện thiết bị Android qua USB. Đang thiết lập ADB forward..."),
            ClientLang::En => println!("Detected Android device over USB. Setting up ADB port forward..."),
        }
        setup_adb_forward(args.port)?;
        return Ok("127.0.0.1".to_string());
    }

    match args.lang {
        ClientLang::Vi => print!("Nhập IP Wi-Fi điện thoại (vd: 192.168.1.50) hoặc 'usb': "),
        ClientLang::En => print!("Enter phone IP address (e.g. 192.168.1.50) or 'usb': "),
    }
    io::stdout().flush().map_err(|e| e.to_string())?;
    let mut input = String::new();
    io::stdin().read_line(&mut input).map_err(|e| e.to_string())?;
    let trimmed = input.trim();
    if trimmed.eq_ignore_ascii_case("usb") {
        setup_adb_forward(args.port)?;
        return Ok("127.0.0.1".to_string());
    }
    if trimmed.is_empty() {
        return Err(match args.lang {
            ClientLang::Vi => "Chưa nhập địa chỉ IP".to_string(),
            ClientLang::En => "No IP address provided".to_string(),
        });
    }
    validate_host(trimmed)
}

pub(crate) fn decode_jpeg_rgb(jpeg: &[u8]) -> Result<(u32, u32, Vec<u8>), String> {
    let options = DecoderOptions::default().jpeg_set_out_colorspace(ColorSpace::RGB);
    let mut decoder = JpegDecoder::new_with_options(jpeg, options);
    let pixels = decoder.decode().map_err(|e| format!("JPEG decode error: {e:?}"))?;
    let info = decoder
        .info()
        .ok_or_else(|| "Missing JPEG dimensions".to_string())?;
    Ok((info.width as u32, info.height as u32, pixels))
}

pub(crate) fn ensure_vcam(
    vcam: &mut Option<VirtualCamOutput>,
    width: u32,
    height: u32,
    fps: f64,
    backend: BackendChoice,
    lang: ClientLang,
) -> Result<(), String> {
    let needs_reopen = match vcam {
        Some(cam) => cam.width != width || cam.height != height,
        None => true,
    };
    if needs_reopen {
        *vcam = None;
        let created = VirtualCamOutput::open(width, height, fps, backend)
            .map_err(|e| format!("Failed to open virtual camera ({width}x{height}): {e}"))?;
        match lang {
            ClientLang::Vi => println!("Webcam ảo đang chạy: {width}x{height} @ {fps} FPS ({backend:?})"),
            ClientLang::En => println!("Virtual webcam active: {width}x{height} @ {fps} FPS ({backend:?})"),
        }
        *vcam = Some(created);
    }
    Ok(())
}

pub(crate) fn upload_bg_image(
    agent: &ureq::Agent,
    base_url: &str,
    path: &PathBuf,
    token: Option<&str>,
    lang: ClientLang,
) -> Result<(), String> {
    let bytes = fs::read(path)
        .map_err(|e| format!("Failed to read background image {}: {e}", path.display()))?;
    let url = format!("{base_url}/v1/bg_image");
    let mut req = agent
        .post(&url)
        .timeout(Duration::from_secs(10))
        .set("Content-Type", "application/octet-stream");
    if let Some(t) = token {
        if !t.is_empty() {
            req = req.set("X-Auth-Token", t);
        }
    }
    req.send_bytes(&bytes)
        .map_err(|e| format_ureq_err(e, lang))?;
    match lang {
        ClientLang::Vi => println!("Đã tải ảnh nền ảo lên điện thoại."),
        ClientLang::En => println!("Uploaded custom virtual background to phone."),
    }
    Ok(())
}

fn stream_mjpeg(
    base_url: &str,
    fps: f64,
    backend: BackendChoice,
    token: Option<&str>,
    lang: ClientLang,
    running: &AtomicBool,
    vcam: &mut Option<VirtualCamOutput>,
    chroma_bg: &mut Option<ChromaBackground>,
) -> Result<(), String> {
    let url = format!("{base_url}/video");
    let resp = http_get_stream(&url, token, 10).map_err(|e| format_ureq_err(e, lang))?;

    let mut reader = MjpegReader::new(resp.into_reader());
    let mut frame_count: u64 = 0;
    let mut last_log = Instant::now();

    while running.load(Ordering::Relaxed) {
        let Some(jpeg) = reader.next_frame().map_err(|e| format!("Stream read error: {e}"))? else {
            return Err("Stream ended by phone".to_string());
        };

        let (w, h, mut rgb) = match decode_jpeg_rgb(&jpeg) {
            Ok(decoded) => decoded,
            Err(_) => continue,
        };

        if let Some(bg) = chroma_bg.as_mut() {
            let bg_rgb = bg.rgb_for_size(w, h);
            apply_chroma_key(&mut rgb, bg_rgb);
        }

        ensure_vcam(vcam, w, h, fps, backend, lang)?;
        if let Some(cam) = vcam.as_mut() {
            cam.send_rgb(&rgb)
                .map_err(|e| format!("VirtualCam send error: {e}"))?;
        }

        frame_count += 1;
        if last_log.elapsed() >= Duration::from_secs(5) {
            let actual_fps = frame_count as f64 / last_log.elapsed().as_secs_f64();
            match lang {
                ClientLang::Vi => println!("Đang phát MJPEG {w}x{h} ({actual_fps:.1} FPS)"),
                ClientLang::En => println!("Streaming MJPEG {w}x{h} ({actual_fps:.1} FPS)"),
            }
            frame_count = 0;
            last_log = Instant::now();
        }
    }
    Ok(())
}

fn stream_h264_ffmpeg(
    base_url: &str,
    width: u32,
    height: u32,
    fps: f64,
    backend: BackendChoice,
    token: Option<&str>,
    lang: ClientLang,
    running: &AtomicBool,
    vcam: &mut Option<VirtualCamOutput>,
    chroma_bg: &mut Option<ChromaBackground>,
) -> Result<(), String> {
    if width < 16 || height < 16 || width > MAX_WIDTH || height > MAX_HEIGHT {
        return Err(format!("Unsupported H.264 stream dimensions: {width}x{height}"));
    }
    let frame_len = (width as usize)
        .checked_mul(height as usize)
        .and_then(|px| px.checked_mul(3))
        .ok_or_else(|| "Frame buffer size overflow".to_string())?;

    let url = format!("{base_url}/h264");
    let mut cmd = hidden_command(resolve_bundled_tool("ffmpeg"));
    cmd.args(["-fflags", "nobuffer", "-flags", "low_delay"]);
    if let Some(t) = token {
        if !t.is_empty() {
            cmd.args(["-headers", &format!("X-Auth-Token: {t}\r\n")]);
        }
    }
    let mut child = cmd
        .args([
            "-f",
            "h264",
            "-i",
            &url,
            "-f",
            "rawvideo",
            "-pix_fmt",
            "rgb24",
            "-",
        ])
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn ffmpeg (is ffmpeg in PATH?): {e}"))?;

    let mut stdout = child
        .stdout
        .take()
        .ok_or_else(|| "Missing ffmpeg stdout".to_string())?;

    ensure_vcam(vcam, width, height, fps, backend, lang)?;
    let mut buf = vec![0u8; frame_len];
    let mut frame_count: u64 = 0;
    let mut last_log = Instant::now();

    while running.load(Ordering::Relaxed) {
        if let Err(e) = stdout.read_exact(&mut buf) {
            let _ = child.kill();
            return Err(format!("ffmpeg stream ended: {e}"));
        }
        if let Some(bg) = chroma_bg.as_mut() {
            let bg_rgb = bg.rgb_for_size(width, height);
            apply_chroma_key(&mut buf, bg_rgb);
        }
        if let Some(cam) = vcam.as_mut() {
            cam.send_rgb(&buf)
                .map_err(|e| format!("VirtualCam send error: {e}"))?;
        }
        frame_count += 1;
        if last_log.elapsed() >= Duration::from_secs(5) {
            let actual_fps = frame_count as f64 / last_log.elapsed().as_secs_f64();
            match lang {
                ClientLang::Vi => println!("Đang phát H.264 {width}x{height} ({actual_fps:.1} FPS)"),
                ClientLang::En => println!("Streaming H.264 {width}x{height} ({actual_fps:.1} FPS)"),
            }
            frame_count = 0;
            last_log = Instant::now();
        }
    }

    let _ = child.kill();
    let _ = child.wait();
    Ok(())
}

#[cfg(target_os = "windows")]
fn attach_parent_console_if_cli() {
    if std::env::args_os().len() > 1 {
        extern "system" {
            fn AttachConsole(dwProcessId: u32) -> i32;
        }
        unsafe {
            AttachConsole(0xFFFF_FFFF);
        }
    }
}

fn main() {
    #[cfg(target_os = "windows")]
    attach_parent_console_if_cli();

    let args = Args::parse();
    if !args.nogui && args.ip.is_none() && !args.usb {
        if let Err(e) = gui::run_gui(args) {
            eprintln!("Error: {e}");
            std::process::exit(1);
        }
        return;
    }
    let token_owned = match validate_token(args.token.as_deref()) {
        Ok(t) => t,
        Err(e) => {
            eprintln!("Error: {e}");
            std::process::exit(1);
        }
    };
    let token = token_owned.as_deref();
    let agent = build_http_agent();

    let mut chroma_bg = match &args.chroma_bg {
        Some(path) => match ChromaBackground::load(path) {
            Ok(bg) => Some(bg),
            Err(e) => {
                eprintln!("Error: {e}");
                std::process::exit(1);
            }
        },
        None => None,
    };

    let host = match resolve_host(&args) {
        Ok(h) => h,
        Err(e) => {
            eprintln!("Error: {e}");
            std::process::exit(1);
        }
    };

    let base_url = build_base_url(&host, args.port);
    let running = Arc::new(AtomicBool::new(true));
    let r = running.clone();
    let _ = ctrlc::set_handler(move || {
        r.store(false, Ordering::SeqCst);
    });

    if let Some(res) = &args.resolution {
        let ctl_url = format!("{base_url}/v1/ctl?cmd=resolution&value={}", percent_encode(res));
        let _ = http_get(&agent, &ctl_url, token, 3);
    }

    if let Some(bg_path) = &args.bg_image {
        if let Err(e) = upload_bg_image(&agent, &base_url, bg_path, token, args.lang) {
            eprintln!("Warning: {e}");
        }
    } else if chroma_bg.is_some() {
        let ctl_url = format!("{base_url}/v1/ctl?cmd=bg&value=green");
        let _ = http_get(&agent, &ctl_url, token, 3);
    } else if let Some(bg_mode) = &args.bg {
        let ctl_url = format!("{base_url}/v1/ctl?cmd=bg&value={}", percent_encode(bg_mode));
        let _ = http_get(&agent, &ctl_url, token, 3);
    }

    match args.lang {
        ClientLang::Vi => println!("Đang kết nối OpenDroidCam tại {base_url} (Ctrl+C để dừng)..."),
        ClientLang::En => println!("Connecting to OpenDroidCam at {base_url} (Ctrl+C to stop)..."),
    }
    let mut vcam: Option<VirtualCamOutput> = None;

    while running.load(Ordering::Relaxed) {
        let status: Option<PhoneStatus> = match http_get(&agent, &format!("{base_url}/v1/status"), token, 3) {
            Ok(resp) => resp.into_json().ok(),
            Err(e) => {
                if matches!(e, ureq::Error::Status(401, _)) {
                    eprintln!("{}", format_ureq_err(e, args.lang));
                    std::thread::sleep(Duration::from_secs(3));
                    continue;
                }
                None
            }
        };

        if let Some(ref st) = status {
            match args.lang {
                ClientLang::Vi => println!(
                    "Trạng thái: {} ({}x{} @ {} FPS, nền={}, pin {}%)",
                    st.resolution, st.actual_width, st.actual_height, st.target_fps, st.bg_mode, st.battery
                ),
                ClientLang::En => println!(
                    "Phone status: {} ({}x{} @ {} FPS target, bg={}, battery {}%)",
                    st.resolution, st.actual_width, st.actual_height, st.target_fps, st.bg_mode, st.battery
                ),
            }
        }

        let result = if args.h264 {
            let (w, h) = status
                .as_ref()
                .filter(|s| s.actual_width > 0 && s.actual_height > 0)
                .map(|s| (s.actual_width, s.actual_height))
                .unwrap_or((1280, 720));
            stream_h264_ffmpeg(
                &base_url,
                w,
                h,
                args.fps,
                args.backend,
                token,
                args.lang,
                &running,
                &mut vcam,
                &mut chroma_bg,
            )
        } else {
            stream_mjpeg(
                &base_url,
                args.fps,
                args.backend,
                token,
                args.lang,
                &running,
                &mut vcam,
                &mut chroma_bg,
            )
        };

        if let Err(err) = result {
            if !running.load(Ordering::Relaxed) {
                break;
            }
            match args.lang {
                ClientLang::Vi => eprintln!("{err}. Thử kết nối lại sau 2 giây..."),
                ClientLang::En => eprintln!("{err}. Reconnecting in 2s..."),
            }
            std::thread::sleep(Duration::from_secs(2));
        }
    }

    match args.lang {
        ClientLang::Vi => println!("Đã dừng OpenDroidCam client."),
        ClientLang::En => println!("OpenDroidCam client stopped."),
    }
}

#[cfg(test)]
mod tests {
    use super::{build_base_url, http_get_stream, percent_encode, validate_host, validate_token};
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::thread;
    use std::time::Duration;

    #[test]
    fn stream_request_does_not_timeout_after_total_duration() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = thread::spawn(move || {
            let (mut sock, _) = listener.accept().unwrap();
            let mut req_buf = [0u8; 512];
            let _ = sock.read(&mut req_buf);
            let _ = sock.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nchunk1");
            let _ = sock.flush();
            thread::sleep(Duration::from_millis(700));
            let _ = sock.write_all(b"chunk2");
            let _ = sock.flush();
            thread::sleep(Duration::from_millis(700));
            let _ = sock.write_all(b"chunk3");
            let _ = sock.flush();
        });

        let url = format!("http://{addr}/video");
        let resp = http_get_stream(&url, None, 1).expect("stream connect");
        let mut body = String::new();
        resp.into_reader().read_to_string(&mut body).expect("stream body read");
        assert_eq!(body, "chunk1chunk2chunk3");
        server.join().unwrap();
    }

    #[test]
    fn resolves_bundled_tool_before_path() {
        let dir = std::env::temp_dir().join(format!("odc_tool_test_{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let bin_name = if cfg!(target_os = "windows") { "ffmpeg.exe" } else { "ffmpeg" };
        let fake_bin = dir.join(bin_name);
        std::fs::write(&fake_bin, b"stub").unwrap();

        assert_eq!(super::resolve_bundled_tool_in_dir(Some(&dir), "ffmpeg"), fake_bin);
        assert_eq!(
            super::resolve_bundled_tool_in_dir(Some(&dir), "missing_tool"),
            std::path::PathBuf::from("missing_tool")
        );

        let _ = std::fs::remove_file(&fake_bin);
        let _ = std::fs::remove_dir(&dir);
    }

    #[test]
    fn builds_expected_base_url() {
        assert_eq!(build_base_url("192.168.1.50", 4747), "http://192.168.1.50:4747");
        assert_eq!(build_base_url("127.0.0.1", 5000), "http://127.0.0.1:5000");
    }

    #[test]
    fn percent_encodes_query_special_chars() {
        assert_eq!(percent_encode("abc123-_."), "abc123-_.");
        assert_eq!(percent_encode("a&b=c #1"), "a%26b%3Dc%20%231");
    }

    #[test]
    fn validates_hosts_and_tokens() {
        assert_eq!(validate_host("192.168.1.50").unwrap(), "192.168.1.50");
        assert_eq!(validate_host("phone.local").unwrap(), "phone.local");
        assert!(validate_host("").is_err());
        assert!(validate_host("evil.com@127.0.0.1").is_err());
        assert!(validate_host("127.0.0.1/path").is_err());
        assert!(validate_host("127.0.0.1:4747?x=1").is_err());
        assert!(validate_host("bad host").is_err());

        assert!(validate_token(Some("123456")).is_ok());
        assert!(validate_token(Some("bad\r\nHeader: x")).is_err());
    }
}
