use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};

use jni::EnvUnowned;
use jni::objects::JClass;

static INSET_TOP: AtomicI32 = AtomicI32::new(0);
static INSET_BOTTOM: AtomicI32 = AtomicI32::new(0);
static INSET_LEFT: AtomicI32 = AtomicI32::new(0);
static INSET_RIGHT: AtomicI32 = AtomicI32::new(0);
static IME_BOTTOM: AtomicI32 = AtomicI32::new(0);
static LAST_IME: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct SafeInsets {
    pub top: f32,
    pub bottom: f32,
    pub left: f32,
    pub right: f32,
}

impl SafeInsets {
    pub fn apply(self, rect: egui::Rect) -> egui::Rect {
        let min = egui::pos2(rect.min.x + self.left, rect.min.y + self.top);
        let max = egui::pos2(
            (rect.max.x - self.right).max(min.x + 1.0),
            (rect.max.y - self.bottom).max(min.y + 1.0),
        );
        egui::Rect::from_min_max(min, max)
    }
}

pub fn safe_insets_points(pixels_per_point: f32) -> SafeInsets {
    let ppp = pixels_per_point.max(0.5);
    let top = INSET_TOP.load(Ordering::Relaxed).max(0) as f32 / ppp;
    let nav_bottom = INSET_BOTTOM.load(Ordering::Relaxed).max(0) as f32;
    let ime_bottom = IME_BOTTOM.load(Ordering::Relaxed).max(0) as f32;
    let bottom = nav_bottom.max(ime_bottom) / ppp;
    let left = INSET_LEFT.load(Ordering::Relaxed).max(0) as f32 / ppp;
    let right = INSET_RIGHT.load(Ordering::Relaxed).max(0) as f32 / ppp;
    SafeInsets { top, bottom, left, right }
}

pub fn sync_ime(wants_keyboard: bool) {
    let prev = LAST_IME.swap(wants_keyboard, Ordering::Relaxed);
    if prev == wants_keyboard {
        return;
    }
    if let Some(app) = super::app() {
        if wants_keyboard {
            app.show_soft_input(true);
        } else {
            app.hide_soft_input(true);
        }
    }
    super::bridge::set_soft_input_visible(wants_keyboard);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeUpdateInsets<'caller>(
    mut _env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    top: jni::sys::jint,
    bottom: jni::sys::jint,
    left: jni::sys::jint,
    right: jni::sys::jint,
    ime_bottom: jni::sys::jint,
) {
    let _ = _env.with_env(|_| -> jni::errors::Result<()> {
        INSET_TOP.store(top.max(0), Ordering::Relaxed);
        INSET_BOTTOM.store(bottom.max(0), Ordering::Relaxed);
        INSET_LEFT.store(left.max(0), Ordering::Relaxed);
        INSET_RIGHT.store(right.max(0), Ordering::Relaxed);
        IME_BOTTOM.store(ime_bottom.max(0), Ordering::Relaxed);
        super::wake_ui();
        Ok(())
    });
}
