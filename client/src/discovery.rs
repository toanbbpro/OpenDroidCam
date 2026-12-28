use crate::{
    build_base_url, build_http_agent, detect_usb_device, hidden_command, http_get,
    setup_adb_forward, PhoneStatus,
};
use serde::Deserialize;
use std::collections::{HashMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpStream, UdpSocket};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const BEACON_PORT: u16 = 4748;

#[cfg(target_os = "macos")]
pub(crate) fn trigger_macos_local_network_prompt() {
    use std::ffi::{c_char, c_void};

    #[link(name = "Network", kind = "framework")]
    extern "C" {
        fn nw_browse_descriptor_create_bonjour_service(
            type_: *const c_char,
            domain: *const c_char,
        ) -> *mut c_void;
        fn nw_parameters_create() -> *mut c_void;
        fn nw_browser_create(descriptor: *mut c_void, parameters: *mut c_void) -> *mut c_void;
        fn nw_browser_set_queue(browser: *mut c_void, queue: *mut c_void);
        fn nw_browser_start(browser: *mut c_void);
        fn nw_browser_cancel(browser: *mut c_void);
        fn nw_release(object: *mut c_void);
    }

    extern "C" {
        fn dispatch_get_global_queue(identifier: isize, flags: usize) -> *mut c_void;
    }

    thread::spawn(|| unsafe {
        let service_type = b"_opendroidcam._udp\0";
        let desc = nw_browse_descriptor_create_bonjour_service(
            service_type.as_ptr() as *const c_char,
            std::ptr::null(),
        );
        if desc.is_null() {
            return;
        }
        let params = nw_parameters_create();
        if params.is_null() {
            nw_release(desc);
            return;
        }
        let browser = nw_browser_create(desc, params);
        if !browser.is_null() {
            let queue = dispatch_get_global_queue(0, 0);
            if !queue.is_null() {
                nw_browser_set_queue(browser, queue);
                nw_browser_start(browser);
                thread::sleep(Duration::from_secs(3));
                nw_browser_cancel(browser);
            }
            nw_release(browser);
        }
        nw_release(params);
        nw_release(desc);
    });
}

#[cfg(not(target_os = "macos"))]
pub(crate) fn trigger_macos_local_network_prompt() {}

#[derive(Debug, Clone)]
pub(crate) struct DiscoveredDevice {
    pub host: String,
    pub port: u16,
    pub is_usb: bool,
    pub auth_required: bool,
    pub device_name: String,
    pub resolution: String,
    pub battery: u32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct UdpBeacon {
    #[serde(default)]
    app: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    ip: String,
    #[serde(default = "default_port")]
    port: u16,
    #[serde(default)]
    auth_enabled: bool,
    #[serde(default)]
    resolution: String,
    #[serde(default)]
    battery: u32,
}

fn default_port() -> u16 {
    4747
}

pub(crate) fn parse_udp_beacon(json_str: &str, sender_ip: Option<String>) -> Option<DiscoveredDevice> {
    let beacon: UdpBeacon = serde_json::from_str(json_str).ok()?;
    if beacon.app != "OpenDroidCam" {
        return None;
    }
    let host = if !beacon.ip.trim().is_empty() && beacon.ip != "0.0.0.0" {
        beacon.ip.trim().to_string()
    } else {
        sender_ip?
    };
    Some(DiscoveredDevice {
        host,
        port: beacon.port,
        is_usb: false,
        auth_required: beacon.auth_enabled,
        device_name: beacon.name,
        resolution: beacon.resolution,
        battery: beacon.battery,
    })
}

pub(crate) fn get_primary_lan_ip() -> Option<String> {
    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(SocketAddr::V4(local)) = sock.local_addr() {
                if !local.ip().is_loopback() && !local.ip().is_link_local() {
                    return Some(local.ip().to_string());
                }
            }
        }
    }
    None
}

pub(crate) fn listen_udp_beacons(listen_ms: u64) -> Vec<DiscoveredDevice> {
    let mut found = Vec::new();
    let Ok(socket) = UdpSocket::bind(("0.0.0.0", BEACON_PORT)) else {
        return found;
    };
    let _ = socket.set_read_timeout(Some(Duration::from_millis(180)));
    let deadline = Instant::now() + Duration::from_millis(listen_ms);
    let mut buf = [0u8; 2048];

    while Instant::now() < deadline {
        match socket.recv_from(&mut buf) {
            Ok((len, src)) => {
                if let Ok(text) = std::str::from_utf8(&buf[..len]) {
                    let sender_ip = match src {
                        SocketAddr::V4(v4) => Some(v4.ip().to_string()),
                        _ => None,
                    };
                    if let Some(dev) = parse_udp_beacon(text, sender_ip) {
                        found.push(dev);
                    }
                }
            }
            Err(_) => continue,
        }
    }
    found
}

fn collect_local_ipv4_prefixes() -> Vec<[u8; 3]> {
    let mut prefixes = HashSet::new();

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
    if let Ok(output) = hidden_command("ipconfig").output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for prefix in parse_ipconfig_prefixes(&text) {
            prefixes.insert(prefix);
        }
    }

    // Parse ifconfig on macOS/Linux to discover additional LAN/Wi-Fi adapters
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    if let Ok(output) = hidden_command("ifconfig").output() {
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
                device_name: status.device_name,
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
                    device_name: String::new(),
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

    // 1. Listen for UDP broadcast beacons on port 4748 in parallel
    let udp_handle = thread::spawn(|| listen_udp_beacons(900));

    // 2. Check USB (ADB)
    if detect_usb_device() {
        let _ = setup_adb_forward(port);
    }
    if let Some(usb_dev) = probe_endpoint("127.0.0.1", port, true, token) {
        if let Ok(mut guard) = found.lock() {
            guard.push(usb_dev);
        }
    }

    // 3. Scan local /24 IPv4 subnets in parallel as fallback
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

    // Merge UDP + TCP results, keeping richest metadata per (host, port)
    let mut merged: HashMap<(String, u16), DiscoveredDevice> = HashMap::new();
    if let Ok(guard) = found.lock() {
        for dev in guard.iter() {
            merged.insert((dev.host.clone(), dev.port), dev.clone());
        }
    }
    if let Ok(udp_list) = udp_handle.join() {
        for dev in udp_list {
            merged
                .entry((dev.host.clone(), dev.port))
                .and_modify(|existing| {
                    if existing.device_name.is_empty() && !dev.device_name.is_empty() {
                        existing.device_name = dev.device_name.clone();
                    }
                    if existing.resolution.is_empty() && !dev.resolution.is_empty() {
                        existing.resolution = dev.resolution.clone();
                        existing.battery = dev.battery;
                    }
                })
                .or_insert(dev);
        }
    }

    let mut list: Vec<DiscoveredDevice> = merged.into_values().collect();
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

    #[test]
    fn parses_udp_beacon_json() {
        let json = r#"{"app":"OpenDroidCam","name":"Pixel 8","ip":"192.168.1.50","port":4747,"authEnabled":false,"resolution":"1080p","fps":30,"battery":88}"#;
        let dev = parse_udp_beacon(json, None).expect("valid beacon");
        assert_eq!(dev.host, "192.168.1.50");
        assert_eq!(dev.device_name, "Pixel 8");
        assert_eq!(dev.resolution, "1080p");
        assert_eq!(dev.battery, 88);
    }
}
