//! A small log file (%APPDATA%\OvozKlaviatura\log.txt) to find out what went wrong.

use std::io::Write;
use std::path::PathBuf;

pub fn path() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    base.join("OvozKlaviatura").join("log.txt")
}

pub fn log(s: &str) {
    let p = path();
    if let Some(d) = p.parent() {
        let _ = std::fs::create_dir_all(d);
    }
    // keep it small
    if std::fs::metadata(&p).map(|m| m.len() > 512 * 1024).unwrap_or(false) {
        let _ = std::fs::remove_file(&p);
    }
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(&p) {
        let t = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let _ = writeln!(f, "[{t}] {s}");
    }
}

/// Writes crashes that are not Rust panics (a stack overflow, a bad memory access, an unsupported CPU
/// instruction) to the log too, and sends stderr to stderr.txt next to it.
#[cfg(windows)]
pub fn install_crash_logging() {
    use std::os::windows::io::AsRawHandle;
    use windows_sys::Win32::System::Console::{SetStdHandle, STD_ERROR_HANDLE};
    use windows_sys::Win32::System::Diagnostics::Debug::{SetUnhandledExceptionFilter, EXCEPTION_POINTERS};

    unsafe extern "system" fn filter(p: *const EXCEPTION_POINTERS) -> i32 {
        unsafe {
            if !p.is_null() && !(*p).ExceptionRecord.is_null() {
                let r = &*(*p).ExceptionRecord;
                let base = windows_sys::Win32::System::LibraryLoader::GetModuleHandleW(std::ptr::null()) as usize;
                let at = r.ExceptionAddress as usize;
                let what = match r.ExceptionCode as u32 {
                    0xC0000005 => "xotiraga noto‘g‘ri murojaat (access violation)",
                    0xC00000FD => "stek to‘lib ketdi (stack overflow)",
                    0xC000001D => "protsessor bu buyruqni bilmaydi (illegal instruction)",
                    0xC0000409 => "stek buzildi / abort (fail-fast)",
                    _ => "noma’lum",
                };
                log(&format!(
                    "CRASH: kod {:#010x} — {what}; manzil {:#x} (exe + {:#x})",
                    r.ExceptionCode as u32,
                    at,
                    at.wrapping_sub(base)
                ));
            }
        }
        0 // EXCEPTION_CONTINUE_SEARCH
    }

    let p = path().with_file_name("stderr.txt");
    if let Some(d) = p.parent() {
        let _ = std::fs::create_dir_all(d);
    }
    if let Ok(f) = std::fs::OpenOptions::new().create(true).append(true).open(&p) {
        unsafe { SetStdHandle(STD_ERROR_HANDLE, f.as_raw_handle() as _) };
        std::mem::forget(f);
    }
    unsafe { SetUnhandledExceptionFilter(Some(filter)) };
}

#[cfg(not(windows))]
pub fn install_crash_logging() {}
