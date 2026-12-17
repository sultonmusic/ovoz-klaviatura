//! Microphone capture: mono 16 kHz, 100 ms chunks.

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::mpsc::Sender;
use std::sync::Arc;

use crate::engine::Cmd;

pub struct Mic {
    running: Arc<AtomicBool>,
    pub level: Arc<AtomicU32>, // f32 bits, 0..1
}

impl Mic {
    pub fn new() -> Mic {
        Mic { running: Arc::new(AtomicBool::new(false)), level: Arc::new(AtomicU32::new(0)) }
    }

    pub fn running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    pub fn level(&self) -> f32 {
        f32::from_bits(self.level.load(Ordering::Relaxed))
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::SeqCst);
        self.level.store(0f32.to_bits(), Ordering::Relaxed);
    }

    /// Starts capturing on its own thread; errors come back through `on_error`.
    pub fn start(&self, engine: Sender<Cmd>, on_error: impl Fn(String) + Send + 'static) {
        if self.running.swap(true, Ordering::SeqCst) {
            return;
        }
        let running = self.running.clone();
        let level = self.level.clone();
        std::thread::Builder::new()
            .name("mic".into())
            .spawn(move || {
                if let Err(e) = capture(running.clone(), level, engine) {
                    running.store(false, Ordering::SeqCst);
                    on_error(e);
                }
            })
            .expect("mic thread");
    }
}

/// Turns device audio (any rate, any channels) into 16 kHz mono chunks of 1600 samples.
pub struct Resampler {
    ratio: f64, // input samples per output sample
    pos: f64,
    prev: f32,
    out: Vec<f32>,
}

impl Resampler {
    pub fn new(in_rate: u32) -> Resampler {
        Resampler { ratio: in_rate as f64 / 16000.0, pos: 0.0, prev: 0.0, out: Vec::with_capacity(3200) }
    }

    /// Feeds mono samples; returns finished chunks.
    pub fn feed(&mut self, mono: &[f32]) -> Vec<Vec<f32>> {
        let mut chunks = Vec::new();
        let n = mono.len() as f64;
        // `pos` counts from this buffer's start; -1 means the last sample of the previous one.
        while self.pos + 1.0 < n {
            let i = self.pos.floor();
            let frac = (self.pos - i) as f32;
            let a = if i < 0.0 { self.prev } else { mono[i as usize] };
            let b = mono[(i + 1.0) as usize];
            self.out.push(a + (b - a) * frac);
            if self.out.len() == 1600 {
                chunks.push(std::mem::replace(&mut self.out, Vec::with_capacity(1600)));
            }
            self.pos += self.ratio;
        }
        self.pos -= n;
        if let Some(&last) = mono.last() {
            self.prev = last;
        }
        chunks
    }
}

#[cfg(windows)]
fn capture(running: Arc<AtomicBool>, level: Arc<AtomicU32>, engine: Sender<Cmd>) -> Result<(), String> {
    use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
    use cpal::SampleFormat;

    let host = cpal::default_host();
    let device = host.default_input_device().ok_or("mikrofon topilmadi")?;
    let cfg = device.default_input_config().map_err(|e| format!("mikrofon: {e}"))?;
    let channels = cfg.channels() as usize;
    let rate = cfg.sample_rate().0;
    let format = cfg.sample_format();
    crate::log::log(&format!(
        "mic: {} · {} Hz · {} ch · {:?}",
        device.name().unwrap_or_default(),
        rate,
        channels,
        format
    ));
    let config: cpal::StreamConfig = cfg.into();

    let mut rs = Resampler::new(rate);
    let mut handle = move |mono: Vec<f32>| {
        let mut sum = 0f32;
        for s in &mono {
            sum += s * s;
        }
        let rms = (sum / mono.len().max(1) as f32).sqrt();
        level.store((rms * 6.0).min(1.0).to_bits(), Ordering::Relaxed);
        for c in rs.feed(&mono) {
            let _ = engine.send(Cmd::Audio(c));
        }
    };
    let err = |e: cpal::StreamError| eprintln!("mic: {e}");
    let stream = match format {
        SampleFormat::F32 => device.build_input_stream(
            &config,
            move |d: &[f32], _: &_| handle(downmix(d, channels, |x| x)),
            err,
            None,
        ),
        SampleFormat::I16 => device.build_input_stream(
            &config,
            move |d: &[i16], _: &_| handle(downmix(d, channels, |x| x as f32 / 32768.0)),
            err,
            None,
        ),
        SampleFormat::U16 => device.build_input_stream(
            &config,
            move |d: &[u16], _: &_| handle(downmix(d, channels, |x| (x as f32 - 32768.0) / 32768.0)),
            err,
            None,
        ),
        other => return Err(format!("mikrofon formati qo‘llanmaydi: {other:?}")),
    }
    .map_err(|e| format!("mikrofon ochilmadi: {e}"))?;
    stream.play().map_err(|e| format!("mikrofon ishga tushmadi: {e}"))?;
    crate::log::log("mic stream playing");
    while running.load(Ordering::SeqCst) {
        std::thread::sleep(std::time::Duration::from_millis(30));
    }
    drop(stream);
    Ok(())
}

#[cfg(windows)]
fn downmix<T: Copy>(d: &[T], channels: usize, f: impl Fn(T) -> f32) -> Vec<f32> {
    let ch = channels.max(1);
    d.chunks(ch).map(|fr| fr.iter().map(|&x| f(x)).sum::<f32>() / ch as f32).collect()
}

#[cfg(not(windows))]
fn capture(_r: Arc<AtomicBool>, _l: Arc<AtomicU32>, _e: Sender<Cmd>) -> Result<(), String> {
    Err("faqat Windows".into())
}

#[cfg(test)]
mod tests {
    use super::Resampler;

    #[test]
    fn resamples_to_16k_chunks() {
        for rate in [16000u32, 44100, 48000] {
            let mut r = Resampler::new(rate);
            let mut total = 0;
            // 2 s of a 440 Hz tone in uneven buffers
            let n = rate as usize * 2;
            let tone: Vec<f32> = (0..n).map(|i| (i as f32 * 440.0 * 6.2832 / rate as f32).sin()).collect();
            for part in tone.chunks(997) {
                for c in r.feed(part) {
                    assert_eq!(c.len(), 1600);
                    assert!(c.iter().all(|x| x.abs() <= 1.0001));
                    total += 1;
                }
            }
            assert!((19..=20).contains(&total), "rate {rate}: {total} chunks");
        }
    }
}
