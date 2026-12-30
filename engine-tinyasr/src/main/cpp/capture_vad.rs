//! Share only immutable capture weights. Each microphone opening owns a fresh recurrent state.
use std::sync::OnceLock;
use tinyasr::{Vad, VadState};

static CAPTURE: OnceLock<Vad> = OnceLock::new();

// SAFETY: JNI pins the verified asset for this call. Vad owns the decoded weights.
#[unsafe(no_mangle)]
unsafe extern "C" fn capture_prepare(bytes: *const u8, size: usize) -> bool {
    if CAPTURE.get().is_none() {
        let model = Vad::from_onnx(unsafe { std::slice::from_raw_parts(bytes, size) });
        let Ok(model) = model else { return false };
        let _ = CAPTURE.set(model);
    }
    true
}

#[unsafe(no_mangle)]
extern "C" fn capture_open() -> *mut VadState {
    if CAPTURE.get().is_none() {
        return std::ptr::null_mut();
    }
    Box::into_raw(Box::new(VadState::new()))
}

// SAFETY: one reader owns the state until close. JNI copies exactly 512 floats.
#[unsafe(no_mangle)]
unsafe extern "C" fn capture_score(state: &mut VadState, frame: *const f32) -> f32 {
    let frame = unsafe { std::slice::from_raw_parts(frame, 512) };
    CAPTURE.get().unwrap().chunk(state, frame)
}

// SAFETY: the owning segmenter closes the stream once, after the last score call.
#[unsafe(no_mangle)]
unsafe extern "C" fn capture_close(state: *mut VadState) {
    drop(unsafe { Box::from_raw(state) });
}
