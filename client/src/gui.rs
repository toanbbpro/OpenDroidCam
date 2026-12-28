use crate::chroma::{apply_chroma_key, ChromaBackground};
use crate::discovery::{
    discover_devices, get_primary_lan_ip, listen_udp_beacons, trigger_macos_local_network_prompt,
    DiscoveredDevice,
};
use crate::mjpeg::MjpegReader;
use crate::updater::{check_github_update, download_and_launch_update, open_url, UpdateInfo};
use crate::vcam::{BackendChoice, VirtualCamOutput};
use crate::{
    build_base_url, build_http_agent, decode_jpeg_rgb, ensure_vcam, fetch_status, http_get,
    send_control, setup_adb_forward, upload_bg_image, validate_host, validate_token, Args,
    ClientLang, H264StreamReader, PhoneStatus,
};
use eframe::egui;
use std::io::Read;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

#[derive(Clone)]
struct PreviewFrame {
    width: u32,
    height: u32,
    rgb: Vec<u8>,
}

#[derive(Clone, Default)]
struct StreamMetrics {
    frames_sent: u64,
    live_fps: f32,
    width: u32,
    height: u32,
    vcam_active: bool,
    backend_name: String,
}

#[derive(Clone)]
struct SharedState {
    devices: Arc<Mutex<Vec<DiscoveredDevice>>>,
    scanning: Arc<AtomicBool>,
    streaming: Arc<AtomicBool>,
    stop_signal: Arc<AtomicBool>,
    status: Arc<Mutex<Option<PhoneStatus>>>,
    preview: Arc<Mutex<Option<PreviewFrame>>>,
    metrics: Arc<Mutex<StreamMetrics>>,
    message: Arc<Mutex<String>>,
    error: Arc<Mutex<Option<String>>>,
}

impl SharedState {
    fn new() -> Self {
        Self {
            devices: Arc::new(Mutex::new(Vec::new())),
            scanning: Arc::new(AtomicBool::new(false)),
            streaming: Arc::new(AtomicBool::new(false)),
            stop_signal: Arc::new(AtomicBool::new(false)),
            status: Arc::new(Mutex::new(None)),
            preview: Arc::new(Mutex::new(None)),
            metrics: Arc::new(Mutex::new(StreamMetrics::default())),
            message: Arc::new(Mutex::new(String::new())),
            error: Arc::new(Mutex::new(None)),
        }
    }

    fn set_error(&self, err: Option<String>) {
        if let Ok(mut g) = self.error.lock() {
            *g = err;
        }
    }

    fn set_message(&self, msg: impl Into<String>) {
        if let Ok(mut g) = self.message.lock() {
            *g = msg.into();
        }
    }
}

const PLAY_STORE_URL: &str = "https://play.google.com/store/apps/details?id=com.toanbb.opendroidcam";
const RELEASES_PAGE_URL: &str = "https://github.com/toanbbpro/OpenDroidCam/releases";

fn build_qr_texture(ctx: &egui::Context, id: &str, content: &str) -> Option<egui::TextureHandle> {
    let code = qrcode::QrCode::new(content.as_bytes()).ok()?;
    let w = code.width();
    let margin = 2usize;
    let scale = 4usize;
    let total = (w + margin * 2) * scale;
    let mut rgb = vec![255u8; total * total * 3];

    for y in 0..w {
        for x in 0..w {
            if code[(x, y)] == qrcode::Color::Dark {
                for sy in 0..scale {
                    for sx in 0..scale {
                        let px = (x + margin) * scale + sx;
                        let py = (y + margin) * scale + sy;
                        let idx = (py * total + px) * 3;
                        rgb[idx] = 15;
                        rgb[idx + 1] = 23;
                        rgb[idx + 2] = 42;
                    }
                }
            }
        }
    }

    let img = egui::ColorImage::from_rgb([total, total], &rgb);
    Some(ctx.load_texture(id, img, egui::TextureOptions::NEAREST))
}

fn load_window_icon() -> Option<egui::IconData> {
    let bytes = include_bytes!("../../docs/logo.png");
    let img = image::load_from_memory(bytes).ok()?.into_rgba8();
    let (width, height) = img.dimensions();
    Some(egui::IconData {
        rgba: img.into_raw(),
        width,
        height,
    })
}

fn install_unicode_fonts(ctx: &egui::Context) {
    let mut fonts = egui::FontDefinitions::default();
    let candidates: &[&str] = if cfg!(target_os = "windows") {
        &[
            r"C:\Windows\Fonts\segoeui.ttf",
            r"C:\Windows\Fonts\arial.ttf",
            r"C:\Windows\Fonts\seguisym.ttf",
        ]
    } else if cfg!(target_os = "macos") {
        &[
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            "/System/Library/Fonts/SFNS.ttf",
            "/Library/Fonts/Arial.ttf",
        ]
    } else {
        &[
            "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        ]
    };

    let mut loaded_names = Vec::new();
    for (idx, path) in candidates.iter().enumerate() {
        if let Ok(data) = std::fs::read(path) {
            let name = format!("sys_unicode_{idx}");
            fonts
                .font_data
                .insert(name.clone(), egui::FontData::from_owned(data));
            loaded_names.push(name);
        }
    }

    if !loaded_names.is_empty() {
        for (offset, name) in loaded_names.iter().enumerate() {
            if let Some(list) = fonts.families.get_mut(&egui::FontFamily::Proportional) {
                list.insert(offset.min(list.len()), name.clone());
            }
            if let Some(list) = fonts.families.get_mut(&egui::FontFamily::Monospace) {
                list.push(name.clone());
            }
        }
        ctx.set_fonts(fonts);
    }
}

pub(crate) fn run_gui(args: Args) -> Result<(), String> {
    let ver = env!("CARGO_PKG_VERSION");
    let title = if cfg!(target_os = "macos") {
        format!("Open Droid Cam v{ver} — macOS Client")
    } else {
        format!("Open Droid Cam v{ver} — Windows Client")
    };
    let mut viewport = egui::ViewportBuilder::default()
        .with_inner_size([1200.0, 760.0])
        .with_min_inner_size([920.0, 600.0])
        .with_title(title);
    if let Some(icon) = load_window_icon() {
        viewport = viewport.with_icon(std::sync::Arc::new(icon));
    }
    let options = eframe::NativeOptions {
        viewport,
        ..Default::default()
    };

    eframe::run_native(
        "Open Droid Cam",
        options,
        Box::new(move |cc| Ok(Box::new(OpenDroidCamApp::new(cc, args)))),
    )
    .map_err(|e| format!("GUI error: {e}"))
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum InspectorTab {
    Video,
    Optics,
    Effects,
}

#[derive(Clone, Copy)]
struct ThemePalette {
    canvas_bg: egui::Color32,
    panel_bg: egui::Color32,
    card_bg: egui::Color32,
    input_bg: egui::Color32,
    border: egui::Color32,
    text: egui::Color32,
    muted: egui::Color32,
    accent: egui::Color32,
    accent_soft: egui::Color32,
    accent_text: egui::Color32,
    success: egui::Color32,
    success_soft: egui::Color32,
    info: egui::Color32,
    info_soft: egui::Color32,
    danger: egui::Color32,
    danger_soft: egui::Color32,
}

impl ThemePalette {
    fn for_mode(dark: bool) -> Self {
        if dark {
            Self {
                canvas_bg: egui::Color32::from_rgb(7, 9, 14),
                panel_bg: egui::Color32::from_rgb(14, 17, 24),
                card_bg: egui::Color32::from_rgb(21, 26, 36),
                input_bg: egui::Color32::from_rgb(26, 33, 48),
                border: egui::Color32::from_rgb(38, 48, 68),
                text: egui::Color32::from_rgb(241, 245, 249),
                muted: egui::Color32::from_rgb(148, 163, 184),
                accent: egui::Color32::from_rgb(234, 88, 12),
                accent_soft: egui::Color32::from_rgba_unmultiplied(234, 88, 12, 38),
                accent_text: egui::Color32::from_rgb(253, 186, 116),
                success: egui::Color32::from_rgb(74, 222, 128),
                success_soft: egui::Color32::from_rgba_unmultiplied(34, 197, 94, 32),
                info: egui::Color32::from_rgb(56, 189, 248),
                info_soft: egui::Color32::from_rgba_unmultiplied(56, 189, 248, 30),
                danger: egui::Color32::from_rgb(248, 113, 113),
                danger_soft: egui::Color32::from_rgba_unmultiplied(239, 68, 68, 32),
            }
        } else {
            Self {
                canvas_bg: egui::Color32::from_rgb(226, 232, 240),
                panel_bg: egui::Color32::from_rgb(248, 250, 252),
                card_bg: egui::Color32::from_rgb(255, 255, 255),
                input_bg: egui::Color32::from_rgb(241, 245, 249),
                border: egui::Color32::from_rgb(203, 213, 225),
                text: egui::Color32::from_rgb(15, 23, 42),
                muted: egui::Color32::from_rgb(71, 85, 105),
                accent: egui::Color32::from_rgb(234, 88, 12),
                accent_soft: egui::Color32::from_rgba_unmultiplied(234, 88, 12, 26),
                accent_text: egui::Color32::from_rgb(194, 65, 12),
                success: egui::Color32::from_rgb(21, 128, 61),
                success_soft: egui::Color32::from_rgba_unmultiplied(22, 163, 74, 24),
                info: egui::Color32::from_rgb(3, 105, 161),
                info_soft: egui::Color32::from_rgba_unmultiplied(2, 132, 199, 22),
                danger: egui::Color32::from_rgb(220, 38, 38),
                danger_soft: egui::Color32::from_rgba_unmultiplied(220, 38, 38, 22),
            }
        }
    }
}

fn apply_theme(ctx: &egui::Context, dark: bool) {
    let p = ThemePalette::for_mode(dark);
    let mut visuals = if dark {
        egui::Visuals::dark()
    } else {
        egui::Visuals::light()
    };
    visuals.panel_fill = p.panel_bg;
    visuals.window_fill = p.card_bg;
    visuals.extreme_bg_color = p.input_bg;
    visuals.faint_bg_color = p.card_bg;
    visuals.window_rounding = egui::Rounding::same(12.0);
    visuals.window_stroke = egui::Stroke::new(1.0_f32, p.border);
    visuals.widgets.noninteractive.bg_fill = p.card_bg;
    visuals.widgets.noninteractive.bg_stroke = egui::Stroke::new(1.0_f32, p.border);
    visuals.widgets.noninteractive.fg_stroke = egui::Stroke::new(1.0_f32, p.text);
    visuals.widgets.inactive.bg_fill = p.input_bg;
    visuals.widgets.inactive.weak_bg_fill = p.input_bg;
    visuals.widgets.inactive.bg_stroke = egui::Stroke::new(1.0_f32, p.border);
    visuals.widgets.inactive.rounding = egui::Rounding::same(7.0);
    visuals.widgets.hovered.bg_stroke = egui::Stroke::new(1.0_f32, p.accent);
    visuals.widgets.hovered.rounding = egui::Rounding::same(7.0);
    visuals.widgets.active.bg_fill = p.accent;
    visuals.widgets.active.rounding = egui::Rounding::same(7.0);
    visuals.selection.bg_fill = p.accent_soft;
    visuals.selection.stroke = egui::Stroke::new(1.0_f32, p.accent);
    ctx.set_visuals(visuals);
}

fn card_frame(p: ThemePalette) -> egui::Frame {
    egui::Frame::none()
        .fill(p.card_bg)
        .stroke(egui::Stroke::new(1.0_f32, p.border))
        .rounding(egui::Rounding::same(10.0))
        .inner_margin(egui::Margin::same(10.0))
}

fn pill_button(
    ui: &mut egui::Ui,
    label: &str,
    active: bool,
    p: ThemePalette,
    danger: bool,
) -> egui::Response {
    let (fill, stroke, text_col) = if active {
        if danger {
            (p.danger_soft, p.danger, p.danger)
        } else {
            (p.accent_soft, p.accent, p.accent_text)
        }
    } else {
        (p.input_bg, p.border, p.text)
    };
    let btn = egui::Button::new(egui::RichText::new(label).size(12.0).color(text_col))
        .fill(fill)
        .stroke(egui::Stroke::new(1.0_f32, stroke))
        .rounding(egui::Rounding::same(7.0));
    ui.add(btn)
}

struct OpenDroidCamApp {
    lang: ClientLang,
    dark_mode: bool,
    inspector_tab: InspectorTab,
    host: String,
    port_text: String,
    token: String,
    use_h264: bool,
    enable_vcam: bool,
    backend: BackendChoice,
    target_vcam_fps: f64,
    sync_vcam_fps: bool,
    chroma_bg_path: Option<PathBuf>,

    // Editable local mirrors synced from PhoneStatus
    zoom_val: f32,
    exposure_val: i32,
    quality_val: u32,
    bitrate_val: u32,
    brightness_val: f32,
    contrast_val: f32,
    last_status_poll: Instant,

    shared: SharedState,
    preview_tex: Option<egui::TextureHandle>,
    mobile_qr_tex: Option<egui::TextureHandle>,
    connect_qr_tex: Option<egui::TextureHandle>,
    connect_qr_url: Option<String>,
    qr_listening: Arc<AtomicBool>,
    show_qr_modal: bool,
    pending_auto_connect: Arc<Mutex<Option<DiscoveredDevice>>>,
    show_update_modal: bool,
    pin_modal_device: Option<DiscoveredDevice>,
    pin_modal_input: String,
    update_info: Arc<Mutex<Option<UpdateInfo>>>,
    checking_update: Arc<AtomicBool>,
    updating: Arc<AtomicBool>,
    update_status: Arc<Mutex<Option<String>>>,
    stream_thread: Option<thread::JoinHandle<()>>,
}

impl OpenDroidCamApp {
    fn new(cc: &eframe::CreationContext<'_>, args: Args) -> Self {
        install_unicode_fonts(&cc.egui_ctx);
        let dark_mode = true;
        apply_theme(&cc.egui_ctx, dark_mode);

        let mobile_qr_tex = build_qr_texture(&cc.egui_ctx, "mobile_qr", PLAY_STORE_URL);
        let connect_qr_url = get_primary_lan_ip().map(|ip| format!("opendroidcam://connect?host={ip}&port=4748"));
        let connect_qr_tex = connect_qr_url
            .as_deref()
            .and_then(|u| build_qr_texture(&cc.egui_ctx, "connect_qr", u));

        let app = Self {
            lang: args.lang,
            dark_mode,
            inspector_tab: InspectorTab::Video,
            host: args.ip.unwrap_or_default(),
            port_text: args.port.to_string(),
            token: args.token.unwrap_or_default(),
            use_h264: args.h264,
            enable_vcam: !cfg!(target_os = "macos"),
            backend: args.backend,
            target_vcam_fps: args.fps,
            sync_vcam_fps: true,
            chroma_bg_path: args.chroma_bg,
            zoom_val: 1.0,
            exposure_val: 0,
            quality_val: 80,
            bitrate_val: 10,
            brightness_val: 0.0,
            contrast_val: 1.0,
            last_status_poll: Instant::now() - Duration::from_secs(10),
            shared: SharedState::new(),
            preview_tex: None,
            mobile_qr_tex,
            connect_qr_tex,
            connect_qr_url,
            qr_listening: Arc::new(AtomicBool::new(false)),
            show_qr_modal: false,
            pending_auto_connect: Arc::new(Mutex::new(None)),
            show_update_modal: false,
            pin_modal_device: None,
            pin_modal_input: String::new(),
            update_info: Arc::new(Mutex::new(None)),
            checking_update: Arc::new(AtomicBool::new(false)),
            updating: Arc::new(AtomicBool::new(false)),
            update_status: Arc::new(Mutex::new(None)),
            stream_thread: None,
        };

        trigger_macos_local_network_prompt();
        app.trigger_scan(&cc.egui_ctx);
        app.trigger_update_check(&cc.egui_ctx, true);
        app
    }

    fn t<'a>(&self, en: &'a str, vi: &'a str) -> &'a str {
        match self.lang {
            ClientLang::En => en,
            ClientLang::Vi => vi,
        }
    }

    fn parsed_port(&self) -> u16 {
        self.port_text.trim().parse::<u16>().unwrap_or(4747)
    }

    fn validated_token(&self) -> Option<String> {
        let t = self.token.trim();
        if t.is_empty() {
            None
        } else {
            validate_token(Some(t)).ok().flatten()
        }
    }

    fn trigger_update_check(&self, ctx: &egui::Context, silent: bool) {
        if self.checking_update.swap(true, Ordering::SeqCst) {
            return;
        }
        let info_arc = Arc::clone(&self.update_info);
        let checking = Arc::clone(&self.checking_update);
        let status_arc = Arc::clone(&self.update_status);
        let ctx = ctx.clone();
        let lang = self.lang;
        if !silent {
            if let Ok(mut s) = status_arc.lock() {
                *s = Some(match lang {
                    ClientLang::En => "Checking GitHub...".to_string(),
                    ClientLang::Vi => "Đang kiểm tra GitHub...".to_string(),
                });
            }
        }
        thread::spawn(move || {
            match check_github_update() {
                Ok(Some(info)) => {
                    if let Ok(mut g) = info_arc.lock() {
                        *g = Some(info.clone());
                    }
                    if let Ok(mut s) = status_arc.lock() {
                        *s = Some(match lang {
                            ClientLang::En => format!("New version {} available!", info.latest_version),
                            ClientLang::Vi => format!("Đã có bản mới {}!", info.latest_version),
                        });
                    }
                }
                Ok(None) if !silent => {
                    if let Ok(mut s) = status_arc.lock() {
                        *s = Some(match lang {
                            ClientLang::En => format!("Up to date (v{})", env!("CARGO_PKG_VERSION")),
                            ClientLang::Vi => format!("Đang là bản mới nhất (v{})", env!("CARGO_PKG_VERSION")),
                        });
                    }
                }
                Err(e) if !silent => {
                    if let Ok(mut s) = status_arc.lock() {
                        *s = Some(e);
                    }
                }
                _ => {}
            }
            checking.store(false, Ordering::SeqCst);
            ctx.request_repaint();
        });
    }

    fn trigger_install_update(&self, ctx: &egui::Context, info: UpdateInfo) {
        if self.updating.swap(true, Ordering::SeqCst) {
            return;
        }
        let updating = Arc::clone(&self.updating);
        let status_arc = Arc::clone(&self.update_status);
        let ctx = ctx.clone();
        let lang = self.lang;
        if let Ok(mut s) = status_arc.lock() {
            *s = Some(match lang {
                ClientLang::En => format!("Downloading {}...", info.asset_name),
                ClientLang::Vi => format!("Đang tải {}...", info.asset_name),
            });
        }
        thread::spawn(move || {
            match download_and_launch_update(&info) {
                Ok(should_exit) => {
                    if should_exit {
                        ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                        return;
                    }
                    if let Ok(mut s) = status_arc.lock() {
                        *s = Some(match lang {
                            ClientLang::En => "Installer launched!".to_string(),
                            ClientLang::Vi => "Đã mở trình cài đặt!".to_string(),
                        });
                    }
                }
                Err(e) => {
                    if let Ok(mut s) = status_arc.lock() {
                        *s = Some(e);
                    }
                }
            }
            updating.store(false, Ordering::SeqCst);
            ctx.request_repaint();
        });
    }

    fn trigger_scan(&self, ctx: &egui::Context) {
        if self.shared.scanning.swap(true, Ordering::SeqCst) {
            return;
        }
        let port = self.parsed_port();
        let token = self.validated_token();
        let shared = self.shared.clone();
        let ctx = ctx.clone();
        let lang = self.lang;
        shared.set_error(None);
        shared.set_message(match lang {
            ClientLang::En => "Scanning USB & local Wi-Fi network...",
            ClientLang::Vi => "Đang quét USB và mạng Wi-Fi nội bộ...",
        });

        let auto_connect_on_single =
            self.host.trim().is_empty() && !self.shared.streaming.load(Ordering::SeqCst);
        let pending_auto = Arc::clone(&self.pending_auto_connect);

        thread::spawn(move || {
            let found = discover_devices(port, token.as_deref());
            let count = found.len();
            if auto_connect_on_single && count == 1 {
                if let Ok(mut pa) = pending_auto.lock() {
                    *pa = Some(found[0].clone());
                }
            }
            if let Ok(mut g) = shared.devices.lock() {
                *g = found;
            }
            shared.set_message(match lang {
                ClientLang::En => format!("Found {count} device(s)"),
                ClientLang::Vi => format!("Tìm thấy {count} thiết bị"),
            });
            shared.scanning.store(false, Ordering::SeqCst);
            ctx.request_repaint();
        });
    }

    fn poll_qr_beacon_async(&self, ctx: &egui::Context) {
        if self.qr_listening.swap(true, Ordering::SeqCst) {
            return;
        }
        let shared = self.shared.clone();
        let listening = Arc::clone(&self.qr_listening);
        let pending_auto = Arc::clone(&self.pending_auto_connect);
        let ctx_clone = ctx.clone();
        thread::spawn(move || {
            let found = listen_udp_beacons(1800);
            if !found.is_empty() {
                if !shared.streaming.load(Ordering::SeqCst) {
                    if let Ok(mut pa) = pending_auto.lock() {
                        *pa = Some(found[0].clone());
                    }
                }
                if let Ok(mut guard) = shared.devices.lock() {
                    for dev in found {
                        if !guard.iter().any(|d| d.host == dev.host && d.port == dev.port) {
                            guard.push(dev);
                        }
                    }
                }
                ctx_clone.request_repaint();
            }
            listening.store(false, Ordering::SeqCst);
        });
    }

    fn poll_status_async(&mut self, ctx: &egui::Context) {
        let Ok(host) = validate_host(&self.host) else {
            return;
        };
        let port = self.parsed_port();
        let token = self.validated_token();
        let shared = self.shared.clone();
        let ctx = ctx.clone();
        self.last_status_poll = Instant::now();

        thread::spawn(move || {
            let agent = build_http_agent();
            let base = build_base_url(&host, port);
            if let Ok(st) = fetch_status(&agent, &base, token.as_deref()) {
                if let Ok(mut g) = shared.status.lock() {
                    *g = Some(st);
                }
                ctx.request_repaint();
            }
        });
    }

    fn send_ctl_async(&self, ctx: &egui::Context, cmd: &str, value: Option<&str>) {
        let Ok(host) = validate_host(&self.host) else {
            return;
        };
        let port = self.parsed_port();
        let token = self.validated_token();
        let shared = self.shared.clone();
        let ctx = ctx.clone();
        let cmd = cmd.to_string();
        let value = value.map(|v| v.to_string());

        thread::spawn(move || {
            let agent = build_http_agent();
            let base = build_base_url(&host, port);
            let res = if cmd == "switch_camera" {
                let url = format!("{base}/v1/ctl?cmd=switch_camera");
                http_get(&agent, &url, token.as_deref(), 5).map_err(|e| e.to_string())
            } else if let Some(val) = value.as_deref() {
                send_control(&agent, &base, token.as_deref(), &cmd, val)
            } else {
                let url = format!("{base}/v1/ctl?cmd={cmd}");
                http_get(&agent, &url, token.as_deref(), 5).map_err(|e| e.to_string())
            };

            match res {
                Ok(resp) => {
                    if let Ok(body) = resp.into_string() {
                        if let Ok(st) = serde_json::from_str::<PhoneStatus>(&body) {
                            if let Ok(mut g) = shared.status.lock() {
                                *g = Some(st);
                            }
                        }
                    }
                    shared.set_error(None);
                }
                Err(e) => shared.set_error(Some(e)),
            }
            ctx.request_repaint();
        });
    }

    fn upload_custom_bg_async(&self, ctx: &egui::Context, path: PathBuf) {
        let Ok(host) = validate_host(&self.host) else {
            return;
        };
        let port = self.parsed_port();
        let token = self.validated_token();
        let shared = self.shared.clone();
        let ctx = ctx.clone();
        thread::spawn(move || {
            let agent = build_http_agent();
            let base = build_base_url(&host, port);
            match upload_bg_image(&agent, &base, &path, token.as_deref(), ClientLang::En) {
                Ok(()) => {
                    if let Ok(st) = fetch_status(&agent, &base, token.as_deref()) {
                        if let Ok(mut g) = shared.status.lock() {
                            *g = Some(st);
                        }
                    }
                    shared.set_error(None);
                }
                Err(e) => shared.set_error(Some(e)),
            }
            ctx.request_repaint();
        });
    }

    fn start_stream(&mut self, ctx: &egui::Context) {
        if self.shared.streaming.load(Ordering::SeqCst) {
            return;
        }
        let host = match validate_host(&self.host) {
            Ok(h) => h,
            Err(e) => {
                self.shared.set_error(Some(e));
                return;
            }
        };
        let port = self.parsed_port();
        let token = self.validated_token();
        let use_h264 = self.use_h264;
        let enable_vcam = self.enable_vcam;
        let backend = self.backend;
        let fps = self.target_vcam_fps;
        let chroma_path = self.chroma_bg_path.clone();
        let lang = self.lang;

        self.shared.stop_signal.store(false, Ordering::SeqCst);
        self.shared.streaming.store(true, Ordering::SeqCst);
        self.shared.set_error(None);
        self.shared.set_message(match lang {
            ClientLang::En => "Connecting stream...",
            ClientLang::Vi => "Đang kết nối luồng...",
        });

        let shared = self.shared.clone();
        let ctx = ctx.clone();

        let handle = thread::spawn(move || {
            let result = run_stream_worker(
                &host,
                port,
                token.as_deref(),
                use_h264,
                enable_vcam,
                backend,
                fps,
                chroma_path.as_deref(),
                &shared,
                &ctx,
            );
            if let Err(e) = result {
                let msg = if cfg!(target_os = "macos")
                    && (e.contains("os error 65") || e.contains("No route to host"))
                {
                    match lang {
                        ClientLang::En => format!(
                            "{e}\n\nmacOS blocked local network access. Open System Settings → Privacy & Security → Local Network and enable Open Droid Cam, then try again."
                        ),
                        ClientLang::Vi => format!(
                            "{e}\n\nmacOS đang chặn quyền Mạng nội bộ (Local Network). Vào System Settings → Privacy & Security → Local Network, bật Open Droid Cam rồi thử lại."
                        ),
                    }
                } else {
                    e
                };
                shared.set_error(Some(msg));
            }
            shared.streaming.store(false, Ordering::SeqCst);
            if let Ok(mut m) = shared.metrics.lock() {
                m.vcam_active = false;
                m.live_fps = 0.0;
            }
            ctx.request_repaint();
        });
        self.stream_thread = Some(handle);
    }

    fn stop_stream(&mut self) {
        self.shared.stop_signal.store(true, Ordering::SeqCst);
        if let Some(h) = self.stream_thread.take() {
            let _ = h.join();
        }
        self.shared.streaming.store(false, Ordering::SeqCst);
    }
}

#[allow(clippy::too_many_arguments)]
fn run_stream_worker(
    host: &str,
    port: u16,
    token: Option<&str>,
    use_h264: bool,
    enable_vcam: bool,
    backend: BackendChoice,
    fps: f64,
    chroma_path: Option<&std::path::Path>,
    shared: &SharedState,
    ctx: &egui::Context,
) -> Result<(), String> {
    if host == "127.0.0.1" && crate::detect_usb_device() {
        let _ = setup_adb_forward(port);
    }

    let agent = build_http_agent();
    let base_url = build_base_url(host, port);

    if let Ok(st) = fetch_status(&agent, &base_url, token) {
        if let Ok(mut g) = shared.status.lock() {
            *g = Some(st);
        }
        ctx.request_repaint();
    }

    let mut chroma_bg = match chroma_path {
        Some(p) => Some(ChromaBackground::load(p)?),
        None => None,
    };

    let mut vcam: Option<VirtualCamOutput> = None;
    let mut frames_sent: u64 = 0;
    let mut fps_counter: u64 = 0;
    let mut fps_timer = Instant::now();

    let mut handle_frame = |w: u32, h: u32, mut rgb: Vec<u8>| -> Result<(), String> {
        if let Some(bg) = chroma_bg.as_mut() {
            let bg_rgb = bg.rgb_for_size(w, h);
            apply_chroma_key(&mut rgb, bg_rgb);
        }

        let mut backend_name = "Preview Only".to_string();
        if enable_vcam {
            ensure_vcam(&mut vcam, w, h, fps, backend, ClientLang::En)?;
            if let Some(cam) = vcam.as_mut() {
                cam.send_rgb(&rgb)
                    .map_err(|e| format!("VirtualCam send error: {e}"))?;
            }
            backend_name = format!("{backend:?}");
        }

        frames_sent += 1;
        fps_counter += 1;
        let elapsed = fps_timer.elapsed().as_secs_f32();
        let live_fps = if elapsed >= 1.0 {
            let val = fps_counter as f32 / elapsed;
            fps_counter = 0;
            fps_timer = Instant::now();
            val
        } else {
            shared.metrics.lock().map(|m| m.live_fps).unwrap_or(0.0)
        };

        if let Ok(mut p) = shared.preview.lock() {
            *p = Some(PreviewFrame {
                width: w,
                height: h,
                rgb,
            });
        }
        if let Ok(mut m) = shared.metrics.lock() {
            m.frames_sent = frames_sent;
            m.live_fps = live_fps;
            m.width = w;
            m.height = h;
            m.vcam_active = enable_vcam;
            m.backend_name = backend_name;
        }
        ctx.request_repaint();
        Ok(())
    };

    if use_h264 {
        'h264_outer: while !shared.stop_signal.load(Ordering::SeqCst) {
            let st = fetch_status(&agent, &base_url, token)?;
            let width = if st.actual_width > 0 { st.actual_width } else { 1280 };
            let height = if st.actual_height > 0 { st.actual_height } else { 720 };
            let mut h264 = H264StreamReader::spawn(&base_url, token, width, height)?;
            let mut frame_buf = vec![0u8; (width * height * 3) as usize];
            shared.set_message(format!("H.264 {width}x{height}"));

            let mut got_any_frame = false;
            while !shared.stop_signal.load(Ordering::SeqCst) {
                if let Ok(guard) = shared.status.lock() {
                    if let Some(cur) = guard.as_ref() {
                        if cur.actual_width > 0
                            && cur.actual_height > 0
                            && (cur.actual_width != width || cur.actual_height != height)
                        {
                            drop(h264);
                            thread::sleep(Duration::from_millis(120));
                            continue 'h264_outer;
                        }
                    }
                }
                if let Err(e) = h264.stdout.read_exact(&mut frame_buf) {
                    if shared.stop_signal.load(Ordering::SeqCst) {
                        break 'h264_outer;
                    }
                    // If stream closed cleanly after delivering frames (e.g. orientation/res change), reconnect seamlessly
                    if got_any_frame && e.kind() == std::io::ErrorKind::UnexpectedEof {
                        drop(h264);
                        thread::sleep(Duration::from_millis(150));
                        continue 'h264_outer;
                    }
                    let detail = h264.stderr_summary();
                    return if detail.is_empty() {
                        Err(format!("H.264 stream ended: {e}"))
                    } else {
                        Err(format!("H.264 stream ended ({e}): {detail}"))
                    };
                }
                got_any_frame = true;
                handle_frame(width, height, frame_buf.clone())?;
            }
        }
    } else {
        let video_url = format!("{base_url}/video");
        let resp =
            crate::http_get_stream(&video_url, token, 10).map_err(|e| format!("HTTP error: {e}"))?;
        let mut reader = MjpegReader::new(resp.into_reader());
        shared.set_message("MJPEG Live");

        while !shared.stop_signal.load(Ordering::SeqCst) {
            let jpeg = match reader.next_frame() {
                Ok(Some(buf)) => buf,
                Ok(None) => break,
                Err(e) => {
                    if shared.stop_signal.load(Ordering::SeqCst) {
                        break;
                    }
                    return Err(format!("MJPEG stream error: {e}"));
                }
            };
            let (w, h, rgb) = decode_jpeg_rgb(&jpeg)?;
            handle_frame(w, h, rgb)?;
        }
    }

    Ok(())
}

impl eframe::App for OpenDroidCamApp {
    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        self.stop_stream();
    }

    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        let p = ThemePalette::for_mode(self.dark_mode);
        let pending_dev = self
            .pending_auto_connect
            .lock()
            .ok()
            .and_then(|mut g| g.take());
        if let Some(dev) = pending_dev {
            self.host = dev.host.clone();
            self.port_text = dev.port.to_string();
            self.show_qr_modal = false;
            self.poll_status_async(ctx);
            if !self.shared.streaming.load(Ordering::SeqCst) {
                if dev.auth_required && self.token.trim().is_empty() {
                    self.pin_modal_input.clear();
                    self.pin_modal_device = Some(dev);
                } else {
                    self.start_stream(ctx);
                }
            }
        }
        let is_streaming = self.shared.streaming.load(Ordering::SeqCst);
        let is_scanning = self.shared.scanning.load(Ordering::SeqCst);

        // Periodic status refresh when host is filled
        if !self.host.trim().is_empty()
            && self.last_status_poll.elapsed() >= Duration::from_millis(1800)
        {
            self.poll_status_async(ctx);
        }

        // Sync local sliders (and optionally PC FPS) when status updates
        let status_snapshot = self.shared.status.lock().ok().and_then(|g| g.clone());
        if let Some(st) = &status_snapshot {
            self.zoom_val = st.zoom;
            self.exposure_val = st.exposure;
            self.quality_val = st.quality.clamp(40, 95);
            self.bitrate_val = st.bitrate.clamp(2, 25);
            self.brightness_val = st.brightness.clamp(-0.5, 0.5);
            self.contrast_val = st.contrast.clamp(0.5, 1.8);
            if self.sync_vcam_fps && st.target_fps > 0 {
                self.target_vcam_fps = (st.target_fps as f64).clamp(15.0, 60.0);
            }
        }

        // Upload newest preview frame to GPU texture
        if let Ok(mut guard) = self.shared.preview.lock() {
            if let Some(frame) = guard.take() {
                let color_img = egui::ColorImage::from_rgb(
                    [frame.width as usize, frame.height as usize],
                    &frame.rgb,
                );
                match &mut self.preview_tex {
                    Some(tex) => tex.set(color_img, egui::TextureOptions::LINEAR),
                    None => {
                        self.preview_tex = Some(ctx.load_texture(
                            "preview",
                            color_img,
                            egui::TextureOptions::LINEAR,
                        ));
                    }
                }
            }
        }

        let metrics = self.shared.metrics.lock().map(|m| m.clone()).unwrap_or_default();
        let error_msg = self.shared.error.lock().ok().and_then(|e| e.clone());
        let info_msg = self.shared.message.lock().map(|m| m.clone()).unwrap_or_default();

        // Top Bar
        egui::TopBottomPanel::top("top_bar")
            .frame(
                egui::Frame::none()
                    .fill(p.panel_bg)
                    .stroke(egui::Stroke::new(1.0_f32, p.border))
                    .inner_margin(egui::Margin::symmetric(14.0, 9.0)),
            )
            .show(ctx, |ui| {
                ui.horizontal(|ui| {
                    // Brand title (clean, no subtitle badge or version)
                    ui.label(
                        egui::RichText::new("Open Droid Cam")
                            .size(16.0)
                            .strong()
                            .color(p.text),
                    );

                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        let lang_label = match self.lang {
                            ClientLang::En => "EN | VI",
                            ClientLang::Vi => "VI | EN",
                        };
                        if ui.button(lang_label).clicked() {
                            self.lang = match self.lang {
                                ClientLang::En => ClientLang::Vi,
                                ClientLang::Vi => ClientLang::En,
                            };
                        }

                        // Dark / Light mode toggle
                        let theme_label = if self.dark_mode {
                            self.t("Light", "Sáng")
                        } else {
                            self.t("Dark", "Tối")
                        };
                        if ui.button(theme_label).clicked() {
                            self.dark_mode = !self.dark_mode;
                            apply_theme(ctx, self.dark_mode);
                        }

                        if ui.button(self.t("Connect QR", "QR Kết nối")).clicked() {
                            self.show_qr_modal = !self.show_qr_modal;
                        }

                        let pending_update = self.update_info.lock().ok().and_then(|g| g.clone());
                        let is_checking = self.checking_update.load(Ordering::SeqCst);
                        let is_updating = self.updating.load(Ordering::SeqCst);
                        if let Some(up) = pending_update {
                            let btn = egui::Button::new(
                                egui::RichText::new(format!("Update {}", up.latest_version))
                                    .strong()
                                    .color(egui::Color32::WHITE),
                            )
                            .fill(egui::Color32::from_rgb(22, 163, 74))
                            .rounding(egui::Rounding::same(7.0));
                            if ui.add_enabled(!is_updating, btn).clicked() {
                                self.show_update_modal = true;
                            }
                        } else {
                            let lbl = if is_checking {
                                self.t("Checking...", "Đang kiểm...")
                            } else {
                                self.t("Check Update", "Kiểm tra cập nhật")
                            };
                            if ui.add_enabled(!is_checking, egui::Button::new(lbl)).clicked() {
                                self.show_update_modal = true;
                                self.trigger_update_check(ctx, false);
                            }
                        }

                        // Status Pill
                        let (badge_text, badge_color, badge_bg) = if is_streaming && metrics.vcam_active {
                            let label = if cfg!(target_os = "macos") {
                                "LIVE + FFplay"
                            } else {
                                "LIVE + VirtualCam"
                            };
                            (label, p.success, p.success_soft)
                        } else if is_streaming {
                            ("LIVE Preview", p.info, p.info_soft)
                        } else {
                            (self.t("Standby", "Chờ kết nối"), p.muted, p.input_bg)
                        };
                        egui::Frame::none()
                            .fill(badge_bg)
                            .stroke(egui::Stroke::new(1.0_f32, badge_color))
                            .rounding(egui::Rounding::same(99.0))
                            .inner_margin(egui::Margin::symmetric(10.0, 3.0))
                            .show(ui, |ui| {
                                ui.label(
                                    egui::RichText::new(format!("● {badge_text}"))
                                        .size(12.0)
                                        .strong()
                                        .color(badge_color),
                                );
                            });
                    });
                });
            });

        // Left Panel: Devices, Connection & Output with Pinned CTA Footer
        egui::SidePanel::left("left_panel")
            .resizable(true)
            .default_width(292.0)
            .min_width(260.0)
            .frame(
                egui::Frame::none()
                    .fill(p.panel_bg)
                    .stroke(egui::Stroke::new(1.0_f32, p.border))
                    .inner_margin(egui::Margin::same(10.0)),
            )
            .show(ctx, |ui| {
                // Pinned CTA Footer at bottom of left panel
                egui::TopBottomPanel::bottom("left_cta_footer")
                    .frame(
                        egui::Frame::none()
                            .fill(p.panel_bg)
                            .inner_margin(egui::Margin {
                                left: 0.0,
                                right: 0.0,
                                top: 8.0,
                                bottom: 0.0,
                            }),
                    )
                    .show_inside(ui, |ui| {
                        if !is_streaming {
                            let start_btn = egui::Button::new(
                                egui::RichText::new(self.t("▶ Start Stream", "▶ Bắt đầu phát"))
                                    .size(13.5)
                                    .strong()
                                    .color(egui::Color32::WHITE),
                            )
                            .fill(p.accent)
                            .rounding(egui::Rounding::same(9.0));
                            if ui.add_sized([ui.available_width(), 38.0], start_btn).clicked() {
                                self.start_stream(ctx);
                            }
                        } else {
                            let stop_btn = egui::Button::new(
                                egui::RichText::new(self.t("■ Stop Stream", "■ Dừng phát"))
                                    .size(13.5)
                                    .strong()
                                    .color(egui::Color32::WHITE),
                            )
                            .fill(egui::Color32::from_rgb(220, 38, 38))
                            .rounding(egui::Rounding::same(9.0));
                            if ui.add_sized([ui.available_width(), 38.0], stop_btn).clicked() {
                                self.stop_stream();
                            }
                        }

                        if let Some(err) = &error_msg {
                            ui.add_space(6.0);
                            egui::Frame::none()
                                .fill(p.danger_soft)
                                .stroke(egui::Stroke::new(1.0_f32, p.danger))
                                .rounding(egui::Rounding::same(7.0))
                                .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                                .show(ui, |ui| {
                                    ui.label(egui::RichText::new(err).small().color(p.danger));
                                    if cfg!(target_os = "macos")
                                        && (err.contains("os error 65")
                                            || err.contains("No route to host"))
                                    {
                                        ui.add_space(4.0);
                                        ui.horizontal_wrapped(|ui| {
                                            if ui
                                                .button(self.t(
                                                    "Open Local Network Settings",
                                                    "Mở cài đặt Mạng nội bộ",
                                                ))
                                                .clicked()
                                            {
                                                let _ = std::process::Command::new("open")
                                                    .arg("x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork")
                                                    .spawn();
                                            }
                                            if ui
                                                .button(self.t(
                                                    "Request Permission",
                                                    "Hiện hộp thoại quyền",
                                                ))
                                                .clicked()
                                            {
                                                trigger_macos_local_network_prompt();
                                            }
                                        });
                                    }
                                });
                        } else if !info_msg.is_empty() {
                            ui.add_space(6.0);
                            egui::Frame::none()
                                .fill(p.info_soft)
                                .stroke(egui::Stroke::new(1.0_f32, p.border))
                                .rounding(egui::Rounding::same(7.0))
                                .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                                .show(ui, |ui| {
                                    ui.label(egui::RichText::new(&info_msg).small().color(p.info));
                                });
                        }
                    });

                // Scrollable Cards above CTA
                egui::ScrollArea::vertical().show(ui, |ui| {
                    // Card 1: Discovered Devices
                    card_frame(p).show(ui, |ui| {
                        let devices = self.shared.devices.lock().map(|d| d.clone()).unwrap_or_default();
                        ui.horizontal(|ui| {
                            ui.label(
                                egui::RichText::new(self.t("DISCOVERED DEVICES", "THIẾT BỊ ĐANG PHÁT"))
                                    .size(11.0)
                                    .strong()
                                    .color(p.muted),
                            );
                            if !devices.is_empty() {
                                egui::Frame::none()
                                    .fill(p.info_soft)
                                    .rounding(egui::Rounding::same(99.0))
                                    .inner_margin(egui::Margin::symmetric(6.0, 1.0))
                                    .show(ui, |ui| {
                                        ui.label(
                                            egui::RichText::new(devices.len().to_string())
                                                .size(11.0)
                                                .strong()
                                                .color(p.info),
                                        );
                                    });
                            }
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                let btn_text = if is_scanning {
                                    self.t("Scanning...", "Đang quét...")
                                } else {
                                    self.t("Scan Devices", "Quét thiết bị")
                                };
                                if ui.add_enabled(!is_scanning, egui::Button::new(btn_text)).clicked() {
                                    self.trigger_scan(ctx);
                                }
                            });
                        });
                        ui.add_space(6.0);

                        if devices.is_empty() {
                            ui.label(
                                egui::RichText::new(if is_scanning {
                                    self.t("Searching USB & LAN...", "Đang dò USB & Wi-Fi...")
                                } else {
                                    self.t(
                                        "No devices found yet. Open the Android app to broadcast.",
                                        "Chưa thấy thiết bị. Hãy mở app trên điện thoại.",
                                    )
                                })
                                .small()
                                .color(p.muted),
                            );
                        } else {
                            let mut double_clicked_dev: Option<DiscoveredDevice> = None;
                            for (idx, dev) in devices.iter().enumerate() {
                                let selected = self.host == dev.host && self.parsed_port() == dev.port;
                                let card_fill = if selected { p.accent_soft } else { p.input_bg };
                                let card_stroke = if selected { p.accent } else { p.border };
                                let frame_resp = egui::Frame::none()
                                    .fill(card_fill)
                                    .stroke(egui::Stroke::new(1.0_f32, card_stroke))
                                    .rounding(egui::Rounding::same(8.0))
                                    .inner_margin(egui::Margin::symmetric(9.0, 7.0))
                                    .show(ui, |ui| {
                                        ui.set_width(ui.available_width());
                                        ui.horizontal(|ui| {
                                            let (kind, k_col, k_bg) = if dev.is_usb {
                                                ("USB", p.success, p.success_soft)
                                            } else {
                                                ("Wi-Fi", p.info, p.info_soft)
                                            };
                                            egui::Frame::none()
                                                .fill(k_bg)
                                                .rounding(egui::Rounding::same(4.0))
                                                .inner_margin(egui::Margin::symmetric(5.0, 1.0))
                                                .show(ui, |ui| {
                                                    ui.label(
                                                        egui::RichText::new(kind)
                                                            .size(10.5)
                                                            .strong()
                                                            .color(k_col),
                                                    );
                                                });
                                            let name = if dev.device_name.is_empty() {
                                                dev.host.as_str()
                                            } else {
                                                dev.device_name.as_str()
                                            };
                                            ui.label(egui::RichText::new(name).size(12.5).strong().color(p.text));
                                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                                if dev.auth_required {
                                                    ui.label(
                                                        egui::RichText::new("PIN")
                                                            .size(10.5)
                                                            .strong()
                                                            .color(p.accent_text),
                                                    );
                                                } else if dev.battery > 0 {
                                                    ui.label(
                                                        egui::RichText::new(format!("{}%", dev.battery))
                                                            .size(11.0)
                                                            .monospace()
                                                            .color(p.success),
                                                    );
                                                }
                                            });
                                        });
                                        ui.add_space(2.0);
                                        ui.horizontal(|ui| {
                                            ui.label(
                                                egui::RichText::new(format!("{}:{}", dev.host, dev.port))
                                                    .size(11.0)
                                                    .monospace()
                                                    .color(p.muted),
                                            );
                                            if !dev.resolution.is_empty() {
                                                ui.with_layout(
                                                    egui::Layout::right_to_left(egui::Align::Center),
                                                    |ui| {
                                                        ui.label(
                                                            egui::RichText::new(&dev.resolution)
                                                                .size(11.0)
                                                                .monospace()
                                                                .color(p.muted),
                                                        );
                                                    },
                                                );
                                            }
                                        });
                                    })
                                    .response;

                                let interact = ui.interact(
                                    frame_resp.rect,
                                    egui::Id::new(("dev_card", idx, &dev.host, dev.port)),
                                    egui::Sense::click(),
                                );
                                if interact.double_clicked() {
                                    double_clicked_dev = Some(dev.clone());
                                } else if interact.clicked() {
                                    self.host = dev.host.clone();
                                    self.port_text = dev.port.to_string();
                                    self.poll_status_async(ctx);
                                }
                                ui.add_space(4.0);
                            }

                            ui.label(
                                egui::RichText::new(self.t(
                                    "Tip: Double-click a device to connect",
                                    "Mẹo: Nháy đúp vào thiết bị để kết nối ngay",
                                ))
                                .size(10.5)
                                .color(p.muted),
                            );

                            if let Some(dev) = double_clicked_dev {
                                self.host = dev.host.clone();
                                self.port_text = dev.port.to_string();
                                if dev.auth_required && self.token.trim().is_empty() {
                                    self.pin_modal_input.clear();
                                    self.pin_modal_device = Some(dev);
                                } else {
                                    if is_streaming {
                                        self.stop_stream();
                                    }
                                    self.start_stream(ctx);
                                }
                            }
                        }
                    });

                    ui.add_space(8.0);

                    // Card 2: Connection
                    card_frame(p).show(ui, |ui| {
                        ui.label(
                            egui::RichText::new(self.t("CONNECTION", "KẾT NỐI"))
                                .size(11.0)
                                .strong()
                                .color(p.muted),
                        );
                        ui.add_space(6.0);

                        ui.horizontal(|ui| {
                            let total_w = ui.available_width();
                            let port_w = 68.0;
                            let host_w = (total_w - port_w - 8.0).max(110.0);
                            ui.vertical(|ui| {
                                ui.label(egui::RichText::new(self.t("Host / IP", "Địa chỉ IP")).size(11.0).color(p.muted));
                                ui.add_sized(
                                    [host_w, 26.0],
                                    egui::TextEdit::singleline(&mut self.host)
                                        .hint_text("192.168.1.50"),
                                );
                            });
                            ui.vertical(|ui| {
                                ui.label(egui::RichText::new(self.t("Port", "Cổng")).size(11.0).color(p.muted));
                                ui.add_sized(
                                    [port_w, 26.0],
                                    egui::TextEdit::singleline(&mut self.port_text),
                                );
                            });
                        });

                        ui.add_space(6.0);
                        ui.label(egui::RichText::new(self.t("PIN / Token", "Mã PIN / Token")).size(11.0).color(p.muted));
                        let pin_hint = self.t("Optional", "Nếu có").to_string();
                        ui.add_sized(
                            [ui.available_width(), 26.0],
                            egui::TextEdit::singleline(&mut self.token)
                                .password(true)
                                .hint_text(pin_hint),
                        );
                    });

                    ui.add_space(8.0);

                    // Card 3: Output & Format
                    card_frame(p).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(
                            egui::RichText::new(self.t("OUTPUT & FORMAT", "ĐẦU RA & ĐỊNH DẠNG"))
                                .size(11.0)
                                .strong()
                                .color(p.muted),
                        );
                        ui.add_space(6.0);

                        // Compact Protocol Segmented Switch: MJPEG | H.264
                        ui.horizontal(|ui| {
                            ui.label(egui::RichText::new(self.t("Codec:", "Định dạng:")).size(12.0).color(p.muted));
                            if ui.selectable_label(!self.use_h264, "MJPEG").clicked() {
                                self.use_h264 = false;
                            }
                            if ui.selectable_label(self.use_h264, "H.264").clicked() {
                                self.use_h264 = true;
                            }
                        });

                        ui.add_space(6.0);
                        let vcam_lbl = if cfg!(target_os = "macos") {
                            self.t("Open FFmpeg Window (ffplay)", "Mở cửa sổ FFmpeg (ffplay)")
                        } else {
                            self.t("Output to Virtual Webcam", "Xuất ra Virtual Webcam")
                        }
                        .to_string();
                        ui.checkbox(&mut self.enable_vcam, vcam_lbl);

                        ui.add_space(4.0);
                        ui.horizontal(|ui| {
                            ui.label(egui::RichText::new("Backend:").size(12.0).color(p.muted));
                            egui::ComboBox::from_id_salt("backend_combo")
                                .selected_text(format!("{:?}", self.backend))
                                .show_ui(ui, |ui| {
                                    ui.selectable_value(&mut self.backend, BackendChoice::Auto, "Auto");
                                    #[cfg(not(target_os = "macos"))]
                                    {
                                        ui.selectable_value(&mut self.backend, BackendChoice::Obs, "OBS");
                                        ui.selectable_value(&mut self.backend, BackendChoice::Mf, "MediaFoundation");
                                    }
                                    ui.selectable_value(&mut self.backend, BackendChoice::Ffplay, "FFplay (FFmpeg)");
                                });
                        });

                        ui.add_space(6.0);
                        ui.label(egui::RichText::new("PC FPS:").size(12.0).color(p.muted));
                        let fps_resp = ui.add(
                            egui::Slider::new(&mut self.target_vcam_fps, 15.0..=60.0)
                                .step_by(1.0)
                                .suffix(" FPS"),
                        );
                        if fps_resp.dragged() || fps_resp.changed() {
                            self.sync_vcam_fps = false;
                        }
                        let sync_lbl = self.t("Sync Mobile FPS", "Đồng bộ FPS Mobile").to_string();
                        if ui.checkbox(&mut self.sync_vcam_fps, sync_lbl).changed() && self.sync_vcam_fps {
                            if let Some(st) = status_snapshot.as_ref() {
                                if st.target_fps > 0 {
                                    self.target_vcam_fps = (st.target_fps as f64).clamp(15.0, 60.0);
                                }
                            }
                        }

                        ui.add_space(6.0);
                        ui.horizontal(|ui| {
                            if ui.button(self.t("PC Chroma BG...", "Chọn nền Chroma PC...")).clicked() {
                                if let Some(path) = rfd::FileDialog::new()
                                    .add_filter("Images", &["png", "jpg", "jpeg"])
                                    .pick_file()
                                {
                                    self.chroma_bg_path = Some(path);
                                }
                            }
                            if self.chroma_bg_path.is_some() && ui.button("✕").clicked() {
                                self.chroma_bg_path = None;
                            }
                        });
                    });
                });
            });

        // Right Panel: 3-Tab Camera Inspector
        egui::SidePanel::right("right_panel")
            .resizable(true)
            .default_width(305.0)
            .min_width(265.0)
            .frame(
                egui::Frame::none()
                    .fill(p.panel_bg)
                    .stroke(egui::Stroke::new(1.0_f32, p.border))
                    .inner_margin(egui::Margin::same(10.0)),
            )
            .show(ctx, |ui| {
                // Header + Reset button
                ui.horizontal(|ui| {
                    ui.label(
                        egui::RichText::new(self.t("CAMERA CONTROLS", "ĐIỀU KHIỂN CAMERA"))
                            .size(11.0)
                            .strong()
                            .color(p.muted),
                    );
                    if status_snapshot.is_some() {
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if ui.button(self.t("Reset", "Mặc định")).clicked() {
                                self.send_ctl_async(ctx, "reset", None);
                            }
                        });
                    }
                });

                let Some(st) = status_snapshot.as_ref() else {
                    ui.add_space(12.0);
                    card_frame(p).show(ui, |ui| {
                        ui.label(
                            egui::RichText::new(self.t(
                                "Select or connect to a phone to adjust camera parameters.",
                                "Chọn hoặc kết nối điện thoại để chỉnh thông số camera.",
                            ))
                            .small()
                            .color(p.muted),
                        );
                    });
                    return;
                };

                ui.add_space(4.0);
                ui.label(
                    egui::RichText::new(format!(
                        "{} • {} • {} FPS • {}%",
                        if st.device_name.is_empty() { "Phone" } else { &st.device_name },
                        st.resolution,
                        st.target_fps,
                        st.battery
                    ))
                    .size(11.5)
                    .monospace()
                    .color(p.success),
                );
                ui.add_space(8.0);

                // 3-Tab Segmented Bar
                ui.columns(3, |cols| {
                    if pill_button(&mut cols[0], self.t("Video", "Video"), self.inspector_tab == InspectorTab::Video, p, false).clicked() {
                        self.inspector_tab = InspectorTab::Video;
                    }
                    if pill_button(&mut cols[1], self.t("Optics", "Quang học"), self.inspector_tab == InspectorTab::Optics, p, false).clicked() {
                        self.inspector_tab = InspectorTab::Optics;
                    }
                    if pill_button(&mut cols[2], self.t("Effects", "Hiệu ứng"), self.inspector_tab == InspectorTab::Effects, p, false).clicked() {
                        self.inspector_tab = InspectorTab::Effects;
                    }
                });
                ui.add_space(8.0);

                egui::ScrollArea::vertical().show(ui, |ui| match self.inspector_tab {
                    InspectorTab::Video => {
                        card_frame(p).show(ui, |ui| {
                            ui.label(egui::RichText::new(self.t("Resolution", "Độ phân giải")).size(11.5).color(p.muted));
                            ui.add_space(4.0);
                            ui.horizontal_wrapped(|ui| {
                                for res in ["480p", "720p", "1080p", "4K"] {
                                    if pill_button(ui, res, st.resolution.eq_ignore_ascii_case(res), p, false).clicked() {
                                        self.send_ctl_async(ctx, "resolution", Some(res));
                                    }
                                }
                            });

                            ui.add_space(8.0);
                            ui.label(egui::RichText::new(self.t("Target FPS", "FPS mục tiêu")).size(11.5).color(p.muted));
                            ui.add_space(4.0);
                            ui.horizontal_wrapped(|ui| {
                                for f in [15u32, 24, 30, 60] {
                                    if pill_button(ui, &format!("{f}"), st.target_fps == f, p, false).clicked() {
                                        self.send_ctl_async(ctx, "fps", Some(&f.to_string()));
                                    }
                                }
                            });

                            ui.add_space(8.0);
                            ui.label(egui::RichText::new(self.t("Orientation", "Hướng xoay")).size(11.5).color(p.muted));
                            ui.add_space(4.0);
                            ui.horizontal_wrapped(|ui| {
                                for ori in ["Auto", "Portrait", "Landscape"] {
                                    if pill_button(ui, ori, st.orientation.eq_ignore_ascii_case(ori), p, false).clicked() {
                                        self.send_ctl_async(ctx, "orientation", Some(ori));
                                    }
                                }
                            });
                        });

                        ui.add_space(8.0);
                        card_frame(p).show(ui, |ui| {
                            ui.label(
                                egui::RichText::new(self.t("ENCODING QUALITY", "CHẤT LƯỢNG MÃ HÓA"))
                                    .size(11.0)
                                    .strong()
                                    .color(p.muted),
                            );
                            ui.add_space(6.0);

                            ui.label(egui::RichText::new(self.t("JPEG Quality", "Chất lượng JPEG")).size(12.0).color(p.text));
                            let q_resp = ui.add(egui::Slider::new(&mut self.quality_val, 40..=95).suffix("%"));
                            if q_resp.drag_stopped() || (q_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                self.send_ctl_async(ctx, "quality", Some(&self.quality_val.to_string()));
                            }

                            ui.add_space(6.0);
                            ui.label(egui::RichText::new("H.264 Bitrate").size(12.0).color(p.text));
                            let b_resp = ui.add(egui::Slider::new(&mut self.bitrate_val, 2..=25).suffix(" Mbps"));
                            if b_resp.drag_stopped() || (b_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                self.send_ctl_async(ctx, "bitrate", Some(&self.bitrate_val.to_string()));
                            }
                        });
                    }

                    InspectorTab::Optics => {
                        card_frame(p).show(ui, |ui| {
                            let max_z = st.max_zoom.max(1.1);
                            let min_z = st.min_zoom.min(1.0);
                            ui.label(egui::RichText::new("Zoom").size(12.0).color(p.text));
                            let z_resp = ui.add(
                                egui::Slider::new(&mut self.zoom_val, min_z..=max_z)
                                    .fixed_decimals(2)
                                    .suffix("×"),
                            );
                            if z_resp.drag_stopped() || (z_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                self.send_ctl_async(ctx, "zoom", Some(&format!("{:.2}", self.zoom_val)));
                            }

                            if st.max_exposure > st.min_exposure {
                                ui.add_space(6.0);
                                ui.label(egui::RichText::new(self.t("Exposure", "Phơi sáng")).size(12.0).color(p.text));
                                let e_resp = ui.add(egui::Slider::new(&mut self.exposure_val, st.min_exposure..=st.max_exposure));
                                if e_resp.drag_stopped() || (e_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                    self.send_ctl_async(ctx, "exposure", Some(&self.exposure_val.to_string()));
                                }
                            }

                            ui.add_space(6.0);
                            ui.label(egui::RichText::new(self.t("Brightness", "Độ sáng")).size(12.0).color(p.text));
                            let br_resp = ui.add(egui::Slider::new(&mut self.brightness_val, -0.5..=0.5).fixed_decimals(2));
                            if br_resp.drag_stopped() || (br_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                self.send_ctl_async(ctx, "brightness", Some(&format!("{:.2}", self.brightness_val)));
                            }

                            ui.add_space(6.0);
                            ui.label(egui::RichText::new(self.t("Contrast", "Tương phản")).size(12.0).color(p.text));
                            let c_resp = ui.add(egui::Slider::new(&mut self.contrast_val, 0.5..=1.8).fixed_decimals(2));
                            if c_resp.drag_stopped() || (c_resp.changed() && !ctx.input(|i| i.pointer.any_down())) {
                                self.send_ctl_async(ctx, "contrast", Some(&format!("{:.2}", self.contrast_val)));
                            }

                            ui.add_space(8.0);
                            ui.horizontal(|ui| {
                                ui.label(egui::RichText::new(self.t("White Balance:", "Cân bằng trắng:")).size(12.0).color(p.muted));
                                egui::ComboBox::from_id_salt("wb_combo")
                                    .selected_text(&st.wb)
                                    .show_ui(ui, |ui| {
                                        for wb in ["auto", "daylight", "cloudy", "tungsten", "fluorescent"] {
                                            if ui.selectable_label(st.wb.eq_ignore_ascii_case(wb), wb).clicked() {
                                                self.send_ctl_async(ctx, "wb", Some(wb));
                                            }
                                        }
                                    });
                            });
                        });

                        ui.add_space(8.0);
                        card_frame(p).show(ui, |ui| {
                            ui.label(
                                egui::RichText::new(self.t("LOCKS & STABILIZATION", "KHÓA & ỔN ĐỊNH"))
                                    .size(11.0)
                                    .strong()
                                    .color(p.muted),
                            );
                            ui.add_space(6.0);
                            ui.horizontal_wrapped(|ui| {
                                if pill_button(ui, "AE Lock", st.ae_lock, p, false).clicked() {
                                    self.send_ctl_async(ctx, "ae_lock", Some(if st.ae_lock { "0" } else { "1" }));
                                }
                                if pill_button(ui, "AWB Lock", st.awb_lock, p, false).clicked() {
                                    self.send_ctl_async(ctx, "awb_lock", Some(if st.awb_lock { "0" } else { "1" }));
                                }
                                if st.supports_stabilization
                                    && pill_button(ui, self.t("Stabilize", "Chống rung"), st.stabilization, p, false).clicked()
                                {
                                    self.send_ctl_async(ctx, "stabilization", Some(if st.stabilization { "0" } else { "1" }));
                                }
                                if pill_button(ui, self.t("Flip V", "Lật dọc"), st.mirror_v, p, false).clicked() {
                                    self.send_ctl_async(ctx, "mirror_v", Some(if st.mirror_v { "0" } else { "1" }));
                                }
                            });
                        });
                    }

                    InspectorTab::Effects => {
                        card_frame(p).show(ui, |ui| {
                            ui.label(
                                egui::RichText::new(self.t("AI VIRTUAL BACKGROUND", "NỀN ẢO AI (ĐIỆN THOẠI)"))
                                    .size(11.0)
                                    .strong()
                                    .color(p.muted),
                            );
                            ui.add_space(6.0);
                            ui.horizontal_wrapped(|ui| {
                                for bg in ["off", "blur", "green", "office", "studio", "sunset", "custom"] {
                                    if pill_button(ui, bg, st.bg_mode.eq_ignore_ascii_case(bg), p, false).clicked() {
                                        self.send_ctl_async(ctx, "bg", Some(bg));
                                    }
                                }
                            });
                            ui.add_space(6.0);
                            if ui.button(self.t("Upload Custom BG...", "Tải ảnh nền lên...")).clicked() {
                                if let Some(path) = rfd::FileDialog::new()
                                    .add_filter("Images", &["png", "jpg", "jpeg"])
                                    .pick_file()
                                {
                                    self.upload_custom_bg_async(ctx, path);
                                }
                            }
                        });

                        ui.add_space(8.0);
                        card_frame(p).show(ui, |ui| {
                            ui.label(
                                egui::RichText::new(self.t("AUDIO & DEVICE", "ÂM THANH & THIẾT BỊ"))
                                    .size(11.0)
                                    .strong()
                                    .color(p.muted),
                            );
                            ui.add_space(6.0);
                            ui.horizontal_wrapped(|ui| {
                                if pill_button(ui, self.t("Noise Supp", "Khử ồn"), st.noise_suppression, p, false).clicked() {
                                    self.send_ctl_async(ctx, "noise_suppression", Some(if st.noise_suppression { "0" } else { "1" }));
                                }
                                if pill_button(ui, "OLED Off", st.blackout, p, false).clicked() {
                                    self.send_ctl_async(ctx, "blackout", Some(if st.blackout { "0" } else { "1" }));
                                }
                                if pill_button(ui, "Mic", st.mic, p, false).clicked() {
                                    self.send_ctl_async(ctx, "mic", Some(if st.mic { "0" } else { "1" }));
                                }
                                if pill_button(ui, self.t("Privacy", "Tạm ẩn"), st.privacy_paused, p, true).clicked() {
                                    self.send_ctl_async(ctx, "privacy", Some(if st.privacy_paused { "0" } else { "1" }));
                                }
                            });
                        });
                    }
                });
            });

        // Center Panel: Live Video Stage + Bottom Quick-Dock
        egui::CentralPanel::default()
            .frame(
                egui::Frame::none()
                    .fill(p.canvas_bg)
                    .inner_margin(egui::Margin::same(12.0)),
            )
            .show(ctx, |ui| {
                // Bottom Studio Quick-Dock when phone status is available
                if let Some(st) = status_snapshot.as_ref() {
                    egui::TopBottomPanel::bottom("studio_quick_dock")
                        .frame(
                            egui::Frame::none()
                                .fill(p.canvas_bg)
                                .inner_margin(egui::Margin {
                                    left: 0.0,
                                    right: 0.0,
                                    top: 8.0,
                                    bottom: 0.0,
                                }),
                        )
                        .show_inside(ui, |ui| {
                            card_frame(p).show(ui, |ui| {
                                ui.horizontal_wrapped(|ui| {
                                    if pill_button(ui, self.t("Switch Cam", "Đổi Camera"), false, p, false).clicked() {
                                        self.send_ctl_async(ctx, "switch_camera", None);
                                    }
                                    if pill_button(ui, self.t("Mirror H", "Lật ngang"), st.mirror_h, p, false).clicked() {
                                        self.send_ctl_async(ctx, "mirror_h", Some(if st.mirror_h { "0" } else { "1" }));
                                    }
                                    if pill_button(ui, self.t("Flash", "Đèn flash"), st.torch, p, false).clicked() {
                                        self.send_ctl_async(ctx, "torch", Some(if st.torch { "0" } else { "1" }));
                                    }
                                    if pill_button(ui, "Mic", st.mic, p, false).clicked() {
                                        self.send_ctl_async(ctx, "mic", Some(if st.mic { "0" } else { "1" }));
                                    }
                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                        if pill_button(ui, self.t("Privacy Pause", "Tạm ẩn Camera"), st.privacy_paused, p, true).clicked() {
                                            self.send_ctl_async(ctx, "privacy", Some(if st.privacy_paused { "0" } else { "1" }));
                                        }
                                    });
                                });
                            });
                        });
                }

                // Telemetry header bar
                ui.horizontal(|ui| {
                    ui.label(
                        egui::RichText::new(self.t("LIVE PREVIEW", "XEM TRƯỚC TRỰC TIẾP"))
                            .size(11.5)
                            .strong()
                            .color(p.muted),
                    );
                    if metrics.width > 0 {
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            let backend_lbl = if metrics.backend_name.is_empty() {
                                "Ready"
                            } else {
                                &metrics.backend_name
                            };
                            let codec_lbl = if self.use_h264 { "H.264" } else { "MJPEG" };
                            for (txt, col) in [
                                (backend_lbl.to_string(), p.muted),
                                (codec_lbl.to_string(), p.info),
                                (format!("{:.1} FPS", metrics.live_fps), p.success),
                                (format!("{}×{}", metrics.width, metrics.height), p.text),
                            ] {
                                egui::Frame::none()
                                    .fill(p.card_bg)
                                    .stroke(egui::Stroke::new(1.0_f32, p.border))
                                    .rounding(egui::Rounding::same(6.0))
                                    .inner_margin(egui::Margin::symmetric(7.0, 2.0))
                                    .show(ui, |ui| {
                                        ui.label(egui::RichText::new(txt).size(11.0).monospace().color(col));
                                    });
                            }
                        });
                    }
                });
                ui.add_space(8.0);

                // Video Viewport Container
                let avail = ui.available_size();
                if let Some(tex) = &self.preview_tex {
                    egui::Frame::none()
                        .fill(egui::Color32::from_rgb(4, 6, 10))
                        .stroke(egui::Stroke::new(1.0_f32, p.border))
                        .rounding(egui::Rounding::same(12.0))
                        .show(ui, |ui| {
                            ui.set_min_size(avail);
                            let tex_size = tex.size_vec2();
                            let inner = ui.available_size();
                            let scale = (inner.x / tex_size.x).min(inner.y / tex_size.y).max(0.1);
                            let draw_size = tex_size * scale;
                            ui.centered_and_justified(|ui| {
                                ui.image((tex.id(), draw_size));
                            });
                        });
                } else {
                    egui::Frame::none()
                        .fill(p.panel_bg)
                        .stroke(egui::Stroke::new(1.0_f32, p.border))
                        .rounding(egui::Rounding::same(12.0))
                        .show(ui, |ui| {
                            ui.set_min_size(avail);
                            ui.vertical_centered(|ui| {
                                ui.add_space((avail.y * 0.14).max(16.0));
                                ui.label(
                                    egui::RichText::new(self.t(
                                        "Ready to connect your phone",
                                        "Sẵn sàng kết nối điện thoại",
                                    ))
                                    .size(16.0)
                                    .strong()
                                    .color(p.text),
                                );
                                ui.add_space(4.0);
                                ui.label(
                                    egui::RichText::new(self.t(
                                        "Double-click a device on the left or click ▶ Start Stream",
                                        "Nháy đúp thiết bị bên trái hoặc bấm ▶ Bắt đầu phát",
                                    ))
                                    .size(12.5)
                                    .color(p.muted),
                                );
                                ui.add_space(18.0);

                                if !is_streaming {
                                    self.poll_qr_beacon_async(ctx);
                                }

                                let box_w = if self.connect_qr_tex.is_some() { 500.0 } else { 250.0 };
                                ui.allocate_ui(egui::vec2(box_w, 250.0), |ui| {
                                    if let Some(conn_tex) = &self.connect_qr_tex {
                                        ui.columns(2, |cols| {
                                            card_frame(p).show(&mut cols[0], |ui| {
                                                ui.vertical_centered(|ui| {
                                                    ui.label(
                                                        egui::RichText::new(self.t("Quick Connect QR", "QR Kết nối nhanh"))
                                                            .strong()
                                                            .color(p.text),
                                                    );
                                                    ui.add_space(4.0);
                                                    ui.label(
                                                        egui::RichText::new(self.t(
                                                            "Scan in Android App (QR button)",
                                                            "Quét bằng nút QR trong app",
                                                        ))
                                                        .small()
                                                        .color(p.muted),
                                                    );
                                                    ui.add_space(8.0);
                                                    ui.image((conn_tex.id(), egui::vec2(140.0, 140.0)));
                                                    if let Some(u) = &self.connect_qr_url {
                                                        ui.add_space(6.0);
                                                        ui.label(egui::RichText::new(u).small().color(p.muted));
                                                    }
                                                });
                                            });

                                            card_frame(p).show(&mut cols[1], |ui| {
                                                ui.vertical_centered(|ui| {
                                                    ui.label(
                                                        egui::RichText::new(self.t("Install Mobile App", "Tải App Android"))
                                                            .strong()
                                                            .color(p.text),
                                                    );
                                                    ui.add_space(4.0);
                                                    ui.label(
                                                        egui::RichText::new(self.t(
                                                            "Scan to install from Google Play",
                                                            "Quét để tải trên Google Play",
                                                        ))
                                                        .small()
                                                        .color(p.muted),
                                                    );
                                                    ui.add_space(8.0);
                                                    if let Some(qr_tex) = &self.mobile_qr_tex {
                                                        ui.image((qr_tex.id(), egui::vec2(140.0, 140.0)));
                                                    }
                                                    ui.add_space(8.0);
                                                    ui.horizontal(|ui| {
                                                        if ui.button("Google Play").clicked() {
                                                            let _ = open_url(PLAY_STORE_URL);
                                                        }
                                                        if ui.button("GitHub APK").clicked() {
                                                            let _ = open_url(RELEASES_PAGE_URL);
                                                        }
                                                    });
                                                });
                                            });
                                        });
                                    } else {
                                        card_frame(p).show(ui, |ui| {
                                            ui.vertical_centered(|ui| {
                                                ui.label(
                                                    egui::RichText::new(self.t("Install Mobile App", "Tải App Android"))
                                                        .strong()
                                                        .color(p.text),
                                                );
                                                ui.add_space(4.0);
                                                if let Some(qr_tex) = &self.mobile_qr_tex {
                                                    ui.image((qr_tex.id(), egui::vec2(140.0, 140.0)));
                                                }
                                                ui.add_space(8.0);
                                                ui.horizontal(|ui| {
                                                    if ui.button("Google Play").clicked() {
                                                        let _ = open_url(PLAY_STORE_URL);
                                                    }
                                                    if ui.button("GitHub APK").clicked() {
                                                        let _ = open_url(RELEASES_PAGE_URL);
                                                    }
                                                });
                                            });
                                        });
                                    }
                                });
                            });
                        });
                }
            });

        // PIN Entry Modal (triggered when double-clicking a PIN-protected device)
        if let Some(dev) = self.pin_modal_device.clone() {
            let mut open = true;
            let mut submit = false;
            egui::Window::new(self.t("Enter Device PIN", "Nhập mã PIN thiết bị"))
                .open(&mut open)
                .collapsible(false)
                .resizable(false)
                .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                .show(ctx, |ui| {
                    ui.set_min_width(270.0);
                    let dev_name = if dev.device_name.is_empty() {
                        format!("{}:{}", dev.host, dev.port)
                    } else {
                        format!("{} ({}:{})", dev.device_name, dev.host, dev.port)
                    };
                    ui.label(egui::RichText::new(dev_name).strong().color(p.text));
                    ui.add_space(4.0);
                    ui.label(
                        egui::RichText::new(self.t(
                            "This phone requires a PIN to stream.",
                            "Điện thoại này đang bật mã PIN bảo vệ.",
                        ))
                        .small()
                        .color(p.muted),
                    );
                    ui.add_space(8.0);
                    let pin_placeholder = self.t("Enter PIN...", "Nhập mã PIN...").to_string();
                    let input_resp = ui.add_sized(
                        [ui.available_width(), 28.0],
                        egui::TextEdit::singleline(&mut self.pin_modal_input)
                            .password(true)
                            .hint_text(pin_placeholder),
                    );
                    input_resp.request_focus();
                    if input_resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)) {
                        submit = true;
                    }
                    ui.add_space(10.0);
                    ui.horizontal(|ui| {
                        let connect_btn = egui::Button::new(
                            egui::RichText::new(self.t("Connect", "Kết nối"))
                                .strong()
                                .color(egui::Color32::WHITE),
                        )
                        .fill(p.accent)
                        .rounding(egui::Rounding::same(7.0));
                        if ui.add_enabled(!self.pin_modal_input.trim().is_empty(), connect_btn).clicked() {
                            submit = true;
                        }
                        if ui.button(self.t("Cancel", "Hủy")).clicked() {
                            self.pin_modal_device = None;
                        }
                    });
                });

            if submit && !self.pin_modal_input.trim().is_empty() {
                self.host = dev.host;
                self.port_text = dev.port.to_string();
                self.token = self.pin_modal_input.trim().to_string();
                self.pin_modal_input.clear();
                self.pin_modal_device = None;
                if is_streaming {
                    self.stop_stream();
                }
                self.start_stream(ctx);
            } else if !open {
                self.pin_modal_device = None;
            }
        }

        if self.show_qr_modal {
            self.poll_qr_beacon_async(ctx);

            let mut open = self.show_qr_modal;
            let modal_w = if self.connect_qr_tex.is_some() { 480.0 } else { 240.0 };
            egui::Window::new(self.t("Quick Connect & Mobile App QR", "QR Kết nối nhanh & Tải App"))
                .open(&mut open)
                .collapsible(false)
                .resizable(false)
                .fixed_size([modal_w, 265.0])
                .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                .show(ctx, |ui| {
                    if let Some(conn_tex) = &self.connect_qr_tex {
                        ui.columns(2, |cols| {
                            cols[0].vertical_centered(|ui| {
                                ui.strong(self.t("Quick Connect", "Kết nối nhanh"));
                                ui.label(
                                    egui::RichText::new(self.t(
                                        "Scan in Android App",
                                        "Quét bằng app Android",
                                    ))
                                    .small()
                                    .color(p.muted),
                                );
                                ui.add_space(6.0);
                                ui.image((conn_tex.id(), egui::vec2(160.0, 160.0)));
                                if let Some(u) = &self.connect_qr_url {
                                    ui.add_space(4.0);
                                    ui.label(egui::RichText::new(u).small().color(p.muted));
                                }
                            });

                            cols[1].vertical_centered(|ui| {
                                ui.strong(self.t("Install Mobile App", "Tải App Android"));
                                ui.label(
                                    egui::RichText::new(self.t(
                                        "Scan with phone camera",
                                        "Quét bằng camera điện thoại",
                                    ))
                                    .small()
                                    .color(p.muted),
                                );
                                ui.add_space(6.0);
                                if let Some(qr_tex) = &self.mobile_qr_tex {
                                    ui.image((qr_tex.id(), egui::vec2(160.0, 160.0)));
                                }
                                ui.add_space(6.0);
                                ui.horizontal(|ui| {
                                    if ui.button("Google Play").clicked() {
                                        let _ = open_url(PLAY_STORE_URL);
                                    }
                                    if ui.button("GitHub APK").clicked() {
                                        let _ = open_url(RELEASES_PAGE_URL);
                                    }
                                });
                            });
                        });
                    } else {
                        ui.vertical_centered(|ui| {
                            ui.strong(self.t("Install Mobile App", "Tải App Android"));
                            ui.add_space(6.0);
                            if let Some(qr_tex) = &self.mobile_qr_tex {
                                ui.image((qr_tex.id(), egui::vec2(160.0, 160.0)));
                            }
                            ui.add_space(6.0);
                            ui.horizontal(|ui| {
                                if ui.button("Google Play").clicked() {
                                    let _ = open_url(PLAY_STORE_URL);
                                }
                                if ui.button("GitHub APK").clicked() {
                                    let _ = open_url(RELEASES_PAGE_URL);
                                }
                            });
                        });
                    }
                });
            self.show_qr_modal = open;
        }

        if self.show_update_modal {
            let mut open = self.show_update_modal;
            let mut close_clicked = false;
            let pending_update = self.update_info.lock().ok().and_then(|g| g.clone());
            let is_checking = self.checking_update.load(Ordering::SeqCst);
            let is_updating = self.updating.load(Ordering::SeqCst);
            let up_msg = self.update_status.lock().ok().and_then(|g| g.clone());

            egui::Window::new(self.t("Software Update", "Cập nhật phần mềm"))
                .open(&mut open)
                .collapsible(false)
                .resizable(false)
                .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                .show(ctx, |ui| {
                    ui.set_min_width(320.0);
                    ui.label(
                        egui::RichText::new(format!(
                            "{}: v{}",
                            self.t("Current version", "Phiên bản hiện tại"),
                            env!("CARGO_PKG_VERSION")
                        ))
                        .small()
                        .color(p.muted),
                    );
                    ui.add_space(8.0);

                    if is_checking {
                        ui.label(
                            egui::RichText::new(self.t("Checking GitHub Releases...", "Đang kiểm tra bản mới trên GitHub..."))
                                .color(p.info),
                        );
                    } else if let Some(msg) = up_msg {
                        ui.label(egui::RichText::new(msg).strong().color(p.text));
                    }

                    ui.add_space(12.0);
                    ui.horizontal(|ui| {
                        if let Some(up) = pending_update {
                            let dl_btn = egui::Button::new(
                                egui::RichText::new(if is_updating {
                                    self.t("Downloading...", "Đang tải...")
                                } else {
                                    self.t("Download & Install", "Tải & Cài đặt")
                                })
                                .strong()
                                .color(egui::Color32::WHITE),
                            )
                            .fill(egui::Color32::from_rgb(22, 163, 74));
                            if ui.add_enabled(!is_updating, dl_btn).clicked() {
                                self.trigger_install_update(ctx, up.clone());
                            }
                            if ui.button("GitHub").clicked() {
                                let _ = open_url(&up.release_url);
                            }
                        } else if !is_checking && ui.button(self.t("Check Again", "Kiểm tra lại")).clicked() {
                            self.trigger_update_check(ctx, false);
                        }

                        if ui.button(self.t("Close", "Đóng")).clicked() {
                            close_clicked = true;
                        }
                    });
                });
            self.show_update_modal = open && !close_clicked;
        }
    }
}
