//! AMLL ABI v3. The JVM owns UI and transport memory; Rust owns algorithms and registered scenes.
mod algorithms;
mod clock;
mod color;
mod fluid;

use std::collections::HashMap;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Mutex, OnceLock};

type Result<T> = std::result::Result<T, ()>;
const MAGIC: &[u8; 4] = b"AMLL";
const VERSION: u16 = 3;
const SCHEMA: u32 = 0x414D4C33;
const HEADER: usize = 24;
const MAX_PACKET: usize = 8 * 1024 * 1024;

#[derive(Default)]
struct Cabinet {
    counter: i64,
    timelines: HashMap<i64, algorithms::Timeline>,
    flows: HashMap<i64, fluid::Fluid>,
    displays: HashMap<i64, clock::Display>,
    rates: HashMap<i64, clock::Rate>,
}
static CABINET: OnceLock<Mutex<Cabinet>> = OnceLock::new();
fn cabinet() -> Result<std::sync::MutexGuard<'static, Cabinet>> {
    CABINET.get_or_init(Default::default).lock().map_err(|_| ())
}

fn checksum(bytes: &[u8]) -> u32 {
    bytes.iter().fold(0x811c9dc5, |h, b| {
        (h ^ u32::from(*b)).wrapping_mul(0x01000193)
    })
}

struct Reader<'a>(&'a [u8]);
impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        let (a, b) = self.0.split_at_checked(n).ok_or(())?;
        self.0 = b;
        Ok(a)
    }
    fn u8(&mut self) -> Result<u8> {
        Ok(self.take(1)?[0])
    }
    fn u16(&mut self) -> Result<u16> {
        Ok(u16::from_le_bytes(self.take(2)?.try_into().unwrap()))
    }
    fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_le_bytes(self.take(4)?.try_into().unwrap()))
    }
    fn i32(&mut self) -> Result<i32> {
        Ok(self.u32()? as i32)
    }
    fn i64(&mut self) -> Result<i64> {
        Ok(i64::from_le_bytes(self.take(8)?.try_into().unwrap()))
    }
    fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_bits(self.u32()?))
    }
    fn f64(&mut self) -> Result<f64> {
        Ok(f64::from_bits(self.i64()? as u64))
    }
    fn string(&mut self) -> Result<&'a str> {
        let n = self.u32()? as usize;
        std::str::from_utf8(self.take(n)?).map_err(|_| ())
    }
    fn end(&self) -> Result<()> {
        if self.0.is_empty() { Ok(()) } else { Err(()) }
    }
}

#[derive(Default)]
struct Body(Vec<u8>);
impl Body {
    fn u8(&mut self, v: u8) {
        self.0.push(v);
    }
    fn i32(&mut self, v: i32) {
        self.0.extend(v.to_le_bytes());
    }
    fn i64(&mut self, v: i64) {
        self.0.extend(v.to_le_bytes());
    }
    fn f32(&mut self, v: f32) {
        self.0.extend(v.to_le_bytes());
    }
    fn f64(&mut self, v: f64) {
        self.0.extend(v.to_le_bytes());
    }
}

fn dispatch(op: u16, mut r: Reader<'_>) -> Result<Body> {
    let mut out = Body::default();
    match op {
        1 => {
            // docket receipt: prove the version, schema, and dispatch are all from the packaged native library
            r.end()?;
            out.i32(SCHEMA as i32);
        }
        10 => {
            let n = r.u32()? as usize;
            if n > 100_000 {
                return Err(());
            }
            let mut lines = Vec::with_capacity(n);
            for _ in 0..n {
                lines.push(algorithms::Line {
                    group: r.i32()?,
                    start: r.i64()?,
                    end: r.i64()?,
                    background: r.u8()? != 0,
                });
            }
            r.end()?;
            let timeline = algorithms::Timeline::new(lines);
            out.i32(timeline.groups.len() as i32);
            for g in &timeline.groups {
                out.i32(g.id);
                out.i64(g.start);
                out.i64(g.end);
                out.i32(g.lines.len() as i32);
                for &i in &g.lines {
                    out.i32(i as i32);
                }
            }
            let mut c = cabinet()?;
            c.counter += 1;
            let id = c.counter;
            c.timelines.insert(id, timeline);
            let mut receipt = Body::default();
            receipt.i64(id);
            receipt.0.extend(out.0);
            out = receipt;
        }
        11 => {
            let id = r.i64()?;
            let time = r.i64()?;
            r.end()?;
            let c = cabinet()?;
            let (active, focus, gap) = c.timelines.get(&id).ok_or(())?.frame(time);
            out.i32(focus as i32);
            out.i32(active.len() as i32);
            for i in active {
                out.i32(i as i32);
            }
            if let Some((start, end, next)) = gap {
                out.u8(1);
                out.i64(start);
                out.i64(end);
                out.i32(next as i32);
            } else {
                out.u8(0);
            }
        }
        12 => {
            let id = r.i64()?;
            r.end()?;
            cabinet()?.timelines.remove(&id);
        }
        20 => {
            let preferred = r.string()?;
            let n = r.u32()? as usize;
            if n > 100_000 {
                return Err(());
            }
            let mut candidates = Vec::with_capacity(n);
            for _ in 0..n {
                candidates.push((r.string()?, r.u8()? != 0));
            }
            r.end()?;
            out.i32(algorithms::translation(preferred, &candidates).map_or(-1, |i| i as i32));
        }
        21 => {
            let value = r.string()?;
            let rate = r.f64()?;
            let ticks = r.f64()?;
            r.end()?;
            out.i64(algorithms::ttml_time(value, rate, ticks).unwrap_or(-1));
        }
        22 => {
            let rgb = r.i32()?;
            r.end()?;
            for v in algorithms::from_rgb(rgb) {
                out.f64(v);
            }
        }
        23 => {
            let a = r.f64()?;
            let b = r.f64()?;
            let l = r.f64()?;
            let c = r.f64()?;
            r.end()?;
            out.i32(algorithms::to_rgb(a, b, l, c));
        }
        24 => {
            let p = r.f32()?;
            let x1 = r.f32()?;
            let y1 = r.f32()?;
            let x2 = r.f32()?;
            let y2 = r.f32()?;
            r.end()?;
            out.f32(algorithms::bezier(p, x1, y1, x2, y2));
        }
        25 => {
            let x = r.f32()?;
            let speed = r.f32()?;
            let target = r.f32()?;
            let stiffness = r.f32()?;
            let damping = r.f32()?;
            let seconds = r.f64()?;
            r.end()?;
            let (x, speed) = algorithms::spring(x, speed, target, stiffness, damping, seconds);
            out.f32(x);
            out.f32(speed);
        }
        26 => {
            let duration = r.f32()?;
            let elapsed = r.f32()?;
            let timed = r.u8()? != 0;
            let background = r.u8()? != 0;
            let last = r.u8()? != 0;
            let eligible = r.u8()? != 0;
            let anchor = r.i32()?;
            let count = r.i32()?;
            let index = r.i32()?;
            r.end()?;
            for value in algorithms::word(
                duration, elapsed, timed, background, last, eligible, anchor, count, index,
            ) {
                out.f32(value);
            }
        }
        28 => {
            let remaining = r.f64()?;
            let hold = r.f64()?;
            let elapsed = r.f64()?;
            r.end()?;
            for v in algorithms::interlude(remaining, hold, elapsed) {
                out.f32(v);
            }
        }
        29 => {
            let count = r.u32()? as usize;
            if count > 100_000 {
                return Err(());
            }
            let mut words = Vec::with_capacity(count);
            for _ in 0..count {
                words.push((r.i64()?, r.i64()?));
            }
            let syllables = r.u32()? as usize;
            if syllables > 100_000 {
                return Err(());
            }
            for _ in 0..syllables {
                let start = r.i64()?;
                let end = r.i64()?;
                out.i32(algorithms::link_syllable(start, end, &words).map_or(-1, |i| i as i32));
            }
            r.end()?;
        }
        33 => {
            let extension = r.string()?;
            r.end()?;
            out.i32(algorithms::cover_demuxer(extension).unwrap_or(-1));
        }
        30 => {
            r.end()?;
            let mut c = cabinet()?;
            c.counter += 1;
            let id = c.counter;
            c.flows.insert(id, fluid::Fluid::new());
            out.i64(id);
        }
        31 => {
            let id = r.i64()?;
            let seconds = r.f32()?;
            let n = r.u32()? as usize;
            if n > 12 {
                return Err(());
            }
            let mut input = Vec::with_capacity(n);
            for _ in 0..n {
                let row = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
                if row.iter().any(|v| !v.is_finite() || v.abs() > 8.0) {
                    return Err(());
                }
                input.push(row);
            }
            r.end()?;
            if !seconds.is_finite() || seconds < 0.0 {
                return Err(());
            }
            let mut c = cabinet()?;
            let f = c.flows.get_mut(&id).ok_or(())?;
            let prior = f.revision;
            f.advance(seconds, input);
            out.u8(u8::from(f.visible));
            out.i64(f.revision);
            out.u8(u8::from(f.pending()));
            out.u8(u8::from(f.revision != prior));
            if f.revision != prior {
                for b in f.bounds {
                    out.f32(b);
                }
                out.0.extend_from_slice(&f.pixels);
            }
        }
        32 => {
            let id = r.i64()?;
            r.end()?;
            cabinet()?.flows.remove(&id);
        }
        40 | 43 => {
            r.end()?;
            let mut c = cabinet()?;
            c.counter += 1;
            let id = c.counter;
            if op == 40 {
                c.displays.insert(id, clock::Display::default());
            } else {
                c.rates.insert(id, clock::Rate::default());
            }
            out.i64(id);
        }
        41 => {
            let id = r.i64()?;
            let raw = r.i64()?;
            let t = r.i64()?;
            let playing = r.u8()?;
            let generation = r.i64()?;
            let rate = r.f32()?;
            r.end()?;
            let mut c = cabinet()?;
            let (pos, rate, jump) = c
                .displays
                .get_mut(&id)
                .ok_or(())?
                .sample(raw, t, playing, generation, rate);
            out.i64(pos);
            out.f32(rate);
            out.u8(u8::from(jump));
        }
        42 | 47 => {
            let id = r.i64()?;
            r.end()?;
            if op == 42 {
                cabinet()?.displays.remove(&id);
            } else {
                cabinet()?.rates.remove(&id);
            }
        }
        44 | 45 | 46 => {
            let id = r.i64()?;
            // Validate the entire document before altering a registered clock.
            let mut c = cabinet()?;
            let rate = c.rates.get_mut(&id).ok_or(())?;
            let changed = match op {
                44 => {
                    let value = r.f64()?;
                    r.end()?;
                    rate.use_rate(value);
                    false
                }
                45 => {
                    let pos = r.i64()?;
                    let t = r.i64()?;
                    let clear = r.u8()? != 0;
                    r.end()?;
                    rate.reset(pos, t, clear);
                    false
                }
                _ => {
                    let pos = r.i64()?;
                    let t = r.i64()?;
                    r.end()?;
                    rate.observe(pos, t)
                }
            };
            out.f64(rate.rate);
            if op == 46 {
                out.u8(u8::from(changed));
            }
        }
        _ => return Err(()),
    }
    Ok(out)
}

fn encode(op: u16, serial: u32, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(HEADER + payload.len());
    out.extend(MAGIC);
    out.extend(VERSION.to_le_bytes());
    out.extend(op.to_le_bytes());
    out.extend(SCHEMA.to_le_bytes());
    out.extend(serial.to_le_bytes());
    out.extend((payload.len() as u32).to_le_bytes());
    out.extend(checksum(payload).to_le_bytes());
    out.extend(payload);
    out
}

fn broker(packet: &[u8], cap: usize) -> Result<Vec<u8>> {
    let mut r = Reader(packet);
    if r.take(4)? != MAGIC || r.u16()? != VERSION {
        return Err(());
    }
    let op = r.u16()?;
    if r.u32()? != SCHEMA {
        return Err(());
    }
    let serial = r.u32()?;
    let n = r.u32()? as usize;
    let signature = r.u32()?;
    let body = r.take(n)?;
    r.end()?;
    if signature != checksum(body) {
        return Err(());
    }
    // Reject a too-small response area before dispatching stateful operations.
    let minimum = match op {
        10 => 12 + 28 * (Reader(body).u32()? as usize),
        11 => 29,
        31 => 11 + 16 + fluid::SIZE * fluid::SIZE * 4,
        12 | 32 | 42 | 47 => 0,
        1 | 20 | 23 | 24 | 33 => 4,
        29 => 0,
        21 | 25 | 30 | 40 | 43 | 44 | 45 => 8,
        41 => 13,
        46 => 9,
        22 | 26 | 28 => 24,
        _ => return Err(()),
    };
    if cap < HEADER + minimum {
        return Err(());
    }
    let data = dispatch(op, Reader(body))?;
    Ok(encode(op | 0x8000, serial, &data.0))
}

/// Entry point for the Java Foreign Function & Memory linker.
/// # Safety
/// Request and response must be valid for their respective lengths, readable/writable and disjoint.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn amll_v3_rpc(
    request: *const u8,
    len: i32,
    response: *mut u8,
    capacity: i32,
) -> i32 {
    if request.is_null()
        || response.is_null()
        || !(HEADER..=MAX_PACKET).contains(&(len as usize))
        || !(HEADER..=MAX_PACKET).contains(&(capacity as usize))
    {
        return -1;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: the Kotlin call site passes two disjoint live FFM allocations.
        let packet = unsafe { std::slice::from_raw_parts(request, len as usize) };
        let reply = broker(packet, capacity as usize)?;
        if reply.len() > capacity as usize {
            return Err(());
        }
        // SAFETY: response has capacity bytes; the source is a distinct Rust Vec.
        unsafe { std::ptr::copy_nonoverlapping(reply.as_ptr(), response, reply.len()) };
        Ok(reply.len() as i32)
    }));
    match result {
        Ok(Ok(n)) => n,
        Ok(Err(())) => -2,
        Err(_) => -3,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn ministerial_stamp_rejects_tampering() {
        let mut req = encode(21, 7, &[0; 20]);
        *req.last_mut().unwrap() = 3;
        assert!(broker(&req, 32).is_err());
        let response = broker(&encode(1, 19, &[]), 28).unwrap();
        assert_eq!(&response[12..16], &19u32.to_le_bytes());
        assert_eq!(&response[24..], &SCHEMA.to_le_bytes());
        assert!(broker(&encode(1, 19, &[]), 27).is_err());
    }
}
