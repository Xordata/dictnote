// dictnote-jni — JNI bridge between the DictNote Android app and the tinyasr engine.
// Mirrors the C API that the Windows build uses via P/Invoke (DictNote.cs / Native class).
// GPL-3.0-or-later, like tinyasr.

use jni::objects::{JClass, JFloatArray, JString, ReleaseMode};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;
use std::ffi::{c_char, c_void, CString};
use std::ptr;

pub mod engine;
mod marian;
mod spm;
mod with_tracing;

// force-link the engine crate: its #[no_mangle] C symbols are resolved via the extern block below
use tinyasr as _;

// ---- tinyasr C API (exported by the linked crate, feature c-api) ----
extern "C" {
    fn tinyasr_version() -> u32;
    fn tinyasr_load_file(asr_path: *const c_char, vad_path: *const c_char, err: *mut c_char, err_len: usize) -> *mut c_void;
    fn tinyasr_set_para_file(m: *mut c_void, para_path: *const c_char, err: *mut c_char, err_len: usize) -> i32;
    fn tinyasr_set_threads(m: *mut c_void, threads: u32);
    fn tinyasr_free(m: *mut c_void);
    fn tinyasr_lang_count(m: *const c_void) -> u32;
    fn tinyasr_lang(m: *const c_void, i: u32) -> *const c_char;
    fn tinyasr_session_new(m: *const c_void, lang: *const c_char, clock: *const c_void, beam: u32, low_cpu: i32, err: *mut c_char, err_len: usize) -> *mut c_void;
    fn tinyasr_session_push(s: *mut c_void, pcm: *const f32, n: usize) -> *const c_char;
    fn tinyasr_session_finish(s: *mut c_void) -> *const c_char;
    fn tinyasr_session_free(s: *mut c_void);
    fn tinylid_load(model: *const u8, len: usize) -> *mut c_void;
    fn tinylid_free(h: *mut c_void);
    fn tinylid_set_vad(m: *mut c_void, vad: *const u8, len: usize) -> i32;
    fn tinylid_detect(m: *const c_void, audio: *const f32, n: usize, candidates: *const c_char, lang_out: *mut c_char, lang_len: usize, p_out: *mut f32) -> i32;
    fn tinyasr_file_new(m: *const c_void, lang: *const c_char, beam: u32, err: *mut c_char, err_len: usize) -> *mut c_void;
    fn tinyasr_file_push(f: *mut c_void, pcm: *const f32, n: usize);
    fn tinyasr_file_finish(f: *mut c_void);
    fn tinyasr_file_next(f: *mut c_void) -> *const c_char;
    fn tinyasr_file_free(f: *mut c_void);
}

fn cstr(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_default()
}

fn throw(env: &mut JNIEnv, msg: &str) {
    let _ = env.throw(format!("java/lang/Exception: {}", msg));
}

fn get_str(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|x| x.into()).unwrap_or_default()
}

// ---- big-core pinning (Android EAS), per tinyasr.h mobile recipe ----
// Источник иерархии: /sys/.../cpuN/capacity (EAS), при отсутствии — scaling_max_freq
// (ядро «большое», если его max >= 90% от максимального по всем). Pin + count для set_threads.
#[cfg(target_os = "android")]
unsafe fn pin_big_cores() -> i32 {
    let ncpu = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).min(32);
    let mut caps: Vec<u32> = Vec::new();
    for cpu in 0..ncpu {
        let cap = format!("/sys/devices/system/cpu/cpu{}/capacity", cpu);
        if let Ok(s) = std::fs::read_to_string(&cap) {
            caps.push(s.trim().parse().unwrap_or(0));
        } else {
            break;
        }
    }
    if caps.is_empty() {
        // нет EAS-capacity (например, новые ядра без CONFIG_ENERGY_MODEL): берём по максимальной частоте
        for cpu in 0..ncpu {
            let f = format!("/sys/devices/system/cpu/cpu{}/cpufreq/scaling_max_freq", cpu);
            match std::fs::read_to_string(&f) {
                Ok(s) => caps.push(s.trim().parse().unwrap_or(0)),
                Err(_) => caps.push(0),
            }
        }
    }
    let max = caps.iter().copied().max().unwrap_or(0);
    if max == 0 {
        return ncpu.min(4) as i32; // ничего не узнали: не пинним, но даём движку несколько потоков
    }
    let mut set: libc::cpu_set_t = std::mem::zeroed();
    let mut big = 0i32;
    for (i, c) in caps.iter().enumerate() {
        if (*c as u64) * 10 >= (max as u64) * 9 {
            libc::CPU_SET(i, &mut set);
            big += 1;
        }
    }
    if big > 0 {
        libc::sched_setaffinity(0, std::mem::size_of::<libc::cpu_set_t>(), &set);
    }
    big.max(1)
}

#[cfg(not(target_os = "android"))]
unsafe fn pin_big_cores() -> i32 {
    1
}

// ============================ JNI surface ============================
// Java side: world.xor.dictnote.Native

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeVersion(_env: JNIEnv, _cls: JClass) -> jint {
    (unsafe { tinyasr_version() }) as jint
}

/// Load models: asr (.tzf), vad (.onnx), para (.tpar, may be ""). Returns handle; throws on error.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeLoadModels(mut env: JNIEnv, _cls: JClass, asr: JString, vad: JString, para: JString) -> jlong {
    let asr_p = get_str(&mut env, &asr);
    let vad_p = get_str(&mut env, &vad);
    let para_p = get_str(&mut env, &para);
    let mut err = [0u8; 256];
    let m = unsafe {
        tinyasr_load_file(cstr(&asr_p).as_ptr(), cstr(&vad_p).as_ptr(), err.as_mut_ptr() as *mut c_char, err.len())
    };
    if m.is_null() {
        throw(&mut env, &read_err(&err));
        return 0;
    }
    if !para_p.is_empty() {
        let mut err2 = [0u8; 256];
        unsafe { tinyasr_set_para_file(m, cstr(&para_p).as_ptr(), err2.as_mut_ptr() as *mut c_char, err2.len()) };
    }
    m as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFreeModels(_env: JNIEnv, _cls: JClass, m: jlong) {
    unsafe { tinyasr_free(m as *mut c_void) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeSetThreads(_env: JNIEnv, _cls: JClass, m: jlong, n: jint) {
    unsafe { tinyasr_set_threads(m as *mut c_void, n.max(1) as u32) }
}

/// Pin the calling thread to big cores; returns the core count to pass to setThreads.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativePinBigCores(_env: JNIEnv, _cls: JClass) -> jint {
    unsafe { pin_big_cores() }
}

/// Language codes of the loaded model (for the "auto" candidate list).
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeLangs(mut env: JNIEnv, _cls: JClass, m: jlong) -> jni::sys::jobjectArray {
    let n = unsafe { tinyasr_lang_count(m as *const c_void) };
    let mut out: Vec<String> = Vec::new();
    for i in 0..n {
        let p = unsafe { tinyasr_lang(m as *const c_void, i) };
        if !p.is_null() {
            out.push(unsafe { std::ffi::CStr::from_ptr(p) }.to_string_lossy().into_owned());
        }
    }
    let cls = match env.find_class("java/lang/String") {
        Ok(c) => c,
        Err(_) => return ptr::null_mut(),
    };
    let empty = match env.new_string("") {
        Ok(s) => s,
        Err(_) => return ptr::null_mut(),
    };
    let arr = match env.new_object_array(out.len() as i32, &cls, &empty) {
        Ok(a) => a,
        Err(_) => return ptr::null_mut(),
    };
    for (i, s) in out.iter().enumerate() {
        if let Ok(js) = env.new_string(s) {
            let _ = env.set_object_array_element(&arr, i as i32, &js);
        }
    }
    arr.into_raw()
}

/// Start a live session for one language. Throws with the reason if the model lacks it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeSessionNew(mut env: JNIEnv, _cls: JClass, m: jlong, lang: JString, low_cpu: jboolean) -> jlong {
    let lang_s = get_str(&mut env, &lang);
    let mut err = [0u8; 256];
    let s = unsafe {
        tinyasr_session_new(m as *const c_void, cstr(&lang_s).as_ptr(), ptr::null(), 0, if low_cpu == JNI_TRUE { 1 } else { 0 }, err.as_mut_ptr() as *mut c_char, err.len())
    };
    if s.is_null() {
        throw(&mut env, &read_err(&err));
        return 0;
    }
    s as jlong
}

/// Push 16 kHz mono float PCM; returns the events JSON array string (or null).
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeSessionPush(mut env: JNIEnv, _cls: JClass, s: jlong, pcm: JFloatArray) -> jstring {
    let elems = match unsafe { env.get_array_elements(&pcm, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return ptr::null_mut(),
    };
    let json = unsafe { tinyasr_session_push(s as *mut c_void, elems.as_ptr() as *const f32, elems.len()) };
    drop(elems); // json lives in the session buffer, not in the array
    unsafe { cstr_to_jstring(&mut env, json) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeSessionFinish(mut env: JNIEnv, _cls: JClass, s: jlong) -> jstring {
    let json = unsafe { tinyasr_session_finish(s as *mut c_void) };
    unsafe { cstr_to_jstring(&mut env, json) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeSessionFree(_env: JNIEnv, _cls: JClass, s: jlong) {
    unsafe { tinyasr_session_free(s as *mut c_void) }
}

/// Load the language-ID model (needs vad for speech trimming).
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeLidLoad(mut env: JNIEnv, _cls: JClass, lid_path: JString, vad_path: JString) -> jlong {
    let lid_p = get_str(&mut env, &lid_path);
    let vad_p = get_str(&mut env, &vad_path);
    let lid_bytes = match std::fs::read(&lid_p) {
        Ok(b) => b,
        Err(e) => {
            throw(&mut env, &format!("lid: {}", e));
            return 0;
        }
    };
    let vad_bytes = match std::fs::read(&vad_p) {
        Ok(b) => b,
        Err(e) => {
            throw(&mut env, &format!("vad: {}", e));
            return 0;
        }
    };
    let h = unsafe { tinylid_load(lid_bytes.as_ptr(), lid_bytes.len()) };
    if h.is_null() {
        throw(&mut env, "tinylid_load failed");
        return 0;
    }
    unsafe { tinylid_set_vad(h, vad_bytes.as_ptr(), vad_bytes.len()) };
    h as jlong
}

/// Detect a language among `candidates` (comma-separated codes). Returns "code p" or null (no speech / error).
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeLidDetect(mut env: JNIEnv, _cls: JClass, h: jlong, audio: JFloatArray, candidates: JString) -> jstring {
    let cands = get_str(&mut env, &candidates);
    let cc = cstr(&cands);
    let elems = match unsafe { env.get_array_elements(&audio, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return ptr::null_mut(),
    };
    let mut lang_out = [0u8; 32];
    let mut p_out = 0f32;
    let rc = unsafe {
        tinylid_detect(h as *const c_void, elems.as_ptr() as *const f32, elems.len(), cc.as_ptr(), lang_out.as_mut_ptr() as *mut c_char, lang_out.len(), &mut p_out)
    };
    drop(elems);
    if rc != 1 {
        return ptr::null_mut();
    }
    let code = String::from_utf8_lossy(&lang_out).trim_end_matches('\0').to_string();
    let res = format!("{} {}", code, p_out);
    env.new_string(res).map(|s| s.into_raw()).unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFreeLid(_env: JNIEnv, _cls: JClass, h: jlong) {
    unsafe { tinylid_free(h as *mut c_void) }
}

// ---- file transcription (sliding window, ~57x realtime) ----

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFileNew(mut env: JNIEnv, _cls: JClass, m: jlong, lang: JString) -> jlong {
    let lang_s = get_str(&mut env, &lang);
    let mut err = [0u8; 256];
    let f = unsafe { tinyasr_file_new(m as *const c_void, cstr(&lang_s).as_ptr(), 0, err.as_mut_ptr() as *mut c_char, err.len()) };
    if f.is_null() {
        throw(&mut env, &read_err(&err));
        return 0;
    }
    f as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFilePush(mut env: JNIEnv, _cls: JClass, f: jlong, pcm: JFloatArray) {
    let elems = match unsafe { env.get_array_elements(&pcm, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return,
    };
    unsafe { tinyasr_file_push(f as *mut c_void, elems.as_ptr() as *const f32, elems.len()) };
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFileFinish(_env: JNIEnv, _cls: JClass, f: jlong) {
    unsafe { tinyasr_file_finish(f as *mut c_void) }
}

/// The next piece's final words (JSON array of {text,start,end}) or null when more audio is needed / done.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFileNext(mut env: JNIEnv, _cls: JClass, f: jlong) -> jstring {
    let json = unsafe { tinyasr_file_next(f as *mut c_void) };
    unsafe { cstr_to_jstring(&mut env, json) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeFileFree(_env: JNIEnv, _cls: JClass, f: jlong) {
    unsafe { tinyasr_file_free(f as *mut c_void) }
}

// ---- helpers ----
fn read_err(buf: &[u8]) -> String {
    let n = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
    String::from_utf8_lossy(&buf[..n]).into_owned()
}

unsafe fn cstr_to_jstring(env: &mut JNIEnv, p: *const c_char) -> jstring {
    if p.is_null() {
        return ptr::null_mut();
    }
    let s = std::ffi::CStr::from_ptr(p).to_string_lossy().into_owned();
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(ptr::null_mut())
}

// ============================ перевод (Marian/OPUS через candle) ============================

/// Загрузить пару из каталога pack. Handle или бросок с причиной.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeTranslLoad(mut env: JNIEnv, _cls: JClass, dir: JString) -> jlong {
    let dir_s = get_str(&mut env, &dir);
    match engine::load(&dir_s) {
        Ok(t) => Box::into_raw(Box::new(t)) as jlong,
        Err(e) => {
            throw(&mut env, &format!("{e:#}"));
            0
        }
    }
}

/// Перевести текст (многострочный — построчно). null + исключение при ошибке.
#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeTranslTranslate(mut env: JNIEnv, _cls: JClass, h: jlong, text: JString) -> jstring {
    let text_s = get_str(&mut env, &text);
    let t = unsafe { &mut *(h as *mut engine::Transl) };
    match t.translate(&text_s) {
        Ok(s) => env.new_string(s).map(|s| s.into_raw()).unwrap_or(ptr::null_mut()),
        Err(e) => {
            throw(&mut env, &format!("{e:#}"));
            ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_world_xor_dictnote_Native_nativeTranslFree(_env: JNIEnv, _cls: JClass, h: jlong) {
    if h != 0 {
        unsafe { drop(Box::from_raw(h as *mut engine::Transl)) }
    }
}
