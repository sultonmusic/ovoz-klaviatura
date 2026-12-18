//! Command mode (Alt+B): one spoken sentence becomes a list of actions that run in order —
//! open / close an app, open a site, search, click something on screen by its name,
//! press keys, type or send a message. Example:
//!   "Chrome ni ochib, poiskka Gmail ni och"          → Open(chrome), Open(gmail)
//!   "Telegramni och, keyin Aliga salom deb yubor"     → Open(telegram), Message(Ali, "salom", send)
//!   "Chrome ni yop" · "YouTubeda mushuk videosi qidir" · "Yuborish tugmasini bos" · "Yangi vkladka"

use std::time::Duration;

use windows_sys::Win32::Foundation::{CloseHandle, HWND, LPARAM};
use windows_sys::Win32::System::Threading::{
    GetCurrentProcessId, OpenProcess, QueryFullProcessImageNameW, PROCESS_QUERY_LIMITED_INFORMATION,
};
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

use crate::commands::{self, Alias};

#[derive(Debug, Clone, PartialEq)]
pub enum Action {
    Open(String),
    /// None: the window in front.
    Close(Option<String>),
    Search { site: Option<String>, query: String },
    Click(String),
    Key(KeyName),
    /// `contact`: None = the chat that is open now. `send`: press Enter after typing.
    Message { contact: Option<String>, text: String, send: bool },
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum KeyName {
    Enter,
    Escape,
    Back,
    Forward,
    NewTab,
    CloseTab,
    SelectAll,
    Copy,
    Paste,
    Save,
    Refresh,
    PageDown,
    PageUp,
}

// ---- words -----------------------------------------------------------------------------

#[derive(Debug, Clone)]
struct W {
    /// As spoken/recognised, without punctuation at the ends.
    o: String,
    /// Lower-case Latin letters and digits only.
    n: String,
}

fn words(text: &str) -> Vec<W> {
    text.split_whitespace()
        .filter_map(|w| {
            let o = w.trim_matches(|c: char| !c.is_alphanumeric()).to_string();
            let n = commands::tokens(&o).join("");
            if n.is_empty() {
                None
            } else {
                Some(W { o, n })
            }
        })
        .collect()
}

fn joined(ws: &[W]) -> String {
    ws.iter().map(|w| w.o.as_str()).collect::<Vec<_>>().join(" ")
}

fn norm(ws: &[W]) -> String {
    ws.iter().map(|w| w.n.as_str()).collect::<Vec<_>>().join("")
}

const SEND: &[&str] = &["yubor", "yuboring", "yuborgin", "yuborib", "jonat", "jonating", "jonatgin", "jonatib", "uborib"];
const TYPE: &[&str] = &["yoz", "yozing", "yozgin", "yozib", "ayt", "ayting", "aytib", "aytgin"];
const CLOSE: &[&str] = &["yop", "yopib", "yoping", "yopish", "yopgin", "ochir", "ochiring", "ochirgin", "ochirib", "yoq", "yok", "yopdi"];
/// English / Russian verbs that come first: "Close Telegram", "Click Send", "Search cats".
const LEAD_CLOSE: &[&str] = &["close", "quit", "exit", "kill", "zakroy", "zakroyte", "zakrit"];
const LEAD_OPEN: &[&str] = &["open", "launch", "start", "run", "otkroy", "otkroyte", "zapusti", "zapustite"];
const LEAD_SEARCH: &[&str] = &["search", "find", "google", "naydi", "poisk"];
const LEAD_CLICK: &[&str] = &["click", "press", "tap", "select", "nazhmi", "nazhmite"];
/// "that one", "what I typed": opening it means pressing Enter.
const PRONOUN: &[&str] = &["osha", "oshani", "oshanarsani", "usha", "ushani", "shu", "shuni", "bu", "buni", "yozilgan", "yozilganni", "yozilgannarsani", "narsa", "narsani", "narsasini", "natija", "natijani", "birinchi", "birinchisini", "it", "this", "that", "result"];
const SEARCH: &[&str] = &["qidir", "qidirib", "qidiring", "qidirgin", "izla", "izlab", "izlang", "izlagin"];
const CLICK: &[&str] = &["bos", "bosing", "bosgin", "bosish", "bosib", "tanla", "tanlang", "tanlagin"];
const TRAIL: &[&str] = &["ber", "bering", "iltimos", "please", "pozhaluysta", "plz", "endi", "hozir", "mumkin", "darrov"];
const LEAD: &[&str] = &["menga", "iltimos", "please", "pozhaluysta", "endi", "hozir", "keyin", "songra", "sung", "va", "hamda", "esa"];
const THIS: &[&str] = &["bu", "shu", "buni", "shuni", "oyna", "oynani", "dastur", "dasturni", "ilova", "ilovani", "hozirgi", "joriy", "oynasini", "dasturini", "ilovasini", "this", "window", "current", "app", "program"];
const APP_FILLER: &[&str] = &[
    "ni", "ilova", "ilovasi", "ilovasini", "dastur", "dasturi", "dasturini", "sayt", "saytini", "saytiga", "app", "application", "programma", "programmasini",
    "prilozhenie", "the", "my", "poisk", "poiskka", "poiskga", "poiskda", "qidiruv", "qidiruvga", "qidiruvda", "brauzer", "brauzerda", "brauzerga", "ochiq",
    "yana",
];

fn is_close(w: &str) -> bool {
    CLOSE.contains(&w)
}
fn is_search(w: &str) -> bool {
    SEARCH.contains(&w)
}
fn is_click(w: &str) -> bool {
    CLICK.contains(&w)
}
fn is_open(w: &str) -> bool {
    !is_close(w) && commands::is_open_word(w)
}
fn is_send(w: &str) -> bool {
    SEND.contains(&w)
}
fn is_type(w: &str) -> bool {
    TYPE.contains(&w)
}

fn strip_ends(mut v: Vec<W>) -> Vec<W> {
    while v.first().map(|w| LEAD.contains(&w.n.as_str())).unwrap_or(false) {
        v.remove(0);
    }
    while v.last().map(|w| TRAIL.contains(&w.n.as_str())).unwrap_or(false) {
        v.pop();
    }
    v
}

/// "telegramni" → "telegram", "chromeda" stays unless asked.
fn stem(n: &str) -> String {
    if n.len() > 4 && n.ends_with("ni") {
        n[..n.len() - 2].to_string()
    } else {
        n.to_string()
    }
}

// ---- parsing ---------------------------------------------------------------------------

/// The actions in a spoken sentence (empty if nothing was understood).
pub fn parse_actions(text: &str) -> Vec<Action> {
    let mut out = Vec::new();
    // pieces: "keyin" / "so'ng" split the sentence; so do commas that the recognizer put in.
    let ws = words(text);
    let mut cur: Vec<W> = Vec::new();
    let mut pieces: Vec<Vec<W>> = Vec::new();
    for w in ws {
        if ["keyin", "songra", "sung", "and", "then", "potom", "zatem"].contains(&w.n.as_str()) {
            pieces.push(std::mem::take(&mut cur));
        } else {
            cur.push(w);
        }
    }
    pieces.push(cur);
    for p in pieces {
        piece(strip_ends(p), &mut out);
    }
    out
}

fn piece(v: Vec<W>, out: &mut Vec<Action>) {
    if v.is_empty() {
        return;
    }
    // message: "... deb yubor"
    if v.len() >= 3 {
        let l = v.len();
        let verb = v[l - 1].n.as_str();
        if v[l - 2].n == "deb" && (is_send(verb) || is_type(verb)) {
            let send = is_send(verb);
            // an "open" verb before the contact: "Telegramni ochib Aliga salom deb yubor"
            if let Some(i) = v[..l - 2].iter().position(|w| is_open(&w.n)) {
                if i + 1 < l - 2 {
                    piece(strip_ends(v[..=i].to_vec()), out);
                    message(&v[i + 1..l - 2], send, out);
                    return;
                }
            }
            message(&v[..l - 2], send, out);
            return;
        }
    }
    // English / Russian verb first: "Close Telegram", "Click Send", "Search cats", "Open Chrome"
    if v.len() >= 2 {
        let f = v[0].n.as_str();
        if LEAD_CLOSE.contains(&f) || LEAD_OPEN.contains(&f) || LEAD_SEARCH.contains(&f) || LEAD_CLICK.contains(&f) {
            segment(v, out);
            return;
        }
    }
    // "qidir mushuk videosi": verb first
    if is_search(&v[0].n) && v.len() >= 2 {
        search(&v[1..], out);
        return;
    }
    // split after the first command verb that is followed by more words
    if let Some(i) = v.iter().position(|w| is_open(&w.n) || is_close(&w.n) || is_search(&w.n) || is_click(&w.n)) {
        if i + 1 < v.len() {
            let rest = strip_ends(v[i + 1..].to_vec());
            // "ishga tushir" has no separate verb here; "ochib" + more words splits
            if !rest.is_empty() {
                let head = strip_ends(v[..=i].to_vec());
                segment(head, out);
                piece(rest, out);
                return;
            }
        }
    }
    segment(v, out);
}

fn message(v: &[W], send: bool, out: &mut Vec<Action>) {
    if v.is_empty() {
        return;
    }
    // optional leading "telegramda" / "telegramdan"
    let mut v = v.to_vec();
    if v.len() >= 2 && v[0].n.starts_with("telegram") && (v[0].n.ends_with("da") || v[0].n.ends_with("dan") || v[0].n.ends_with("ga")) {
        v.remove(0);
    }
    // "Google poiskka YouTube deb yoz": the target is a search box, not a person
    let boxy = |n: &str| {
        ["google", "gugl", "googleda", "guglda", "yandex", "youtube", "yutub", "search", "adres", "brauzer", "brauzerda"].contains(&n)
            || ["poisk", "qidiruv", "manzil", "qator", "satr"].iter().any(|p| n.starts_with(p))
    };
    if v.len() >= 2 && boxy(&v[0].n) {
        while v.len() >= 2 && (boxy(&v[0].n) || ["ga", "ka", "qa"].contains(&v[0].n.as_str())) {
            v.remove(0);
        }
        push_message(None, joined(&v), send, out);
        return;
    }
    // "bu chatga ...", "shu chatga ...", "bunga ..."
    if v.len() >= 3 && ["bu", "shu"].contains(&v[0].n.as_str()) && v[1].n.starts_with("chat") {
        push_message(None, joined(&v[2..]), send, out);
        return;
    }
    if v.len() >= 2 && ["bunga", "shunga", "buga", "shuga"].contains(&v[0].n.as_str()) {
        push_message(None, joined(&v[1..]), send, out);
        return;
    }
    // contact: words up to a "ga" word, or one word ending in ga/ka/qa
    let is_to = |n: &str| ["ga", "ka", "qa", "gaa"].contains(&n);
    let first_to = v.iter().position(|w| is_to(&w.n));
    if let Some(i) = first_to {
        if i >= 1 && i + 1 < v.len() && i <= 3 {
            let contact = joined(&v[..i]);
            let text = joined(&v[i + 1..]);
            push_message(Some(contact), text, send, out);
            return;
        }
    }
    let w0 = &v[0];
    for suf in ["ga", "ka", "qa"] {
        if w0.n.len() > 3 && w0.n.ends_with(suf) && v.len() >= 2 {
            let base: String = w0.o.chars().take(w0.o.chars().count().saturating_sub(2)).collect();
            let text = joined(&v[1..]);
            push_message(Some(base), text, send, out);
            return;
        }
    }
    // "bunga ...", "shu chatga ..."
    push_message(None, joined(&v), send, out);
}

fn push_message(contact: Option<String>, text: String, send: bool, out: &mut Vec<Action>) {
    let contact = contact.filter(|c| {
        let n = commands::tokens(c).join("");
        // "Google poiskka YouTube deb yoz": a search box, not a person
        if ["poisk", "qidiruv", "qidir", "google", "gugl", "brauzer", "sayt", "youtube", "yutub", "adres", "manzil", "search", "yandex", "yandeks", "panel"].iter().any(|b| n.contains(b)) {
            return false;
        }
        !["bu", "shu", "buchat", "shuchat", "bunga", "shunga", "buga", "chat", "bu chat"].contains(&n.as_str())
            && !n.ends_with("chat")
    });
    if !text.trim().is_empty() {
        out.push(Action::Message { contact, text, send });
    }
}

fn key_for(n: &str) -> Option<KeyName> {
    Some(match n {
        "enter" | "enterbos" | "entir" | "yuborish" | "yuboring" | "yubor" => KeyName::Enter,
        "escape" | "esc" | "bekor" | "bekorqil" => KeyName::Escape,
        "orqaga" | "back" | "ortga" => KeyName::Back,
        "oldinga" | "forward" => KeyName::Forward,
        "yangivkladka" | "yangitab" | "yangisahifa" | "yangioyna" | "yangivarak" | "newtab" => KeyName::NewTab,
        "vkladkaniyop" | "tabniyop" | "varaqniyop" | "sahifaniyop" | "vkladkaniyoping" => KeyName::CloseTab,
        "hammasinitanla" | "hammasinitanlash" | "hammasinibelgila" | "barchasinitanla" => KeyName::SelectAll,
        "nusxaol" | "nusxaoling" | "kopiya" | "kopiyaqil" | "nusxala" => KeyName::Copy,
        "qoy" | "qoying" | "vstavka" | "qoyish" | "joylashtir" => KeyName::Paste,
        "saqla" | "saqlash" | "saqlang" => KeyName::Save,
        "yangila" | "yangilash" | "yangilang" | "refresh" | "yangilab" => KeyName::Refresh,
        "pastga" | "pastgaaylantir" | "pastgatush" | "pastgasurish" => KeyName::PageDown,
        "yuqoriga" | "yuqorigaaylantir" | "tepaga" | "tepagaaylantir" => KeyName::PageUp,
        _ => return None,
    })
}

fn segment(v: Vec<W>, out: &mut Vec<Action>) {
    let v = strip_ends(v);
    if v.is_empty() {
        return;
    }
    if let Some(k) = key_for(&norm(&v)) {
        out.push(Action::Key(k));
        return;
    }
    let l = v.len();
    let last = v[l - 1].n.as_str();
    if l >= 2 {
        let f = v[0].n.as_str();
        let rest = &v[1..];
        if LEAD_CLOSE.contains(&f) {
            let r: Vec<W> = rest.iter().filter(|w| !APP_FILLER.contains(&w.n.as_str())).cloned().collect();
            if r.is_empty() || r.iter().all(|w| THIS.contains(&w.n.as_str())) {
                out.push(Action::Close(None));
            } else {
                out.push(Action::Close(Some(norm(&r))));
            }
            return;
        }
        if LEAD_OPEN.contains(&f) {
            app_open(rest, out);
            return;
        }
        if LEAD_SEARCH.contains(&f) {
            search(rest, out);
            return;
        }
        if LEAD_CLICK.contains(&f) {
            out.push(Action::Click(joined(rest)));
            return;
        }
    }
    if l == 1 && LEAD_CLOSE.contains(&last) {
        out.push(Action::Close(None));
        return;
    }
    // "qidir" / "och" alone: press Enter (search what was typed, open the typed address)
    if l == 1 && (is_search(last) || is_open(last)) {
        out.push(Action::Key(KeyName::Enter));
        return;
    }
    // "ishga tushir"
    if l >= 2 && v[l - 2].n == "ishga" && last.starts_with("tushir") {
        app_open(&v[..l - 2], out);
        return;
    }
    if is_close(last) {
        let rest: Vec<W> = v[..l - 1].iter().filter(|w| !APP_FILLER.contains(&w.n.as_str())).cloned().collect();
        if let Some(k) = key_for(&format!("{}yop", norm(&rest))) {
            out.push(Action::Key(k));
        } else if rest.is_empty() || rest.iter().all(|w| THIS.contains(&w.n.as_str())) {
            out.push(Action::Close(None));
        } else {
            out.push(Action::Close(Some(stem(&norm(&rest)))));
        }
        return;
    }
    if is_search(last) {
        search(&v[..l - 1], out);
        return;
    }
    if is_click(last) {
        let rest: Vec<W> = v[..l - 1].to_vec();
        let mut label = joined(&rest);
        let low = label.to_lowercase();
        for suf in ["ni", "ga", "ka", "qa", "ni "] {
            if low.ends_with(suf) && label.chars().count() > suf.len() + 2 {
                let keep = label.chars().count() - suf.len();
                label = label.chars().take(keep).collect();
                break;
            }
        }
        for tail in [" tugmasini", " tugmasi", " tugmani", " knopkasini", " knopka", " tugma", " havolani", " ssilkani"] {
            if label.to_lowercase().ends_with(tail) {
                let keep = label.chars().count() - tail.chars().count();
                label = label.chars().take(keep).collect();
            }
        }
        if !label.trim().is_empty() {
            out.push(Action::Click(label.trim().to_string()));
        }
        return;
    }
    if is_open(last) {
        app_open(&v[..l - 1], out);
        return;
    }
}

fn app_open(rest: &[W], out: &mut Vec<Action>) {
    let app: Vec<String> = rest.iter().filter(|w| !APP_FILLER.contains(&w.n.as_str())).map(|w| w.n.clone()).collect();
    if app.is_empty() || app.iter().all(|w| PRONOUN.contains(&w.as_str())) {
        // "o‘shani och", "shuni och": open what was just typed = Enter
        out.push(Action::Key(KeyName::Enter));
        return;
    }
    if app.len() > 3 {
        return;
    }
    let mut a = app.join(" ");
    if a.len() > 4 && a.ends_with("ni") {
        a.truncate(a.len() - 2);
    }
    out.push(Action::Open(a));
}

const SITES: &[(&str, &str)] = &[
    ("google", "google"),
    ("gugl", "google"),
    ("youtube", "youtube"),
    ("yutub", "youtube"),
    ("yutyub", "youtube"),
    ("yandex", "yandex"),
    ("yandeks", "yandex"),
    ("xarita", "maps"),
    ("maps", "maps"),
];

fn search(v: &[W], out: &mut Vec<Action>) {
    let mut v: Vec<W> = v.iter().filter(|w| !APP_FILLER.contains(&w.n.as_str()) || w.n == "ni").cloned().collect();
    let mut site = None;
    if let Some(f) = v.first() {
        for (k, name) in SITES {
            for suf in ["", "da", "dan", "ga", "ni"] {
                if f.n == format!("{k}{suf}") && v.len() >= 2 {
                    site = Some(name.to_string());
                }
            }
        }
        if site.is_some() {
            v.remove(0);
        }
    }
    while v.last().map(|w| ["ni", "haqida", "boyicha", "togrisida"].contains(&w.n.as_str())).unwrap_or(false) {
        v.pop();
    }
    let mut q = joined(&v);
    // "mushukni" at the end of the query → keep as is (search engines cope)
    if q.trim().is_empty() {
        return;
    }
    q = q.trim().to_string();
    out.push(Action::Search { site, query: q });
}

// ---- running ---------------------------------------------------------------------------

/// Runs the actions one after another. Ok: a short summary; Err: what failed.
pub fn run(actions: &[Action]) -> Result<String, String> {
    let mut done: Vec<String> = Vec::new();
    let mut browser: Option<&'static str> = None;
    for a in actions {
        match a {
            Action::Open(app) => {
                let was_open = !find_windows(app).is_empty();
                if let Some(Alias::Exec(e)) = commands::alias(app) {
                    if ["chrome.exe", "msedge.exe", "firefox.exe"].contains(&e) {
                        browser = Some(e);
                    }
                }
                // a site name while a browser was named: open it in that browser
                if let (Some(b), Some(url)) = (browser, commands::site_url(app)) {
                    if commands::alias(app).is_none() && commands::shell_open_with(b, Some(url)) {
                        done.push(format!("{app} ochildi"));
                        sleep(900);
                        continue;
                    }
                }
                match commands::launch(app) {
                    Ok(name) => {
                        done.push(format!("{name} ochildi"));
                        sleep(if was_open { 900 } else { 2600 });
                    }
                    Err(n) => return Err(format!("«{n}» topilmadi{}", summary(&done))),
                }
            }
            Action::Close(None) => {
                if close_foreground() {
                    done.push("oyna yopildi".into());
                    sleep(500);
                } else {
                    return Err(format!("yopadigan oyna yo‘q{}", summary(&done)));
                }
            }
            Action::Close(Some(app)) => {
                let n = close_app(app);
                if n == 0 {
                    return Err(format!("«{app}» ochiq emas{}", summary(&done)));
                }
                done.push(format!("{app} yopildi"));
                sleep(500);
            }
            Action::Search { site, query } => {
                let q = url_encode(query);
                let url = match site.as_deref() {
                    Some("youtube") => format!("https://www.youtube.com/results?search_query={q}"),
                    Some("yandex") => format!("https://yandex.com/search/?text={q}"),
                    Some("maps") => format!("https://www.google.com/maps/search/?api=1&query={q}"),
                    _ => format!("https://www.google.com/search?q={q}"),
                };
                let ok = match browser {
                    Some(b) => commands::shell_open_with(b, Some(&url)),
                    None => commands::shell_open(&url),
                };
                if !ok {
                    return Err(format!("brauzer ochilmadi{}", summary(&done)));
                }
                done.push(format!("«{query}» qidirildi"));
                sleep(900);
            }
            Action::Click(label) => match click_by_name(label) {
                Ok(name) => {
                    done.push(format!("«{name}» bosildi"));
                    sleep(500);
                }
                Err(e) => return Err(format!("{e}{}", summary(&done))),
            },
            Action::Key(k) => {
                press(*k);
                done.push(format!("{k:?}"));
                sleep(250);
            }
            Action::Message { contact, text, send } => {
                if let Some(c) = contact {
                    if fg_stem() != "telegram" {
                        match commands::launch("telegram") {
                            Ok(_) => sleep(2800),
                            Err(_) => return Err(format!("Telegram topilmadi{}", summary(&done))),
                        }
                    }
                    // Telegram Desktop: Ctrl+K = chat search; Enter opens the first match
                    combo(&[VK_CONTROL, VK_K]);
                    sleep(600);
                    crate::type_text(c);
                    sleep(1100);
                    tap(VK_RETURN);
                    sleep(800);
                    done.push(format!("{c} chati"));
                }
                crate::type_text(text);
                if *send {
                    sleep(250);
                    tap(VK_RETURN);
                    done.push("yuborildi".into());
                } else {
                    done.push("yozildi".into());
                }
                sleep(300);
            }
        }
    }
    Ok(done.join(" · "))
}

fn summary(done: &[String]) -> String {
    if done.is_empty() {
        String::new()
    } else {
        format!(" (bajarildi: {})", done.join(", "))
    }
}

fn sleep(ms: u64) {
    std::thread::sleep(Duration::from_millis(ms));
}

fn url_encode(s: &str) -> String {
    let mut o = String::new();
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => o.push(b as char),
            b' ' => o.push('+'),
            _ => o.push_str(&format!("%{b:02X}")),
        }
    }
    o
}

// ---- keys ------------------------------------------------------------------------------

fn key_input(vk: u16, up: bool) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT { wVk: vk, wScan: 0, dwFlags: if up { KEYEVENTF_KEYUP } else { 0 }, time: 0, dwExtraInfo: 0 },
        },
    }
}

fn combo(keys: &[u16]) {
    let mut v: Vec<INPUT> = keys.iter().map(|k| key_input(*k, false)).collect();
    v.extend(keys.iter().rev().map(|k| key_input(*k, true)));
    unsafe { SendInput(v.len() as u32, v.as_ptr(), std::mem::size_of::<INPUT>() as i32) };
}

fn tap(vk: u16) {
    combo(&[vk]);
}

fn press(k: KeyName) {
    match k {
        KeyName::Enter => tap(VK_RETURN),
        KeyName::Escape => tap(VK_ESCAPE),
        KeyName::Back => combo(&[VK_MENU, VK_LEFT]),
        KeyName::Forward => combo(&[VK_MENU, VK_RIGHT]),
        KeyName::NewTab => combo(&[VK_CONTROL, VK_T]),
        KeyName::CloseTab => combo(&[VK_CONTROL, VK_W]),
        KeyName::SelectAll => combo(&[VK_CONTROL, VK_A]),
        KeyName::Copy => combo(&[VK_CONTROL, VK_C]),
        KeyName::Paste => combo(&[VK_CONTROL, VK_V]),
        KeyName::Save => combo(&[VK_CONTROL, VK_S]),
        KeyName::Refresh => tap(VK_F5),
        KeyName::PageDown => tap(VK_NEXT),
        KeyName::PageUp => tap(VK_PRIOR),
    }
}

// ---- windows ---------------------------------------------------------------------------

struct Win {
    hwnd: HWND,
    stem: String,
    title: String,
}

fn exe_stem(pid: u32) -> String {
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return String::new();
        }
        let mut buf = [0u16; 520];
        let mut n = buf.len() as u32;
        let ok = QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut n);
        CloseHandle(h);
        if ok == 0 {
            return String::new();
        }
        let p = String::from_utf16_lossy(&buf[..n as usize]);
        std::path::Path::new(&p).file_stem().map(|s| s.to_string_lossy().to_lowercase()).unwrap_or_default()
    }
}

unsafe extern "system" fn collect(hwnd: HWND, lp: LPARAM) -> i32 {
    let v = &mut *(lp as *mut Vec<Win>);
    if IsWindowVisible(hwnd) == 0 || (GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32 & WS_EX_TOOLWINDOW) != 0 {
        return 1;
    }
    let mut t = [0u16; 256];
    let n = GetWindowTextW(hwnd, t.as_mut_ptr(), 256);
    if n <= 0 {
        return 1;
    }
    let mut pid = 0u32;
    GetWindowThreadProcessId(hwnd, &mut pid);
    if pid == GetCurrentProcessId() {
        return 1;
    }
    v.push(Win { hwnd, stem: exe_stem(pid), title: String::from_utf16_lossy(&t[..n as usize]) });
    1
}

fn all_windows() -> Vec<Win> {
    let mut v: Vec<Win> = Vec::new();
    unsafe { EnumWindows(Some(collect), &mut v as *mut _ as LPARAM) };
    v
}

fn app_matches(w: &Win, app: &str) -> bool {
    let mut names: Vec<String> = vec![app.to_string()];
    if let Some(Alias::Exec(e)) = commands::alias(app) {
        names.push(e.trim_end_matches(".exe").to_string());
    }
    if let Some(Alias::Scan(n)) = commands::alias(app) {
        names.push(n.to_string());
    }
    let stem = commands::tokens(&w.stem).join(" ");
    let title = commands::tokens(&w.title).join(" ");
    names.iter().any(|n| commands::score(&stem, n) >= 70 || (n.len() >= 6 && commands::score(&stem, n) >= 50) || (n.len() >= 4 && commands::score(&title, n) >= 60))
}

fn find_windows(app: &str) -> Vec<Win> {
    all_windows().into_iter().filter(|w| app_matches(w, app)).collect()
}

fn close_app(app: &str) -> usize {
    let ws = find_windows(app);
    for w in &ws {
        unsafe { PostMessageW(w.hwnd, WM_CLOSE, 0, 0) };
    }
    ws.len()
}

fn close_foreground() -> bool {
    unsafe {
        let h = GetForegroundWindow();
        if h.is_null() {
            return false;
        }
        let mut pid = 0u32;
        GetWindowThreadProcessId(h, &mut pid);
        if pid == GetCurrentProcessId() {
            return false;
        }
        PostMessageW(h, WM_CLOSE, 0, 0) != 0
    }
}

fn fg_stem() -> String {
    unsafe {
        let h = GetForegroundWindow();
        let mut pid = 0u32;
        GetWindowThreadProcessId(h, &mut pid);
        exe_stem(pid)
    }
}

// ---- clicking things by their name (UI Automation through PowerShell) ---------------------

fn click_by_name(label: &str) -> Result<String, String> {
    use std::io::Read;
    use std::os::windows::process::CommandExt;
    use std::process::{Command, Stdio};

    let hwnd = unsafe { GetForegroundWindow() } as isize;
    if hwnd == 0 {
        return Err("oyna topilmadi".into());
    }
    let script = format!(
        r#"[Console]::OutputEncoding=[Text.Encoding]::UTF8
Add-Type -TypeDefinition 'using System.Runtime.InteropServices; public class D {{ [DllImport("user32.dll")] public static extern bool SetProcessDPIAware(); }}'
[void][D]::SetProcessDPIAware()
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$r=[Windows.Automation.AutomationElement]::FromHandle([IntPtr]{hwnd})
$all=$r.FindAll([Windows.Automation.TreeScope]::Descendants,[Windows.Automation.Condition]::TrueCondition)
$i=0
foreach($e in $all){{ $c=$e.Current; if($c.Name -and -not $c.IsOffscreen){{ $b=$c.BoundingRectangle; if($b.Width -gt 0 -and $b.Height -gt 0 -and $b.Width -lt 3000){{ ('{{0}}|{{1}}|{{2}}|{{3}}|{{4}}' -f ($c.Name -replace '[|\r\n]',' '),[int]$b.Left,[int]$b.Top,[int]$b.Right,[int]$b.Bottom); $i++; if($i -ge 2500){{break}} }} }} }}"#
    );
    let mut child = Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .creation_flags(0x0800_0000)
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| "PowerShell ishga tushmadi".to_string())?;
    let mut stdout = child.stdout.take().unwrap();
    let reader = std::thread::spawn(move || {
        let mut b = Vec::new();
        let _ = stdout.read_to_end(&mut b);
        b
    });
    let t0 = std::time::Instant::now();
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) if t0.elapsed() > Duration::from_secs(20) => {
                let _ = child.kill();
                break;
            }
            Ok(None) => sleep(60),
            Err(_) => break,
        }
    }
    let bytes = reader.join().unwrap_or_default();
    let text = String::from_utf8_lossy(&bytes).to_string();
    let want = commands::tokens(label).join(" ");
    let mut best: Option<(u32, usize, String, i32, i32)> = None;
    for line in text.lines() {
        let p: Vec<&str> = line.trim().rsplitn(5, '|').collect();
        if p.len() != 5 {
            continue;
        }
        let (b, r, t, l, name) = (p[0], p[1], p[2], p[3], p[4]);
        let (Ok(l), Ok(t), Ok(r), Ok(b)) = (l.parse::<i32>(), t.parse::<i32>(), r.parse::<i32>(), b.parse::<i32>()) else { continue };
        let n = commands::tokens(name).join(" ");
        let s = commands::score(&n, &want);
        if s >= 60 && best.as_ref().map(|x| s > x.0 || (s == x.0 && name.len() < x.1)).unwrap_or(true) {
            best = Some((s, name.len(), name.to_string(), (l + r) / 2, (t + b) / 2));
        }
    }
    let Some((_, _, name, x, y)) = best else {
        return Err(format!("«{label}» nomli tugma topilmadi"));
    };
    unsafe {
        SetCursorPos(x, y);
        let mi = |f: u32| INPUT {
            r#type: INPUT_MOUSE,
            Anonymous: INPUT_0 { mi: MOUSEINPUT { dx: 0, dy: 0, mouseData: 0, dwFlags: f, time: 0, dwExtraInfo: 0 } },
        };
        let v = [mi(MOUSEEVENTF_LEFTDOWN), mi(MOUSEEVENTF_LEFTUP)];
        SendInput(2, v.as_ptr(), std::mem::size_of::<INPUT>() as i32);
    }
    Ok(name)
}

#[cfg(test)]
mod tests {
    use super::*;
    use Action::*;

    #[test]
    fn open_and_site() {
        assert_eq!(parse_actions("Chrome ni ochib poiskka Jimayilni och"), vec![Open("chrome".into()), Open("jimayil".into())]);
        assert_eq!(parse_actions("Telegramni och"), vec![Open("telegram".into())]);
        assert_eq!(parse_actions("Chrome ni ochib ber"), vec![Open("chrome".into())]);
        assert_eq!(parse_actions("Bloknotni ishga tushir"), vec![Open("bloknot".into())]);
    }

    #[test]
    fn close_and_keys() {
        assert_eq!(parse_actions("Chrome ni yop"), vec![Close(Some("chrome".into()))]);
        assert_eq!(parse_actions("Telegramni yopib ber"), vec![Close(Some("telegram".into()))]);
        assert_eq!(parse_actions("Oynani yop"), vec![Close(None)]);
        assert_eq!(parse_actions("Yangi vkladka"), vec![Key(KeyName::NewTab)]);
        assert_eq!(parse_actions("Vkladkani yop"), vec![Key(KeyName::CloseTab)]);
        assert_eq!(parse_actions("Orqaga"), vec![Key(KeyName::Back)]);
    }

    #[test]
    fn search_and_click() {
        assert_eq!(parse_actions("Mushuk videosini qidir"), vec![Search { site: None, query: "Mushuk videosini".into() }]);
        assert_eq!(parse_actions("YouTubeda mushuk videolari qidir"), vec![Search { site: Some("youtube".into()), query: "mushuk videolari".into() }]);
        assert_eq!(parse_actions("Yuborish tugmasini bos"), vec![Click("Yuborish".into())]);
        assert_eq!(parse_actions("Kirish ni bos"), vec![Click("Kirish".into())]);
    }

    #[test]
    fn messages() {
        assert_eq!(
            parse_actions("Aliga salom deb yubor"),
            vec![Message { contact: Some("Ali".into()), text: "salom".into(), send: true }]
        );
        assert_eq!(
            parse_actions("Ali ga qalaysan deb yozib ber"),
            vec![Message { contact: Some("Ali".into()), text: "qalaysan".into(), send: false }]
        );
        assert_eq!(
            parse_actions("Telegramni och keyin Ali Valiyev ga ertaga uchrashamiz deb yubor"),
            vec![Open("telegram".into()), Message { contact: Some("Ali Valiyev".into()), text: "ertaga uchrashamiz".into(), send: true }]
        );
        assert_eq!(
            parse_actions("Telegramni ochib Aliga salom deb yubor"),
            vec![Open("telegram".into()), Message { contact: Some("Ali".into()), text: "salom".into(), send: true }]
        );
        assert_eq!(parse_actions("Bu chatga rahmat deb yubor"), vec![Message { contact: None, text: "rahmat".into(), send: true }]);
        assert_eq!(parse_actions("Rahmat deb yubor"), vec![Message { contact: None, text: "Rahmat".into(), send: true }]);
    }

    #[test]
    fn english_and_enter() {
        assert_eq!(parse_actions("Close Telegram."), vec![Close(Some("telegram".into()))]);
        assert_eq!(parse_actions("Close Telegraph."), vec![Close(Some("telegraph".into()))]);
        assert_eq!(parse_actions("Open Telegram."), vec![Open("telegram".into())]);
        assert_eq!(parse_actions("Close"), vec![Close(None)]);
        assert_eq!(parse_actions("Close this window"), vec![Close(None)]);
        assert_eq!(parse_actions("Click Send"), vec![Click("Send".into())]);
        assert_eq!(parse_actions("Search cats on YouTube"), vec![Search { site: None, query: "cats on YouTube".into() }]);
        assert_eq!(parse_actions("O‘shani och"), vec![Key(KeyName::Enter)]);
        assert_eq!(parse_actions("Shuni ochib ber"), vec![Key(KeyName::Enter)]);
        assert_eq!(parse_actions("Qidir"), vec![Key(KeyName::Enter)]);
        assert_eq!(parse_actions("Google poiskka YouTube deb yoz keyin o‘shani och"), vec![Message { contact: None, text: "YouTube".into(), send: false }, Key(KeyName::Enter)]);
        assert_eq!(parse_actions("Google poisk ga YouTube deb ayt"), vec![Message { contact: None, text: "YouTube".into(), send: false }]);
    }

    #[test]
    fn nothing() {
        assert!(parse_actions("Bugun havo juda yaxshi").is_empty());
    }
}
