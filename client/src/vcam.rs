use clap::ValueEnum;
use std::io::Write;
use std::process::{Child, ChildStdin, Command, Stdio};

#[derive(Debug, Clone, Copy, ValueEnum, PartialEq, Eq)]
pub enum BackendChoice {
    Auto,
    Obs,
    Mf,
    Ffplay,
}

#[cfg(not(target_os = "macos"))]
use virtualcam::{BackendKind, Camera};

pub struct VirtualCamOutput {
    inner: OutputInner,
    pub width: u32,
    pub height: u32,
}

enum OutputInner {
    #[cfg(not(target_os = "macos"))]
    VirtualCam(Camera),
    Ffplay {
        child: Child,
        stdin: ChildStdin,
    },
}

impl Drop for OutputInner {
    fn drop(&mut self) {
        if let OutputInner::Ffplay { child, .. } = self {
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

impl VirtualCamOutput {
    pub fn open(width: u32, height: u32, fps: f64, backend: BackendChoice) -> Result<Self, String> {
        let inner = match backend {
            #[cfg(target_os = "macos")]
            BackendChoice::Auto | BackendChoice::Ffplay => open_ffplay(width, height, fps)?,
            #[cfg(target_os = "macos")]
            BackendChoice::Obs | BackendChoice::Mf => {
                return Err(
                    "Windows virtual camera backends are not supported on macOS. Use --backend auto or --backend ffplay."
                        .to_string(),
                );
            }
            #[cfg(not(target_os = "macos"))]
            BackendChoice::Ffplay => open_ffplay(width, height, fps)?,
            #[cfg(not(target_os = "macos"))]
            BackendChoice::Auto => {
                let camera = Camera::builder(width, height, fps)
                    .format(virtualcam::PixelFormat::RGB)
                    .build()
                    .or_else(|_| {
                        Camera::builder(width, height, fps)
                            .format(virtualcam::PixelFormat::RGB)
                            .backend(BackendKind::Obs)
                            .build()
                    })
                    .map_err(|e| e.to_string())?;
                OutputInner::VirtualCam(camera)
            }
            #[cfg(not(target_os = "macos"))]
            BackendChoice::Obs => {
                let camera = Camera::builder(width, height, fps)
                    .format(virtualcam::PixelFormat::RGB)
                    .backend(BackendKind::Obs)
                    .build()
                    .map_err(|e| e.to_string())?;
                OutputInner::VirtualCam(camera)
            }
            #[cfg(not(target_os = "macos"))]
            BackendChoice::Mf => {
                let camera = Camera::builder(width, height, fps)
                    .format(virtualcam::PixelFormat::RGB)
                    .backend(BackendKind::MediaFoundation)
                    .build()
                    .map_err(|e| e.to_string())?;
                OutputInner::VirtualCam(camera)
            }
        };

        Ok(Self {
            inner,
            width,
            height,
        })
    }

    pub fn send_rgb(&mut self, rgb: &[u8]) -> Result<(), String> {
        match &mut self.inner {
            #[cfg(not(target_os = "macos"))]
            OutputInner::VirtualCam(camera) => camera.send(rgb).map_err(|e| e.to_string()),
            OutputInner::Ffplay { stdin, .. } => stdin
                .write_all(rgb)
                .map_err(|e| format!("ffplay write error: {e}")),
        }
    }
}

fn open_ffplay(width: u32, height: u32, fps: f64) -> Result<OutputInner, String> {
    let size = format!("{width}x{height}");
    let rate = format!("{fps}");
    let mut child = Command::new(crate::resolve_bundled_tool("ffplay"))
        .args([
            "-f",
            "rawvideo",
            "-pixel_format",
            "rgb24",
            "-video_size",
            &size,
            "-framerate",
            &rate,
            "-window_title",
            "OpenDroidCam",
            "-fflags",
            "nobuffer",
            "-flags",
            "low_delay",
            "-framedrop",
            "-i",
            "pipe:0",
        ])
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| {
            format!("Failed to spawn ffplay (install with `brew install ffmpeg` on macOS): {e}")
        })?;
    let stdin = child
        .stdin
        .take()
        .ok_or_else(|| "Missing ffplay stdin".to_string())?;
    Ok(OutputInner::Ffplay { child, stdin })
}
