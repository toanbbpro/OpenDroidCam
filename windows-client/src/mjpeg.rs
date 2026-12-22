use std::io::{self, BufRead, Read};

const MAX_HEADER_LINE_BYTES: usize = 4096;
const MAX_HEADER_LINES: usize = 32;
const MAX_FRAME_BYTES: usize = 32 * 1024 * 1024;

/// Reads individual JPEG frames from an HTTP `multipart/x-mixed-replace` MJPEG stream.
pub struct MjpegReader<R: Read> {
    reader: io::BufReader<R>,
    line_buf: Vec<u8>,
}

impl<R: Read> MjpegReader<R> {
    pub fn new(inner: R) -> Self {
        Self {
            reader: io::BufReader::with_capacity(64 * 1024, inner),
            line_buf: Vec::with_capacity(128),
        }
    }

    fn read_bounded_line(&mut self, max_len: usize) -> io::Result<Option<String>> {
        self.line_buf.clear();
        loop {
            let available = self.reader.fill_buf()?;
            if available.is_empty() {
                if self.line_buf.is_empty() {
                    return Ok(None);
                }
                break;
            }
            if let Some(pos) = available.iter().position(|&b| b == b'\n') {
                let to_take = pos + 1;
                if self.line_buf.len() + to_take > max_len {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "MJPEG header line exceeds limit",
                    ));
                }
                self.line_buf.extend_from_slice(&available[..to_take]);
                self.reader.consume(to_take);
                break;
            }
            let chunk_len = available.len();
            if self.line_buf.len() + chunk_len > max_len {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    "MJPEG header line exceeds limit",
                ));
            }
            self.line_buf.extend_from_slice(available);
            self.reader.consume(chunk_len);
        }

        let s = String::from_utf8_lossy(&self.line_buf).into_owned();
        Ok(Some(s))
    }

    pub fn next_frame(&mut self) -> io::Result<Option<Vec<u8>>> {
        let mut content_length: Option<usize> = None;
        let mut header_count: usize = 0;

        // Read multipart headers until blank line
        loop {
            let Some(line) = self.read_bounded_line(MAX_HEADER_LINE_BYTES)? else {
                return Ok(None);
            };
            let trimmed = line.trim();
            if trimmed.is_empty() {
                if content_length.is_some() {
                    break;
                }
                continue;
            }
            header_count += 1;
            if header_count > MAX_HEADER_LINES {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    "too many MJPEG header lines",
                ));
            }
            if let Some((name, val)) = trimmed.split_once(':') {
                if name.trim().eq_ignore_ascii_case("Content-Length") {
                    content_length = val.trim().parse::<usize>().ok();
                }
            }
        }

        if let Some(len) = content_length {
            if len == 0 || len > MAX_FRAME_BYTES {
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

    #[test]
    fn rejects_oversized_header_line() {
        let huge = vec![b'A'; 5000];
        let mut reader = MjpegReader::new(Cursor::new(huge));
        assert!(reader.next_frame().is_err());
    }
}
