pub mod back;
pub mod bridge;
pub mod dac;
pub mod insets;

use std::ffi::CString;
use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, LazyLock, Mutex, OnceLock};

use android_activity::AndroidApp;
use crossbeam_channel::unbounded;
use jni::objects::{Global, JObject};
use jni::{Env, JavaVM};

use crate::{audio, backend, deeplink, destination, dns, i18n, images, media, preset, proxy, renderer, shader, sources, stream, theme, ui};

pub use back::{can_consume_back, set_can_consume_back, take_back_pressed};
pub use bridge::{
    clipboard_get, clipboard_set, delete_published_download, launch_login_webview,
    launch_turnstile_webview, media_update_metadata, media_update_playback,
    open_url, pick_files, pick_folder, publish_download_to_music, register_media_handler,
    request_record_audio_permission, save_file_bytes, set_awake, set_multicast_lock,
    set_soft_input_visible, vault_delete, vault_get, vault_set,
};
pub use insets::{safe_insets_points, sync_ime};

static ANDROID_APP: OnceLock<AndroidApp> = OnceLock::new();
static JAVA_VM: OnceLock<JavaVM> = OnceLock::new();
static ACTIVITY: OnceLock<Global<JObject<'static>>> = OnceLock::new();
static DATA_DIR: OnceLock<PathBuf> = OnceLock::new();
static EGUI_CTX: OnceLock<egui::Context> = OnceLock::new();
static APP_REF: OnceLock<Arc<Mutex<ui::App>>> = OnceLock::new();
static SAVE_LOCK: LazyLock<Mutex<()>> = LazyLock::new(|| Mutex::new(()));
static IN_BACKGROUND: AtomicBool = AtomicBool::new(false);
static SHUTTING_DOWN: AtomicBool = AtomicBool::new(false);
static LOG_INITIALIZED: AtomicBool = AtomicBool::new(false);
static LOG_EPOCH: LazyLock<std::time::Instant> = LazyLock::new(std::time::Instant::now);
static EARLY_KOTLIN_LOGS: LazyLock<Mutex<Vec<String>>> = LazyLock::new(Default::default);
static OPEN_NP_PENDING: AtomicBool = AtomicBool::new(false);
static BG_WAKE: LazyLock<(Mutex<u64>, Condvar)> = LazyLock::new(|| (Mutex::new(0), Condvar::new()));

pub fn is_shutting_down() -> bool {
    SHUTTING_DOWN.load(Ordering::Acquire)
}

struct RonMapStorage(std::collections::HashMap<String, String>);

impl eframe::Storage for RonMapStorage {
    fn get_string(&self, key: &str) -> Option<String> {
        self.0.get(key).cloned()
    }

    fn set_string(&mut self, key: &str, value: String) {
        self.0.insert(key.to_owned(), value);
    }

    fn remove_string(&mut self, key: &str) {
        self.0.remove(key);
    }

    fn flush(&mut self) {}
}

pub fn persist_app_ron(app: &mut ui::App) {
    let _guard = SAVE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let dir = data_dir();
    let target = dir.join("app.ron");
    let tmp = dir.join("app.ron.tmp");
    let existing = std::fs::read_to_string(&target)
        .ok()
        .and_then(|text| ron::from_str::<std::collections::HashMap<String, String>>(&text).ok())
        .unwrap_or_default();
    let mut store = RonMapStorage(existing);
    <ui::App as eframe::App>::save(app, &mut store);
    if let Err(err) = std::fs::create_dir_all(&dir) {
        log::warn!("android: failed to create data dir {}: {err}", dir.display());
        return;
    }
    let write_res = (|| -> Result<(), Box<dyn std::error::Error>> {
        let file = std::fs::File::create(&tmp)?;
        let mut writer = std::io::BufWriter::new(file);
        ron::Options::default().to_io_writer_pretty(&mut writer, &store.0, ron::ser::PrettyConfig::default())?;
        writer.flush()?;
        writer.into_inner()?.sync_all()?;
        std::fs::rename(&tmp, &target)?;
        Ok(())
    })();
    if let Err(err) = write_res {
        log::warn!("android: failed to persist {}: {err}", target.display());
        let _ = std::fs::remove_file(&tmp);
    }
}

pub fn flush_state_sync() {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        return;
    }
    let Some(app) = APP_REF.get() else { return };
    let mut guard = app.lock().unwrap_or_else(|e| e.into_inner());
    persist_app_ron(&mut guard);
}

pub fn shutdown_sync() {
    if SHUTTING_DOWN.swap(true, Ordering::AcqRel) {
        return;
    }
    log::info!("android: shutdown_sync begin");
    IN_BACKGROUND.store(false, Ordering::Release);
    notify_bg_ticker();
    if let Some(app) = APP_REF.get() {
        let mut guard = app.lock().unwrap_or_else(|e| e.into_inner());
        // Save current track & playback position BEFORE stopping audio.
        persist_app_ron(&mut guard);
        guard.shutdown_android();
    }
    log::info!("android: shutdown_sync complete");
    log::logger().flush();
}

pub fn set_app_in_background(in_bg: bool) {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        return;
    }
    IN_BACKGROUND.store(in_bg, Ordering::Release);
    notify_bg_ticker();
    if !in_bg
        && let Some(ctx) = EGUI_CTX.get()
    {
        ctx.request_repaint();
    }
}

pub fn request_open_now_playing() {
    OPEN_NP_PENDING.store(true, Ordering::Release);
    wake_ui();
}

pub fn take_open_now_playing() -> bool {
    OPEN_NP_PENDING.swap(false, Ordering::AcqRel)
}

fn notify_bg_ticker() {
    let (lock, cvar) = &*BG_WAKE;
    let mut seq = lock.lock().unwrap_or_else(|e| e.into_inner());
    *seq = seq.wrapping_add(1);
    cvar.notify_all();
}

pub fn app() -> Option<&'static AndroidApp> {
    ANDROID_APP.get()
}

pub fn data_dir() -> PathBuf {
    DATA_DIR
        .get()
        .cloned()
        .unwrap_or_else(|| PathBuf::from("/data/local/tmp/aeri"))
}

pub fn wake_ui() {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        return;
    }
    if let Some(ctx) = EGUI_CTX.get() {
        ctx.request_repaint();
    }
    notify_bg_ticker();
}

pub fn with_env<T>(f: impl FnOnce(&mut Env<'_>, &JObject<'_>) -> jni::errors::Result<T>) -> Option<T> {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        return None;
    }
    let vm = JAVA_VM.get()?;
    let activity = ACTIVITY.get()?;
    let res: jni::errors::Result<T> = vm.attach_current_thread(|env| {
        let obj = activity.as_obj();
        f(env, obj)
    });
    match res {
        Ok(v) => Some(v),
        Err(e) => {
            log::warn!("android jni error: {e}");
            None
        }
    }
}

pub fn with_env_result<T>(
    f: impl FnOnce(&mut Env<'_>, &JObject<'_>) -> jni::errors::Result<T>,
) -> anyhow::Result<T> {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        anyhow::bail!("Android app shutting down");
    }
    let vm = JAVA_VM
        .get()
        .ok_or_else(|| anyhow::anyhow!("Android JVM not initialized"))?;
    let activity = ACTIVITY
        .get()
        .ok_or_else(|| anyhow::anyhow!("Android Activity not initialized"))?;
    vm.attach_current_thread(|env| {
        let obj = activity.as_obj();
        f(env, obj)
    })
    .map_err(|e| anyhow::anyhow!("Android JNI error: {e}"))
}

// ------------------------------------------------------------------ logging

#[link(name = "log")]
unsafe extern "C" {
    fn __android_log_write(prio: libc::c_int, tag: *const libc::c_char, text: *const libc::c_char) -> libc::c_int;
}

struct AndroidLogger {
    file: Option<Mutex<std::fs::File>>,
    tag: CString,
    filter: env_logger::Logger,
}

impl AndroidLogger {
    fn new(log_path: Option<PathBuf>) -> Self {
        let filter = env_logger::Builder::new()
            .parse_filters(option_env!("YTM_DEFAULT_LOG").unwrap_or("warn,ytm_rs=info"))
            .build();
        let file = log_path.and_then(|p| {
            if let Some(parent) = p.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            std::fs::File::create(p).ok().map(Mutex::new)
        });
        Self {
            file,
            tag: CString::new("Aeri").expect("static tag"),
            filter,
        }
    }
}

impl log::Log for AndroidLogger {
    fn enabled(&self, metadata: &log::Metadata) -> bool {
        log::Log::enabled(&self.filter, metadata)
    }

    fn log(&self, record: &log::Record) {
        if !self.filter.matches(record) {
            return;
        }
        let prio: libc::c_int = match record.level() {
            log::Level::Error => 6,
            log::Level::Warn => 5,
            log::Level::Info => 4,
            log::Level::Debug => 3,
            log::Level::Trace => 2,
        };
        let line = format!("[{}] {}", record.target(), record.args());
        if let Ok(c_msg) = CString::new(line.replace('\0', "")) {
            unsafe {
                __android_log_write(prio, self.tag.as_ptr(), c_msg.as_ptr());
            }
        }
        if let Some(file) = &self.file
            && let Ok(mut f) = file.lock()
        {
            let _ = writeln!(f, "{:>8.3}s {} {line}", LOG_EPOCH.elapsed().as_secs_f64(), record.level());
            let _ = f.flush();
        }
    }

    fn flush(&self) {
        if let Some(file) = &self.file
            && let Ok(mut f) = file.lock()
        {
            let _ = f.flush();
        }
    }
}

fn init_logging(dir: &std::path::Path) {
    let _ = *LOG_EPOCH;
    let prev = dir.join("aeri.prev.log");
    let cur = dir.join("aeri.log");
    if cur.exists() {
        let _ = std::fs::rename(&cur, &prev);
    }
    let logger = AndroidLogger::new(Some(cur));
    let _ = log::set_boxed_logger(Box::new(logger));
    log::set_max_level(log::LevelFilter::Trace);
    LOG_INITIALIZED.store(true, Ordering::Release);
    let pending = {
        let mut guard = EARLY_KOTLIN_LOGS.lock().unwrap_or_else(|e| e.into_inner());
        std::mem::take(&mut *guard)
    };
    for entry in pending {
        log::info!(target: "ytm_rs::kotlin", "{entry}");
    }
    let default = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        log::error!("thread '{}' {info}", std::thread::current().name().unwrap_or("<unnamed>"));
        default(info);
    }));
}

pub fn log_from_kotlin(tag: &str, msg: &str) {
    let formatted = format!("[{tag}] {msg}");
    if LOG_INITIALIZED.load(Ordering::Acquire) {
        log::info!(target: "ytm_rs::kotlin", "{formatted}");
    } else {
        let mut guard = EARLY_KOTLIN_LOGS.lock().unwrap_or_else(|e| e.into_inner());
        if guard.len() < 128 {
            guard.push(formatted);
        }
    }
}

pub fn share_logs() {
    log::logger().flush();
    let dir = data_dir();
    let cur = std::fs::read_to_string(dir.join("aeri.log")).unwrap_or_default();
    let prev = std::fs::read_to_string(dir.join("aeri.prev.log")).unwrap_or_default();
    let mut combined = String::with_capacity(cur.len() + prev.len() + 128);
    combined.push_str("--- Current Session (aeri.log) ---\n");
    if cur.is_empty() {
        combined.push_str("(empty)\n");
    } else {
        combined.push_str(&cur);
        if !combined.ends_with('\n') {
            combined.push('\n');
        }
    }
    if !prev.trim().is_empty() {
        combined.push_str("\n--- Previous Session (aeri.prev.log) ---\n");
        combined.push_str(&prev);
        if !combined.ends_with('\n') {
            combined.push('\n');
        }
    }
    bridge::share_log_file(&combined);
}

// ------------------------------------------------------------------ entrypoint

pub fn run(app: AndroidApp) {
    let dir = app
        .internal_data_path()
        .unwrap_or_else(|| PathBuf::from("/data/user/0/app.aerimusic.aeri/files"));
    let _ = std::fs::create_dir_all(&dir);
    let _ = DATA_DIR.set(dir.clone());
    init_logging(&dir);

    let _ = ANDROID_APP.set(app.clone());
    // SAFETY: android-activity guarantees valid JavaVM and Activity jobject pointers.
    unsafe {
        let vm = JavaVM::from_raw(app.vm_as_ptr().cast());
        let _ = vm.attach_current_thread(|env| -> jni::errors::Result<()> {
            let obj = JObject::from_raw(env, app.activity_as_ptr() as jni::sys::jobject);
            let global = env.new_global_ref(obj)?;
            let _ = ACTIVITY.set(global);
            Ok(())
        });
        let _ = JAVA_VM.set(vm);
    }

    log::info!("android: starting Aeri, data_dir={}", dir.display());

    stream::init_dev_hooks();
    dns::init(&dir);
    proxy::init(&dir);
    let bg_dir_1 = dir.clone();
    std::thread::spawn(move || drop(sources::load(&bg_dir_1)));
    let bg_dir_2 = dir.clone();
    std::thread::spawn(move || backend::sweep_own_parts(&bg_dir_2));
    preset::load_installed(&preset::themes_dir(&dir));

    let chosen_renderer = renderer::init(&dir);
    let options = eframe::NativeOptions {
        android_app: Some(app),
        renderer: match chosen_renderer {
            renderer::Renderer::OpenGl => eframe::Renderer::Glow,
            renderer::Renderer::Wgpu => eframe::Renderer::Wgpu,
        },
        persistence_path: Some(dir.join("app.ron")),
        multisampling: 0,
        depth_buffer: 0,
        stencil_buffer: 0,
        wgpu_options: renderer::wgpu_options(),
        ..Default::default()
    };

    let res = eframe::run_native(
        "ytm-rs",
        options,
        Box::new(move |cc| {
            let language = cc
                .storage
                .and_then(|storage| storage.get_string("language"))
                .filter(|l| !l.is_empty());
            i18n::init(language.as_deref());

            let ctx = cc.egui_ctx.clone();
            let _ = EGUI_CTX.set(ctx.clone());
            theme::install_style(&ctx);
            theme::install_fonts(&ctx, "inter", &[]);
            theme::warm_fonts(&ctx);

            let wake = wake_ui;
            deeplink::listen(wake);

            let volume = cc
                .storage
                .and_then(|s| s.get_string("volume"))
                .and_then(|v| v.parse().ok())
                .unwrap_or(0.8f32);
            let log_setting = cc.storage.and_then(|s| s.get_string("log_volume"));
            let log_volume = log_setting.as_deref().is_none_or(|v| v == "1");
            let volume = if log_setting.is_none() { volume.cbrt() } else { volume };

            let device = destination::Destination::parse(
                &cc.storage.and_then(|s| s.get_string("output_device")).unwrap_or_default(),
            );
            destination::set_allowed(
                cc.storage.and_then(|s| s.get_string("local_network")).is_some_and(|v| v == "1"),
            );

            let (audio_tx, audio_rx) = unbounded();
            let audio = audio::spawn(volume, log_volume, device, audio_tx, wake);

            let (resp_tx, resp_rx) = unbounded();
            let backend = backend::Backend::new(data_dir(), resp_tx, audio.clone(), std::sync::Arc::new(wake))?;

            egui_extras::install_image_loaders(&ctx);
            ctx.add_bytes_loader(std::sync::Arc::new(images::HttpImages::new(backend.clone())));

            if let Some(gl) = &cc.gl {
                use eframe::glow::HasContext;
                unsafe {
                    let (vendor, renderer_name, version) = (
                        gl.get_parameter_string(eframe::glow::VENDOR),
                        gl.get_parameter_string(eframe::glow::RENDERER),
                        gl.get_parameter_string(eframe::glow::VERSION),
                    );
                    log::info!("gl: {renderer_name} ({version}, {vendor})");
                }
                shader::install_glass(gl);
            }
            if let Some(rs) = &cc.wgpu_render_state {
                let info = rs.adapter.get_info();
                log::info!("wgpu: {} ({:?}, driver {} {})", info.name, info.backend, info.driver, info.driver_info);
            }

            let (media_tx, media_rx) = unbounded();
            let media = Some(media::Media::new(None, media_tx, media::Direct::new(audio.clone()), wake));

            let bg = match (&cc.gl, &cc.wgpu_render_state) {
                (Some(gl), _) => shader::Background::new(gl)
                    .map_err(|e| log::warn!("background shader unavailable: {e:#}"))
                    .ok(),
                (_, Some(rs)) => Some(shader::Background::new_wgpu(rs)),
                _ => None,
            };

            let app = Arc::new(Mutex::new(ui::App::new(
                backend,
                audio,
                ui::Channels { resp_rx, audio_rx, media_rx },
                media,
                bg,
                cc.storage,
                language,
            )));
            let _ = APP_REF.set(Arc::clone(&app));
            spawn_bg_ticker(Arc::clone(&app), ctx);
            Ok(Box::new(AndroidAppHost { app }))
        }),
    );

    if let Err(e) = res {
        log::error!("android: eframe exited with error: {e}");
    }
    log::info!("android: eframe run_native finished");
    if !SHUTTING_DOWN.load(Ordering::Acquire) {
        shutdown_sync();
    } else {
        log::logger().flush();
    }
}

struct AndroidAppHost {
    app: Arc<Mutex<ui::App>>,
}

impl eframe::App for AndroidAppHost {
    fn clear_color(&self, visuals: &egui::Visuals) -> [f32; 4] {
        self.app.lock().unwrap_or_else(|e| e.into_inner()).clear_color(visuals)
    }

    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        self.app.lock().unwrap_or_else(|e| e.into_inner()).logic(ctx, frame);
    }

    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        self.app.lock().unwrap_or_else(|e| e.into_inner()).ui(ui, frame);
    }

    fn persist_egui_memory(&self) -> bool {
        self.app.lock().unwrap_or_else(|e| e.into_inner()).persist_egui_memory()
    }

    fn auto_save_interval(&self) -> std::time::Duration {
        self.app.lock().unwrap_or_else(|e| e.into_inner()).auto_save_interval()
    }

    fn save(&mut self, storage: &mut dyn eframe::Storage) {
        if SHUTTING_DOWN.load(Ordering::Acquire) {
            return;
        }
        self.app.lock().unwrap_or_else(|e| e.into_inner()).save(storage);
    }

    fn on_exit(&mut self, gl: Option<&eframe::glow::Context>) {
        if SHUTTING_DOWN.load(Ordering::Acquire) {
            return;
        }
        self.app.lock().unwrap_or_else(|e| e.into_inner()).on_exit(gl);
    }
}

fn spawn_bg_ticker(app: Arc<Mutex<ui::App>>, ctx: egui::Context) {
    let _ = std::thread::Builder::new().name("aeri-bg-tick".into()).spawn(move || {
        let mut last_seq = 0u64;
        loop {
            if SHUTTING_DOWN.load(Ordering::Acquire) {
                break;
            }
            let wait = if IN_BACKGROUND.load(Ordering::Acquire) {
                let mut guard = app.lock().unwrap_or_else(|e| e.into_inner());
                guard.tick_background(&ctx);
                Some(guard.bg_wait())
            } else {
                None
            };

            let (lock, cvar) = &*BG_WAKE;
            let seq = lock.lock().unwrap_or_else(|e| e.into_inner());
            if SHUTTING_DOWN.load(Ordering::Acquire) {
                break;
            }
            if *seq != last_seq {
                last_seq = *seq;
                continue;
            }
            let seq = match wait {
                Some(dur) => cvar.wait_timeout(seq, dur).unwrap_or_else(|e| e.into_inner()).0,
                None => cvar.wait(seq).unwrap_or_else(|e| e.into_inner()),
            };
            last_seq = *seq;
            if SHUTTING_DOWN.load(Ordering::Acquire) {
                break;
            }
        }
    });
}
