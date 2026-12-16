//! The way between Kotlin (`com.nativeytm.core.Native`) and the app.

use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::Ordering;

use jni::objects::{GlobalRef, JClass, JFloatArray, JObject, JString, JValue};
use jni::sys::{jboolean, jdouble, jint};
use jni::{JNIEnv, JavaVM};

use crate::{audio, bridge, host};

struct Kotlin {
    vm: JavaVM,
    host: GlobalRef,
}

impl Kotlin {
    /// Runs `f` with this thread attached to the JVM, and an exception it
    /// left behind taken for its message.
    fn with<T>(&self, f: impl FnOnce(&mut JNIEnv, &JObject) -> jni::errors::Result<T>) -> Result<T, String> {
        let mut env = self.vm.attach_current_thread_permanently().map_err(|e| e.to_string())?;
        let result = env.with_local_frame(16, |env| f(env, self.host.as_obj()));
        result.map_err(|error: jni::errors::Error| {
            let mut said = error.to_string();
            if env.exception_check().unwrap_or(false) {
                let thrown = env.exception_occurred();
                let _ = env.exception_clear();
                if let Ok(thrown) = thrown
                    && let Ok(message) = env.call_method(&thrown, "getMessage", "()Ljava/lang/String;", &[])
                    && let Ok(message) = message.l()
                    && !message.is_null()
                    && let Ok(message) = env.get_string(&JString::from(message))
                {
                    said = message.into();
                }
                let _ = env.exception_clear();
            }
            said
        })
    }
}

impl host::Host for Kotlin {
    fn state(&self, slice: &str, json: &str) {
        let done = self.with(|env, host| {
            let (slice, json) = (env.new_string(slice)?, env.new_string(json)?);
            env.call_method(host, "state", "(Ljava/lang/String;Ljava/lang/String;)V", &[JValue::Object(&slice), JValue::Object(&json)])?;
            Ok(())
        });
        if let Err(error) = done {
            log::warn!("state {slice}: {error}");
        }
    }

    fn call(&self, name: &str, arg: &str) -> Result<String, String> {
        self.with(|env, host| {
            let (name, arg) = (env.new_string(name)?, env.new_string(arg)?);
            let answer = env
                .call_method(host, "call", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", &[JValue::Object(&name), JValue::Object(&arg)])?
                .l()?;
            if answer.is_null() {
                return Ok(String::new());
            }
            let answer = JString::from(answer);
            Ok(env.get_string(&answer)?.into())
        })
    }
}

fn text(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_start(
    mut env: JNIEnv,
    _class: JClass,
    callbacks: JObject,
    config: JString,
    cache: JString,
    programs: JString,
    rate: jint,
    utc_offset: jint,
) {
    #[cfg(target_os = "android")]
    android_logger::init_once(android_logger::Config::default().with_max_level(log::LevelFilter::Info).with_tag("native-ytm"));
    let (config, cache, programs) = (text(&mut env, &config), text(&mut env, &cache), text(&mut env, &programs));
    let (Ok(vm), Ok(callbacks)) = (env.get_java_vm(), env.new_global_ref(callbacks)) else {
        log::error!("no way back to Kotlin");
        return;
    };
    audio::RATE.store(rate.max(8_000) as u32, Ordering::Relaxed);
    host::UTC_OFFSET.store(utc_offset, Ordering::Relaxed);
    host::set(Arc::new(Kotlin { vm, host: callbacks }), PathBuf::from(config), PathBuf::from(cache), PathBuf::from(programs));
    bridge::start();
}

/// What went wrong, or null.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_dispatch<'a>(mut env: JNIEnv<'a>, _class: JClass<'a>, json: JString<'a>) -> JString<'a> {
    let json = text(&mut env, &json);
    match bridge::dispatch(&json) {
        Ok(()) => JObject::null().into(),
        Err(error) => env.new_string(error).unwrap_or_else(|_| JObject::null().into()),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_position(_env: JNIEnv, _class: JClass) -> jdouble {
    bridge::position()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_herePosition(_env: JNIEnv, _class: JClass) -> jdouble {
    bridge::here_position()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_online(_env: JNIEnv, _class: JClass, online: jboolean) {
    host::ONLINE.store(online != 0, Ordering::SeqCst);
    crate::net::changed();
    bridge::wake();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_spectrum(env: JNIEnv, _class: JClass, out: JFloatArray, playing: jboolean) -> jboolean {
    let len = env.get_array_length(&out).unwrap_or(0).max(0) as usize;
    let mut bands = vec![0.0f32; len];
    let lit = bridge::spectrum(&mut bands, playing != 0);
    let _ = env.set_float_array_region(&out, 0, &bands);
    jboolean::from(lit)
}

/// Fills `out` with the next block to be heard (interleaved stereo).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_render(env: JNIEnv, _class: JClass, out: JFloatArray) {
    thread_local!(static BLOCK: std::cell::RefCell<Vec<f32>> = const { std::cell::RefCell::new(Vec::new()) });
    let len = env.get_array_length(&out).unwrap_or(0).max(0) as usize;
    BLOCK.with(|block| {
        let mut block = block.borrow_mut();
        block.resize(len, 0.0);
        audio::render(&mut block);
        let _ = env.set_float_array_region(&out, 0, &block);
    });
}

/// The equaliser's curve, in dB, at frequencies spaced by octaves from
/// 20 Hz to 20 kHz, for `gains` (ten bands).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_eqCurve(env: JNIEnv, _class: JClass, gains: JFloatArray, out: JFloatArray) {
    let mut bands = [0.0f32; 10];
    if env.get_float_array_region(&gains, 0, &mut bands).is_err() {
        return;
    }
    let n = env.get_array_length(&out).unwrap_or(0).max(0) as usize;
    let curve: Vec<f32> = (0..n)
        .map(|i| 20.0 * 1000f32.powf(i as f32 / (n.max(2) - 1) as f32))
        .map(|hz| crate::player::eq::response_db(&bands, hz, 48_000))
        .collect();
    let _ = env.set_float_array_region(&out, 0, &curve);
}

/// `text` as it is searched by: without case or marks, and Japanese as it
/// sounds, so "torikago" finds its song.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nativeytm_core_Native_loose<'a>(mut env: JNIEnv<'a>, _class: JClass<'a>, from: JString<'a>) -> JString<'a> {
    let from = text(&mut env, &from);
    env.new_string(crate::local::loose(&from)).unwrap_or_else(|_| JObject::null().into())
}
