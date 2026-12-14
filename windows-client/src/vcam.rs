use clap::ValueEnum;
use virtualcam::{BackendKind, Camera, PixelFormat, VirtualCamError};

#[derive(Debug, Clone, Copy, ValueEnum, PartialEq, Eq)]
pub enum BackendChoice {
    Auto,
    Obs,
    Mf,
}

pub struct VirtualCamOutput {
    camera: Camera,
    pub width: u32,
    pub height: u32,
}

impl VirtualCamOutput {
    pub fn open(width: u32, height: u32, fps: f64, backend: BackendChoice) -> Result<Self, VirtualCamError> {
        let camera = match backend {
            BackendChoice::Auto => {
                Camera::builder(width, height, fps)
                    .format(PixelFormat::RGB)
                    .build()
                    .or_else(|_| {
                        Camera::builder(width, height, fps)
                            .format(PixelFormat::RGB)
                            .backend(BackendKind::Obs)
                            .build()
                    })?
            }
            BackendChoice::Obs => Camera::builder(width, height, fps)
                .format(PixelFormat::RGB)
                .backend(BackendKind::Obs)
                .build()?,
            BackendChoice::Mf => Camera::builder(width, height, fps)
                .format(PixelFormat::RGB)
                .backend(BackendKind::MediaFoundation)
                .build()?,
        };

        Ok(Self {
            camera,
            width,
            height,
        })
    }

    pub fn send_rgb(&mut self, rgb: &[u8]) -> Result<(), VirtualCamError> {
        self.camera.send(rgb)
    }
}
