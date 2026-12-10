//! The host supplies no Compose surface. All widgets below are Win32/GDI and owned by Rust.
use crate::{
    color,
    fluid::{Fluid, SIZE},
    mod_state::{self, Snapshot},
};
use std::{
    cell::RefCell,
    mem::zeroed,
    ptr,
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

type Handle = isize;
#[repr(C)]
#[derive(Clone, Copy)]
struct Rect {
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
}
#[repr(C)]
struct Paint {
    dc: Handle,
    erase: i32,
    rect: Rect,
    restore: i32,
    update: i32,
    reserved: [u8; 32],
}
#[repr(C)]
struct Class {
    style: u32,
    proc: extern "system" fn(Handle, u32, usize, isize) -> isize,
    extra_class: i32,
    extra_window: i32,
    instance: Handle,
    icon: Handle,
    cursor: Handle,
    background: Handle,
    menu: *const u16,
    name: *const u16,
}
#[repr(C)]
struct Point {
    x: i32,
    y: i32,
}
#[repr(C)]
struct Msg {
    hwnd: Handle,
    message: u32,
    wparam: usize,
    lparam: isize,
    time: u32,
    pos: Point,
    private: u32,
}
#[repr(C)]
struct Size {
    cx: i32,
    cy: i32,
}

#[link(name = "user32")]
unsafe extern "system" {
    fn RegisterClassW(class: *const Class) -> u16;
    fn UnregisterClassW(name: *const u16, instance: Handle) -> i32;
    fn CreateWindowExW(
        ex: u32,
        class: *const u16,
        title: *const u16,
        style: u32,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        parent: Handle,
        menu: Handle,
        instance: Handle,
        param: *mut std::ffi::c_void,
    ) -> Handle;
    fn DefWindowProcW(w: Handle, m: u32, wp: usize, lp: isize) -> isize;
    fn DestroyWindow(w: Handle) -> i32;
    fn ShowWindow(w: Handle, cmd: i32) -> i32;
    fn PostQuitMessage(code: i32);
    fn GetMessageW(msg: *mut Msg, w: Handle, min: u32, max: u32) -> i32;
    fn TranslateMessage(msg: *const Msg) -> i32;
    fn DispatchMessageW(msg: *const Msg) -> isize;
    fn BeginPaint(w: Handle, p: *mut Paint) -> Handle;
    fn EndPaint(w: Handle, p: *const Paint) -> i32;
    fn GetClientRect(w: Handle, r: *mut Rect) -> i32;
    fn FillRect(dc: Handle, r: *const Rect, brush: Handle) -> i32;
    fn LoadCursorW(inst: Handle, name: *const u16) -> Handle;
    fn SetTimer(w: Handle, id: usize, ms: u32, callback: usize) -> usize;
    fn InvalidateRect(w: Handle, r: *const Rect, erase: i32) -> i32;
    fn DrawTextW(dc: Handle, text: *const u16, size: i32, rect: *mut Rect, format: u32) -> i32;
}
#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetModuleHandleW(name: *const u16) -> Handle;
}
#[link(name = "gdi32")]
unsafe extern "system" {
    fn CreateSolidBrush(c: u32) -> Handle;
    fn CreateFontW(
        h: i32,
        w: i32,
        escape: i32,
        orientation: i32,
        weight: i32,
        italic: u32,
        underline: u32,
        strike: u32,
        charset: u32,
        out: u32,
        clip: u32,
        quality: u32,
        pitch: u32,
        face: *const u16,
    ) -> Handle;
    fn SelectObject(dc: Handle, obj: Handle) -> Handle;
    fn DeleteObject(obj: Handle) -> i32;
    fn SetBkMode(dc: Handle, mode: i32) -> i32;
    fn SetTextColor(dc: Handle, color: u32) -> u32;
    fn TextOutW(dc: Handle, x: i32, y: i32, text: *const u16, count: i32) -> i32;
    fn GetTextExtentPoint32W(dc: Handle, text: *const u16, count: i32, size: *mut Size) -> i32;
    fn CreateCompatibleDC(dc: Handle) -> Handle;
    fn CreateCompatibleBitmap(dc: Handle, w: i32, h: i32) -> Handle;
    fn DeleteDC(dc: Handle) -> i32;
    fn BitBlt(
        out: Handle,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        input: Handle,
        sx: i32,
        sy: i32,
        operation: u32,
    ) -> i32;
    fn SaveDC(dc: Handle) -> i32;
    fn RestoreDC(dc: Handle, save: i32) -> i32;
    fn IntersectClipRect(dc: Handle, l: i32, t: i32, r: i32, b: i32) -> i32;
}

const DESTROY: u32 = 0x0002;
const PAINT: u32 = 0x000f;
const CLOSE: u32 = 0x0010;
const ERASE: u32 = 0x0014;
const MODE_KEY: u32 = 0x0100;
const TIMER: u32 = 0x0113;
const MOUSE: u32 = 0x0200;
const SINGLE_ELLIPSIS: u32 = 0x0020 | 0x0800 | 0x8000;
const COPY: u32 = 0x00cc0020;

struct Surface {
    id: i64,
    born: Instant,
    previous: Instant,
    fluid: Fluid,
    moves: Vec<[f32; 4]>,
    last: Option<[f32; 2]>,
    small: Handle,
    normal: Handle,
    large: Handle,
}
thread_local! { static SURFACE:RefCell<Option<Surface>>=const { RefCell::new(None) }; }
fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().filter(|&v| v != 0).chain([0]).collect()
}

pub fn open(id: i64) -> Result<(), ()> {
    let (tx, rx) = mpsc::sync_channel(1);
    thread::Builder::new()
        .name("amll-rust-window".into())
        .spawn(move || {
            let class = wide(&format!("AMLLOffice_{id}_{}", std::process::id()));
            let title = wide("AMLL into SPW · 独立行政窗口");
            // SAFETY: all handles are used only on this thread; class/title strings outlive registration/creation.
            let started = unsafe {
                let instance = GetModuleHandleW(ptr::null());
                let desc = Class {
                    style: 3,
                    proc: window,
                    extra_class: 0,
                    extra_window: 0,
                    instance,
                    icon: 0,
                    cursor: LoadCursorW(0, 32512usize as *const u16),
                    background: 0,
                    menu: ptr::null(),
                    name: class.as_ptr(),
                };
                if RegisterClassW(&desc) == 0 {
                    let _ = tx.send(false);
                    return;
                }
                let face = wide("Microsoft YaHei UI");
                let font = |h: i32, weight: i32| {
                    CreateFontW(-h, 0, 0, 0, weight, 0, 0, 0, 1, 0, 0, 5, 0, face.as_ptr())
                };
                SURFACE.with(|s| {
                    *s.borrow_mut() = Some(Surface {
                        id,
                        born: Instant::now(),
                        previous: Instant::now(),
                        fluid: Fluid::new(),
                        moves: Vec::with_capacity(12),
                        last: None,
                        small: font(16_i32, 400),
                        normal: font(24_i32, 400),
                        large: font(36_i32, 700),
                    })
                });
                let w = CreateWindowExW(
                    0,
                    class.as_ptr(),
                    title.as_ptr(),
                    0x00cf0000,
                    0x80000000u32 as i32,
                    0x80000000u32 as i32,
                    860,
                    560,
                    0,
                    0,
                    instance,
                    ptr::null_mut(),
                );
                if w == 0 || SetTimer(w, 1, 33, 0) == 0 {
                    if w != 0 {
                        DestroyWindow(w);
                    }
                    let _ = tx.send(false);
                    None
                } else if tx.send(true).is_err() {
                    DestroyWindow(w);
                    None
                } else {
                    ShowWindow(w, 5);
                    Some(instance)
                }
            };
            if started.is_some() {
                // SAFETY: Win32 initializes an MSG value before we dispatch it.
                unsafe {
                    let mut m: Msg = zeroed();
                    while GetMessageW(&mut m, 0, 0, 0) > 0 {
                        TranslateMessage(&m);
                        DispatchMessageW(&m);
                    }
                }
            }
            SURFACE.with(|s| {
                if let Some(surface) = s.borrow_mut().take() {
                    // SAFETY: none of these fonts are selected into a persistent device context.
                    unsafe {
                        for h in [surface.small, surface.normal, surface.large] {
                            if h != 0 {
                                DeleteObject(h);
                            }
                        }
                    }
                }
            });
            unsafe {
                UnregisterClassW(class.as_ptr(), GetModuleHandleW(ptr::null()));
            }
        })
        .map_err(|_| ())?;
    if rx.recv_timeout(Duration::from_secs(4)).ok() == Some(true) {
        Ok(())
    } else {
        Err(())
    }
}

extern "system" fn window(w: Handle, msg: u32, wp: usize, lp: isize) -> isize {
    // Never let an unwinding Rust frame cross user32.
    std::panic::catch_unwind(|| route(w, msg, wp, lp))
        .unwrap_or_else(|_| unsafe { DefWindowProcW(w, msg, wp, lp) })
}
fn route(w: Handle, msg: u32, wp: usize, lp: isize) -> isize {
    // The callback receives a live HWND from user32.
    unsafe {
        match msg {
            ERASE => 1,
            CLOSE => {
                DestroyWindow(w);
                0
            }
            DESTROY => {
                PostQuitMessage(0);
                0
            }
            MODE_KEY if wp == 27 => {
                DestroyWindow(w);
                0
            }
            TIMER => {
                let valid =
                    SURFACE.with(|s| s.borrow().as_ref().is_some_and(|p| mod_state::live(p.id)));
                if valid {
                    InvalidateRect(w, ptr::null(), 0);
                } else {
                    DestroyWindow(w);
                }
                0
            }
            MOUSE => {
                let mut r: Rect = zeroed();
                GetClientRect(w, &mut r);
                let x = (lp as u16 as i16) as f32;
                let y = ((lp >> 16) as u16 as i16) as f32;
                let p = [
                    (x / r.right.max(1) as f32 - 0.5).clamp(-0.5, 0.5),
                    (y / r.bottom.max(1) as f32 - 0.5).clamp(-0.5, 0.5),
                ];
                SURFACE.with(|s| {
                    if let Some(surface) = s.borrow_mut().as_mut() {
                        if let Some(old) = surface.last.replace(p)
                            && old != p
                        {
                            if surface.moves.len() < 12 {
                                surface.moves.push([old[0], old[1], p[0], p[1]]);
                            } else {
                                surface.moves[11][2..].copy_from_slice(&p);
                            }
                        }
                    }
                });
                0
            }
            PAINT => {
                let mut p: Paint = zeroed();
                let target = BeginPaint(w, &mut p);
                let mut rect: Rect = zeroed();
                GetClientRect(w, &mut rect);
                let (width, height) = (rect.right, rect.bottom);
                if target != 0 && width > 0 && height > 0 {
                    let buffer = CreateCompatibleDC(target);
                    let bitmap = CreateCompatibleBitmap(target, width, height);
                    let back = if buffer != 0 && bitmap != 0 {
                        SelectObject(buffer, bitmap)
                    } else {
                        0
                    };
                    let dc = if back != 0 && back != -1 {
                        buffer
                    } else {
                        target
                    };
                    SURFACE.with(|s| {
                        if let Some(ui) = s.borrow_mut().as_mut() {
                            if let Some(frame) = mod_state::snapshot(ui.id) {
                                draw(ui, &frame, dc, width, height);
                            }
                        }
                    });
                    if dc == buffer {
                        BitBlt(target, 0, 0, width, height, buffer, 0, 0, COPY);
                        SelectObject(buffer, back);
                    }
                    if bitmap != 0 {
                        DeleteObject(bitmap);
                    }
                    if buffer != 0 {
                        DeleteDC(buffer);
                    }
                }
                EndPaint(w, &p);
                0
            }
            _ => DefWindowProcW(w, msg, wp, lp),
        }
    }
}

fn colorref(rgb: i32) -> u32 {
    let rgb = rgb as u32;
    ((rgb >> 16) & 255) | (rgb & 0xff00) | ((rgb & 255) << 16)
}
fn solid(dc: Handle, rect: Rect, rgb: i32) {
    // SAFETY: dc and the temporary brush are used within the paint callback.
    unsafe {
        let brush = CreateSolidBrush(colorref(rgb));
        if brush != 0 {
            FillRect(dc, &rect, brush);
            DeleteObject(brush);
        }
    }
}
fn label(dc: Handle, font: Handle, rgb: i32, mut rect: Rect, s: &str) {
    let utf16 = wide(s);
    unsafe {
        if font != 0 {
            SelectObject(dc, font);
        }
        SetTextColor(dc, colorref(rgb));
        DrawTextW(
            dc,
            utf16.as_ptr(),
            (utf16.len() - 1) as i32,
            &mut rect,
            SINGLE_ELLIPSIS,
        );
    }
}

fn draw(ui: &mut Surface, frame: &Snapshot, dc: Handle, width: i32, height: i32) {
    let time = ui.born.elapsed().as_secs_f32();
    let dt = ui.previous.elapsed().as_secs_f32().min(0.10);
    ui.previous = Instant::now();
    ui.fluid.advance(dt, std::mem::take(&mut ui.moves));
    // 48 bands colored in Oklab; the Rust mouse solver supplies the wake energy.
    for y in 0..SIZE {
        let row = height * y as i32 / SIZE as i32;
        let next = height * (y + 1) as i32 / SIZE as i32;
        let wake = if ui.fluid.visible {
            ui.fluid
                .pixels
                .chunks_exact(4)
                .skip(y * SIZE)
                .take(SIZE)
                .map(|x| f64::from(x[2]) / 255.0)
                .fold(0.0, f64::max)
        } else {
            0.0
        };
        let phase = f64::from(time) * 0.35 + y as f64 * 0.06;
        let rgb = color::to_rgb(
            0.45 + phase.sin() * 0.22,
            -0.8 + phase.cos() * 0.20,
            0.17 + (1.0 - y as f64 / SIZE as f64) * 0.09 + wake * 0.14,
            0.06 + wake * 0.04,
        );
        solid(
            dc,
            Rect {
                left: 0,
                top: row,
                right: width,
                bottom: next,
            },
            rgb,
        );
    }
    unsafe {
        SetBkMode(dc, 1);
    }
    let left = if width >= 680 { 42 } else { 24 };
    let choose = |top: i32| Rect {
        left,
        top,
        right: (width - left).max(left + 1),
        bottom: top + 60,
    };
    label(
        dc,
        ui.small,
        0xe9a993,
        choose(28),
        "AMLL / Rust · 跨进程感很强的单进程业务",
    );
    let short_title = format!("曲目档案：{}", frame.title);
    label(dc, ui.normal, 0xf6e8f4, choose(54), &short_title);
    let clock = format!(
        "{}   {:02}:{:02}.{:02}   |   已盖章 {} 件",
        if frame.playing { "办理中" } else { "暂停" },
        frame.ms / 60000,
        frame.ms / 1000 % 60,
        frame.ms / 10 % 100,
        frame.notices
    );
    label(
        dc,
        ui.small,
        0xcebbd2,
        choose((height - 42).max(90)),
        &clock,
    );
    if frame.lines().is_empty() {
        label(
            dc,
            ui.large,
            0xf6e8f4,
            choose((height / 2 - 22).max(104)),
            "等 SPW 发歌词",
        );
        return;
    }
    let y = (height / 2 - 16).max(138);
    if let Some((start, end)) = frame.gap {
        let effect = crate::algorithms::interlude(
            end.saturating_sub(start) as f64,
            0.0,
            frame.ms.saturating_sub(start) as f64,
        );
        if effect[0] > 0.0 {
            for i in 0..3 {
                let shade = (130.0 + 125.0 * effect[i + 3] * effect[2]) as i32;
                let x = left + i as i32 * 18;
                label(
                    dc,
                    ui.normal,
                    (shade << 16) | (shade << 8) | shade,
                    Rect {
                        left: x,
                        top: y - 31,
                        right: x + 24,
                        bottom: y + 6,
                    },
                    "●",
                );
            }
        }
    }
    let index = frame
        .active
        .unwrap_or(frame.focus)
        .min(frame.lines().len() - 1);
    let line = &frame.lines()[index];
    if let Some(prev) = index.checked_sub(1).and_then(|i| frame.lines().get(i)) {
        label(dc, ui.normal, 0xaa92b4, choose(y - 60), &prev.main);
    }
    if let Some(next) = frame.lines().get(index + 1) {
        label(dc, ui.normal, 0xc7a9c2, choose(y + 87), &next.main);
    }
    label(dc, ui.small, 0xe5c9d7, choose(y + 49), &line.translation);
    if frame.active.is_none() || line.spans.is_empty() {
        label(
            dc,
            ui.large,
            if frame.active.is_some() {
                0xffedc9
            } else {
                0xd7c3e3
            },
            choose(y),
            &line.main,
        );
        return;
    }
    let right = (width - left).max(left + 1);
    let mut x = left;
    // Clip the bright pass to a fraction of each measured word. The dim pass remains intact.
    unsafe {
        if ui.large != 0 {
            SelectObject(dc, ui.large);
        }
        let save = SaveDC(dc);
        if save == 0 {
            return;
        }
        IntersectClipRect(dc, left, y - 7, right, y + 49);
        for span in &line.spans {
            let text = wide(&span.text);
            let len = (text.len() - 1) as i32;
            let mut size: Size = zeroed();
            GetTextExtentPoint32W(dc, text.as_ptr(), len, &mut size);
            let lift = (mod_state::lyric_lift(frame, span) * 36.0).round() as i32;
            let top = y - lift;
            SetTextColor(dc, colorref(0xbfa9c7));
            TextOutW(dc, x, top, text.as_ptr(), len);
            let px = (size.cx as f32 * frame.progress(span)).round() as i32;
            if px > 0 {
                let mask = SaveDC(dc);
                if mask != 0 {
                    IntersectClipRect(dc, x, top, x.saturating_add(px), top + 49);
                    SetTextColor(dc, colorref(0xffebc2));
                    TextOutW(dc, x, top, text.as_ptr(), len);
                    RestoreDC(dc, mask);
                }
            }
            x = x.saturating_add(size.cx);
            if x >= right {
                break;
            }
        }
        RestoreDC(dc, save);
    }
}
