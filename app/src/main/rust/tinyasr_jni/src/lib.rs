//! JNI boundary of `org.futo.voiceinput.tinyasr.TinyAsrNative`.
//!
//! Each handle is one thread that owns the models and the running session: a `Session` borrows its `Models`, and the
//! worker threads of TinyASR inherit the processor cores of the thread that calls in. If TinyASR panics, that thread
//! ends, its reply channel closes, and the app gets an exception.

use jni_sys::*;
use std::ffi::CString;
use std::ptr::null_mut;
use std::sync::mpsc::{channel, Receiver, Sender};
use std::thread::JoinHandle;
use std::time::Instant;
use tinyasr::{Event, Models, Options, Session, Transcription, Word, DEFAULT_BEAM};

/// Strength of the phrase hints; measured in docs/plans/tinyasr-integration.md.
const PHRASE_SCORE: f32 = 1.3;
const THREADS: usize = 2;

enum Command {
    Start,
    Push(Vec<f32>),
    Finish,
    File(Vec<f32>),
    Phrases(Vec<String>),
    Close,
}

type Reply = Result<String, String>;

struct Handle {
    commands: Sender<Command>,
    replies: Receiver<Reply>,
    thread: JoinHandle<()>,
}

impl Handle {
    fn call(&self, command: Command) -> Reply {
        let stopped = |_| "TinyASR stopped unexpectedly".to_string();
        self.commands.send(command).map_err(|_| "TinyASR stopped unexpectedly".to_string())?;
        self.replies.recv().map_err(stopped)?
    }
}

/// The text of a live session: what is final, and the sentence still being recognized.
#[derive(Default)]
struct Text {
    fixed: String,
    open: String,
}

impl Text {
    fn add(&mut self, events: Vec<Event>) {
        for event in events {
            match event {
                Event::Commit(words) => {
                    append(&mut self.fixed, &words);
                    self.open.clear();
                }
                Event::Replace(words) => {
                    self.fixed.clear();
                    append(&mut self.fixed, &words);
                }
                Event::Partial { open, tail } => {
                    self.open.clear();
                    // Starts from the final text so that the first word is joined to it correctly.
                    let mut all = self.fixed.clone();
                    append(&mut all, &open);
                    append(&mut all, &tail);
                    self.open.push_str(&all[self.fixed.len()..]);
                }
                _ => {}
            }
        }
    }

    fn shown(&self) -> String {
        format!("{}{}", self.fixed, self.open)
    }
}

fn append(text: &mut String, words: &[Word]) {
    for word in words {
        if !word.join && !text.is_empty() && !text.ends_with(char::is_whitespace) {
            text.push(' ');
        }
        text.push_str(&word.text);
    }
}

fn recognize(models: &Models, lang: &str, commands: &Receiver<Command>, replies: &Sender<Reply>) {
    let mut phrases: Vec<String> = Vec::new();
    let mut session: Option<Session> = None;
    let mut text = Text::default();
    while let Ok(command) = commands.recv() {
        let hints: Vec<&str> = phrases.iter().map(String::as_str).collect();
        let reply = match command {
            Command::Start => {
                let begin = Instant::now();
                let options = Options {
                    clock: Some(Box::new(move || begin.elapsed().as_secs_f64())),
                    low_cpu: true,
                    ..Default::default()
                };
                text = Text::default();
                session = None;
                Session::new(models, lang, options).map(|mut new| {
                    new.set_context_phrases(&hints, PHRASE_SCORE);
                    session = Some(new);
                    String::new()
                })
            }
            Command::Push(samples) => match session.as_mut() {
                Some(running) => {
                    text.add(running.push(&samples));
                    Ok(text.shown())
                }
                None => Err("TinyASR has not started".into()),
            },
            Command::Finish => match session.take() {
                Some(mut running) => {
                    text.add(running.finish());
                    Ok(std::mem::take(&mut text.fixed))
                }
                None => Err("TinyASR has not started".into()),
            },
            Command::File(samples) => Transcription::new(models, lang, DEFAULT_BEAM).map(|mut file| {
                file.set_context_phrases(&hints, PHRASE_SCORE);
                file.push(&samples);
                file.finish();
                let mut all = String::new();
                for words in file.by_ref() {
                    append(&mut all, &words);
                }
                all
            }),
            Command::Phrases(new) => {
                phrases = new;
                if let Some(running) = session.as_mut() {
                    let hints: Vec<&str> = phrases.iter().map(String::as_str).collect();
                    running.set_context_phrases(&hints, PHRASE_SCORE);
                }
                Ok(String::new())
            }
            Command::Close => return,
        };
        if replies.send(reply).is_err() {
            return;
        }
    }
}

fn open(asr: String, vad: String, lang: String) -> Result<Handle, String> {
    let (commands, inbox) = channel();
    let (outbox, replies) = channel();
    let thread = std::thread::Builder::new()
        .name("tinyasr-main".into())
        .spawn(move || {
            use_fast_cores();
            let models = Models::load_file(&asr, &vad).map(|mut models| {
                models.set_threads(THREADS);
                models
            });
            match models {
                Ok(models) => {
                    if outbox.send(Ok(String::new())).is_ok() {
                        recognize(&models, &lang, &inbox, &outbox);
                    }
                }
                Err(failure) => {
                    let _ = outbox.send(Err(failure.to_string()));
                }
            }
        })
        .map_err(|failure| failure.to_string())?;
    let handle = Handle { commands, replies, thread };
    handle.replies.recv().map_err(|_| "TinyASR stopped while loading".to_string())??;
    Ok(handle)
}

/// Keeps this thread, and the threads it starts, off the slowest cores. Without the capacities, or if Android
/// refuses, the scheduler decides.
fn use_fast_cores() {
    extern "C" {
        fn sched_setaffinity(pid: i32, size: usize, mask: *const u64) -> i32;
    }
    let capacities: Vec<(usize, u32)> = (0..64)
        .filter_map(|cpu| {
            let path = format!("/sys/devices/system/cpu/cpu{cpu}/cpu_capacity");
            Some((cpu, std::fs::read_to_string(path).ok()?.trim().parse().ok()?))
        })
        .collect();
    let Some(slowest) = capacities.iter().map(|&(_, capacity)| capacity).min() else { return };
    let fast: Vec<usize> = capacities.iter().filter(|&&(_, capacity)| capacity > slowest).map(|&(cpu, _)| cpu).collect();
    if fast.len() >= THREADS {
        let mask = fast.iter().fold(0u64, |mask, cpu| mask | 1 << cpu);
        // SAFETY: `mask` is a CPU set of the 8 bytes given as its size; 0 is the calling thread.
        unsafe { sched_setaffinity(0, 8, &mask) };
    }
}

// SAFETY of the functions below: `env` and the references come from the JVM for the running call, and `handle` is a
// value from `open` that `close` has not taken yet; the Kotlin decoder guarantees both.

unsafe fn throw(env: *mut JNIEnv, message: &str) {
    let class = ((**env).FindClass.unwrap())(env, c"java/lang/IllegalStateException".as_ptr());
    let message = CString::new(message.replace('\0', " ")).unwrap_or_default();
    if !class.is_null() {
        ((**env).ThrowNew.unwrap())(env, class, message.as_ptr());
    }
}

unsafe fn bytes(env: *mut JNIEnv, array: jbyteArray) -> String {
    let mut data = vec![0u8; ((**env).GetArrayLength.unwrap())(env, array) as usize];
    ((**env).GetByteArrayRegion.unwrap())(env, array, 0, data.len() as jsize, data.as_mut_ptr().cast());
    String::from_utf8_lossy(&data).into_owned()
}

unsafe fn samples(env: *mut JNIEnv, array: jfloatArray) -> Vec<f32> {
    let mut data = vec![0f32; ((**env).GetArrayLength.unwrap())(env, array) as usize];
    ((**env).GetFloatArrayRegion.unwrap())(env, array, 0, data.len() as jsize, data.as_mut_ptr());
    data
}

/// UTF-8 bytes: `NewStringUTF` takes a different encoding.
unsafe fn answer(env: *mut JNIEnv, reply: Reply) -> jbyteArray {
    match reply {
        Ok(text) => {
            let array = ((**env).NewByteArray.unwrap())(env, text.len() as jsize);
            if !array.is_null() {
                ((**env).SetByteArrayRegion.unwrap())(env, array, 0, text.len() as jsize, text.as_ptr().cast());
            }
            array
        }
        Err(failure) => {
            throw(env, &failure);
            null_mut()
        }
    }
}

unsafe fn call(env: *mut JNIEnv, handle: jlong, command: Command) -> jbyteArray {
    answer(env, (*(handle as *const Handle)).call(command))
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_open(
    env: *mut JNIEnv, _: jobject, asr: jbyteArray, vad: jbyteArray, lang: jbyteArray,
) -> jlong {
    match open(bytes(env, asr), bytes(env, vad), bytes(env, lang)) {
        Ok(handle) => Box::into_raw(Box::new(handle)) as jlong,
        Err(failure) => {
            throw(env, &failure);
            0
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_start(
    env: *mut JNIEnv, _: jobject, handle: jlong,
) -> jbyteArray {
    call(env, handle, Command::Start)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_push(
    env: *mut JNIEnv, _: jobject, handle: jlong, audio: jfloatArray,
) -> jbyteArray {
    call(env, handle, Command::Push(samples(env, audio)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_finish(
    env: *mut JNIEnv, _: jobject, handle: jlong,
) -> jbyteArray {
    call(env, handle, Command::Finish)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_transcribe(
    env: *mut JNIEnv, _: jobject, handle: jlong, audio: jfloatArray,
) -> jbyteArray {
    call(env, handle, Command::File(samples(env, audio)))
}

/// `phrases`: UTF-8, one on each line.
#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_setPhrases(
    env: *mut JNIEnv, _: jobject, handle: jlong, phrases: jbyteArray,
) -> jbyteArray {
    let phrases = bytes(env, phrases).lines().filter(|line| !line.is_empty()).map(String::from).collect();
    call(env, handle, Command::Phrases(phrases))
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_futo_voiceinput_tinyasr_TinyAsrNative_close(
    _: *mut JNIEnv, _: jobject, handle: jlong,
) {
    let handle = Box::from_raw(handle as *mut Handle);
    let _ = handle.commands.send(Command::Close);
    let _ = handle.thread.join(); // the model's memory is free when this returns
}
