//! Unified file/folder picker wrapper: `rfd` on desktop, Android SAF via JNI on Android.

use std::path::{Path, PathBuf};

#[allow(dead_code)]
pub fn pick_folder(title: &str, dir: Option<&Path>) -> Option<PathBuf> {
    #[cfg(not(target_os = "android"))]
    {
        let mut d = rfd::FileDialog::new().set_title(title);
        if let Some(dir) = dir {
            d = d.set_directory(dir);
        }
        d.pick_folder()
    }
    #[cfg(target_os = "android")]
    {
        let _ = (title, dir);
        crate::android::pick_folder().map(PathBuf::from)
    }
}

#[allow(dead_code)]
pub fn pick_file(title: &str, filter_name: &str, exts: &[&str], dir: Option<&Path>) -> Option<PathBuf> {
    #[cfg(not(target_os = "android"))]
    {
        let mut d = rfd::FileDialog::new().set_title(title).add_filter(filter_name, exts);
        if let Some(dir) = dir {
            d = d.set_directory(dir);
        }
        d.pick_file()
    }
    #[cfg(target_os = "android")]
    {
        let _ = (title, filter_name, dir);
        let mime = exts_to_mime(exts);
        crate::android::pick_files(mime, false).into_iter().next().map(PathBuf::from)
    }
}

#[allow(dead_code)]
pub fn pick_files(title: &str, filter_name: &str, exts: &[&str]) -> Option<Vec<PathBuf>> {
    #[cfg(not(target_os = "android"))]
    {
        rfd::FileDialog::new().set_title(title).add_filter(filter_name, exts).pick_files()
    }
    #[cfg(target_os = "android")]
    {
        let _ = (title, filter_name);
        let mime = exts_to_mime(exts);
        let v: Vec<PathBuf> = crate::android::pick_files(mime, true).into_iter().map(PathBuf::from).collect();
        (!v.is_empty()).then_some(v)
    }
}

/// Picks a save destination and writes `data` directly (supporting Android SAF `content://` URIs).
/// Returns `None` if the user cancelled, `Some(Ok(path_or_label))` on success, `Some(Err(err))` on write error.
#[allow(dead_code)]
pub fn save_bytes(
    title: &str,
    filter_name: &str,
    exts: &[&str],
    file_name: &str,
    dir: Option<&Path>,
    data: &[u8],
) -> Option<Result<PathBuf, String>> {
    #[cfg(not(target_os = "android"))]
    {
        let mut d = rfd::FileDialog::new()
            .set_title(title)
            .add_filter(filter_name, exts)
            .set_file_name(file_name);
        if let Some(dir) = dir {
            d = d.set_directory(dir);
        }
        let path = d.save_file()?;
        match std::fs::write(&path, data) {
            Ok(()) => Some(Ok(path)),
            Err(e) => Some(Err(e.to_string())),
        }
    }
    #[cfg(target_os = "android")]
    {
        let _ = (title, filter_name, dir);
        let mime = exts_to_mime(exts);
        crate::android::save_file_bytes(file_name, mime, data)
            .map(|r| r.map(PathBuf::from))
    }
}

#[allow(dead_code)]
pub fn pick_save_target(title: &str, filter_name: &str, exts: &[&str], file_name: &str, dir: Option<&Path>) -> Option<PathBuf> {
    #[cfg(not(target_os = "android"))]
    {
        let mut d = rfd::FileDialog::new()
            .set_title(title)
            .add_filter(filter_name, exts)
            .set_file_name(file_name);
        if let Some(dir) = dir {
            d = d.set_directory(dir);
        }
        d.save_file()
    }
    #[cfg(target_os = "android")]
    {
        let _ = (title, filter_name, exts, file_name, dir);
        None
    }
}

#[cfg(target_os = "android")]
fn exts_to_mime(exts: &[&str]) -> &'static str {
    if exts.iter().any(|e| matches!(e.to_ascii_lowercase().as_str(), "png" | "jpg" | "jpeg" | "webp")) {
        "image/*"
    } else if exts.iter().any(|e| matches!(e.to_ascii_lowercase().as_str(), "mp3" | "m4a" | "flac" | "opus" | "ogg" | "wav" | "aac")) {
        "audio/*"
    } else if exts.iter().any(|e| matches!(e.to_ascii_lowercase().as_str(), "json" | "jsonl")) {
        "application/json"
    } else if exts.iter().any(|e| matches!(e.to_ascii_lowercase().as_str(), "m3u" | "m3u8")) {
        "audio/x-mpegurl"
    } else if exts.iter().any(|e| e.eq_ignore_ascii_case("csv")) {
        "text/csv"
    } else {
        "*/*"
    }
}
