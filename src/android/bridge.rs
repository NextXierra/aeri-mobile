use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{LazyLock, Mutex};

use jni::objects::{JClass, JString, JValue};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean};
use jni::{EnvUnowned, jni_sig, jni_str};

use super::{with_env, with_env_result};
use crate::deeplink;
use crate::link;

#[inline]
fn jb(v: bool) -> jboolean {
    if v { JNI_TRUE } else { JNI_FALSE }
}

// ------------------------------------------------------------------ async callback tables

static NEXT_REQ_ID: AtomicI64 = AtomicI64::new(1);
type WebViewCallback = Box<dyn FnOnce(i32, String) + Send>;
type FilePickerCallback = Box<dyn FnOnce(Vec<String>) + Send>;
type PermCallback = Box<dyn FnOnce(bool) + Send>;

static WEBVIEW_CBS: LazyLock<Mutex<HashMap<i64, WebViewCallback>>> = LazyLock::new(Default::default);
static PICKER_CBS: LazyLock<Mutex<HashMap<i64, FilePickerCallback>>> = LazyLock::new(Default::default);
static PERM_CBS: LazyLock<Mutex<HashMap<i64, PermCallback>>> = LazyLock::new(Default::default);

type MediaActionCb = Box<dyn Fn(i32, i64) + Send + Sync>;
static MEDIA_HANDLER: LazyLock<Mutex<Option<MediaActionCb>>> = LazyLock::new(Default::default);

fn next_id() -> i64 {
    NEXT_REQ_ID.fetch_add(1, Ordering::Relaxed)
}

pub fn register_media_handler(handler: impl Fn(i32, i64) + Send + Sync + 'static) {
    *MEDIA_HANDLER.lock().unwrap_or_else(|e| e.into_inner()) = Some(Box::new(handler));
}

// ------------------------------------------------------------------ WebView login / turnstile

pub fn launch_login_webview(
    start_url: &str,
    home_prefix: &str,
    cookie_name: &str,
    done: impl FnOnce(i32, String) + Send + 'static,
) {
    let id = next_id();
    WEBVIEW_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(id, Box::new(done));
    let called = with_env(|env, activity| {
        let j_start = env.new_string(start_url)?;
        let j_home = env.new_string(home_prefix)?;
        let j_cookie = env.new_string(cookie_name)?;
        env.call_method(
            activity,
            jni_str!("launchLoginWebView"),
            jni_sig!("(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
            &[
                JValue::Long(id),
                JValue::Object(j_start.as_ref()),
                JValue::Object(j_home.as_ref()),
                JValue::Object(j_cookie.as_ref()),
            ],
        )?;
        Ok(())
    });
    if called.is_none()
        && let Some(cb) = WEBVIEW_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id)
    {
        cb(2, "Android Activity unavailable".to_owned());
    }
}

pub fn launch_turnstile_webview(challenge_url: &str, done: impl FnOnce(i32, String) + Send + 'static) {
    let id = next_id();
    WEBVIEW_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(id, Box::new(done));
    let called = with_env(|env, activity| {
        let j_url = env.new_string(challenge_url)?;
        env.call_method(
            activity,
            jni_str!("launchTurnstileWebView"),
            jni_sig!("(JLjava/lang/String;)V"),
            &[JValue::Long(id), JValue::Object(j_url.as_ref())],
        )?;
        Ok(())
    });
    if called.is_none()
        && let Some(cb) = WEBVIEW_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id)
    {
        cb(2, "Android Activity unavailable".to_owned());
    }
}

// ------------------------------------------------------------------ Vault (Keystore AES-GCM)

pub fn vault_get(key: &str) -> anyhow::Result<Option<Vec<u8>>> {
    with_env_result(|env, activity| {
        let j_key = env.new_string(key)?;
        let ret = env.call_method(
            activity,
            jni_str!("vaultGet"),
            jni_sig!("(Ljava/lang/String;)[B"),
            &[JValue::Object(j_key.as_ref())],
        )?;
        let obj = ret.l()?;
        if obj.is_null() {
            return Ok(None);
        }
        let arr = env.cast_local::<jni::objects::JByteArray>(obj)?;
        Ok(Some(env.convert_byte_array(arr)?))
    })
}

pub fn vault_set(key: &str, secret: &[u8]) -> anyhow::Result<()> {
    with_env_result(|env, activity| {
        let j_key = env.new_string(key)?;
        let j_bytes = env.byte_array_from_slice(secret)?;
        let ok = env
            .call_method(
                activity,
                jni_str!("vaultSet"),
                jni_sig!("(Ljava/lang/String;[B)Z"),
                &[JValue::Object(j_key.as_ref()), JValue::Object(j_bytes.as_ref())],
            )?
            .z()?;
        if !ok {
            return Err(jni::errors::Error::JavaException);
        }
        Ok(())
    })
}

pub fn vault_delete(key: &str) -> anyhow::Result<()> {
    with_env_result(|env, activity| {
        let j_key = env.new_string(key)?;
        env.call_method(
            activity,
            jni_str!("vaultDelete"),
            jni_sig!("(Ljava/lang/String;)V"),
            &[JValue::Object(j_key.as_ref())],
        )?;
        Ok(())
    })
}

// ------------------------------------------------------------------ MediaSession & ForegroundService

pub fn media_update_metadata(title: &str, artist: &str, album: &str, duration_ms: i64, cover_path: Option<&str>) {
    with_env(|env, activity| {
        let j_title = env.new_string(title)?;
        let j_artist = env.new_string(artist)?;
        let j_album = env.new_string(album)?;
        let j_cover = env.new_string(cover_path.unwrap_or(""))?;
        env.call_method(
            activity,
            jni_str!("mediaUpdateMetadata"),
            jni_sig!("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JLjava/lang/String;)V"),
            &[
                JValue::Object(j_title.as_ref()),
                JValue::Object(j_artist.as_ref()),
                JValue::Object(j_album.as_ref()),
                JValue::Long(duration_ms),
                JValue::Object(j_cover.as_ref()),
            ],
        )?;
        Ok(())
    });
}

pub fn media_update_playback(state_code: i32, position_ms: i64, speed: f32, shuffle: bool, repeat_code: i32, liked: bool) {
    with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("mediaUpdatePlayback"),
            jni_sig!("(IJFZIZ)V"),
            &[
                JValue::Int(state_code),
                JValue::Long(position_ms),
                JValue::Float(speed),
                JValue::Bool(jb(shuffle)),
                JValue::Int(repeat_code),
                JValue::Bool(jb(liked)),
            ],
        )?;
        Ok(())
    });
}

// ------------------------------------------------------------------ Clipboard, URL, Awake, Notify, Multicast, IME

pub fn clipboard_set(text: &str) {
    with_env(|env, activity| {
        let j_text = env.new_string(text)?;
        env.call_method(
            activity,
            jni_str!("clipboardSet"),
            jni_sig!("(Ljava/lang/String;)V"),
            &[JValue::Object(j_text.as_ref())],
        )?;
        Ok(())
    });
}

pub fn clipboard_get() -> Option<String> {
    with_env(|env, activity| {
        let ret = env.call_method(
            activity,
            jni_str!("clipboardGet"),
            jni_sig!("()Ljava/lang/String;"),
            &[],
        )?;
        let obj = ret.l()?;
        if obj.is_null() {
            return Ok(None);
        }
        let s = env.cast_local::<JString>(obj)?;
        Ok(Some(s.try_to_string(env)?))
    })
    .flatten()
}

pub fn open_url(url: &str) -> std::io::Result<()> {
    let ok = with_env(|env, activity| {
        let j_url = env.new_string(url)?;
        let b = env
            .call_method(
                activity,
                jni_str!("openUrl"),
                jni_sig!("(Ljava/lang/String;)Z"),
                &[JValue::Object(j_url.as_ref())],
            )?
            .z()?;
        Ok(b)
    })
    .unwrap_or(false);
    if ok {
        Ok(())
    } else {
        Err(std::io::Error::other("could not open URL on Android"))
    }
}

pub fn set_awake(mode: i32) {
    with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("setAwake"),
            jni_sig!("(I)V"),
            &[JValue::Int(mode)],
        )?;
        Ok(())
    });
}

#[allow(dead_code)]
pub fn notify_song(title: &str, artist: &str, cover_path: Option<&str>) {
    with_env(|env, activity| {
        let j_title = env.new_string(title)?;
        let j_artist = env.new_string(artist)?;
        let j_cover = env.new_string(cover_path.unwrap_or(""))?;
        env.call_method(
            activity,
            jni_str!("notifySong"),
            jni_sig!("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
            &[
                JValue::Object(j_title.as_ref()),
                JValue::Object(j_artist.as_ref()),
                JValue::Object(j_cover.as_ref()),
            ],
        )?;
        Ok(())
    });
}

pub fn set_multicast_lock(enabled: bool) {
    with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("setMulticastLock"),
            jni_sig!("(Z)V"),
            &[JValue::Bool(jb(enabled))],
        )?;
        Ok(())
    });
}

pub fn set_soft_input_visible(visible: bool) {
    with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("setSoftInputVisible"),
            jni_sig!("(Z)V"),
            &[JValue::Bool(jb(visible))],
        )?;
        Ok(())
    });
}

// ------------------------------------------------------------------ USB DAC (Android 14+ Bit-Perfect)

pub fn configure_usb_dac(device_id: i32, sample_rate: u32) -> Option<(u32, i32, bool)> {
    let packed = with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("configureUsbDac"),
            jni_sig!("(II)J"),
            &[JValue::Int(device_id), JValue::Int(sample_rate as i32)],
        )?
        .j()
    })?;
    if packed <= 0 {
        return None;
    }
    let rate = (packed & 0xFFFF_FFFF) as u32;
    let fmt = ((packed >> 32) & 0xFF) as i32;
    let bit_perfect = ((packed >> 40) & 1) != 0;
    (rate > 0).then_some((rate, fmt, bit_perfect))
}

pub fn clear_usb_dac() {
    with_env(|env, activity| {
        env.call_method(activity, jni_str!("clearUsbDac"), jni_sig!("()V"), &[])?;
        Ok(())
    });
}

pub fn share_log_file(content: &str) {
    with_env(|env, activity| {
        let j_content = env.new_string(content)?;
        env.call_method(
            activity,
            jni_str!("shareLogFile"),
            jni_sig!("(Ljava/lang/String;)V"),
            &[JValue::Object(j_content.as_ref())],
        )?;
        Ok(())
    });
}

// ------------------------------------------------------------------ Permissions

pub fn request_record_audio_permission() -> bool {
    let (tx, rx) = std::sync::mpsc::channel();
    let id = next_id();
    PERM_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(
        id,
        Box::new(move |granted| {
            let _ = tx.send(granted);
        }),
    );
    let called = with_env(|env, activity| {
        env.call_method(
            activity,
            jni_str!("requestRecordAudioPermission"),
            jni_sig!("(J)V"),
            &[JValue::Long(id)],
        )?;
        Ok(())
    });
    if called.is_none() {
        PERM_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        return false;
    }
    rx.recv_timeout(std::time::Duration::from_secs(60)).unwrap_or(false)
}

// ------------------------------------------------------------------ SAF File / Folder Picker & MediaStore

pub fn pick_folder() -> Option<String> {
    let (tx, rx) = std::sync::mpsc::channel();
    let id = next_id();
    PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(
        id,
        Box::new(move |items| {
            let _ = tx.send(items.into_iter().next());
        }),
    );
    let called = with_env(|env, activity| {
        env.call_method(activity, jni_str!("pickFolder"), jni_sig!("(J)V"), &[JValue::Long(id)])?;
        Ok(())
    });
    if called.is_none() {
        PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        return None;
    }
    rx.recv_timeout(std::time::Duration::from_secs(300)).ok().flatten()
}

pub fn pick_files(mime_filter: &str, multiple: bool) -> Vec<String> {
    let (tx, rx) = std::sync::mpsc::channel();
    let id = next_id();
    PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(
        id,
        Box::new(move |items| {
            let _ = tx.send(items);
        }),
    );
    let called = with_env(|env, activity| {
        let j_mime = env.new_string(mime_filter)?;
        env.call_method(
            activity,
            jni_str!("pickFile"),
            jni_sig!("(JLjava/lang/String;Z)V"),
            &[
                JValue::Long(id),
                JValue::Object(j_mime.as_ref()),
                JValue::Bool(jb(multiple)),
            ],
        )?;
        Ok(())
    });
    if called.is_none() {
        PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        return Vec::new();
    }
    rx.recv_timeout(std::time::Duration::from_secs(300)).unwrap_or_default()
}

/// Opens `ACTION_CREATE_DOCUMENT` and writes `data` directly to the chosen `content://` URI.
/// Returns `None` if cancelled, `Some(Ok(display_or_uri))` on success, `Some(Err(msg))` on failure.
pub fn save_file_bytes(suggested_name: &str, mime_type: &str, data: &[u8]) -> Option<Result<String, String>> {
    let (tx, rx) = std::sync::mpsc::channel();
    let id = next_id();
    PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).insert(
        id,
        Box::new(move |items| {
            let _ = tx.send(items.into_iter().next());
        }),
    );
    let called = with_env(|env, activity| {
        let j_name = env.new_string(suggested_name)?;
        let j_mime = env.new_string(mime_type)?;
        let j_bytes = env.byte_array_from_slice(data)?;
        env.call_method(
            activity,
            jni_str!("saveFileBytes"),
            jni_sig!("(JLjava/lang/String;Ljava/lang/String;[B)V"),
            &[
                JValue::Long(id),
                JValue::Object(j_name.as_ref()),
                JValue::Object(j_mime.as_ref()),
                JValue::Object(j_bytes.as_ref()),
            ],
        )?;
        Ok(())
    });
    if called.is_none() {
        PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        return Some(Err("Android Activity unavailable".to_owned()));
    }
    let res = rx.recv_timeout(std::time::Duration::from_secs(300)).ok().flatten()?;
    if let Some(err) = res.strip_prefix("ERR:") {
        Some(Err(err.to_owned()))
    } else {
        Some(Ok(res))
    }
}

pub fn publish_download_to_music(local_path: &Path, rel_subpath: &str, mime_type: &str) -> Option<String> {
    let path_str = local_path.to_str()?;
    with_env(|env, activity| {
        let j_local = env.new_string(path_str)?;
        let j_rel = env.new_string(rel_subpath)?;
        let j_mime = env.new_string(mime_type)?;
        let ret = env.call_method(
            activity,
            jni_str!("publishDownloadToMusic"),
            jni_sig!("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"),
            &[
                JValue::Object(j_local.as_ref()),
                JValue::Object(j_rel.as_ref()),
                JValue::Object(j_mime.as_ref()),
            ],
        )?;
        let obj = ret.l()?;
        if obj.is_null() {
            return Ok(None);
        }
        let s = env.cast_local::<JString>(obj)?;
        Ok(Some(s.try_to_string(env)?))
    })
    .flatten()
}

pub fn delete_published_download(rel_subpath: &str) {
    with_env(|env, activity| {
        let j_rel = env.new_string(rel_subpath)?;
        env.call_method(
            activity,
            jni_str!("deletePublishedDownload"),
            jni_sig!("(Ljava/lang/String;)V"),
            &[JValue::Object(j_rel.as_ref())],
        )?;
        Ok(())
    });
}

// ------------------------------------------------------------------ JNI callbacks from Kotlin

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnWebViewResult<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    req_id: jni::sys::jlong,
    status: jni::sys::jint,
    payload: JString<'caller>,
) {
    let _ = env.with_env(|env| -> jni::errors::Result<()> {
        let text = if payload.is_null() {
            String::new()
        } else {
            payload.try_to_string(env).unwrap_or_default()
        };
        if let Some(cb) = WEBVIEW_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&req_id) {
            cb(status, text);
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnFilePickerResult<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    req_id: jni::sys::jlong,
    packed_paths: JString<'caller>,
) {
    let _ = env.with_env(|env| -> jni::errors::Result<()> {
        let text = if packed_paths.is_null() {
            String::new()
        } else {
            packed_paths.try_to_string(env).unwrap_or_default()
        };
        let items: Vec<String> = text
            .lines()
            .filter(|l| !l.is_empty())
            .map(ToOwned::to_owned)
            .collect();
        if let Some(cb) = PICKER_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&req_id) {
            cb(items);
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnPermissionResult<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    req_id: jni::sys::jlong,
    granted: jboolean,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        if let Some(cb) = PERM_CBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&req_id) {
            cb(granted == JNI_TRUE);
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnMediaAction<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    action_code: jni::sys::jint,
    position_ms: jni::sys::jlong,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        if let Some(handler) = MEDIA_HANDLER.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
            handler(action_code, position_ms);
        }
        super::wake_ui();
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnDeepLink<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    url: JString<'caller>,
) {
    let _ = env.with_env(|env| -> jni::errors::Result<()> {
        if url.is_null() {
            return Ok(());
        }
        let s = url.try_to_string(env).unwrap_or_default();
        if let Some(code) = deeplink::parse(&s) {
            deeplink::push(link::Link::Jam(code));
            super::wake_ui();
        } else if let Some(parsed) = link::parse(&s) {
            deeplink::push(parsed);
            super::wake_ui();
        }
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeSetAppInBackground<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    in_background: jboolean,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        super::set_app_in_background(in_background == JNI_TRUE);
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOpenNowPlaying<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        super::request_open_now_playing();
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeFlushState<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        super::flush_state_sync();
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeShutdown<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) {
    let _ = env.with_env(|_| -> jni::errors::Result<()> {
        super::shutdown_sync();
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnUsbDacChanged<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    device_id: jni::sys::jint,
    product_name: JString<'caller>,
) {
    let _ = env.with_env(|env| -> jni::errors::Result<()> {
        let name = if product_name.is_null() {
            String::new()
        } else {
            product_name.try_to_string(env).unwrap_or_default()
        };
        super::dac::on_usb_dac_changed(device_id, name);
        Ok(())
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeLog<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    tag: JString<'caller>,
    msg: JString<'caller>,
) {
    let _ = env.with_env(|env| -> jni::errors::Result<()> {
        let t = if tag.is_null() {
            String::new()
        } else {
            tag.try_to_string(env).unwrap_or_default()
        };
        let m = if msg.is_null() {
            String::new()
        } else {
            msg.try_to_string(env).unwrap_or_default()
        };
        super::log_from_kotlin(&t, &m);
        Ok(())
    });
}
