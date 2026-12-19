use super::{
    beats::Grid,
    copy_samples,
    pcm::{Command, Output, Transport},
    volume::{random_percent, Session},
};
use crate::{guard, handles::Store, Result};
use jni::{
    objects::{JByteArray, JFloatArray, JObject, JValue},
    JNIEnv,
};

static SESSIONS: Store<Session> = Store::new();

fn transport(position: i64, generation: i64, playing: u8, stored: f32) -> Transport {
    Transport {
        position,
        generation,
        playing: playing != 0,
        stored,
    }
}

// Production draws are local. Tests inject a deterministic sequence for waveform and routing checks.
fn next(env: &mut JNIEnv, source: &JObject, previous: Option<i32>) -> Result<i32> {
    if source.is_null() {
        Ok(random_percent(previous))
    } else {
        Ok(env
            .call_method(
                source,
                "draw",
                "(I)I",
                &[JValue::Int(previous.unwrap_or(-1))],
            )?
            .i()?)
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_create(
    mut env: JNIEnv,
    _: JObject,
) -> i64 {
    guard(&mut env, |_| SESSIONS.insert(Session::default()))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| SESSIONS.remove(id))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_tick(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    position: i64,
    generation: i64,
    playing: u8,
    stored: f32,
    scanning: u8,
    source: JObject,
    route: JFloatArray,
) -> u8 {
    guard(&mut env, |env| {
        SESSIONS.with(id, |session| {
            let scan = session.tick(
                transport(position, generation, playing, stored),
                scanning != 0,
                |previous| next(env, &source, previous),
            )?;
            env.set_float_array_region(&route, 0, &session.route())?;
            Ok(scan as u8)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_calibrate(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    position: i64,
    generation: i64,
    period: f64,
    first: f64,
    estimated: u8,
) {
    guard(&mut env, |_| {
        SESSIONS.with(id, |session| {
            session.calibrate(
                generation,
                position,
                Grid {
                    period,
                    first,
                    estimated: estimated != 0,
                },
            )
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_attach(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    rate: i32,
    channels: i32,
) -> i32 {
    guard(&mut env, |_| {
        SESSIONS.with(id, |session| {
            let output = Output::new(rate, channels)?;
            let count = output.pcm.len() / 2;
            session.output = Some(output);
            Ok(count as i32)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_poll(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    position: i64,
    generation: i64,
    playing: u8,
    stored: f32,
    queued: i32,
    ready: u8,
    now: i64,
    route: JFloatArray,
) -> i64 {
    guard(&mut env, |env| {
        SESSIONS.with(id, |session| {
            let poll = session.poll(
                transport(position, generation, playing, stored),
                queued,
                ready != 0,
                now,
            )?;
            env.set_float_array_region(&route, 0, &session.route())?;
            Ok(match poll.command {
                Command::Seek(ms) => ms,
                Command::Discard => i64::MIN + 1,
                Command::Read => i64::MIN,
                Command::Wait(ms) => -ms,
            })
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_render(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    position: i64,
    generation: i64,
    playing: u8,
    stored: f32,
    samples: JFloatArray,
    count: i32,
    pcm: JByteArray,
    now: i64,
    source: JObject,
    route: JFloatArray,
) -> u8 {
    guard(&mut env, |env| {
        SESSIONS.with(id, |session| {
            let output = session.output.as_mut().ok_or("no audio device")?;
            if count < 0 || count as usize > output.pcm.len() / 2 {
                return Err("invalid decoded block size".into());
            }
            copy_samples(env, &samples, count as usize, &mut output.input)?;
            let block = session.render(
                transport(position, generation, playing, stored),
                now,
                |previous| next(env, &source, previous),
            )?;
            let Some(block) = block else {
                return Ok(0);
            };
            env.set_byte_array_region(&pcm, 0, block)?;
            env.set_float_array_region(&route, 0, &session.route())?;
            Ok(1)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeVolume_detach(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    stored: f32,
    closing: u8,
    route: JFloatArray,
) {
    guard(&mut env, |env| {
        SESSIONS.with(id, |session| {
            session.detach(stored, closing != 0);
            env.set_float_array_region(&route, 0, &session.route())?;
            Ok(())
        })
    })
}
