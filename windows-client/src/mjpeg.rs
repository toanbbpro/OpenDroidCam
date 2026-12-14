use std::io::{self, BufRead, Read};

/// Reads individual JPEG frames from an HTTP `multipart/x-mixed-replace` MJPEG stream.
pub struct MjpegReader<R: Read> {
    reader: io::BufReader<R>,
    line_buf: String,
}

impl<R: Read> MjpegReader<R> {
    pub fn new(inner: R) -> Self {
        Self {
            reader: io::BufReader::with_capacity(64 * 1024, inner),
            line_buf: String::with_capacity(128),
        }
    }

    pub fn next_frame(&mut self) -> io::Result<Option<Vec<u8>>> {
        let mut content_length: Option<usize> = None;

        // Read multipart headers until blank line
        loop {
            self.line_buf.clear();
            let n = self.reader.read_line(&mut self.line_buf)?;
            if n == 0 {
                return Ok(None);
            }
            let trimmed = self.line_buf.trim();
            if trimmed.is_empty() {
                if content_length.is_some() {
                    break;
                }
                continue;
            }
            if let Some(rest) = trimmed.strip_prefix("Content-Length:") {
                content_length = rest.trim().parse::<usize>().ok();
            } else if let Some(rest) = trimmed.strip_prefix("content-length:") {
                content_length = rest.trim().parse::<usize>().ok();
            }
        }

        if let Some(len) = content_length {
            if len == 0 || len > 32 * 1024 * 1024 {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    format!("invalid MJPEG frame length: {len}"),
                ));
            }
            let mut buf = vec![0u8; len];
            self.reader.read_exact(&mut buf)?;
            return Ok(Some(buf));
        }

        Ok(None)
    }
}

#[cfg(test)]
mod tests {
    use super::MjpegReader;
    use std::io::Cursor;

    #[test]
    fn parses_multiple_multipart_frames() {
        let f1 = vec![0xFF, 0xD8, 0x01, 0x02, 0xFF, 0xD9];
        let f2 = vec![0xFF, 0xD8, 0xAA, 0xBB, 0xCC, 0xFF, 0xD9];

        let mut payload = Vec::new();
        payload.extend_from_slice(
            format!(
                "--opendroidcamframe\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
                f1.len()
            )
            .as_bytes(),
        );
        payload.extend_from_slice(&f1);
        payload.extend_from_slice(b"\r\n");
        payload.extend_from_slice(
            format!(
                "--opendroidcamframe\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
                f2.len()
            )
            .as_bytes(),
        );
        payload.extend_from_slice(&f2);
        payload.extend_from_slice(b"\r\n");

        let mut reader = MjpegReader::new(Cursor::new(payload));
        assert_eq!(reader.next_frame().unwrap(), Some(f1));
        assert_eq!(reader.next_frame().unwrap(), Some(f2));
        assert_eq!(reader.next_frame().unwrap(), None);
    }
}
