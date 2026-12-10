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
    fn IsIconic(window: Handle) -> i32;
    fn IsZoomed(window: Handle) -> i32;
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
    fn CreatePopupMenu() -> Handle;
    fn AppendMenuW(menu: Handle, flags: u32, id: usize, title: *const u16) -> i32;
    fn DestroyMenu(menu: Handle) -> i32;
    fn TrackPopupMenu(
        menu: Handle,
        flags: u32,
        x: i32,
        y: i32,
        reserved: i32,
        window: Handle,
        rect: *const Rect,
    ) -> i32;
    fn GetCursorPos(point: *mut Point) -> i32;
    fn OpenClipboard(window: Handle) -> i32;
    fn MessageBoxW(window: Handle, text: *const u16, title: *const u16, style: u32) -> i32;
    fn EmptyClipboard() -> i32;
    fn SetClipboardData(kind: u32, data: Handle) -> Handle;
    fn CloseClipboard() -> i32;
    fn DrawTextW(dc: Handle, text: *const u16, size: i32, rect: *mut Rect, format: u32) -> i32;
}
#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetModuleHandleW(name: *const u16) -> Handle;
    fn GlobalAlloc(flags: u32, len: usize) -> Handle;
    fn GlobalLock(handle: Handle) -> *mut u16;
    fn GlobalUnlock(handle: Handle) -> i32;
    fn GlobalFree(handle: Handle) -> Handle;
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
    fn StretchDIBits(
        dc: Handle,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        src_x: i32,
        src_y: i32,
        src_w: i32,
        src_h: i32,
        bits: *const u8,
        info: *const BitmapHeader,
        usage: u32,
        operation: u32,
    ) -> i32;
    fn SaveDC(dc: Handle) -> i32;
    fn RestoreDC(dc: Handle, save: i32) -> i32;
    fn IntersectClipRect(dc: Handle, l: i32, t: i32, r: i32, b: i32) -> i32;
}

#[repr(C)]
struct BitmapHeader {
    size: u32,
    width: i32,
    height: i32,
    planes: u16,
    bits: u16,
    compression: u32,
    image_size: u32,
    x_pixels: i32,
    y_pixels: i32,
    used: u32,
    important: u32,
}
const CLICK: u32 = 0x0202;
const DOUBLE: u32 = 0x0203;
const CONTEXT: u32 = 0x007b;
const WHEEL: u32 = 0x020a;
const TRANSLATION: u16 = 1;
const ROMAN: u16 = 2;
const FOOTER: u16 = 4;
const REDUCED: u16 = 8;
const COVER: u16 = 16;
const HIDE_POEM: u16 = 32;
const ENHANCED: u16 = 64;
const BASS: u16 = 128;
const ENGLISH: u16 = 256;
const IMMERSIVE: u16 = 512;
fn prefs() -> Option<std::path::PathBuf> {
    let folder = std::env::var_os("LOCALAPPDATA")
        .map(std::path::PathBuf::from)?
        .join("AMLL-Rust-Slop");
    Some(folder.join("view.flags"))
}
fn preference_bits() -> u16 {
    prefs()
        .and_then(|p| std::fs::read_to_string(p).ok())
        .and_then(|p| p.trim().parse().ok())
        .unwrap_or(TRANSLATION | ROMAN | FOOTER)
}
fn save_bits(v: u16) {
    if let Some(p) = prefs()
        && let Some(dir) = p.parent()
        && std::fs::create_dir_all(dir).is_ok()
    {
        let _ = std::fs::write(p, v.to_string());
    }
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
    flags: u16,
    browsing: Option<(usize, Instant)>,
    panel: bool,
    queue: bool,
    panel_scroll: usize,
    poem: usize,
    hits: Vec<(Rect, i64)>,
    movie: Option<crate::video::Movie>,
    video_key: Option<(std::path::PathBuf, bool)>,
    palette_owner: Option<std::sync::Arc<crate::video::Frame>>,
    palette_from: crate::substitution::Palette,
    palette_to: crate::substitution::Palette,
    palette_started: Instant,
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
                    style: 11,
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
                        flags: preference_bits(),
                        browsing: None,
                        panel: false,
                        queue: false,
                        panel_scroll: 0,
                        poem: 0,
                        hits: Vec::new(),
                        movie: None,
                        video_key: None,
                        palette_owner: None,
                        palette_from: crate::substitution::artwork(None),
                        palette_to: crate::substitution::artwork(None),
                        palette_started: Instant::now(),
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
                    mod_state::describe_window(id, true);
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
                SURFACE.with(|s| {
                    if let Some(ui) = s.borrow().as_ref() {
                        mod_state::describe_window(ui.id, false);
                        if ui.panel {
                            mod_state::request(ui.id, -11);
                        }
                    }
                });
                PostQuitMessage(0);
                0
            }
            MODE_KEY if wp == 0x7a => {
                ShowWindow(w, if IsZoomed(w) == 0 { 3 } else { 9 });
                0
            }
            MODE_KEY => {
                SURFACE.with(|s| {
                    if let Some(ui) = s.borrow_mut().as_mut() {
                        match wp {
                            0x1b | 0x24 => {
                                if ui.panel {
                                    ui.panel = false;
                                    mod_state::request(ui.id, -11);
                                }
                                ui.browsing = None;
                            }
                            0x70 => toggle_panel(ui, false),
                            0x71 => toggle_panel(ui, true),
                            0x20 => {
                                if mod_state::snapshot(ui.id).is_some_and(|s| s.lines().is_empty())
                                {
                                    ui.poem = ui.poem.wrapping_add(1);
                                } else {
                                    mod_state::request(ui.id, -2);
                                }
                            }
                            0x25 => mod_state::request(ui.id, -3),
                            0x27 => mod_state::request(ui.id, -4),
                            0x26 => browse(ui, -1),
                            0x28 => browse(ui, 1),
                            0x21 => browse(ui, -5),
                            0x22 => browse(ui, 5),
                            _ => {}
                        }
                    }
                });
                0
            }
            CLICK | DOUBLE => {
                let x = lp as u16 as i16 as i32;
                let y = (lp >> 16) as u16 as i16 as i32;
                let hit = SURFACE.with(|s| {
                    let mut state = s.borrow_mut();
                    let ui = state.as_mut()?;
                    if msg == DOUBLE {
                        ui.browsing = None;
                        if mod_state::snapshot(ui.id).is_some_and(|f| f.lines().is_empty()) {
                            ui.poem = ui.poem.wrapping_add(1);
                        }
                        return None;
                    }
                    let (_, action) =
                        ui.hits.iter().rev().find(|(r, _)| {
                            r.left <= x && x < r.right && r.top <= y && y < r.bottom
                        })?;
                    ui.browsing = None;
                    Some((ui.id, *action))
                });
                if let Some((id, action)) = hit {
                    if action < -4_000_000 {
                        let yes = MessageBoxW(
                            w,
                            wide("清空当前 SPW 播放列表？").as_ptr(),
                            wide("AMLL 播放列表").as_ptr(),
                            0x4 | 0x30 | 0x100,
                        );
                        if yes == 6 {
                            mod_state::request(id, action + 4_000_000);
                        }
                    } else {
                        mod_state::request(id, action);
                    }
                }
                0
            }
            WHEEL => {
                let step = (wp >> 16) as u16 as i16;
                SURFACE.with(|s| {
                    if let Some(ui) = s.borrow_mut().as_mut() {
                        browse(ui, if step > 0 { -1 } else { 1 });
                    }
                });
                0
            }
            CONTEXT => {
                preferences_menu(w);
                0
            }
            TIMER => {
                let valid =
                    SURFACE.with(|s| s.borrow().as_ref().is_some_and(|p| mod_state::live(p.id)));
                if valid {
                    if IsIconic(w) == 0 {
                        InvalidateRect(w, ptr::null(), 0);
                    } else {
                        SURFACE.with(|s| {
                            if let Some(ui) = s.borrow_mut().as_mut() {
                                ui.movie = None;
                                ui.video_key = None;
                            }
                        });
                    }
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

fn toggle_panel(ui: &mut Surface, queue: bool) {
    let close = ui.panel && ui.queue == queue;
    ui.panel = !close;
    ui.queue = queue && !close;
    ui.panel_scroll = 0;
    mod_state::request(
        ui.id,
        if close {
            -11
        } else if queue {
            -12
        } else {
            -10
        },
    );
}
fn language(ui: &Surface) -> &'static str {
    if ui.flags & ENGLISH != 0 {
        "en"
    } else {
        "zh-CN"
    }
}
fn browse(ui: &mut Surface, step: isize) {
    let Some(frame) = mod_state::snapshot(ui.id) else {
        return;
    };
    if ui.panel {
        ui.panel_scroll = ui
            .panel_scroll
            .saturating_add_signed(step)
            .min(frame.panel.rows.len().saturating_sub(1));
        return;
    }
    if frame.lines().is_empty() {
        ui.poem = ui.poem.wrapping_add(1);
        return;
    }
    let index = ui
        .browsing
        .map_or(frame.focus, |(i, _)| i)
        .saturating_add_signed(step)
        .min(frame.lines().len() - 1);
    ui.browsing = Some((index, Instant::now()));
}
fn preferences_menu(window: Handle) {
    let bits = SURFACE.with(|s| s.borrow().as_ref().map_or(0, |ui| ui.flags));
    let flags = [
        (TRANSLATION, "显示翻译"),
        (ROMAN, "显示音译/注音"),
        (FOOTER, "显示底栏"),
        (COVER, "动态封面"),
        (REDUCED, "减少动态效果"),
        (ENHANCED, "流光增强"),
        (HIDE_POEM, "隐藏诗词"),
        (BASS, "低频扰动与频谱"),
        (ENGLISH, "优先 English 译文"),
        (IMMERSIVE, "沉浸式封面"),
    ];
    let action = unsafe {
        let menu = CreatePopupMenu();
        if menu == 0 {
            return;
        }
        for (i, (bit, title)) in flags.iter().enumerate() {
            AppendMenuW(
                menu,
                if bits & bit != 0 { 8 } else { 0 },
                i + 1,
                wide(title).as_ptr(),
            );
        }
        AppendMenuW(menu, 0x800, 0, ptr::null());
        AppendMenuW(menu, 0, 20, wide("复制整首歌词").as_ptr());
        AppendMenuW(menu, 0, 21, wide("复制歌词和译文").as_ptr());
        AppendMenuW(menu, 0, 22, wide("查看完整底栏").as_ptr());
        AppendMenuW(menu, 0, 23, wide("扩展面板  F1").as_ptr());
        AppendMenuW(menu, 0, 24, wide("播放列表  F2").as_ptr());
        AppendMenuW(menu, 0, 25, wide("影院视图  F11").as_ptr());
        let mut point: Point = zeroed();
        GetCursorPos(&mut point);
        let action = TrackPopupMenu(menu, 0x102, point.x, point.y, 0, window, ptr::null());
        DestroyMenu(menu);
        action
    };
    if action == 25 {
        unsafe {
            ShowWindow(window, if IsZoomed(window) == 0 { 3 } else { 9 });
        }
        return;
    }
    if action == 22 {
        let footer = SURFACE.with(|s| {
            s.borrow()
                .as_ref()
                .and_then(|ui| mod_state::snapshot(ui.id))
                .map(|f| f.footer.join("\r\n"))
        });
        if let Some(footer) = footer
            && !footer.is_empty()
        {
            unsafe {
                MessageBoxW(
                    window,
                    wide(&footer).as_ptr(),
                    wide("AMLL 底栏").as_ptr(),
                    0,
                );
            }
        }
        return;
    }
    SURFACE.with(|s| {
        if let Some(ui) = s.borrow_mut().as_mut() {
            if action == 23 || action == 24 {
                toggle_panel(ui, action == 24);
                return;
            }
            if (1..=flags.len() as i32).contains(&action) {
                ui.flags ^= flags[action as usize - 1].0;
                save_bits(ui.flags);
            } else if (action == 20 || action == 21)
                && let Some(f) = mod_state::snapshot(ui.id)
            {
                let text = f
                    .lines()
                    .iter()
                    .flat_map(|r| {
                        [
                            Some(r.main.as_str()),
                            (action == 21 && !r.translated(language(ui)).is_empty())
                                .then_some(r.translated(language(ui))),
                        ]
                        .into_iter()
                        .flatten()
                    })
                    .collect::<Vec<_>>()
                    .join("\r\n");
                if !text.is_empty() {
                    clipboard(window, &text);
                }
            }
        }
    });
}
fn clipboard(window: Handle, text: &str) {
    let text = wide(text);
    unsafe {
        if OpenClipboard(window) == 0 {
            return;
        }
        let data = GlobalAlloc(2, text.len() * 2);
        if data != 0 {
            let dest = GlobalLock(data);
            if !dest.is_null() {
                ptr::copy_nonoverlapping(text.as_ptr(), dest, text.len());
                GlobalUnlock(data);
                if EmptyClipboard() == 0 || SetClipboardData(13, data) == 0 {
                    GlobalFree(data);
                }
            } else {
                GlobalFree(data);
            }
        }
        CloseClipboard();
    }
}
fn cover(ui: &mut Surface, frame: &Snapshot, dc: Handle, width: i32, height: i32) -> i32 {
    let reduced = ui.flags & REDUCED != 0;
    let wanted = if ui.flags & COVER != 0 && frame.decoder.is_some() {
        frame.cover.as_ref().map(|p| (p.clone(), reduced))
    } else {
        None
    };
    if wanted != ui.video_key {
        ui.movie = wanted
            .as_ref()
            .zip(frame.decoder.as_ref())
            .and_then(|((path, still), decoder)| crate::video::Movie::open(decoder, path, *still));
        if wanted.is_some() && ui.movie.is_none() {
            ui.movie = frame
                .fallback_cover
                .as_ref()
                .zip(frame.decoder.as_ref())
                .and_then(|(path, decoder)| crate::video::Movie::open(decoder, path, reduced));
        }
        ui.video_key = wanted;
    }
    if let Some(movie) = ui.movie.as_ref()
        && movie.failed()
    {
        let fallback = frame
            .fallback_cover
            .as_ref()
            .filter(|path| *path != &movie.path);
        ui.movie = fallback
            .zip(frame.decoder.as_ref())
            .and_then(|(path, decoder)| crate::video::Movie::open(decoder, path, reduced));
    }
    let Some(cover) = ui
        .movie
        .as_ref()
        .and_then(|m| m.frame())
        .or_else(|| frame.art.clone())
    else {
        return 0;
    };
    if width < 620 {
        return 0;
    }
    let size = (width / 3).min(height / 2).max(1);
    let (w, h) = if cover.width >= cover.height {
        (size, (size * cover.height / cover.width).max(1))
    } else {
        ((size * cover.width / cover.height).max(1), size)
    };
    let info = BitmapHeader {
        size: 40,
        width: cover.width,
        height: -cover.height,
        planes: 1,
        bits: 32,
        compression: 0,
        image_size: 0,
        x_pixels: 0,
        y_pixels: 0,
        used: 0,
        important: 0,
    };
    unsafe {
        StretchDIBits(
            dc,
            25 + (size - w) / 2,
            (height - h) / 2,
            w,
            h,
            0,
            0,
            cover.width,
            cover.height,
            cover.bgra.as_ptr(),
            &info,
            0,
            COPY,
        );
    }
    size + 34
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
    ui.hits.clear();
    mod_state::wants_spectrum(ui.id, ui.flags & BASS != 0);
    let reduced = ui.flags & REDUCED != 0;
    let time = if reduced {
        0.0
    } else {
        ui.born.elapsed().as_secs_f32()
    };
    if ui
        .browsing
        .is_some_and(|(_, t)| t.elapsed() > Duration::from_secs(3))
    {
        ui.browsing = None;
    }
    let dt = ui.previous.elapsed().as_secs_f32().min(0.10);
    ui.previous = Instant::now();
    let moves = std::mem::take(&mut ui.moves);
    if !reduced && ui.flags & ENHANCED != 0 {
        ui.fluid.advance(dt, moves);
    }
    let same_art = match (&ui.palette_owner, &frame.art) {
        (Some(a), Some(b)) => std::sync::Arc::ptr_eq(a, b),
        (None, None) => true,
        _ => false,
    };
    if !same_art {
        let t = ui.palette_started.elapsed().as_secs_f64() / 0.54;
        ui.palette_from = std::array::from_fn(|i| {
            crate::substitution::mix(ui.palette_from[i], ui.palette_to[i], t)
        });
        ui.palette_to = crate::substitution::artwork(frame.art.as_deref());
        ui.palette_owner = frame.art.clone();
        ui.palette_started = Instant::now();
    }
    let t = if reduced {
        1.0
    } else {
        (ui.palette_started.elapsed().as_secs_f64() / 0.54).min(1.0)
    };
    let t = t * t * (3.0 - 2.0 * t);
    let immersive = ui.flags & IMMERSIVE != 0;
    let spectrum = if ui.flags & BASS == 0 || reduced {
        [0.0; 24]
    } else if frame.has_spectrum {
        frame.spectrum
    } else {
        let current = frame.active.and_then(|i| frame.lines().get(i));
        let hit = current.and_then(|line| {
            line.spans
                .iter()
                .rev()
                .find(|span| span.start <= frame.ms)
                .map(|span| span.start)
                .or(Some(line.start))
        });
        crate::substitution::lyric_meter(frame.playing, frame.ms, hit.unwrap_or(0), hit.is_some())
    };
    let bass = if frame.has_spectrum {
        frame.bass
    } else {
        spectrum[..4].iter().sum::<f32>() / 4.0
    };
    for y in 0..SIZE {
        let row = height * y as i32 / SIZE as i32;
        let next = height * (y + 1) as i32 / SIZE as i32;
        let wake = if !reduced && ui.flags & ENHANCED != 0 && ui.fluid.visible {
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
        let y_norm = y as f64 / (SIZE - 1) as f64;
        let sample_at = if immersive { y_norm } else { 0.5 };
        let [l, a, b] = crate::substitution::mix(
            crate::substitution::sample(&ui.palette_from, sample_at),
            crate::substitution::sample(&ui.palette_to, sample_at),
            t,
        );
        let rgb = color::to_rgb(
            a + phase.sin() * 0.06,
            b + phase.cos() * 0.05,
            0.17 + (1.0 - y_norm) * 0.09
                + if immersive { l * 0.25 } else { 0.0 }
                + wake * 0.14
                + if reduced || ui.flags & BASS == 0 {
                    0.0
                } else {
                    f64::from(bass) * 0.08
                },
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
    let cover_area = cover(ui, frame, dc, width, height);
    let left = if width >= 680 { 42 } else { 24 } + cover_area;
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
    for (i, (action, title)) in [
        (-3, "上一首"),
        (-2, if frame.playing { "暂停" } else { "播放" }),
        (-4, "下一首"),
    ]
    .into_iter()
    .enumerate()
    {
        let x = left + i as i32 * 75;
        let r = Rect {
            left: x,
            top: height - 72,
            right: x + 70,
            bottom: height - 43,
        };
        solid(dc, r, 0x46334f);
        label(dc, ui.small, 0xf2d9ec, r, title);
        ui.hits.push((r, action));
    }
    if frame.duration > 0 {
        let x = (left + 230).min(width - 90);
        let right = (width - 30).max(x + 1);
        let bar = Rect {
            left: x,
            top: height - 60,
            right,
            bottom: height - 54,
        };
        solid(dc, bar, 0x50415b);
        let amount = (frame.ms as f64 / frame.duration as f64).clamp(0.0, 1.0);
        solid(
            dc,
            Rect {
                right: x + ((right - x) as f64 * amount) as i32,
                ..bar
            },
            0xffdab5,
        );
        for px in x..right {
            ui.hits.push((
                Rect {
                    left: px,
                    top: bar.top - 7,
                    right: px + 1,
                    bottom: bar.bottom + 7,
                },
                (frame.duration as f64 * (px - x) as f64 / (right - x) as f64) as i64,
            ));
        }
    }
    if let Some(volume) = frame.volume {
        let start = (width - 179).max(left);
        let end = (width - 30).max(start + 1);
        let bar = Rect {
            left: start,
            top: height - 43,
            right: end,
            bottom: height - 37,
        };
        solid(dc, bar, 0x362744);
        solid(
            dc,
            Rect {
                right: start + ((end - start) * volume as i32 / 100),
                ..bar
            },
            0xf3bfe3,
        );
        for x in start..end {
            ui.hits.push((
                Rect {
                    left: x,
                    right: x + 1,
                    top: bar.top - 7,
                    bottom: bar.bottom + 6,
                },
                -200 - 100 * i64::from(x - start) / i64::from((end - start - 1).max(1)),
            ));
        }
    }
    if ui.flags & BASS != 0 {
        for (i, value) in spectrum.iter().enumerate() {
            let x = (width - 195) + 7 * i as i32;
            let height_bar = (value.sqrt() * 27.0) as i32;
            if height_bar > 0 {
                solid(
                    dc,
                    Rect {
                        left: x,
                        top: height - 77 - height_bar,
                        right: x + 4,
                        bottom: height - 77,
                    },
                    0xc8a0d0,
                );
            }
        }
    }
    if ui.flags & FOOTER != 0 {
        for (i, text) in frame.footer.iter().take(2).enumerate() {
            label(
                dc,
                ui.small,
                0xc7a9c2,
                choose(height - 115 + 20 * i as i32),
                text,
            );
        }
    }
    if ui.panel {
        draw_panel(ui, frame, dc, left, width, height);
        return;
    }
    if frame.lines().is_empty() {
        let y = (height / 2 - 90).max(110);
        label(dc, ui.large, 0xeedecf, choose(y), "纯音乐");
        if ui.flags & HIDE_POEM == 0 {
            let poem = crate::culture::poem(ui.poem);
            label(
                dc,
                ui.normal,
                0xf6e8f4,
                choose(y + 47),
                &format!("{} · {}", poem[0], poem[1]),
            );
            for (i, line) in poem[3].split('|').take(4).enumerate() {
                label(dc, ui.small, 0xd8bdd4, choose(y + 82 + i as i32 * 25), line);
            }
        }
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
    let index = ui
        .browsing
        .map_or(frame.active.unwrap_or(frame.focus), |(i, _)| i)
        .min(frame.lines().len() - 1);
    let line = &frame.lines()[index];
    if let Some(prev) = index.checked_sub(1).and_then(|i| frame.lines().get(i)) {
        label(dc, ui.normal, 0xaa92b4, choose(y - 60), &prev.main);
        ui.hits.push((
            Rect {
                bottom: y - 10,
                ..choose(y - 60)
            },
            prev.start,
        ));
    }
    if let Some(next) = frame.lines().get(index + 1) {
        label(dc, ui.normal, 0xc7a9c2, choose(y + 87), &next.main);
        ui.hits.push((choose(y + 87), next.start));
    }
    ui.hits.push((
        Rect {
            bottom: y + 46,
            ..choose(y)
        },
        line.start,
    ));
    if ui.flags & TRANSLATION != 0 {
        label(
            dc,
            ui.small,
            0xe5c9d7,
            choose(y + 44),
            line.translated(language(ui)),
        );
    }
    if ui.flags & ROMAN != 0 {
        let basic = if line.romanization.is_empty() {
            let jp = crate::substitution::kana(&line.main);
            if jp.is_empty() {
                crate::culture::hangul(&line.main)
            } else {
                jp
            }
        } else {
            line.romanization.clone()
        };
        label(dc, ui.small, 0xcfaac6, choose(y + 65), &basic);
    }
    let companion = frame
        .lines()
        .iter()
        .find(|r| r.group == line.group && r.background && r.start <= frame.ms && frame.ms < r.end);
    if !line.background
        && let Some(bg) = companion
    {
        let r = Rect {
            left: (left + width) / 2,
            top: y - 35,
            ..choose(y - 35)
        };
        label(dc, ui.small, 0xe2aecd, r, &bg.main);
    }
    let main = if line.duet {
        Rect {
            left: (left + width) / 2,
            ..choose(y)
        }
    } else {
        choose(y)
    };
    if frame.active != Some(index) || line.spans.is_empty() {
        label(
            dc,
            ui.large,
            if frame.active == Some(index) {
                0xffedc9
            } else {
                0xd7c3e3
            },
            main,
            &line.main,
        );
        return;
    }
    let right = (width - left).max(left + 1);
    let mut x = main.left;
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
            let lift = if reduced {
                0
            } else {
                (mod_state::lyric_lift(frame, span) * 36.0).round() as i32
            };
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

fn draw_panel(ui: &mut Surface, frame: &Snapshot, dc: Handle, left: i32, width: i32, height: i32) {
    let right = (width - 25).max(left + 1);
    let title = if frame.panel.title.is_empty() {
        "扩展面板（Esc 返回）"
    } else {
        &frame.panel.title
    };
    label(
        dc,
        ui.large,
        0xf4ddf0,
        Rect {
            left,
            top: 104,
            right,
            bottom: 150,
        },
        title,
    );
    if frame.panel.rows.is_empty() {
        label(
            dc,
            ui.normal,
            0xd8bbd1,
            Rect {
                left,
                top: 165,
                right,
                bottom: 205,
            },
            "还没有可显示的项目",
        );
    }
    let row_count = ((height - 262) / 33).max(0) as usize;
    let action = |id: i32, value: i32| {
        -1000 - i64::from(id) * 4096 - i64::from(value.clamp(-2048, 2047) + 2048)
    };
    for (i, row) in frame
        .panel
        .rows
        .iter()
        .skip(ui.panel_scroll)
        .take(row_count)
        .enumerate()
    {
        let top = 160 + i as i32 * 33;
        let r = Rect {
            left,
            top,
            right,
            bottom: top + 29,
        };
        if row.kind > 0 {
            solid(dc, r, 0x382941);
        }
        label(dc, ui.small, 0xf5ddf0, r, &row.label);
        if row.kind == 1 && row.id >= 0 {
            ui.hits.push((r, action(row.id, 0)));
        }
        if row.kind == 4 && row.id >= 0 {
            ui.hits.push((r, action(row.id, 0) - 4_000_000));
        }
        if row.kind == 2 || row.kind == 3 {
            let start = left + (right - left) / 2;
            if start >= right {
                continue;
            }
            let ratio = i64::from(row.value)
                .saturating_sub(i64::from(row.min))
                .max(0) as f64
                / i64::from(row.max).saturating_sub(i64::from(row.min)).max(1) as f64;
            solid(
                dc,
                Rect {
                    left: start,
                    top: top + 13,
                    right,
                    bottom: top + 20,
                },
                0x53425d,
            );
            solid(
                dc,
                Rect {
                    left: start,
                    top: top + 13,
                    right: start + ((right - start) as f64 * ratio) as i32,
                    bottom: top + 20,
                },
                0xcfa6cb,
            );
            if row.kind == 3 && row.id >= 0 {
                for x in start..right {
                    let value = (i64::from(row.min)
                        + (i64::from(row.max) - i64::from(row.min)) * i64::from(x - start)
                            / i64::from((right - start - 1).max(1)))
                        as i32;
                    ui.hits.push((
                        Rect {
                            left: x,
                            right: x + 1,
                            top,
                            bottom: top + 29,
                        },
                        action(row.id, value),
                    ));
                }
            }
        }
    }
}
