use serde::Deserialize;
use std::fs::File;
use std::io;
use std::path::Path;
#[cfg(not(target_os = "windows"))]
use std::process::Command;
use std::time::Duration;

const RELEASES_API: &str = "https://api.github.com/repos/toanbbpro/OpenDroidCam/releases/latest";

#[derive(Debug, Clone)]
pub(crate) struct UpdateInfo {
    pub latest_version: String,
    pub download_url: String,
    pub release_url: String,
    pub asset_name: String,
}

#[derive(Debug, Deserialize)]
struct GithubRelease {
    tag_name: String,
    html_url: String,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[derive(Debug, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
}

pub(crate) fn parse_semver(version: &str) -> Option<(u64, u64, u64)> {
    let clean = version.trim().trim_start_matches('v');
    let core = clean.split(['-', '+']).next()?;
    let mut parts = core.split('.');
    let major = parts.next()?.parse::<u64>().ok()?;
    let minor = parts.next()?.parse::<u64>().ok()?;
    let patch = parts.next()?.parse::<u64>().ok()?;
    Some((major, minor, patch))
}

pub(crate) fn is_newer_version(latest: &str, current: &str) -> bool {
    match (parse_semver(latest), parse_semver(current)) {
        (Some(l), Some(c)) => l > c,
        _ => false,
    }
}

fn pick_platform_asset(assets: &[GithubAsset]) -> Option<&GithubAsset> {
    if cfg!(target_os = "windows") {
        assets.iter().find(|a| a.name.to_ascii_lowercase().ends_with(".msi"))
    } else if cfg!(target_os = "macos") {
        assets
            .iter()
            .find(|a| a.name.to_ascii_lowercase().ends_with(".dmg"))
            .or_else(|| assets.iter().find(|a| a.name.to_ascii_lowercase().ends_with(".pkg")))
    } else {
        assets.first()
    }
}

pub(crate) fn check_github_update() -> Result<Option<UpdateInfo>, String> {
    let agent = ureq::AgentBuilder::new().timeout(Duration::from_secs(8)).build();
    let resp = agent
        .get(RELEASES_API)
        .set("User-Agent", "OpenDroidCam-Client")
        .set("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| format!("Update check failed: {e}"))?;

    let release: GithubRelease = resp
        .into_json()
        .map_err(|e| format!("Invalid GitHub release JSON: {e}"))?;

    let current = env!("CARGO_PKG_VERSION");
    if !is_newer_version(&release.tag_name, current) {
        return Ok(None);
    }

    let asset = pick_platform_asset(&release.assets);
    Ok(Some(UpdateInfo {
        latest_version: release.tag_name.clone(),
        download_url: asset
            .map(|a| a.browser_download_url.clone())
            .unwrap_or_else(|| release.html_url.clone()),
        release_url: release.html_url,
        asset_name: asset
            .map(|a| a.name.clone())
            .unwrap_or_else(|| format!("OpenDroidCam-{}.bin", release.tag_name)),
    }))
}

pub(crate) fn download_and_launch_update(info: &UpdateInfo) -> Result<bool, String> {
    let safe_name = Path::new(&info.asset_name)
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| "Invalid asset filename".to_string())?;

    if !(safe_name.ends_with(".msi") || safe_name.ends_with(".dmg") || safe_name.ends_with(".pkg")) {
        let _ = open_url(&info.release_url);
        return Ok(false);
    }

    let dest = std::env::temp_dir().join(safe_name);
    let agent = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(60))
        .build();
    let resp = agent
        .get(&info.download_url)
        .set("User-Agent", "OpenDroidCam-Client")
        .call()
        .map_err(|e| format!("Download failed: {e}"))?;

    let mut file = File::create(&dest).map_err(|e| format!("Create temp file failed: {e}"))?;
    let mut reader = resp.into_reader();
    io::copy(&mut reader, &mut file).map_err(|e| format!("Write installer failed: {e}"))?;
    drop(file);

    #[cfg(target_os = "windows")]
    {
        let current_exe = std::env::current_exe()
            .ok()
            .map(|p| p.to_string_lossy().to_string())
            .unwrap_or_default();
        let msi_path = dest.to_string_lossy().to_string();
        let script_path = std::env::temp_dir().join("opendroidcam_relaunch.cmd");
        let relaunch_line = if current_exe.is_empty() {
            String::new()
        } else {
            format!("start \"\" \"{current_exe}\"\r\n")
        };
        let script = format!(
            "@echo off\r\ntimeout /t 1 /nobreak >nul\r\nmsiexec /i \"{msi_path}\" /passive\r\n{relaunch_line}del \"%~f0\" >nul 2>&1\r\n"
        );
        std::fs::write(&script_path, script)
            .map_err(|e| format!("Failed to write update helper: {e}"))?;
        crate::hidden_command("cmd")
            .args(["/C", &script_path.to_string_lossy()])
            .spawn()
            .map_err(|e| format!("Failed to launch installer: {e}"))?;
        return Ok(true);
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(&dest)
            .spawn()
            .map_err(|e| format!("Failed to open installer: {e}"))?;
    }

    #[allow(unreachable_code)]
    Ok(false)
}

pub(crate) fn open_url(url: &str) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        crate::hidden_command("cmd")
            .args(["/C", "start", "", url])
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(url)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(url)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compares_semver_versions() {
        assert!(is_newer_version("v1.1.2", "1.1.1"));
        assert!(is_newer_version("v1.2.0", "1.1.9"));
        assert!(!is_newer_version("v1.1.1", "1.1.1"));
        assert!(!is_newer_version("v1.0.9", "1.1.1"));
    }
}
