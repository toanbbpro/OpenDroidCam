use crate::{build_base_url, build_http_agent, detect_usb_device, http_get, setup_adb_forward, PhoneStatus};
use std::collections::HashSet;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpStream, UdpSocket};
use std::process::Command;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

#[derive(Debug, Clone)]
pub(crate) struct DiscoveredDevice {
    pub host: String,
    pub port: u16,
    pub is_usb: bool,
    pub auth_required: bool,
    pub resolution: String,
    pub battery: u32,
}

impl DiscoveredDevice {
    pub fn display_label(&self) -> String {
        let kind = if self.is_usb { "USB" } else { "Wi-Fi" };
        if self.auth_required {
            format!("[{kind}] {}:{} (PIN)", self.host, self.port)
        } else if self.resolution.is_empty() {
            format!("[{kind}] {}:{}", self.host, self.port)
        } else {
            format!(
                "[{kind}] {}:{} • {} • {}%",
                self.host, self.port, self.resolution, self.battery
            )
        }
    }
}

fn collect_local_ipv4_prefixes() -> Vec<[u8; 3]> {
    let mut prefixes = HashSet::new();

    // Primary outbound interface via UDP socket (no packets sent)
    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(SocketAddr::V4(local)) = sock.local_addr() {
                let octets = local.ip().octets();
                if !local.ip().is_loopback() && !local.ip().is_link_local() {
                    prefixes.insert([octets[0], octets[1], octets[2]]);
                }
            }
        }
    }

    // Parse ipconfig on Windows to discover additional LAN/Wi-Fi adapters
    #[cfg(target_os = "windows")]
    if let Ok(output) = Command::new("ipconfig").output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for prefix in parse_ipconfig_prefixes(&text) {
            prefixes.insert(prefix);
        }
    }

    // Parse ifconfig on macOS/Linux to discover additional LAN/Wi-Fi adapters
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    if let Ok(output) = Command::new("ifconfig").output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for prefix in parse_ifconfig_prefixes(&text) {
            prefixes.insert(prefix);
        }
    }

    prefixes.into_iter().collect()
}

#[cfg_attr(not(any(target_os = "macos", target_os = "linux")), allow(dead_code))]
pub(crate) fn parse_ifconfig_prefixes(text: &str) -> Vec<[u8; 3]> {
    let mut out = Vec::new();
    for line in text.lines() {
        let trimmed = line.trim();
        let rest = if let Some(r) = trimmed.strip_prefix("inet ") {
            r
        } else {
            continue;
        };
        let Some(candidate) = rest.split_whitespace().next() else {
            continue;
        };
        if let Ok(ip) = candidate.parse::<Ipv4Addr>() {
            let o = ip.octets();
            if !ip.is_loopback() && !ip.is_link_local() && o[0] != 0 {
                let prefix = [o[0], o[1], o[2]];
                if !out.contains(&prefix) {
                    out.push(prefix);
                }
            }
        }
    }
    out
}

#[cfg_attr(not(target_os = "windows"), allow(dead_code))]
pub(crate) fn parse_ipconfig_prefixes(text: &str) -> Vec<[u8; 3]> {
    let mut out = Vec::new();
    for line in text.lines() {
        let lower = line.to_ascii_lowercase();
        if !(lower.contains("ipv4") || lower.contains("ip address")) {
            continue;
        }
        if let Some((_, rhs)) = line.rsplit_once(':') {
            let candidate = rhs
                .trim()
                .trim_end_matches("(Preferred)")
                .trim();
            if let Ok(ip) = candidate.parse::<Ipv4Addr>() {
                let o = ip.octets();
                if !ip.is_loopback() && !ip.is_link_local() && o[0] != 0 {
                    let prefix = [o[0], o[1], o[2]];
                    if !out.contains(&prefix) {
                        out.push(prefix);
                    }
                }
            }
        }
    }
    out
}

fn probe_endpoint(host: &str, port: u16, is_usb: bool, token: Option<&str>) -> Option<DiscoveredDevice> {
    let ip: Ipv4Addr = host.parse().ok()?;
    let addr = SocketAddr::V4(SocketAddrV4::new(ip, port));
    if TcpStream::connect_timeout(&addr, Duration::from_millis(180)).is_err() {
        return None;
    }

    let agent = build_http_agent();
    let url = format!("{}/v1/status", build_base_url(host, port));
    match http_get(&agent, &url, token, 1) {
        Ok(resp) => {
            let body = resp.into_string().ok()?;
            let status: PhoneStatus = serde_json::from_str(&body).ok()?;
            if status.app != "OpenDroidCam" && !body.contains("OpenDroidCam") {
                return None;
            }
            Some(DiscoveredDevice {
                host: host.to_string(),
                port,
                is_usb,
                auth_required: false,
                resolution: status.resolution,
                battery: status.battery,
            })
        }
        Err(ureq::Error::Status(401, resp)) => {
            let realm = resp.header("WWW-Authenticate").unwrap_or_default();
            if realm.contains("OpenDroidCam") {
                Some(DiscoveredDevice {
                    host: host.to_string(),
                    port,
                    is_usb,
                    auth_required: true,
                    resolution: String::new(),
                    battery: 0,
                })
            } else {
                None
            }
        }
        Err(_) => None,
    }
}

pub(crate) fn discover_devices(port: u16, token: Option<&str>) -> Vec<DiscoveredDevice> {
    let found = Arc::new(Mutex::new(Vec::<DiscoveredDevice>::new()));

    // 1. Check USB (ADB) first
    if detect_usb_device() {
        let _ = setup_adb_forward(port);
    }
    if let Some(usb_dev) = probe_endpoint("127.0.0.1", port, true, token) {
        if let Ok(mut guard) = found.lock() {
            guard.push(usb_dev);
        }
    }

    // 2. Scan local /24 IPv4 subnets in parallel
    let prefixes = collect_local_ipv4_prefixes();
    let mut targets = Vec::new();
    for p in prefixes {
        for last in 1..=254u8 {
            targets.push(format!("{}.{}.{}.{}", p[0], p[1], p[2], last));
        }
    }

    if !targets.is_empty() {
        let queue = Arc::new(Mutex::new(targets));
        let token_owned = token.map(|s| s.to_string());
        let worker_count = 64;
        let mut handles = Vec::with_capacity(worker_count);

        for _ in 0..worker_count {
            let q = Arc::clone(&queue);
            let out = Arc::clone(&found);
            let tok = token_owned.clone();
            handles.push(thread::spawn(move || loop {
                let next_host = {
                    let mut guard = match q.lock() {
                        Ok(g) => g,
                        Err(_) => break,
                    };
                    guard.pop()
                };
                let Some(host) = next_host else { break };
                if let Some(dev) = probe_endpoint(&host, port, false, tok.as_deref()) {
                    if let Ok(mut guard) = out.lock() {
                        guard.push(dev);
                    }
                }
            }));
        }

        for h in handles {
            let _ = h.join();
        }
    }

    let mut list = found.lock().map(|g| g.clone()).unwrap_or_default();
    list.sort_by(|a, b| b.is_usb.cmp(&a.is_usb).then_with(|| a.host.cmp(&b.host)));
    list
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_ipconfig_ipv4_prefixes() {
        let sample = r#"
Wireless LAN adapter Wi-Fi:
   IPv4 Address. . . . . . . . . . . : 192.168.1.42(Preferred)
   Subnet Mask . . . . . . . . . . . : 255.255.255.0
Ethernet adapter vEthernet (WSL):
   IPv4 Address. . . . . . . . . . . : 172.25.160.1(Preferred)
Loopback:
   IPv4 Address. . . . . . . . . . . : 127.0.0.1
"#;
        let prefixes = parse_ipconfig_prefixes(sample);
        assert_eq!(prefixes, vec![[192, 168, 1], [172, 25, 160]]);
    }

    #[test]
    fn parses_ifconfig_ipv4_prefixes() {
        let sample = r#"
lo0: flags=8049<UP,LOOPBACK,RUNNING,MULTICAST> mtu 16384
	inet 127.0.0.1 netmask 0xff000000
en0: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
	inet 192.168.1.42 netmask 0xffffff00 broadcast 192.168.1.255
	inet6 fe80::1%en0 prefixlen 64 scopeid 0x6
bridge100: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
	inet 192.168.64.1 netmask 0xffffff00 broadcast 192.168.64.255
"#;
        let prefixes = parse_ifconfig_prefixes(sample);
        assert_eq!(prefixes, vec![[192, 168, 1], [192, 168, 64]]);
    }
}
