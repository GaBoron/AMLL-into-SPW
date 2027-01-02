//! Bounded, serial diagnostic writes. Export is a barrier: all records
//! accepted before it are written before the archive is read.
mod files;

use crate::{guard, handles::Store, Result};
use files::Logs;
use jni::{
    objects::{JObject, JString},
    sys::jstring,
    JNIEnv,
};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::mpsc::{sync_channel, RecvTimeoutError, SyncSender};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

enum Command {
    Record(SystemTime, String, String),
    Maintain(SystemTime, SyncSender<()>),
    Export(SyncSender<std::result::Result<Option<PathBuf>, String>>),
    Stop,
}
struct Writer {
    queue: SyncSender<Command>,
    thread: Option<JoinHandle<()>>,
    skipped: usize,
}
impl Drop for Writer {
    fn drop(&mut self) {
        let _ = self.queue.send(Command::Stop);
        if let Some(worker) = self.thread.take() {
            let _ = worker.join();
        }
    }
}
impl Writer {
    fn open(root: PathBuf) -> Result<Self> {
        let (queue, receiver) = sync_channel(512);
        let worker = thread::Builder::new()
            .name("amll-diagnostics".into())
            .spawn(move || {
                let mut logs = Logs::new(root);
                let mut failures = HashMap::new();
                let mut next = Instant::now() + Duration::from_secs(3600);
                loop {
                    if Instant::now() >= next {
                        let _ = logs.maintain(SystemTime::now(), 0);
                        next = Instant::now() + Duration::from_secs(3600);
                    }
                    match receiver.recv_timeout(next.saturating_duration_since(Instant::now())) {
                        Err(RecvTimeoutError::Timeout) => continue,
                        Err(_) | Ok(Command::Stop) => break,
                        Ok(Command::Maintain(now, done)) => {
                            let _ = logs.maintain(now, 0);
                            let _ = done.send(());
                        }
                        Ok(Command::Record(now, message, key)) => {
                            if !key.is_empty() {
                                let tick = Instant::now();
                                failures.retain(|_, time: &mut Instant| {
                                    tick.saturating_duration_since(*time) < Duration::from_secs(10)
                                });
                                if failures.contains_key(&key) {
                                    continue;
                                }
                                failures.insert(key, tick);
                            }
                            logs.append(now, message);
                        }
                        Ok(Command::Export(reply)) => {
                            let _ = reply.send(
                                logs.export(SystemTime::now())
                                    .map_err(|_| "log export failed".into()),
                            );
                        }
                    }
                }
            })?;
        Ok(Self {
            queue,
            thread: Some(worker),
            skipped: 0,
        })
    }
    fn submit(&mut self, time: SystemTime, mut text: String, key: String) {
        if self.skipped != 0 {
            text = format!("WARN 日志队列繁忙，跳过 {} 条\n{}", self.skipped, text)
        }
        if self
            .queue
            .try_send(Command::Record(time, text, key))
            .is_err()
        {
            self.skipped += 1;
        } else {
            self.skipped = 0;
        }
    }
}
static WRITERS: Store<Writer> = Store::new();
fn timestamp(value: i64) -> SystemTime {
    UNIX_EPOCH + Duration::from_millis(value.max(0) as u64)
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_diagnostics_NativeLog_create(
    mut env: JNIEnv,
    _: JObject,
    path: JString,
) -> i64 {
    guard(&mut env, |env| {
        let root: String = env.get_string(&path)?.into();
        WRITERS.insert(Writer::open(PathBuf::from(root))?)
    })
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_diagnostics_NativeLog_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| WRITERS.remove(id))
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_diagnostics_NativeLog_record(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    now: i64,
    text: JString,
    key: JString,
) {
    guard(&mut env, |env| {
        let text = env.get_string(&text)?.into();
        let key = env.get_string(&key)?.into();
        WRITERS.with(id, |w| {
            w.submit(timestamp(now), text, key);
            Ok(())
        })
    })
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_diagnostics_NativeLog_maintain(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    now: i64,
) {
    guard(&mut env, |_| {
        WRITERS.with(id, |w| {
            let (tx, rx) = sync_channel(1);
            w.queue.send(Command::Maintain(timestamp(now), tx))?;
            rx.recv()?;
            Ok(())
        })
    })
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_diagnostics_NativeLog_export(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) -> jstring {
    guard(&mut env, |env| {
        let (sender, reply) = sync_channel(1);
        WRITERS.with(id, |w| {
            w.queue.send(Command::Export(sender))?;
            Ok(())
        })?;
        let Some(path) = reply.recv()?? else {
            return Ok(std::ptr::null_mut());
        };
        Ok(env.new_string(path.to_string_lossy())?.into_raw())
    })
}
