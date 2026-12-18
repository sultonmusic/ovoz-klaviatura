//! Voice commands: "Telegramni och", "Chrome ni ochib ber", "open notepad" start an app
//! instead of being typed.

use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};

use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

/// Spoken text in lower-case Latin letters and plain words (apostrophes dropped, Cyrillic and the
/// Turkish look-alikes the recognizer sometimes produces mapped to Uzbek Latin).
pub fn tokens(s: &str) -> Vec<String> {
    let mut out = String::new();
    for c in s.chars().flat_map(|c| c.to_lowercase()) {
        let m: &str = match c {
            '\'' | '’' | '‘' | 'ʻ' | 'ʼ' | '`' | '´' | '′' | 'ъ' | 'ь' => "",
            'ş' | 'ш' | 'щ' => "sh",
            'ç' | 'ч' => "ch",
            'ı' | 'и' | 'ы' | 'ӣ' => "i",
            'ö' | 'о' | 'ў' => "o",
            'ü' | 'у' | 'ӯ' => "u",
            'ğ' | 'г' | 'ғ' => "g",
            'ä' | 'а' => "a",
            'б' => "b",
            'в' => "v",
            'д' => "d",
            'е' | 'э' => "e",
            'ё' => "yo",
            'ж' | 'ҷ' => "j",
            'з' => "z",
            'й' => "y",
            'к' => "k",
            'қ' => "q",
            'л' => "l",
            'м' => "m",
            'н' => "n",
            'п' => "p",
            'р' => "r",
            'с' => "s",
            'т' => "t",
            'ф' => "f",
            'х' | 'ҳ' => "x",
            'ц' => "ts",
            'ю' => "yu",
            'я' => "ya",
            c if c.is_ascii_alphanumeric() => {
                out.push(c);
                continue;
            }
            _ => " ",
        };
        out.push_str(m);
    }
    out.split_whitespace().map(|w| w.to_string()).collect()
}

pub fn dist(a: &str, b: &str) -> usize {
    let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
    let mut prev: Vec<usize> = (0..=b.len()).collect();
    for i in 1..=a.len() {
        let mut cur = vec![i; b.len() + 1];
        for j in 1..=b.len() {
            let c = (a[i - 1] != b[j - 1]) as usize;
            cur[j] = (prev[j] + 1).min(cur[j - 1] + 1).min(prev[j - 1] + c);
        }
        prev = cur;
    }
    prev[b.len()]
}

/// "och", "ochib", "ochgin", "ochish" … (one letter of noise allowed).
pub fn is_open_word(w: &str) -> bool {
    const V: [&str; 7] = ["och", "ochib", "ochgin", "ochish", "ochinglar", "ochsin", "ochay"];
    if ["ochiq", "ochil", "ochilgan", "ochildi", "ochilib", "ochdi"].contains(&w) {
        return false;
    }
    V.contains(&w) || (w.len() >= 4 && w.starts_with('o') && V.iter().filter(|v| v.len() >= 5).any(|v| dist(w, v) <= 1))
}

fn is_lead_verb(w: &str) -> bool {
    ["open", "launch", "start", "run", "otkroy", "otkroyte", "zapusti", "zapustite", "zapustit", "otkrit", "ochib"].contains(&w)
}

const FILLER: &[&str] = &["ber", "bering", "iltimos", "menga", "please", "pozhaluysta", "plz", "endi", "hozir", "ni", "ilova", "ilovasi", "ilovasini", "dastur", "dasturi", "dasturini", "app", "application", "programma", "programmasini", "prilozhenie", "the", "my"];

/// If the text is a "open an app" command: the spoken app name (normalised, e.g. "telegram").
pub fn parse(text: &str) -> Option<String> {
    let t = tokens(text);
    if t.is_empty() || t.len() > 7 {
        return None;
    }
    let mut v: Vec<&str> = t.iter().map(|s| s.as_str()).collect();
    // leading polite words
    while v.first().map(|w| ["menga", "iltimos", "please", "pozhaluysta"].contains(w)).unwrap_or(false) {
        v.remove(0);
    }
    // trailing "ber", "bering", "iltimos"
    while v.last().map(|w| ["ber", "bering", "iltimos", "please", "pozhaluysta", "plz"].contains(w)).unwrap_or(false) {
        v.pop();
    }
    let rest: Vec<&str> = if v.len() >= 2 && v[v.len() - 2] == "ishga" && v[v.len() - 1].starts_with("tushir") {
        v[..v.len() - 2].to_vec()
    } else if v.len() >= 2 && is_open_word(v[v.len() - 1]) {
        v[..v.len() - 1].to_vec()
    } else if v.len() >= 2 && is_lead_verb(v[0]) {
        v[1..].to_vec()
    } else {
        return None;
    };
    let mut app: Vec<String> = rest.iter().filter(|w| !FILLER.contains(w)).map(|w| w.to_string()).collect();
    if let Some(l) = app.last_mut() {
        // telegramni → telegram
        if l.len() > 4 && l.ends_with("ni") {
            l.truncate(l.len() - 2);
        }
    }
    if app.is_empty() || app.len() > 3 {
        return None;
    }
    Some(app.join(" "))
}

pub enum Alias {
    Exec(&'static str),
    Scan(&'static str),
}

pub fn alias(app: &str) -> Option<Alias> {
    let a = app.replace(' ', "");
    let r = match a.as_str() {
        "chrome" | "chrom" | "xrom" | "hrom" | "krom" | "xrome" | "hrome" | "googlechrome" | "guglxrom" | "guglchrome" | "gugl" | "google" => Alias::Exec("chrome.exe"),
        "edge" | "edj" | "microsoftedge" => Alias::Exec("msedge.exe"),
        "firefox" | "fayerfoks" | "fayrfoks" | "mozilla" => Alias::Exec("firefox.exe"),
        "word" | "vord" => Alias::Exec("winword.exe"),
        "excel" | "eksel" => Alias::Exec("excel.exe"),
        "powerpoint" | "pauerpoint" | "paverpoint" => Alias::Exec("powerpnt.exe"),
        "notepad" | "bloknot" | "bloknut" => Alias::Exec("notepad.exe"),
        "kalkulyator" | "kalkulator" | "calculator" | "hisoblagich" => Alias::Exec("calc.exe"),
        "paint" | "peynt" => Alias::Exec("mspaint.exe"),
        "explorer" | "provodnik" | "fayllar" | "papka" | "kompyuter" => Alias::Exec("explorer.exe"),
        "cmd" | "buyruqsatri" | "komandastroka" | "terminal" | "konsol" => Alias::Exec("cmd.exe"),
        "sozlamalar" | "parametrlar" | "settings" | "nastroyki" => Alias::Exec("ms-settings:"),
        "dispetcher" | "taskmanager" | "vazifalardispetcheri" => Alias::Exec("taskmgr.exe"),
        "vscode" | "vskod" | "kod" | "code" => Alias::Scan("visual studio code"),
        "vatsap" | "uotsap" | "whatsapp" | "vatsapp" => Alias::Scan("whatsapp"),
        "tg" | "telega" | "telegramm" => Alias::Scan("telegram"),
        _ => return None,
    };
    Some(r)
}

fn start_menu_dirs() -> Vec<PathBuf> {
    let mut v = Vec::new();
    for (var, tail) in [("ProgramData", r"Microsoft\Windows\Start Menu\Programs"), ("APPDATA", r"Microsoft\Windows\Start Menu\Programs")] {
        if let Some(b) = std::env::var_os(var) {
            v.push(PathBuf::from(b).join(tail));
        }
    }
    v
}

fn collect_lnk(dir: &Path, depth: u32, out: &mut Vec<PathBuf>) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    for e in rd.flatten() {
        let p = e.path();
        if p.is_dir() {
            if depth < 3 {
                collect_lnk(&p, depth + 1, out);
            }
        } else if p.extension().map(|x| x.eq_ignore_ascii_case("lnk")).unwrap_or(false) {
            out.push(p);
        }
    }
}

pub fn score(name: &str, app: &str) -> u32 {
    let n = name.replace(' ', "");
    let a = app.replace(' ', "");
    if n.is_empty() || a.is_empty() {
        return 0;
    }
    if n == a {
        100
    } else if n.starts_with(&a) && a.len() >= 3 {
        80
    } else if a.starts_with(&n) && n.len() >= 4 {
        70
    } else if n.contains(&a) && a.len() >= 4 {
        60
    } else if a.len() >= 5 && dist(&n, &a) <= 2 {
        50
    } else if a.len() >= 4 && dist(&n, &a) <= 1 {
        45
    } else {
        0
    }
}

/// A Start-menu shortcut whose name is close to the spoken one: (display name, path).
fn find_shortcut(app: &str) -> Option<(String, PathBuf)> {
    let mut files = Vec::new();
    for d in start_menu_dirs() {
        collect_lnk(&d, 0, &mut files);
    }
    let mut best: Option<(u32, String, PathBuf)> = None;
    for f in files {
        let stem = f.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
        let low = stem.to_lowercase();
        if ["uninstall", "o'chirish", "удалить", "readme", "help", "license", "website", "documentation"].iter().any(|b| low.contains(b)) {
            continue;
        }
        let name = tokens(&stem).join(" ");
        let s = score(&name, app);
        if s > 0 && best.as_ref().map(|b| s > b.0).unwrap_or(true) {
            best = Some((s, stem, f));
        }
    }
    best.map(|b| (b.1, b.2))
}

pub fn shell_open(target: &str) -> bool {
    shell_open_with(target, None)
}

pub fn shell_open_with(target: &str, params: Option<&str>) -> bool {
    let file: Vec<u16> = target.encode_utf16().chain(std::iter::once(0)).collect();
    let op: Vec<u16> = "open\0".encode_utf16().collect();
    let par: Option<Vec<u16>> = params.map(|p| p.encode_utf16().chain(std::iter::once(0)).collect());
    let pp = par.as_ref().map(|p| p.as_ptr()).unwrap_or(null());
    let r = unsafe { ShellExecuteW(null_mut(), op.as_ptr(), file.as_ptr(), pp, null(), SW_SHOWNORMAL) };
    (r as usize) > 32
}

/// Well-known sites that can be "opened" by name.
pub fn site_url(app: &str) -> Option<&'static str> {
    let a = app.replace(' ', "");
    Some(match a.as_str() {
        "gmail" | "jimayil" | "jimeyl" | "gmeyl" | "gmayl" | "jmayl" | "pochta" | "pocta" | "email" | "elektronpochta" => "https://mail.google.com",
        "youtube" | "yutub" | "yutyub" | "yutube" => "https://www.youtube.com",
        "google" | "gugl" | "googl" => "https://www.google.com",
        "instagram" | "instagramm" => "https://www.instagram.com",
        "facebook" | "feysbuk" | "fb" => "https://www.facebook.com",
        "github" | "gitxab" | "gitxub" => "https://github.com",
        "chatgpt" | "chatjipiti" | "chatgpt" => "https://chatgpt.com",
        "claude" | "klod" => "https://claude.ai",
        "xarita" | "maps" | "googlemaps" | "kartalar" => "https://www.google.com/maps",
        "tarjimon" | "translate" | "googletranslate" | "perevodchik" => "https://translate.google.com",
        "telegramweb" | "webtelegram" => "https://web.telegram.org",
        "whatsappweb" => "https://web.whatsapp.com",
        "yandex" | "yandeks" => "https://yandex.com",
        "wikipedia" | "vikipediya" => "https://uz.wikipedia.org",
        _ => return None,
    })
}

/// Store apps (WhatsApp, Spotify from the Store …) have no .lnk: ask PowerShell's Get-StartApps.
fn open_store_app(app: &str) -> Option<String> {
    use std::os::windows::process::CommandExt;
    let safe: String = app.chars().filter(|c| c.is_ascii_alphanumeric() || *c == ' ').collect();
    if safe.trim().len() < 3 {
        return None;
    }
    let script = format!(
        "$n='{}'; $a = Get-StartApps | Where-Object {{ $_.Name -like \"*$n*\" }} | Select-Object -First 1; if ($a) {{ Start-Process explorer.exe \"shell:AppsFolder\\$($a.AppID)\"; Write-Output $a.Name }} else {{ exit 3 }}",
        safe.trim()
    );
    let out = std::process::Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .creation_flags(0x0800_0000) // CREATE_NO_WINDOW
        .output()
        .ok()?;
    if out.status.success() {
        let n = String::from_utf8_lossy(&out.stdout).trim().to_string();
        Some(if n.is_empty() { app.to_string() } else { n })
    } else {
        None
    }
}

/// Starts the app that was named. Ok = what was started; Err = nothing found.
pub fn launch(app: &str) -> Result<String, String> {
    let mut scan_name = app.to_string();
    match alias(app) {
        Some(Alias::Exec(e)) => {
            if shell_open(e) {
                return Ok(app.to_string());
            }
        }
        Some(Alias::Scan(n)) => scan_name = n.to_string(),
        None => {}
    }
    if let Some((name, path)) = find_shortcut(&scan_name) {
        if shell_open(&path.display().to_string()) {
            return Ok(name);
        }
    }
    if let Some(u) = site_url(&scan_name) {
        if shell_open(u) {
            return Ok(app.to_string());
        }
    }
    if let Some(n) = open_store_app(&scan_name) {
        return Ok(n);
    }
    Err(app.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses() {
        assert_eq!(parse("Telegramni och").as_deref(), Some("telegram"));
        assert_eq!(parse("Telegramni o‘ch.").as_deref(), Some("telegram"));
        assert_eq!(parse("Chrome ni ochib ber").as_deref(), Some("chrome"));
        assert_eq!(parse("Xromni ochish").as_deref(), Some("xrom"));
        assert_eq!(parse("Telegram'ni ishga tushir").as_deref(), Some("telegram"));
        assert_eq!(parse("open Notepad").as_deref(), Some("notepad"));
        assert_eq!(parse("Открой калькулятор").as_deref(), Some("kalkulyator"));
        assert_eq!(parse("Телеграмни оч").as_deref(), Some("telegram"));
        assert_eq!(parse("Salom işladi"), None);
        assert_eq!(parse("och"), None);
        assert_eq!(parse("Men bugun ishga bordim"), None);
    }

    #[test]
    fn aliases() {
        assert!(matches!(alias("google chrome"), Some(Alias::Exec("chrome.exe"))));
        assert!(alias("telegram").is_none());
        assert!(score("telegram desktop", "telegram") >= 80);
        assert!(score("telegram", "telegramm") >= 45);
    }
}
