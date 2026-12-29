use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

use jni::EnvUnowned;
use jni::objects::JClass;

static CAN_CONSUME: AtomicBool = AtomicBool::new(false);
static PENDING: AtomicUsize = AtomicUsize::new(0);

pub fn set_can_consume_back(can_consume: bool) {
    CAN_CONSUME.store(can_consume, Ordering::Relaxed);
}

pub fn can_consume_back() -> bool {
    CAN_CONSUME.load(Ordering::Relaxed)
}

pub fn take_back_pressed() -> bool {
    let mut cur = PENDING.load(Ordering::Acquire);
    while cur > 0 {
        match PENDING.compare_exchange_weak(cur, cur - 1, Ordering::AcqRel, Ordering::Acquire) {
            Ok(_) => return true,
            Err(next) => cur = next,
        }
    }
    false
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_aerimusic_aeri_NativeBridge_nativeOnBackPressed<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) -> jni::sys::jboolean {
    let outcome = env.with_env(|_| -> jni::errors::Result<bool> {
        if CAN_CONSUME.load(Ordering::Relaxed) {
            PENDING.fetch_add(1, Ordering::Release);
            super::wake_ui();
            Ok(true)
        } else {
            Ok(false)
        }
    });
    match outcome.resolve::<jni::errors::LogErrorAndDefault>() {
        true => jni::sys::JNI_TRUE,
        false => jni::sys::JNI_FALSE,
    }
}
