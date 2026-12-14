use image::imageops::FilterType;
use image::DynamicImage;
use std::path::Path;

pub struct ChromaBackground {
    raw: DynamicImage,
    cached_width: u32,
    cached_height: u32,
    cached_rgb: Vec<u8>,
}

impl ChromaBackground {
    pub fn load(path: &Path) -> Result<Self, String> {
        let raw = image::open(path)
            .map_err(|e| format!("Failed to open chroma background {}: {e}", path.display()))?;
        Ok(Self {
            raw,
            cached_width: 0,
            cached_height: 0,
            cached_rgb: Vec::new(),
        })
    }

    pub fn rgb_for_size(&mut self, width: u32, height: u32) -> &[u8] {
        if self.cached_width != width || self.cached_height != height {
            let resized = self.raw.resize_to_fill(width, height, FilterType::Triangle);
            self.cached_rgb = resized.to_rgb8().into_raw();
            self.cached_width = width;
            self.cached_height = height;
        }
        &self.cached_rgb
    }
}

/// Replaces chroma-key green pixels in `frame_rgb` with `bg_rgb` with smooth edge spill suppression.
pub fn apply_chroma_key(frame_rgb: &mut [u8], bg_rgb: &[u8]) {
    let len = frame_rgb.len().min(bg_rgb.len());
    let pixel_bytes = len - (len % 3);

    for i in (0..pixel_bytes).step_by(3) {
        let r = frame_rgb[i] as i32;
        let g = frame_rgb[i + 1] as i32;
        let b = frame_rgb[i + 2] as i32;

        let max_rb = r.max(b);
        let green_excess = g - max_rb;

        if g > 90 && green_excess > 25 {
            // Smooth ramp: 25..75 maps to fg alpha 1.0..0.0
            let bg_weight = ((green_excess - 25) as f32 / 50.0).clamp(0.0, 1.0);
            let fg_weight = 1.0 - bg_weight;

            // Despill green on transition edge pixels
            let despilled_g = g.min(max_rb + 10);

            let br = bg_rgb[i] as f32;
            let bg = bg_rgb[i + 1] as f32;
            let bb = bg_rgb[i + 2] as f32;

            frame_rgb[i] = ((r as f32) * fg_weight + br * bg_weight).round() as u8;
            frame_rgb[i + 1] = ((despilled_g as f32) * fg_weight + bg * bg_weight).round() as u8;
            frame_rgb[i + 2] = ((b as f32) * fg_weight + bb * bg_weight).round() as u8;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::apply_chroma_key;

    #[test]
    fn replaces_green_and_preserves_non_green_pixels() {
        // Pixel 0: pure green screen; Pixel 1: skin/warm tone; Pixel 2: transition green
        let mut frame = vec![
            0, 180, 60,
            210, 160, 140,
            60, 110, 60,
        ];
        let bg = vec![
            10, 20, 30,
            10, 20, 30,
            100, 100, 100,
        ];

        apply_chroma_key(&mut frame, &bg);

        assert_eq!(&frame[0..3], &[10, 20, 30]);
        assert_eq!(&frame[3..6], &[210, 160, 140]);
        // Transition pixel should be partially blended toward bg
        assert!(frame[6] > 60 && frame[6] < 100);
    }
}
