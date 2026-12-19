//! Recognition on its own thread: models are loaded once per pack and kept.

use std::path::PathBuf;
use std::sync::mpsc::{channel, Receiver, Sender};
use std::time::Instant;

use tinyasr::{Event, Files, Models, Options, Session, Word};

pub enum Cmd {
    Start { pack: String, code: String },
    Audio(Vec<f32>),
    Stop,
    Cancel,
}

pub enum Out {
    Loading,
    Listening,
    /// Live view: final words so far, words that may still change.
    Live { committed: String, partial: String },
    /// New final words, ready to type.
    Commit(String),
    /// The session is over; its whole text.
    Final(String),
    Error(String),
}

const SILENCE_AFTER_TEXT: f64 = 4.0;
const SILENCE_NO_TEXT: f64 = 9.0;

pub fn words_text(ws: &[Word]) -> String {
    let mut s = String::new();
    for w in ws {
        if !s.is_empty() && !w.join {
            s.push(' ');
        }
        s.push_str(&w.text);
    }
    s
}

/// `auto_stop`: end a session by itself after a silence (off: it runs until told to stop).
pub fn spawn(models_dir: PathBuf, auto_stop: bool, notify: impl Fn(Out) + Send + 'static) -> Sender<Cmd> {
    let (tx, rx) = channel();
    std::thread::Builder::new()
        .name("tinyasr".into())
        .stack_size(64 << 20)
        .spawn(move || run(models_dir, auto_stop, rx, notify))
        .expect("engine thread");
    tx
}

struct Live {
    session: Session<'static>,
    committed: String,
    partial: String,
    started: Instant,
    last_change: Instant,
    any_text: bool,
    logged_first: bool,
}

fn run(dir: PathBuf, auto_stop: bool, rx: Receiver<Cmd>, notify: impl Fn(Out)) {
    // The models outlive every session made from them: a session is dropped before its models.
    let mut models: Option<(String, *mut Models)> = None;
    let mut live: Option<Live> = None;

    let finish = |live: &mut Option<Live>, notify: &dyn Fn(Out)| {
        if let Some(mut l) = live.take() {
            let ev = l.session.finish();
            apply(&mut l, ev, notify);
            let text = if l.committed.is_empty() { l.partial.clone() } else { l.committed.clone() };
            if l.committed.is_empty() && !l.partial.is_empty() {
                notify(Out::Commit(l.partial.clone()));
            }
            notify(Out::Final(text.trim().to_string()));
        }
    };

    while let Ok(cmd) = rx.recv() {
        match cmd {
            Cmd::Start { pack, code } => {
                live = None;
                if models.as_ref().map(|m| m.0 != pack).unwrap_or(true) {
                    notify(Out::Loading);
                    if let Some((_, p)) = models.take() {
                        unsafe { drop(Box::from_raw(p)) };
                    }
                    match load(&dir, &pack) {
                        Ok(m) => models = Some((pack.clone(), Box::into_raw(Box::new(m)))),
                        Err(e) => {
                            notify(Out::Error(e));
                            continue;
                        }
                    }
                }
                let m: &'static Models = unsafe { &*models.as_ref().unwrap().1 };
                let t0 = Instant::now();
                let opt = Options {
                    start_lang: code.clone(),
                    clock: Some(Box::new(move || t0.elapsed().as_secs_f64())),
                    ..Options::default()
                };
                crate::log::log("session new");
                let session = Session::new(m, &[code.as_str()], opt);
                crate::log::log("session ready");
                let now = Instant::now();
                live = Some(Live {
                    session,
                    committed: String::new(),
                    partial: String::new(),
                    started: now,
                    last_change: now,
                    any_text: false,
                    logged_first: false,
                });
                notify(Out::Listening);
            }
            Cmd::Audio(pcm) => {
                let mut stop = false;
                if let Some(l) = live.as_mut() {
                    if !l.logged_first {
                        crate::log::log("first audio chunk");
                    }
                    let ev = l.session.push(&pcm);
                    if !l.logged_first {
                        crate::log::log("first chunk decoded");
                        l.logged_first = true;
                    }
                    if apply(l, ev, &notify) {
                        l.last_change = Instant::now();
                    }
                    let quiet = l.last_change.elapsed().as_secs_f64();
                    stop = auto_stop
                        && (l.started.elapsed().as_secs() > 300
                            || (l.any_text && quiet > SILENCE_AFTER_TEXT)
                            || (!l.any_text && quiet > SILENCE_NO_TEXT));
                }
                if stop {
                    finish(&mut live, &notify);
                }
            }
            Cmd::Stop => {
                if live.is_some() {
                    finish(&mut live, &notify);
                } else {
                    notify(Out::Final(String::new()));
                }
            }
            Cmd::Cancel => live = None,
        }
    }
}

fn load(dir: &PathBuf, pack: &str) -> Result<Models, String> {
    crate::log::log(&format!("loading {pack}"));
    let asr = std::fs::read(dir.join(pack)).map_err(|_| format!("model topilmadi: models\\{pack}"))?;
    let vad = std::fs::read(dir.join("silero_vad.onnx")).map_err(|_| "model topilmadi: models\\silero_vad.onnx".to_string())?;
    crate::log::log(&format!("read {} + {} bytes", asr.len(), vad.len()));
    let mut m = Models::load(Files { asr: &asr, vad: &vad }).map_err(|e| format!("model yuklanmadi: {e}"))?;
    crate::log::log("models parsed");
    let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(1, 8);
    m.set_threads(threads);
    crate::log::log(&format!("model {pack} loaded, {threads} threads"));
    Ok(m)
}

/// Applies events; true when the visible text changed.
fn apply(l: &mut Live, events: Vec<Event>, notify: &dyn Fn(Out)) -> bool {
    let mut changed = false;
    // Words were committed and no newer partial followed in this batch: the old partial still holds
    // those very words, and showing it again repeats them ("Salom. Ishladi. Salom ishladi").
    let mut stale = false;
    for e in events {
        match e {
            Event::Commit(ws) => {
                let t = words_text(&ws);
                if t.is_empty() {
                    continue;
                }
                if !l.committed.is_empty() {
                    l.committed.push(' ');
                }
                l.committed.push_str(&t);
                l.any_text = true;
                changed = true;
                stale = true;
                notify(Out::Commit(t));
            }
            Event::Partial { open, tail } => {
                stale = false;
                let mut p = words_text(&open);
                let t = words_text(&tail);
                if !t.is_empty() {
                    if !p.is_empty() {
                        p.push(' ');
                    }
                    p.push_str(&t);
                }
                if p != l.partial {
                    if !p.is_empty() {
                        l.any_text = true;
                    }
                    l.partial = p;
                    changed = true;
                }
            }
            _ => {}
        }
    }
    if stale && !l.partial.is_empty() {
        l.partial.clear();
        changed = true;
    }
    if changed {
        notify(Out::Live { committed: l.committed.clone(), partial: l.partial.clone() });
    }
    changed
}
