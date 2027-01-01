// tasbench asr vad lang threads file|live score phrases.txt|- a.pcm... ; output: name \t audio_s \t work_ms \t first_partial_s \t max_push_ms \t text
use std::time::Instant;
use tinyasr::*;
fn join(ws: &[Word], out: &mut String) {
    for w in ws { if !w.join && !out.is_empty() && !out.ends_with('\n') { out.push(' '); } out.push_str(&w.text); }
}
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let t = Instant::now();
    let mut m = Models::load_file(&a[1], &a[2]).unwrap();
    m.set_threads(a[4].parse().unwrap());
    let score: f32 = a[6].parse().unwrap();
    let ph: Vec<String> = if a[7] == "-" { vec![] } else { std::fs::read_to_string(&a[7]).unwrap().lines().map(String::from).filter(|s| !s.is_empty()).collect() };
    let pr: Vec<&str> = ph.iter().map(|s| s.as_str()).collect();
    eprintln!("load_ms {} langs {:?}", t.elapsed().as_millis(), m.langs());
    for f in &a[8..] {
        let pcm: Vec<f32> = std::fs::read(f).unwrap().chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0).collect();
        let dur = pcm.len() as f64 / 16000.0;
        let mut fin = 0.0f64; let (mut text, mut first, mut maxp, mut work) = (String::new(), -1.0f64, 0.0f64, 0.0f64);
        if a[5] == "file" {
            let t = Instant::now();
            let mut tr = Transcription::new(&m, &a[3], 4).unwrap();
            if !pr.is_empty() { tr.set_context_phrases(&pr, score); }
            tr.push(&pcm); tr.finish();
            for ws in tr.by_ref() { join(&ws, &mut text); }
            work = t.elapsed().as_secs_f64() * 1e3;
        } else {
            let t0 = Instant::now();
            let mut s = Session::new(&m, &a[3], Options { clock: Some(Box::new(move || t0.elapsed().as_secs_f64())), low_cpu: a[5]=="livelow", ..Default::default() }).unwrap();
            if !pr.is_empty() { s.set_context_phrases(&pr, score); }
            let mut done = 0;
            let mut evs = |ev: Vec<Event>, at: f64, text: &mut String| for e in ev { match e {
                Event::Commit(w) => join(&w, text),
                Event::Replace(w) => { text.clear(); join(&w, text) }
                Event::Partial { open, tail } => if first < 0.0 && !(open.is_empty() && tail.is_empty()) { first = at },
                _ => {} } };
            for c in pcm.chunks(1600) {
                let t = Instant::now(); let ev = s.push(c); let d = t.elapsed().as_secs_f64() * 1e3;
                done += c.len(); work += d; maxp = maxp.max(d); evs(ev, done as f64 / 16000.0, &mut text);
            }
            let t = Instant::now(); let ev = s.finish(); let d = t.elapsed().as_secs_f64() * 1e3;
            work += d; evs(ev, dur, &mut text); fin = d;
        }
        println!("{}\t{:.2}\t{:.0}\t{:.2}\t{:.0}\t{}\t{:.0}", f.rsplit('/').next().unwrap(), dur, work, first, maxp, text.replace('\n', " "), fin);
    }
    if let Ok(s) = std::fs::read_to_string("/proc/self/status") { for l in s.lines().filter(|l| l.starts_with("VmHWM")) { eprintln!("{l}"); } }
}
