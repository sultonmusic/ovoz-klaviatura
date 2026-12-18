//! Ovoz Klaviatura for Windows.
//!
//! A small black panel that stays on top without taking the focus: press the
//! microphone (or Ctrl+Shift+Space anywhere), speak, and the words are typed
//! into whatever app you are writing in. Recognition runs on this computer
//! (tinyasr); only the optional translation uses the internet.

#![windows_subsystem = "windows"]
#![allow(clippy::missing_safety_doc)]

mod actions;
mod audio;
mod commands;
mod engine;
mod langs;
mod log;
mod translate;

use std::path::PathBuf;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, Ordering};
use std::sync::mpsc::{channel, Receiver, Sender};

use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Dwm::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::Graphics::GdiPlus::*;
use windows_sys::Win32::System::LibraryLoader::*;
use windows_sys::Win32::System::Registry::*;
use windows_sys::Win32::UI::HiDpi::*;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

// GdiPlus exports a constant named `Ok`; keep Result's.
#[allow(unused_imports)]
use std::result::Result::{Err, Ok};

use audio::Mic;
use engine::{Cmd, Out};
use langs::{LANGS, TARGETS};

const WM_APP_WAKE: u32 = WM_APP + 1;
const WM_APP_TRAY: u32 = WM_APP + 2;
const HK_TOGGLE: i32 = 1; // Ctrl+Shift+Space
const HK_START: i32 = 2; // Alt+Z
const HK_PAUSE: i32 = 3; // Alt+X
const HK_STOP: i32 = 4; // Alt+C
const HK_CMD: i32 = 5; // Alt+B: command mode
const TIMER_ANIM: usize = 1;

// Layout in 96-dpi pixels.
const W: f32 = 488.0;
const H: f32 = 92.0;
const MIC: (f32, f32, f32) = (46.0, 46.0, 30.0); // centre x, y, radius
const LANG_BOX: (f32, f32, f32, f32) = (344.0, 12.0, 100.0, 30.0);
const TR_BOX: (f32, f32, f32, f32) = (344.0, 50.0, 100.0, 30.0);
const HIDE_BOX: (f32, f32, f32, f32) = (452.0, 12.0, 28.0, 28.0);

// Colours (GDI+ ARGB).
const C_BG: u32 = 0xFF000000;
const C_BORDER: u32 = 0xFF2A2B2F;
const C_KEY: u32 = 0xFF2E2F33;
const C_ACCENT: u32 = 0xFFA8C7FA;
const C_ON_ACCENT: u32 = 0xFF062E6F;
const C_RED: u32 = 0xFFF28B82;
const C_WHITE: u32 = 0xFFFFFFFF;

enum UiMsg {
    Engine(Out),
    Translated(Result<String, String>, String),
    MicError(String),
    /// A voice command: Ok(what was started) / Err(app name that was not found), and the spoken text.
    Launched(Result<String, String>, String),
    /// Command mode finished: Ok(summary) / Err(what failed).
    Acted(Result<String, String>),
}

struct App {
    hwnd: HWND,
    lang: usize,
    target: String,
    engine: Sender<Cmd>,
    mic: Mic,
    rx: Receiver<UiMsg>,
    tx: Sender<UiMsg>,
    listening: bool,
    paused: bool,
    busy: bool,
    ind: HWND,
    status: String,
    live: String,
    scale: f32,
    font_small: HFONT,
    font_big: HFONT,
    hotkey_ok: bool,
    models_dir: PathBuf,
    shown: bool,
    pos: Option<(i32, i32)>,
    /// A short phrase kept back for a moment: the next words may turn it into a command.
    held: Option<(String, std::time::Instant)>,
    /// Command mode (Alt+B): what is heard is not typed but run as one command when speech ends.
    cmd_mode: bool,
    cmd_buf: String,
    cmd_last: std::time::Instant,
}

static HWND_BITS: AtomicIsize = AtomicIsize::new(0);
static mut APP: *mut App = null_mut();

#[allow(static_mut_refs)]
fn app() -> &'static mut App {
    unsafe { &mut *APP }
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn wake() {
    let h = HWND_BITS.load(Ordering::SeqCst);
    if h != 0 {
        unsafe { PostMessageW(h as HWND, WM_APP_WAKE, 0, 0) };
    }
}

// ---- settings ----------------------------------------------------------------

fn config_path() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    base.join("OvozKlaviatura").join("config.txt")
}

fn load_config() -> (usize, String, Option<(i32, i32)>) {
    let mut lang = 0;
    let mut tr = String::new();
    let (mut x, mut y) = (None, None);
    if let Ok(s) = std::fs::read_to_string(config_path()) {
        for line in s.lines() {
            if let Some((k, v)) = line.split_once('=') {
                match k.trim() {
                    "lang" => lang = langs::index_of(v.trim()),
                    "tr" => tr = v.trim().to_string(),
                    "x" => x = v.trim().parse().ok(),
                    "y" => y = v.trim().parse().ok(),
                    _ => {}
                }
            }
        }
    }
    if !TARGETS.iter().any(|t| t.0 == tr) {
        tr.clear();
    }
    (lang, tr, x.zip(y))
}

fn save_config(a: &App) {
    let p = config_path();
    if let Some(d) = p.parent() {
        let _ = std::fs::create_dir_all(d);
    }
    let mut s = format!("lang={}\ntr={}\n", LANGS[a.lang].id, a.target);
    let mut r: RECT = unsafe { std::mem::zeroed() };
    if unsafe { GetWindowRect(a.hwnd, &mut r) } != 0 {
        s.push_str(&format!("x={}\ny={}\n", r.left, r.top));
    }
    let _ = std::fs::write(p, s);
}

const RUN_KEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
const RUN_NAME: &str = "OvozKlaviatura";

fn autostart_on() -> bool {
    unsafe {
        let mut key: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, wide(RUN_KEY).as_ptr(), 0, KEY_READ, &mut key) != 0 {
            return false;
        }
        let mut size = 0u32;
        let ok = RegQueryValueExW(key, wide(RUN_NAME).as_ptr(), null(), null_mut(), null_mut(), &mut size) == 0;
        RegCloseKey(key);
        ok
    }
}

fn set_autostart(on: bool) {
    unsafe {
        let mut key: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, wide(RUN_KEY).as_ptr(), 0, KEY_SET_VALUE, &mut key) != 0 {
            return;
        }
        if on {
            let exe = std::env::current_exe().unwrap_or_default();
            let v = wide(&format!("\"{}\"", exe.display()));
            RegSetValueExW(key, wide(RUN_NAME).as_ptr(), 0, REG_SZ, v.as_ptr() as *const u8, (v.len() * 2) as u32);
        } else {
            RegDeleteValueW(key, wide(RUN_NAME).as_ptr());
        }
        RegCloseKey(key);
    }
}

// ---- typing into the focused app ------------------------------------------------------

fn type_text(s: &str) {
    let mut inputs: Vec<INPUT> = Vec::new();
    let key = |vk: u16, scan: u16, flags: u32| INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 { ki: KEYBDINPUT { wVk: vk, wScan: scan, dwFlags: flags, time: 0, dwExtraInfo: 0 } },
    };
    for ch in s.chars() {
        if ch == '\n' {
            inputs.push(key(VK_RETURN, 0, 0));
            inputs.push(key(VK_RETURN, 0, KEYEVENTF_KEYUP));
            continue;
        }
        let mut buf = [0u16; 2];
        for unit in ch.encode_utf16(&mut buf) {
            inputs.push(key(0, *unit, KEYEVENTF_UNICODE));
            inputs.push(key(0, *unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
        }
    }
    if !inputs.is_empty() {
        unsafe { SendInput(inputs.len() as u32, inputs.as_ptr(), std::mem::size_of::<INPUT>() as i32) };
    }
}

// ---- dictation ---------------------------------------------------------------------

fn idle_status(a: &App) -> String {
    let tr = if a.target.is_empty() { String::new() } else { format!(" → {}", langs::target_label(&a.target)) };
    if a.paused {
        format!("Pauza · Alt+Z davom · Alt+C to‘xtatish{}", tr)
    } else if a.hotkey_ok {
        format!("Alt+Z boshlash · Alt+X pauza · Alt+C to‘xtatish · {}{}", LANGS[a.lang].label, tr)
    } else {
        format!("Mikrofonni bosing · {}{}", LANGS[a.lang].label, tr)
    }
}

/// Alt+Z: start listening (or continue after a pause).
fn start_rec(a: &mut App) {
    if a.listening || a.busy {
        return;
    }
    let l = &LANGS[a.lang];
    if !a.models_dir.join(l.pack).is_file() {
        a.status = format!("Model topilmadi: models\\{}", l.pack);
        log::log(&a.status);
        redraw(a);
        return;
    }
    log::log(&format!("start {}", l.code));
    let _ = a.engine.send(Cmd::Start { pack: l.pack.into(), code: l.code.into() });
    let tx = a.tx.clone();
    a.mic.start(a.engine.clone(), move |e| {
        log::log(&format!("mic error: {e}"));
        let _ = tx.send(UiMsg::MicError(e));
        wake();
    });
    a.listening = true;
    a.paused = false;
    a.live.clear();
    a.status = "Tayyorlanmoqda…".into();
    unsafe { SetTimer(a.hwnd, TIMER_ANIM, 33, None) };
    redraw(a);
}

/// Ends the running session: what was said is typed. `pause`: keep the pause sign on screen.
fn end_rec(a: &mut App, pause: bool) {
    if a.listening {
        a.mic.stop();
        let _ = a.engine.send(Cmd::Stop);
        a.listening = false;
        a.busy = true;
        a.status = "Yakunlanmoqda…".into();
    }
    a.paused = pause;
    log::log(if pause { "pause" } else { "stop" });
    redraw(a);
}

/// Typed text goes straight to the focused app, except a voice command ("Telegramni och"), which
/// starts the app. A short phrase waits up to ~1.2 s in case the next words complete a command.
fn on_commit(a: &mut App, t: String) {
    let held = a.held.take().map(|h| h.0);
    if let Some(h) = &held {
        let both = format!("{h} {t}");
        if commands::parse(&both).is_some() {
            run_command(a, both);
            return;
        }
    }
    if let Some(h) = held {
        type_text(&format!("{h} "));
    }
    if commands::parse(&t).is_some() {
        run_command(a, t);
    } else if t.split_whitespace().count() <= 3 {
        a.held = Some((t, std::time::Instant::now()));
    } else {
        type_text(&format!("{t} "));
    }
}

fn flush_held(a: &mut App) {
    if let Some((h, _)) = a.held.take() {
        type_text(&format!("{h} "));
    }
}

fn run_command(a: &mut App, said: String) {
    let Some(app_name) = commands::parse(&said) else { return };
    a.status = format!("Ochilmoqda: {app_name}…");
    log::log(&format!("command: «{said}» → {app_name}"));
    let tx = a.tx.clone();
    std::thread::spawn(move || {
        let _ = tx.send(UiMsg::Launched(commands::launch(&app_name), said));
        wake();
    });
}

fn toggle(a: &mut App) {
    if a.listening {
        end_rec(a, false);
    } else {
        start_rec(a);
    }
}

fn finished(a: &mut App) {
    a.mic.stop();
    a.listening = false;
    unsafe { KillTimer(a.hwnd, TIMER_ANIM) };
    redraw(a);
}

fn handle(a: &mut App, m: UiMsg) {
    match m {
        UiMsg::Engine(Out::Loading) => a.status = "Model yuklanmoqda… (bir necha soniya)".into(),
        UiMsg::Engine(Out::Listening) => {
            let tr = if a.target.is_empty() { String::new() } else { format!(" → {}", langs::target_label(&a.target)) };
            a.status = format!("Gapiring… · {}{}", LANGS[a.lang].label, tr);
        }
        UiMsg::Engine(Out::Live { committed, partial }) => {
            if a.cmd_mode {
                a.cmd_last = std::time::Instant::now();
            }
            a.live = if committed.is_empty() {
                partial
            } else if partial.is_empty() {
                committed
            } else {
                format!("{committed} {partial}")
            };
        }
        UiMsg::Engine(Out::Commit(t)) => {
            if a.cmd_mode {
                if !a.cmd_buf.is_empty() {
                    a.cmd_buf.push(' ');
                }
                a.cmd_buf.push_str(&t);
                a.cmd_last = std::time::Instant::now();
            } else if a.target.is_empty() {
                on_commit(a, t);
            }
        }
        UiMsg::Launched(r, said) => match r {
            Ok(name) => {
                log::log(&format!("command: {name} ochildi («{said}»)"));
                a.status = format!("Ochildi: {name}");
            }
            Err(app) => {
                log::log(&format!("command: «{app}» topilmadi, matn sifatida yozildi"));
                type_text(&format!("{said} "));
            }
        },
        UiMsg::Acted(r) => {
            a.busy = false;
            match r {
                Ok(m) => {
                    log::log(&format!("buyruq bajarildi: {m}"));
                    a.status = format!("Bajarildi: {m}");
                }
                Err(e) => {
                    log::log(&format!("buyruq xato: {e}"));
                    a.status = format!("Buyruq: {e}");
                }
            }
        }
        UiMsg::Engine(Out::Final(text)) if a.cmd_mode => {
            finished(a);
            a.cmd_mode = false;
            let said = if a.cmd_buf.trim().is_empty() { text } else { std::mem::take(&mut a.cmd_buf) };
            a.cmd_buf.clear();
            a.busy = false;
            let acts = actions::parse_actions(&said);
            log::log(&format!("buyruq: «{said}» → {acts:?}"));
            if acts.is_empty() {
                a.status = if said.trim().is_empty() { "Buyruq eshitilmadi".into() } else { format!("Tushunmadim: «{}»", said.trim()) };
            } else {
                a.busy = true;
                a.status = "Bajarilmoqda…".into();
                let tx = a.tx.clone();
                std::thread::spawn(move || {
                    let _ = tx.send(UiMsg::Acted(actions::run(&acts)));
                    wake();
                });
            }
        }
        UiMsg::Engine(Out::Final(text)) => {
            flush_held(a);
            finished(a);
            let from = langs::base_code(&LANGS[a.lang]);
            if !a.target.is_empty() && !text.is_empty() && a.target != from {
                a.busy = true;
                a.status = format!("Tarjima qilinmoqda → {}…", langs::target_label(&a.target));
                let (tx, to, original) = (a.tx.clone(), a.target.clone(), text.clone());
                std::thread::spawn(move || {
                    let r = translate::translate(&original, from, &to);
                    let _ = tx.send(UiMsg::Translated(r, original));
                    wake();
                });
            } else {
                a.busy = false;
                a.status = if text.is_empty() { "Hech narsa eshitilmadi — yana urinib ko‘ring".into() } else { idle_status(a) };
            }
        }
        UiMsg::Engine(Out::Error(e)) => {
            log::log(&format!("engine error: {e}"));
            finished(a);
            a.paused = false;
            a.busy = false;
            a.cmd_mode = false;
            a.status = format!("Xato: {e}");
        }
        UiMsg::Translated(r, original) => {
            a.busy = false;
            match r {
                Ok(t) => {
                    type_text(&format!("{t} "));
                    a.live = t;
                    a.status = idle_status(a);
                }
                Err(e) => {
                    type_text(&format!("{original} "));
                    a.status = e;
                }
            }
        }
        UiMsg::MicError(e) => {
            flush_held(a);
            a.cmd_mode = false;
            let _ = a.engine.send(Cmd::Cancel);
            finished(a);
            a.paused = false;
            a.busy = false;
            a.status = format!("Xato: {e}");
        }
    }
    redraw(a);
}

// ---- drawing -------------------------------------------------------------------------

fn redraw(a: &App) {
    unsafe {
        InvalidateRect(a.hwnd, null(), 0);
        indicator_update(a);
    }
}

fn make_fonts(a: &mut App) {
    unsafe {
        if !a.font_small.is_null() {
            DeleteObject(a.font_small);
            DeleteObject(a.font_big);
        }
        let face = wide("Segoe UI");
        let f = |px: f32, weight: i32| {
            CreateFontW(-(px * a.scale).round() as i32, 0, 0, 0, weight, 0, 0, 0, DEFAULT_CHARSET as u32,
                OUT_DEFAULT_PRECIS as u32, CLIP_DEFAULT_PRECIS as u32, CLEARTYPE_QUALITY as u32,
                (DEFAULT_PITCH | FF_DONTCARE) as u32, face.as_ptr())
        };
        a.font_small = f(13.0, 400);
        a.font_big = f(17.0, 500);
    }
}

unsafe fn round_rect_path(x: f32, y: f32, w: f32, h: f32, r: f32) -> *mut GpPath {
    let mut p: *mut GpPath = null_mut();
    GdipCreatePath(FillModeAlternate, &mut p);
    let d = r * 2.0;
    GdipAddPathArc(p, x, y, d, d, 180.0, 90.0);
    GdipAddPathArc(p, x + w - d, y, d, d, 270.0, 90.0);
    GdipAddPathArc(p, x + w - d, y + h - d, d, d, 0.0, 90.0);
    GdipAddPathArc(p, x, y + h - d, d, d, 90.0, 90.0);
    GdipClosePathFigure(p);
    p
}

unsafe fn fill_path(g: *mut GpGraphics, p: *mut GpPath, color: u32) {
    let mut b: *mut GpSolidFill = null_mut();
    GdipCreateSolidFill(color, &mut b);
    GdipFillPath(g, b as *mut GpBrush, p);
    GdipDeleteBrush(b as *mut GpBrush);
}

unsafe fn fill_circle(g: *mut GpGraphics, cx: f32, cy: f32, r: f32, color: u32) {
    let mut b: *mut GpSolidFill = null_mut();
    GdipCreateSolidFill(color, &mut b);
    GdipFillEllipse(g, b as *mut GpBrush, cx - r, cy - r, r * 2.0, r * 2.0);
    GdipDeleteBrush(b as *mut GpBrush);
}

unsafe fn draw_text(dc: HDC, s: &str, font: HFONT, color: u32, x: f32, y: f32, w: f32, h: f32, scale: f32, flags: u32) {
    let mut r = RECT {
        left: (x * scale) as i32,
        top: (y * scale) as i32,
        right: ((x + w) * scale) as i32,
        bottom: ((y + h) * scale) as i32,
    };
    SelectObject(dc, font);
    // COLORREF is 0x00BBGGRR
    let c = ((color & 0xFF) << 16) | (color & 0xFF00) | ((color >> 16) & 0xFF);
    SetTextColor(dc, c);
    // DT_END_ELLIPSIS may write the ellipsis into the buffer it is given (Windows 11 24H2 does, even
    // without DT_MODIFYSTRING): give it a writable, NUL-terminated buffer with room to spare.
    let mut t: Vec<u16> = s.encode_utf16().collect();
    let n = t.len() as i32;
    t.extend_from_slice(&[0; 8]);
    DrawTextW(dc, t.as_mut_ptr(), n, &mut r, flags);
}

unsafe fn paint(a: &App, hdc: HDC) {
    let s = a.scale;
    let (w, h) = ((W * s).round() as i32, (H * s).round() as i32);
    let mem = CreateCompatibleDC(hdc);
    let bmp = CreateCompatibleBitmap(hdc, w, h);
    let old = SelectObject(mem, bmp);

    let mut g: *mut GpGraphics = null_mut();
    GdipCreateFromHDC(mem, &mut g);
    GdipSetSmoothingMode(g, SmoothingModeAntiAlias);
    {
        let mut b: *mut GpSolidFill = null_mut();
        GdipCreateSolidFill(C_BG, &mut b);
        GdipFillRectangle(g, b as *mut GpBrush, 0.0, 0.0, w as f32, h as f32);
        GdipDeleteBrush(b as *mut GpBrush);
    }
    // border
    let p = round_rect_path(0.5, 0.5, W * s - 1.0, H * s - 1.0, 10.0 * s);
    let mut pen: *mut GpPen = null_mut();
    GdipCreatePen1(C_BORDER, 1.0 * s, UnitPixel, &mut pen);
    windows_sys::Win32::Graphics::GdiPlus::GdipDrawPath(g, pen, p);
    GdipDeletePen(pen);
    GdipDeletePath(p);

    // microphone
    let (mx, my, mr) = (MIC.0 * s, MIC.1 * s, MIC.2 * s);
    let col = if a.listening && a.cmd_mode { 0xFF8AB4F8 } else if a.listening { C_RED } else { C_ACCENT };
    if a.listening {
        let lv = a.mic.level();
        fill_circle(g, mx, my, mr * (1.0 + 0.30 * lv), (0x40 << 24) | (col & 0xFFFFFF));
    }
    let r_in = if a.listening { mr * 0.86 } else { mr * 0.9 };
    fill_circle(g, mx, my, r_in, col);
    let ic = if a.listening { C_WHITE } else { C_ON_ACCENT };
    let cw = r_in * 0.36;
    let cap = round_rect_path(mx - cw / 2.0, my - r_in * 0.5, cw, r_in * 0.62, cw / 2.0);
    fill_path(g, cap, ic);
    GdipDeletePath(cap);
    let mut pen: *mut GpPen = null_mut();
    GdipCreatePen1(ic, r_in * 0.09, UnitPixel, &mut pen);
    GdipSetPenStartCap(pen, LineCapRound);
    GdipSetPenEndCap(pen, LineCapRound);
    let aw = r_in * 0.62;
    GdipDrawArc(g, pen, mx - aw / 2.0, my - r_in * 0.25, aw, r_in * 0.5, 0.0, 180.0);
    GdipDrawLine(g, pen, mx, my + r_in * 0.25, mx, my + r_in * 0.42);
    GdipDrawLine(g, pen, mx - r_in * 0.18, my + r_in * 0.42, mx + r_in * 0.18, my + r_in * 0.42);
    GdipDeletePen(pen);

    // pills
    let pill = |b: (f32, f32, f32, f32), color: u32| {
        let p = round_rect_path(b.0 * s, b.1 * s, b.2 * s, b.3 * s, b.3 * s / 2.0);
        fill_path(g, p, color);
        GdipDeletePath(p);
    };
    pill(LANG_BOX, C_KEY);
    pill(TR_BOX, if a.target.is_empty() { C_KEY } else { C_ACCENT });
    fill_circle(g, (HIDE_BOX.0 + HIDE_BOX.2 / 2.0) * s, (HIDE_BOX.1 + HIDE_BOX.3 / 2.0) * s, HIDE_BOX.2 / 2.0 * s, C_KEY);
    GdipDeleteGraphics(g);

    // text
    SetBkMode(mem, TRANSPARENT as i32);
    let one = DT_SINGLELINE | DT_VCENTER | DT_CENTER | DT_END_ELLIPSIS;
    draw_text(mem, &format!("{} ▾", LANGS[a.lang].label), a.font_small, C_WHITE, LANG_BOX.0, LANG_BOX.1, LANG_BOX.2, LANG_BOX.3, s, one);
    let tr = format!("Tarjima: {}", langs::target_label(&a.target));
    draw_text(mem, &tr, a.font_small, if a.target.is_empty() { C_WHITE } else { C_ON_ACCENT }, TR_BOX.0, TR_BOX.1, TR_BOX.2, TR_BOX.3, s, one);
    draw_text(mem, "—", a.font_small, 0xFFA8ABB2, HIDE_BOX.0, HIDE_BOX.1, HIDE_BOX.2, HIDE_BOX.3, s, one);
    draw_text(mem, &a.status, a.font_small, 0xFFA8ABB2, 92.0, 12.0, 244.0, 22.0, s,
        DT_SINGLELINE | DT_VCENTER | DT_LEFT | DT_END_ELLIPSIS);
    let live: String = if a.live.chars().count() > 70 {
        let v: Vec<char> = a.live.chars().collect();
        format!("…{}", v[v.len() - 70..].iter().collect::<String>())
    } else if a.live.is_empty() && !a.listening {
        "Ovoz Klaviatura".into()
    } else {
        a.live.clone()
    };
    draw_text(mem, &live, a.font_big, C_WHITE, 92.0, 36.0, 244.0, 46.0, s, DT_LEFT | DT_WORDBREAK | DT_END_ELLIPSIS);

    BitBlt(hdc, 0, 0, w, h, mem, 0, 0, SRCCOPY);
    SelectObject(mem, old);
    DeleteObject(bmp);
    DeleteDC(mem);
}

// ---- hit testing, menus, tray --------------------------------------------------------------

#[derive(PartialEq)]
enum Hit {
    Mic,
    Lang,
    Tr,
    Hide,
    None,
}

fn hit(a: &App, x: i32, y: i32) -> Hit {
    let (x, y) = (x as f32 / a.scale, y as f32 / a.scale);
    let inside = |b: (f32, f32, f32, f32)| x >= b.0 && x <= b.0 + b.2 && y >= b.1 && y <= b.1 + b.3;
    if (x - MIC.0).powi(2) + (y - MIC.1).powi(2) <= MIC.2.powi(2) {
        Hit::Mic
    } else if inside(LANG_BOX) {
        Hit::Lang
    } else if inside(TR_BOX) {
        Hit::Tr
    } else if inside(HIDE_BOX) {
        Hit::Hide
    } else {
        Hit::None
    }
}

fn set_lang(a: &mut App, i: usize) {
    if a.listening {
        toggle(a);
    }
    a.lang = i % LANGS.len();
    a.status = idle_status(a);
    save_config(a);
    tray_tip(a);
    redraw(a);
}

fn set_target(a: &mut App, code: &str) {
    a.target = code.to_string();
    if !a.listening && !a.busy {
        a.status = idle_status(a);
    }
    save_config(a);
    redraw(a);
}

fn show(a: &mut App, on: bool) {
    a.shown = on;
    unsafe { ShowWindow(a.hwnd, if on { SW_SHOWNOACTIVATE } else { SW_HIDE }) };
}

const ID_SHOW: usize = 100;
const ID_LANG: usize = 200;
const ID_TR: usize = 300;
const ID_TALK: usize = 400;
const ID_AUTO: usize = 500;
const ID_LOG: usize = 600;
const ID_EXIT: usize = 999;

unsafe fn menu(a: &mut App, only: Option<&str>) {
    let m = CreatePopupMenu();
    let add = |m: HMENU, id: usize, s: &str, checked: bool| {
        AppendMenuW(m, MF_STRING | if checked { MF_CHECKED } else { MF_UNCHECKED }, id, wide(s).as_ptr());
    };
    let langs_menu = CreatePopupMenu();
    for (i, l) in LANGS.iter().enumerate() {
        add(langs_menu, ID_LANG + i, l.label, i == a.lang);
    }
    let tr_menu = CreatePopupMenu();
    for (i, t) in TARGETS.iter().enumerate() {
        add(tr_menu, ID_TR + i, if t.0.is_empty() { "Yo‘q (o‘chiq)" } else { t.1 }, t.0 == a.target);
    }
    match only {
        Some("lang") => {
            DestroyMenu(m);
            return popup(a, langs_menu);
        }
        Some("tr") => {
            DestroyMenu(m);
            return popup(a, tr_menu);
        }
        _ => {}
    }
    add(m, ID_SHOW, if a.shown { "Panelni yashirish" } else { "Panelni ko‘rsatish" }, false);
    add(m, ID_TALK, if a.listening { "To‘xtatish   Alt+C" } else { "Gapirish   Alt+Z" }, false);
    add(m, ID_LOG, "Xatolar jurnalini ochish", false);
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    AppendMenuW(m, MF_POPUP, langs_menu as usize, wide("Til").as_ptr());
    AppendMenuW(m, MF_POPUP, tr_menu as usize, wide("Tarjima").as_ptr());
    add(m, ID_AUTO, "Windows bilan birga ishga tushirish", autostart_on());
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    add(m, ID_EXIT, "Chiqish", false);
    popup(a, m);
}

unsafe fn popup(a: &mut App, m: HMENU) {
    let prev = GetForegroundWindow();
    let mut pt = POINT { x: 0, y: 0 };
    GetCursorPos(&mut pt);
    SetForegroundWindow(a.hwnd);
    let cmd = TrackPopupMenu(m, TPM_RETURNCMD | TPM_RIGHTBUTTON | TPM_NONOTIFY, pt.x, pt.y, 0, a.hwnd, null()) as usize;
    PostMessageW(a.hwnd, WM_NULL, 0, 0);
    DestroyMenu(m);
    // give the focus back to the app being typed in
    if !prev.is_null() && prev != a.hwnd {
        SetForegroundWindow(prev);
    }
    match cmd {
        0 => {}
        ID_SHOW => show(a, !a.shown),
        ID_TALK => toggle(a),
        ID_AUTO => set_autostart(!autostart_on()),
        ID_LOG => {
            let p = wide(&log::path().display().to_string());
            ShellExecuteW(null_mut(), wide("open").as_ptr(), p.as_ptr(), null(), null(), SW_SHOWNORMAL);
        }
        ID_EXIT => {
            DestroyWindow(a.hwnd);
        }
        c if (ID_LANG..ID_LANG + LANGS.len()).contains(&c) => set_lang(a, c - ID_LANG),
        c if (ID_TR..ID_TR + TARGETS.len()).contains(&c) => set_target(a, TARGETS[c - ID_TR].0),
        _ => {}
    }
}

unsafe fn tray_data(a: &App) -> NOTIFYICONDATAW {
    let mut d: NOTIFYICONDATAW = std::mem::zeroed();
    d.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    d.hWnd = a.hwnd;
    d.uID = 1;
    d
}

fn tray_tip(a: &App) {
    unsafe {
        let mut d = tray_data(a);
        d.uFlags = NIF_TIP;
        let tip = format!("Ovoz Klaviatura · {}", LANGS[a.lang].label);
        for (i, u) in tip.encode_utf16().take(127).enumerate() {
            d.szTip[i] = u;
        }
        Shell_NotifyIconW(NIM_MODIFY, &d);
    }
}

unsafe fn tray_add(a: &App) {
    let mut d = tray_data(a);
    d.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    d.uCallbackMessage = WM_APP_TRAY;
    let inst = GetModuleHandleW(null());
    let cx = GetSystemMetrics(SM_CXSMICON);
    let mut icon = LoadImageW(inst, 1 as _, IMAGE_ICON, cx, cx, 0) as HICON;
    if icon.is_null() {
        icon = LoadIconW(null_mut(), IDI_APPLICATION);
    }
    d.hIcon = icon;
    let tip = format!("Ovoz Klaviatura · {}", LANGS[a.lang].label);
    for (i, u) in tip.encode_utf16().take(127).enumerate() {
        d.szTip[i] = u;
    }
    Shell_NotifyIconW(NIM_ADD, &d);
}

// ---- window ---------------------------------------------------------------------------------

fn lparam_xy(l: LPARAM) -> (i32, i32) {
    ((l & 0xFFFF) as i16 as i32, ((l >> 16) & 0xFFFF) as i16 as i32)
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    if APP.is_null() {
        return DefWindowProcW(hwnd, msg, wp, lp);
    }
    let a = app();
    match msg {
        WM_MOUSEACTIVATE => MA_NOACTIVATE as LRESULT,
        WM_NCHITTEST => {
            let (sx, sy) = lparam_xy(lp);
            let mut r: RECT = std::mem::zeroed();
            GetWindowRect(hwnd, &mut r);
            if hit(a, sx - r.left, sy - r.top) == Hit::None {
                HTCAPTION as LRESULT
            } else {
                HTCLIENT as LRESULT
            }
        }
        WM_SETCURSOR => {
            SetCursor(LoadCursorW(null_mut(), IDC_HAND));
            1
        }
        WM_LBUTTONUP => {
            let (x, y) = lparam_xy(lp);
            match hit(a, x, y) {
                Hit::Mic => toggle(a),
                Hit::Lang => menu(a, Some("lang")),
                Hit::Tr => menu(a, Some("tr")),
                Hit::Hide => show(a, false),
                Hit::None => {}
            }
            0
        }
        WM_RBUTTONUP | WM_NCRBUTTONUP => {
            menu(a, None);
            0
        }
        WM_EXITSIZEMOVE => {
            save_config(a);
            0
        }
        WM_HOTKEY => {
            match wp as i32 {
                HK_TOGGLE => toggle(a),
                HK_START => start_rec(a),
                HK_PAUSE => end_rec(a, true),
                HK_STOP => end_rec(a, false),
                HK_CMD => {
                    if a.listening {
                        end_rec(a, false);
                    } else if !a.busy {
                        a.cmd_mode = true;
                        a.cmd_buf.clear();
                        a.cmd_last = std::time::Instant::now();
                        start_rec(a);
                        if !a.listening {
                            a.cmd_mode = false;
                        } else {
                            a.status = "Buyruq: gapiring…".into();
                        }
                    }
                }
                _ => {}
            }
            0
        }
        WM_APP_WAKE => {
            while let Ok(m) = a.rx.try_recv() {
                handle(a, m);
            }
            0
        }
        WM_APP_TRAY => {
            match (lp & 0xFFFF) as u32 {
                WM_LBUTTONUP => show(a, !a.shown),
                WM_RBUTTONUP | WM_CONTEXTMENU => menu(a, None),
                _ => {}
            }
            0
        }
        WM_TIMER => {
            if a.cmd_mode && a.listening {
                let idle = a.cmd_last.elapsed().as_secs_f32();
                if (!a.cmd_buf.is_empty() && idle > 1.8) || idle > 12.0 {
                    end_rec(a, false);
                }
            }
            if a.held.as_ref().map(|h| h.1.elapsed().as_millis() > 1200).unwrap_or(false) {
                flush_held(a);
            }
            redraw(a);
            0
        }
        WM_ERASEBKGND => 1,
        WM_PAINT => {
            let mut ps: PAINTSTRUCT = std::mem::zeroed();
            let hdc = BeginPaint(hwnd, &mut ps);
            paint(a, hdc);
            EndPaint(hwnd, &ps);
            0
        }
        WM_DPICHANGED => {
            a.scale = (wp & 0xFFFF) as f32 / 96.0;
            make_fonts(a);
            let r = &*(lp as *const RECT);
            SetWindowPos(hwnd, HWND_TOPMOST, r.left, r.top, (W * a.scale) as i32, (H * a.scale) as i32,
                SWP_NOACTIVATE);
            redraw(a);
            0
        }
        WM_DESTROY => {
            save_config(a);
            a.mic.stop();
            let d = tray_data(a);
            Shell_NotifyIconW(NIM_DELETE, &d);
            for id in [HK_TOGGLE, HK_START, HK_PAUSE, HK_STOP, HK_CMD] {
                UnregisterHotKey(hwnd, id);
            }
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wp, lp),
    }
}

// ---- the status square at the top centre of the screen --------------------------------------

const IND: f32 = 44.0;

unsafe extern "system" fn ind_proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_MOUSEACTIVATE => MA_NOACTIVATE as LRESULT,
        WM_NCHITTEST => HTTRANSPARENT as LRESULT,
        WM_ERASEBKGND => 1,
        WM_PAINT => {
            let mut ps: PAINTSTRUCT = std::mem::zeroed();
            let hdc = BeginPaint(hwnd, &mut ps);
            if !APP.is_null() {
                ind_paint(app(), hdc);
            }
            EndPaint(hwnd, &ps);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wp, lp),
    }
}

unsafe fn indicator_create(inst: HINSTANCE) -> HWND {
    let class = wide("OvozKlaviaturaIndicator");
    let wc = WNDCLASSEXW {
        cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
        style: CS_HREDRAW | CS_VREDRAW,
        lpfnWndProc: Some(ind_proc),
        cbClsExtra: 0,
        cbWndExtra: 0,
        hInstance: inst,
        hIcon: null_mut(),
        hCursor: LoadCursorW(null_mut(), IDC_ARROW),
        hbrBackground: null_mut(),
        lpszMenuName: null(),
        lpszClassName: class.as_ptr(),
        hIconSm: null_mut(),
    };
    RegisterClassExW(&wc);
    let h = CreateWindowExW(
        WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED | WS_EX_TRANSPARENT,
        class.as_ptr(),
        wide("Ovoz Klaviatura holati").as_ptr(),
        WS_POPUP,
        0, 0, IND as i32, IND as i32,
        null_mut(), null_mut(), inst, null(),
    );
    SetLayeredWindowAttributes(h, 0, 140, LWA_ALPHA);
    let corner = DWMWCP_ROUND;
    DwmSetWindowAttribute(h, DWMWA_WINDOW_CORNER_PREFERENCE as u32, &corner as *const _ as *const _, 4);
    h
}

/// Shows ▶ while listening, ⏸ while paused, nothing when stopped.
unsafe fn indicator_update(a: &App) {
    if a.ind.is_null() {
        return;
    }
    let visible = a.listening || a.paused;
    if !visible {
        ShowWindow(a.ind, SW_HIDE);
        return;
    }
    let s = a.scale;
    let size = (IND * s) as i32;
    let mut work: RECT = std::mem::zeroed();
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &mut work as *mut _ as *mut _, 0);
    let x = (work.left + work.right - size) / 2;
    let y = work.top + (14.0 * s) as i32;
    SetWindowPos(a.ind, HWND_TOPMOST, x, y, size, size, SWP_NOACTIVATE | SWP_SHOWWINDOW);
    InvalidateRect(a.ind, null(), 0);
}

unsafe fn ind_paint(a: &App, hdc: HDC) {
    let s = a.scale;
    let n = (IND * s).round() as i32;
    let mem = CreateCompatibleDC(hdc);
    let bmp = CreateCompatibleBitmap(hdc, n, n);
    let old = SelectObject(mem, bmp);
    let mut g: *mut GpGraphics = null_mut();
    GdipCreateFromHDC(mem, &mut g);
    GdipSetSmoothingMode(g, SmoothingModeAntiAlias);
    let f = n as f32;
    {
        let mut b: *mut GpSolidFill = null_mut();
        GdipCreateSolidFill(C_BG, &mut b);
        GdipFillRectangle(g, b as *mut GpBrush, 0.0, 0.0, f, f);
        GdipDeleteBrush(b as *mut GpBrush);
    }
    let listening = a.listening;
    let col = if listening && a.cmd_mode { 0xFF4DA3FF } else if listening { 0xFF34C759 } else { 0xFFFFC107 };
    // border that breathes with the voice
    let lv = if listening { a.mic.level() } else { 0.0 };
    let bw = (2.0 + 4.0 * lv) * s;
    let p = round_rect_path(bw / 2.0, bw / 2.0, f - bw, f - bw, 14.0 * s);
    let mut pen: *mut GpPen = null_mut();
    GdipCreatePen1(col, bw, UnitPixel, &mut pen);
    windows_sys::Win32::Graphics::GdiPlus::GdipDrawPath(g, pen, p);
    GdipDeletePen(pen);
    GdipDeletePath(p);

    let (cx, cy) = (f / 2.0, f / 2.0);
    let r = f * 0.24;
    let mut b: *mut GpSolidFill = null_mut();
    GdipCreateSolidFill(col, &mut b);
    if listening {
        // ▶
        let pts = [
            PointF { X: cx - r * 0.8, Y: cy - r },
            PointF { X: cx + r * 1.05, Y: cy },
            PointF { X: cx - r * 0.8, Y: cy + r },
        ];
        GdipFillPolygon(g, b as *mut GpBrush, pts.as_ptr(), 3, FillModeAlternate);
    } else {
        // ⏸
        let (bw2, bh) = (r * 0.55, r * 2.0);
        for x in [cx - r * 0.75, cx + r * 0.2] {
            let p = round_rect_path(x, cy - r, bw2, bh, bw2 * 0.3);
            GdipFillPath(g, b as *mut GpBrush, p);
            GdipDeletePath(p);
        }
    }
    GdipDeleteBrush(b as *mut GpBrush);
    GdipDeleteGraphics(g);

    BitBlt(hdc, 0, 0, n, n, mem, 0, 0, SRCCOPY);
    SelectObject(mem, old);
    DeleteObject(bmp);
    DeleteDC(mem);
}

fn models_dir() -> PathBuf {
    let exe = std::env::current_exe().unwrap_or_default();
    let dir = exe.parent().map(|p| p.to_path_buf()).unwrap_or_default();
    dir.join("models")
}

/// `--selftest PACK CODE FILE.wav`: no window, no microphone. The WAV goes through the same
/// resampler and engine as the microphone would (as 48 kHz stereo, 10 ms at a time) and the
/// result is written to the log. Exit code 0 when some text came out.
fn selftest(args: &[String]) -> i32 {
    let (pack, code, wav) = (&args[2], &args[3], &args[4]);
    log::log(&format!("selftest {pack} {code} {wav}"));
    let b = match std::fs::read(wav) {
        Ok(b) => b,
        Err(e) => {
            log::log(&format!("selftest: wav: {e}"));
            return 2;
        }
    };
    let rate = u32::from_le_bytes([b[24], b[25], b[26], b[27]]);
    let mut i = 12;
    while &b[i..i + 4] != b"data" {
        i += 8 + u32::from_le_bytes([b[i + 4], b[i + 5], b[i + 6], b[i + 7]]) as usize;
    }
    let pcm: Vec<f32> = b[i + 8..].chunks(2).map(|c| i16::from_le_bytes([c[0], c[1]]) as f32 / 32768.0).collect();
    let n48 = (pcm.len() as u64 * 48000 / rate as u64) as usize;
    let mut mono48: Vec<f32> = (0..n48).map(|k| pcm[(k as u64 * rate as u64 / 48000) as usize]).collect();
    mono48.extend(std::iter::repeat(0.0).take(96000));
    let (tx, rx) = channel();
    let eng = engine::spawn(models_dir(), false, move |o| {
        let _ = tx.send(o);
    });
    let _ = eng.send(Cmd::Start { pack: pack.clone(), code: code.clone() });
    let mut rs = audio::Resampler::new(48000);
    for f in mono48.chunks(480) {
        for c in rs.feed(f) {
            let _ = eng.send(Cmd::Audio(c));
        }
    }
    let _ = eng.send(Cmd::Stop);
    loop {
        match rx.recv_timeout(std::time::Duration::from_secs(300)) {
            Ok(Out::Final(t)) => {
                log::log(&format!("selftest result: «{t}»"));
                return if t.is_empty() { 1 } else { 0 };
            }
            Ok(Out::Error(e)) => {
                log::log(&format!("selftest error: {e}"));
                return 3;
            }
            Ok(_) => {}
            Err(_) => {
                log::log("selftest: no answer");
                return 4;
            }
        }
    }
}

fn main() {
    log::install_crash_logging();
    let args: Vec<String> = std::env::args().collect();
    // --command "Telegramni och": what a voice command would do, without a microphone.
    if args.len() >= 3 && args[1] == "--command" {
        let r = commands::parse(&args[2]).map(|app| commands::launch(&app));
        log::log(&format!("command test «{}»: {:?}", args[2], r));
        std::process::exit(if matches!(r, Some(Ok(_))) { 0 } else { 1 });
    }
    // --act "Bloknotni och": a whole command-mode sentence, without a microphone.
    if args.len() >= 3 && args[1] == "--act" {
        let acts = actions::parse_actions(&args[2]);
        log::log(&format!("act test «{}» → {acts:?}", args[2]));
        let r = actions::run(&acts);
        log::log(&format!("act result: {r:?}"));
        std::process::exit(if r.is_ok() && !acts.is_empty() { 0 } else { 1 });
    }
    if args.len() >= 5 && args[1] == "--selftest" {
        std::process::exit(selftest(&args));
    }
    std::panic::set_hook(Box::new(|info| {
        log::log(&format!("PANIC: {info}"));
        let t = wide(&format!("Ovoz Klaviatura xato bilan to‘xtadi:\n{info}\n\nJurnal: {}", log::path().display()));
        unsafe { MessageBoxW(null_mut(), t.as_ptr(), wide("Ovoz Klaviatura").as_ptr(), MB_ICONERROR) };
    }));
    log::log(&format!("start, version {}", env!("CARGO_PKG_VERSION")));
    unsafe {
        // Only one copy at a time: the second one just exits.
        let class = wide("OvozKlaviaturaPanel");
        if !FindWindowW(class.as_ptr(), null()).is_null() {
            return;
        }
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);

        let mut token = 0usize;
        let input = GdiplusStartupInput { GdiplusVersion: 1, DebugEventCallback: 0, SuppressBackgroundThread: 0, SuppressExternalCodecs: 0 };
        GdiplusStartup(&mut token, &input, null_mut());

        let inst = GetModuleHandleW(null());
        let wc = WNDCLASSEXW {
            cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: inst,
            hIcon: LoadIconW(inst, 1 as _),
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            hbrBackground: null_mut(),
            lpszMenuName: null(),
            lpszClassName: class.as_ptr(),
            hIconSm: null_mut(),
        };
        RegisterClassExW(&wc);

        let (lang, target, pos) = load_config();
        let (ui_tx, ui_rx) = channel::<UiMsg>();
        let etx = ui_tx.clone();
        let engine = engine::spawn(models_dir(), false, move |o| {
            let _ = etx.send(UiMsg::Engine(o));
            wake();
        });

        let hwnd = CreateWindowExW(
            WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
            class.as_ptr(),
            wide("Ovoz Klaviatura").as_ptr(),
            WS_POPUP,
            0, 0, W as i32, H as i32,
            null_mut(), null_mut(), inst, null(),
        );
        HWND_BITS.store(hwnd as isize, Ordering::SeqCst);
        let corner = DWMWCP_ROUND;
        DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE as u32, &corner as *const _ as *const _, 4);

        let scale = GetDpiForWindow(hwnd) as f32 / 96.0;
        let boxed = Box::new(App {
            hwnd,
            lang,
            target,
            engine,
            mic: Mic::new(),
            rx: ui_rx,
            tx: ui_tx,
            listening: false,
            paused: false,
            busy: false,
            ind: null_mut(),
            status: String::new(),
            live: String::new(),
            scale,
            font_small: null_mut(),
            font_big: null_mut(),
            hotkey_ok: false,
            models_dir: models_dir(),
            shown: true,
            pos,
            held: None,
            cmd_mode: false,
            cmd_buf: String::new(),
            cmd_last: std::time::Instant::now(),
        });
        APP = Box::into_raw(boxed);
        let a = app();
        make_fonts(a);
        let keys = [
            (HK_START, MOD_ALT, VK_Z, "Alt+Z"),
            (HK_PAUSE, MOD_ALT, VK_X, "Alt+X"),
            (HK_STOP, MOD_ALT, VK_C, "Alt+C"),
            (HK_CMD, MOD_ALT, VK_B, "Alt+B"),
            (HK_TOGGLE, MOD_CONTROL | MOD_SHIFT, VK_SPACE, "Ctrl+Shift+Space"),
        ];
        let mut ok = 0;
        for (id, m, vk, name) in keys {
            let r = RegisterHotKey(hwnd, id, m | MOD_NOREPEAT, vk as u32) != 0;
            log::log(&format!("hotkey {name}: {}", if r { "ok" } else { "band (boshqa dastur ishlatyapti)" }));
            ok += r as i32;
        }
        a.hotkey_ok = ok > 0;
        a.ind = indicator_create(inst);
        a.status = idle_status(a);
        if !a.models_dir.join("silero_vad.onnx").is_file() {
            a.status = "models papkasi topilmadi — dasturni papkasi bilan birga oching".into();
            log::log(&format!("models not found in {}", a.models_dir.display()));
        }

        // Always start at the bottom centre, just above the taskbar (a dragged position is not kept).
        let (w, h) = ((W * scale) as i32, (H * scale) as i32);
        let mut work: RECT = std::mem::zeroed();
        SystemParametersInfoW(SPI_GETWORKAREA, 0, &mut work as *mut _ as *mut _, 0);
        let (x, y) = ((work.left + work.right - w) / 2, work.bottom - h - (24.0 * scale) as i32);
        SetWindowPos(hwnd, HWND_TOPMOST, x, y, w, h, SWP_NOACTIVATE);
        ShowWindow(hwnd, SW_SHOWNOACTIVATE);
        tray_add(a);

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        GdiplusShutdown(token);
    }
}
