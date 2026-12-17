//! Reference: tinyasr's whole-file transcription of the same WAV (16 kHz mono).
use tinyasr::{Files, Models, Transcription};
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let asr = std::fs::read(format!("{}/{}", a[1], a[2])).unwrap();
    let vad = std::fs::read(format!("{}/silero_vad.onnx", a[1])).unwrap();
    let m = Models::load(Files { asr: &asr, vad: &vad }).unwrap();
    let b = std::fs::read(&a[4]).unwrap();
    let rate = u32::from_le_bytes([b[24], b[25], b[26], b[27]]);
    let pcm: Vec<f32> = b[44..].chunks(2).map(|c| i16::from_le_bytes([c[0], c[1]]) as f32 / 32768.0).collect();
    let n16 = pcm.len() * 16000 / rate as usize;
    let x: Vec<f32> = (0..n16).map(|k| pcm[k * rate as usize / 16000]).collect();
    for ws in Transcription::new(&m, &x, &[a[3].as_str()], 4) {
        println!("{}", ws.iter().map(|w| w.text.clone()).collect::<Vec<_>>().join(" "));
    }
}
