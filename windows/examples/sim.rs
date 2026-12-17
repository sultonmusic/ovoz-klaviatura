//! Simulates the Windows app without Windows: a WAV file plays the part of the
//! microphone (48 kHz stereo, 10 ms callbacks, like WASAPI), goes through the
//! same resampler and engine, and what would be typed is printed.
//! usage: cargo run --release --example sim -- MODELS_DIR PACK CODE FILE.wav

#[path = "../src/audio.rs"]
#[allow(dead_code)]
mod audio;
#[path = "../src/engine.rs"]
mod engine;
#[path = "../src/log.rs"]
mod log;

use std::sync::mpsc::channel;
use std::time::{Duration, Instant};

fn read_wav(p: &str) -> (u32, Vec<f32>) {
    let b = std::fs::read(p).expect("wav");
    let rate = u32::from_le_bytes([b[24], b[25], b[26], b[27]]);
    let mut i = 12;
    while &b[i..i + 4] != b"data" {
        i += 8 + u32::from_le_bytes([b[i + 4], b[i + 5], b[i + 6], b[i + 7]]) as usize;
    }
    let d = &b[i + 8..];
    (rate, d.chunks(2).map(|c| i16::from_le_bytes([c[0], c[1]]) as f32 / 32768.0).collect())
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let (dir, pack, code, wav) = (&a[1], &a[2], &a[3], &a[4]);
    let (rate, pcm) = read_wav(wav);
    // to 48 kHz stereo, as a sound card delivers it
    let n48 = (pcm.len() as u64 * 48000 / rate as u64) as usize;
    let mut stereo = Vec::with_capacity(n48 * 2);
    for k in 0..n48 {
        let x = pcm[(k as u64 * rate as u64 / 48000) as usize];
        stereo.push(x);
        stereo.push(x);
    }
    stereo.extend(std::iter::repeat(0.0).take(48000 * 2 * 2)); // 2 s of silence after

    let (tx, rx) = channel();
    let t0 = Instant::now();
    let eng = engine::spawn(dir.into(), false, move |o| {
        let _ = tx.send(o);
    });
    eng.send(engine::Cmd::Start { pack: pack.clone(), code: code.clone() }).unwrap();
    let mut rs = audio::Resampler::new(48000);
    let realtime = std::env::var("REALTIME").is_ok();
    for frame in stereo.chunks(480 * 2) {
        if realtime {
            std::thread::sleep(Duration::from_millis(10));
        }
        let mono: Vec<f32> = frame.chunks(2).map(|f| (f[0] + f[1]) / 2.0).collect();
        for c in rs.feed(&mono) {
            eng.send(engine::Cmd::Audio(c)).unwrap();
        }
    }
    eng.send(engine::Cmd::Stop).unwrap();
    let mut typed = String::new();
    loop {
        match rx.recv_timeout(Duration::from_secs(120)).expect("engine") {
            engine::Out::Loading => println!("[{:5.2}s] model yuklanmoqda", t0.elapsed().as_secs_f32()),
            engine::Out::Listening => println!("[{:5.2}s] eshitmoqda (▶)", t0.elapsed().as_secs_f32()),
            engine::Out::Live { committed, partial } => if std::env::var("LIVE").is_ok() { println!("   live: [{committed}] ~ [{partial}]") },
            engine::Out::Commit(t) => {
                println!("[{:5.2}s] YOZILDI: {t} ", t0.elapsed().as_secs_f32());
                typed.push_str(&t);
                typed.push(' ');
            }
            engine::Out::Final(t) => {
                println!("[{:5.2}s] TUGADI. Butun matn: {t}", t0.elapsed().as_secs_f32());
                break;
            }
            engine::Out::Error(e) => {
                println!("XATO: {e}");
                break;
            }
        }
    }
    println!("Maydonga yozilgan: «{}»  (audio {:.1}s, ishlov {:.1}s)", typed.trim(), pcm.len() as f32 / rate as f32 + 2.0, t0.elapsed().as_secs_f32());
}
