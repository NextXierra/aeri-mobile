use std::ffi::c_void;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
use std::sync::{LazyLock, Mutex};

const AAUDIO_OK: i32 = 0;
const AAUDIO_DIRECTION_OUTPUT: i32 = 0;

pub const AAUDIO_FORMAT_PCM_I16: i32 = 1;
pub const AAUDIO_FORMAT_PCM_FLOAT: i32 = 2;
pub const AAUDIO_FORMAT_PCM_I24_PACKED: i32 = 3;
pub const AAUDIO_FORMAT_PCM_I32: i32 = 4;

const AAUDIO_SHARING_MODE_EXCLUSIVE: i32 = 0;
const AAUDIO_SHARING_MODE_SHARED: i32 = 1;

const AAUDIO_PERFORMANCE_MODE_NONE: i32 = 10;
const AAUDIO_PERFORMANCE_MODE_LOW_LATENCY: i32 = 12;

const AAUDIO_USAGE_MEDIA: i32 = 1;
const AAUDIO_CONTENT_TYPE_MUSIC: i32 = 2;

const AAUDIO_CALLBACK_RESULT_CONTINUE: i32 = 0;

#[repr(C)]
struct AAudioStreamBuilder {
    _private: [u8; 0],
}

#[repr(C)]
struct AAudioStream {
    _private: [u8; 0],
}

type AAudioDataCallback = extern "C" fn(
    stream: *mut AAudioStream,
    user_data: *mut c_void,
    audio_data: *mut c_void,
    num_frames: i32,
) -> i32;

type AAudioErrorCallback = extern "C" fn(
    stream: *mut AAudioStream,
    user_data: *mut c_void,
    error: i32,
);

#[link(name = "aaudio")]
unsafe extern "C" {
    fn AAudio_createStreamBuilder(builder: *mut *mut AAudioStreamBuilder) -> i32;
    fn AAudioStreamBuilder_setDeviceId(builder: *mut AAudioStreamBuilder, device_id: i32);
    fn AAudioStreamBuilder_setDirection(builder: *mut AAudioStreamBuilder, direction: i32);
    fn AAudioStreamBuilder_setSampleRate(builder: *mut AAudioStreamBuilder, sample_rate: i32);
    fn AAudioStreamBuilder_setChannelCount(builder: *mut AAudioStreamBuilder, channel_count: i32);
    fn AAudioStreamBuilder_setFormat(builder: *mut AAudioStreamBuilder, format: i32);
    fn AAudioStreamBuilder_setSharingMode(builder: *mut AAudioStreamBuilder, sharing_mode: i32);
    fn AAudioStreamBuilder_setPerformanceMode(builder: *mut AAudioStreamBuilder, mode: i32);
    fn AAudioStreamBuilder_setUsage(builder: *mut AAudioStreamBuilder, usage: i32);
    fn AAudioStreamBuilder_setContentType(builder: *mut AAudioStreamBuilder, content_type: i32);
    fn AAudioStreamBuilder_setDataCallback(
        builder: *mut AAudioStreamBuilder,
        callback: Option<AAudioDataCallback>,
        user_data: *mut c_void,
    );
    fn AAudioStreamBuilder_setErrorCallback(
        builder: *mut AAudioStreamBuilder,
        callback: Option<AAudioErrorCallback>,
        user_data: *mut c_void,
    );
    fn AAudioStreamBuilder_openStream(
        builder: *mut AAudioStreamBuilder,
        stream: *mut *mut AAudioStream,
    ) -> i32;
    fn AAudioStreamBuilder_delete(builder: *mut AAudioStreamBuilder) -> i32;

    fn AAudioStream_requestStart(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_requestStop(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_close(stream: *mut AAudioStream) -> i32;

    fn AAudioStream_setBufferSizeInFrames(stream: *mut AAudioStream, num_frames: i32) -> i32;
    fn AAudioStream_getBufferSizeInFrames(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getFramesPerBurst(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getBufferCapacityInFrames(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getSampleRate(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getHardwareSampleRate(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getChannelCount(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getFormat(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getSharingMode(stream: *mut AAudioStream) -> i32;
}

static USB_DAC_DEVICE_ID: AtomicI32 = AtomicI32::new(-1);
static USB_DAC_NAME: LazyLock<Mutex<String>> = LazyLock::new(Default::default);
type DacChangeCb = Box<dyn Fn() + Send + Sync>;
static DAC_HANDLER: LazyLock<Mutex<Option<DacChangeCb>>> = LazyLock::new(Default::default);

pub fn active_device_id() -> Option<i32> {
    let id = USB_DAC_DEVICE_ID.load(Ordering::Acquire);
    (id >= 0).then_some(id)
}

pub fn active_device_name() -> String {
    USB_DAC_NAME.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

pub fn register_dac_change_handler(handler: impl Fn() + Send + Sync + 'static) {
    *DAC_HANDLER.lock().unwrap_or_else(|e| e.into_inner()) = Some(Box::new(handler));
}

pub fn on_usb_dac_changed(device_id: i32, name: String) {
    {
        *USB_DAC_NAME.lock().unwrap_or_else(|e| e.into_inner()) = name.clone();
    }
    let prev = USB_DAC_DEVICE_ID.swap(device_id, Ordering::AcqRel);
    if device_id >= 0 {
        log::info!("dac: USB DAC connected (id={device_id}, name={name:?})");
    } else {
        log::info!("dac: USB DAC disconnected (prev_id={prev})");
    }
    if prev != device_id
        && let Some(handler) = DAC_HANDLER.lock().unwrap_or_else(|e| e.into_inner()).as_ref()
    {
        handler();
    }
}

pub fn format_name(fmt: i32) -> &'static str {
    match fmt {
        AAUDIO_FORMAT_PCM_I16 => "PCM_I16",
        AAUDIO_FORMAT_PCM_FLOAT => "PCM_FLOAT",
        AAUDIO_FORMAT_PCM_I24_PACKED => "PCM_I24_PACKED",
        AAUDIO_FORMAT_PCM_I32 => "PCM_I32",
        _ => "UNKNOWN",
    }
}

struct CallbackState {
    source: Box<dyn Iterator<Item = f32> + Send>,
    format: i32,
    channels: usize,
    on_error: Box<dyn Fn() + Send + Sync>,
    stopped: AtomicBool,
}

#[inline]
fn sanitize(s: f32) -> f32 {
    if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 }
}

extern "C" fn data_callback(
    _stream: *mut AAudioStream,
    user_data: *mut c_void,
    audio_data: *mut c_void,
    num_frames: i32,
) -> i32 {
    if user_data.is_null() || audio_data.is_null() || num_frames <= 0 {
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: `user_data` remains valid while the AAudio stream is active and is only
        // freed in `UsbDacStream::drop` after `AAudioStream_close` returns.
        let state = unsafe { &mut *(user_data as *mut CallbackState) };
        let frames = num_frames as usize;
        let channels = state.channels.max(1);
        let format = state.format;
        let total_samples = frames.saturating_mul(channels);

        let next_sample = |ch: usize, left: f32, right: f32| -> f32 {
            if channels == 1 {
                sanitize(0.5 * (left + right))
            } else if ch == 0 {
                sanitize(left)
            } else if ch == 1 {
                sanitize(right)
            } else {
                0.0
            }
        };

        match format {
            AAUDIO_FORMAT_PCM_FLOAT => {
                // SAFETY: AAudio guarantees `audio_data` holds `frames * channels` f32 values.
                let out = unsafe { std::slice::from_raw_parts_mut(audio_data as *mut f32, total_samples) };
                for f in 0..frames {
                    let left = state.source.next().unwrap_or(0.0);
                    let right = state.source.next().unwrap_or(0.0);
                    let base = f * channels;
                    if channels == 2 {
                        out[base] = sanitize(left);
                        out[base + 1] = sanitize(right);
                    } else {
                        for c in 0..channels {
                            out[base + c] = next_sample(c, left, right);
                        }
                    }
                }
            }
            AAUDIO_FORMAT_PCM_I32 => {
                // SAFETY: AAudio guarantees `audio_data` holds `frames * channels` i32 values.
                let out = unsafe { std::slice::from_raw_parts_mut(audio_data as *mut i32, total_samples) };
                for f in 0..frames {
                    let left = state.source.next().unwrap_or(0.0);
                    let right = state.source.next().unwrap_or(0.0);
                    let base = f * channels;
                    for c in 0..channels {
                        let s = if channels == 2 {
                            sanitize(if c == 0 { left } else { right })
                        } else {
                            next_sample(c, left, right)
                        };
                        out[base + c] = (s as f64 * 2_147_483_647.0)
                            .round()
                            .clamp(-2_147_483_648.0, 2_147_483_647.0) as i32;
                    }
                }
            }
            AAUDIO_FORMAT_PCM_I24_PACKED => {
                // SAFETY: AAudio guarantees `audio_data` holds `frames * channels * 3` bytes.
                let out = unsafe { std::slice::from_raw_parts_mut(audio_data as *mut u8, total_samples * 3) };
                for f in 0..frames {
                    let left = state.source.next().unwrap_or(0.0);
                    let right = state.source.next().unwrap_or(0.0);
                    let base = f * channels;
                    for c in 0..channels {
                        let s = if channels == 2 {
                            sanitize(if c == 0 { left } else { right })
                        } else {
                            next_sample(c, left, right)
                        };
                        let v = (s as f64 * 8_388_607.0)
                            .round()
                            .clamp(-8_388_608.0, 8_388_607.0) as i32;
                        let b = v.to_le_bytes();
                        let idx = (base + c) * 3;
                        out[idx] = b[0];
                        out[idx + 1] = b[1];
                        out[idx + 2] = b[2];
                    }
                }
            }
            AAUDIO_FORMAT_PCM_I16 => {
                // SAFETY: AAudio guarantees `audio_data` holds `frames * channels` i16 values.
                let out = unsafe { std::slice::from_raw_parts_mut(audio_data as *mut i16, total_samples) };
                for f in 0..frames {
                    let left = state.source.next().unwrap_or(0.0);
                    let right = state.source.next().unwrap_or(0.0);
                    let base = f * channels;
                    for c in 0..channels {
                        let s = if channels == 2 {
                            sanitize(if c == 0 { left } else { right })
                        } else {
                            next_sample(c, left, right)
                        };
                        out[base + c] = (s * 32_767.0).round().clamp(-32_768.0, 32_767.0) as i16;
                    }
                }
            }
            _ => {}
        }
    }));
    AAUDIO_CALLBACK_RESULT_CONTINUE
}

extern "C" fn error_callback(_stream: *mut AAudioStream, user_data: *mut c_void, error: i32) {
    if user_data.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: `user_data` stays valid until `AAudioStream_close` finishes in `Drop`.
        let state = unsafe { &*(user_data as *const CallbackState) };
        if !state.stopped.load(Ordering::Acquire) {
            log::warn!("dac: AAudio stream error {error}");
            (state.on_error)();
        }
    }));
}

fn supported_format(fmt: i32) -> bool {
    matches!(
        fmt,
        AAUDIO_FORMAT_PCM_I16 | AAUDIO_FORMAT_PCM_FLOAT | AAUDIO_FORMAT_PCM_I24_PACKED | AAUDIO_FORMAT_PCM_I32
    )
}

pub struct UsbDacStream {
    stream: *mut AAudioStream,
    state_ptr: *mut CallbackState,
    #[allow(dead_code)]
    pub device_id: i32,
    pub sample_rate: u32,
    pub hardware_rate: u32,
    pub format: i32,
    pub bit_perfect: bool,
    pub exclusive: bool,
    pub latency_ms: u32,
}

// SAFETY: `AAudioStream` and the boxed `CallbackState` are only owned/dropped from the audio
// thread after `AAudioStream_close` synchronously joins AAudio's callback thread.
unsafe impl Send for UsbDacStream {}

impl UsbDacStream {
    pub fn open(
        device_id: i32,
        sample_rate: u32,
        preferred_format: i32,
        bit_perfect: bool,
        source: Box<dyn Iterator<Item = f32> + Send>,
        on_error: impl Fn() + Send + Sync + 'static,
    ) -> Option<Self> {
        let mut attempts: Vec<(i32, i32, i32, bool)> = Vec::with_capacity(4);
        let fmt = if supported_format(preferred_format) {
            preferred_format
        } else {
            AAUDIO_FORMAT_PCM_FLOAT
        };
        if bit_perfect {
            // Android 14 routes PERFORMANCE_MODE_NONE + matching AudioAttributes/format to the
            // Bit-Perfect USB mixer thread instead of the 48 kHz FastMixer.
            attempts.push((AAUDIO_SHARING_MODE_SHARED, AAUDIO_PERFORMANCE_MODE_NONE, fmt, true));
        }
        attempts.push((AAUDIO_SHARING_MODE_EXCLUSIVE, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY, fmt, false));
        if fmt != AAUDIO_FORMAT_PCM_FLOAT {
            attempts.push((
                AAUDIO_SHARING_MODE_EXCLUSIVE,
                AAUDIO_PERFORMANCE_MODE_LOW_LATENCY,
                AAUDIO_FORMAT_PCM_FLOAT,
                false,
            ));
        }
        attempts.push((AAUDIO_SHARING_MODE_SHARED, AAUDIO_PERFORMANCE_MODE_NONE, AAUDIO_FORMAT_PCM_FLOAT, false));

        let mut state_opt = Some(Box::new(CallbackState {
            source,
            format: fmt,
            channels: 2,
            on_error: Box::new(on_error),
            stopped: AtomicBool::new(false),
        }));

        for (sharing, perf, req_fmt, is_bp) in attempts {
            let mut state = state_opt.take()?;
            state.format = req_fmt;
            state.channels = 2;
            state.stopped.store(false, Ordering::Release);
            let state_ptr = Box::into_raw(state);

            let mut builder: *mut AAudioStreamBuilder = std::ptr::null_mut();
            let rc = unsafe { AAudio_createStreamBuilder(&mut builder) };
            if rc != AAUDIO_OK || builder.is_null() {
                log::warn!("dac: AAudio_createStreamBuilder failed: {rc}");
                state_opt = Some(unsafe { Box::from_raw(state_ptr) });
                continue;
            }

            unsafe {
                AAudioStreamBuilder_setDeviceId(builder, device_id);
                AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
                AAudioStreamBuilder_setSampleRate(builder, sample_rate as i32);
                AAudioStreamBuilder_setChannelCount(builder, 2);
                AAudioStreamBuilder_setFormat(builder, req_fmt);
                AAudioStreamBuilder_setSharingMode(builder, sharing);
                AAudioStreamBuilder_setPerformanceMode(builder, perf);
                AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
                AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
                AAudioStreamBuilder_setDataCallback(builder, Some(data_callback), state_ptr as *mut c_void);
                AAudioStreamBuilder_setErrorCallback(builder, Some(error_callback), state_ptr as *mut c_void);
            }

            let mut stream: *mut AAudioStream = std::ptr::null_mut();
            let open_rc = unsafe { AAudioStreamBuilder_openStream(builder, &mut stream) };
            unsafe {
                AAudioStreamBuilder_delete(builder);
            }
            if open_rc != AAUDIO_OK || stream.is_null() {
                log::debug!(
                    "dac: openStream failed (rc={open_rc}, device={device_id}, rate={sample_rate}, fmt={}, sharing={sharing}, perf={perf}, bp={is_bp})",
                    format_name(req_fmt)
                );
                state_opt = Some(unsafe { Box::from_raw(state_ptr) });
                continue;
            }

            let actual_rate = unsafe { AAudioStream_getSampleRate(stream) };
            let hw_rate = unsafe { AAudioStream_getHardwareSampleRate(stream) };
            let actual_channels = unsafe { AAudioStream_getChannelCount(stream) };
            let actual_format = unsafe { AAudioStream_getFormat(stream) };
            let actual_sharing = unsafe { AAudioStream_getSharingMode(stream) };

            if actual_rate <= 0 || actual_channels <= 0 || !supported_format(actual_format) {
                log::warn!(
                    "dac: rejecting unsupported AAudio config (rate={actual_rate}, ch={actual_channels}, fmt={actual_format})"
                );
                unsafe {
                    AAudioStream_close(stream);
                }
                state_opt = Some(unsafe { Box::from_raw(state_ptr) });
                continue;
            }

            // Update format/channels before `requestStart` begins firing callbacks.
            unsafe {
                (*state_ptr).format = actual_format;
                (*state_ptr).channels = actual_channels as usize;
            }

            let burst = unsafe { AAudioStream_getFramesPerBurst(stream) }.max(1);
            let cap = unsafe { AAudioStream_getBufferCapacityInFrames(stream) }.max(burst);
            let target_buf = if is_bp || actual_sharing == AAUDIO_SHARING_MODE_SHARED {
                (actual_rate / 20).max(burst * 2).min(cap)
            } else {
                (burst * 4).min(cap)
            };
            unsafe {
                AAudioStream_setBufferSizeInFrames(stream, target_buf);
            }
            let actual_buf = unsafe { AAudioStream_getBufferSizeInFrames(stream) }.max(burst);
            let latency_ms = (actual_buf as u64 * 1000 / actual_rate as u64) as u32;

            let start_rc = unsafe { AAudioStream_requestStart(stream) };
            if start_rc != AAUDIO_OK {
                log::warn!("dac: AAudioStream_requestStart failed: {start_rc}");
                unsafe {
                    AAudioStream_close(stream);
                }
                state_opt = Some(unsafe { Box::from_raw(state_ptr) });
                continue;
            }

            return Some(Self {
                stream,
                state_ptr,
                device_id,
                sample_rate: actual_rate as u32,
                hardware_rate: if hw_rate > 0 { hw_rate as u32 } else { actual_rate as u32 },
                format: actual_format,
                bit_perfect: is_bp,
                exclusive: actual_sharing == AAUDIO_SHARING_MODE_EXCLUSIVE,
                latency_ms,
            });
        }

        // Dropping `state_opt` drops `Bridge`, returning `MixerSource` cleanly to `Output::slot`.
        drop(state_opt);
        None
    }
}

impl Drop for UsbDacStream {
    fn drop(&mut self) {
        if !self.state_ptr.is_null() {
            unsafe {
                (*self.state_ptr).stopped.store(true, Ordering::Release);
            }
        }
        if !self.stream.is_null() {
            unsafe {
                AAudioStream_requestStop(self.stream);
                AAudioStream_close(self.stream);
            }
            self.stream = std::ptr::null_mut();
        }
        if !self.state_ptr.is_null() {
            // SAFETY: `AAudioStream_close` has joined the callback thread, so reclaiming and
            // dropping `CallbackState` (which returns `MixerSource` via `Bridge::drop`) is safe.
            unsafe {
                drop(Box::from_raw(self.state_ptr));
            }
            self.state_ptr = std::ptr::null_mut();
        }
    }
}
