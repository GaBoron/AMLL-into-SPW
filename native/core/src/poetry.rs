use crate::{guard, handles::Store, Result};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde::Serialize;
use std::collections::VecDeque;

#[derive(Serialize)]
struct Poem<'a> {
    title: &'a str,
    author: &'a str,
    collection: &'a str,
    paragraphs: Vec<&'a str>,
}

const SOURCE: &str = include_str!("../../../src/main/resources/poetry/poems.tsv");
static POEMS: std::sync::LazyLock<Vec<Poem>> = std::sync::LazyLock::new(|| {
    SOURCE
        .lines()
        .filter(|s| !s.starts_with('#') && !s.trim().is_empty())
        .map(|line| {
            let mut parts = line.split('\t');
            Poem {
                title: parts.next().unwrap(),
                author: parts.next().unwrap(),
                collection: parts.next().unwrap(),
                paragraphs: parts.next().unwrap().split('|').collect(),
            }
        })
        .collect()
});

#[derive(Default)]
struct Selections(VecDeque<(String, usize)>);
impl Selections {
    fn select(&mut self, key: String, next: bool) -> Result<String> {
        let prior = self
            .0
            .iter()
            .position(|(k, _)| k == &key)
            .and_then(|i| self.0.remove(i))
            .map(|(_, p)| p);
        let skip = prior.or_else(|| self.0.front().map(|(_, p)| *p));
        let index = match (prior, next) {
            (Some(index), false) => index,
            _ if POEMS.len() < 2 => 0,
            _ => {
                let index = fastrand::usize(..POEMS.len() - usize::from(skip.is_some()));
                index + usize::from(skip.is_some_and(|excluded| index >= excluded))
            }
        };
        self.0.push_front((key, index));
        self.0.truncate(64);
        Ok(serde_json::to_string(&POEMS[index])?)
    }
}
static SESSIONS: Store<Selections> = Store::new();
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_poetry_NativePoetry_create(
    mut env: JNIEnv,
    _: JClass,
) -> i64 {
    guard(&mut env, |_| SESSIONS.insert(Selections::default()))
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_poetry_NativePoetry_release(
    mut env: JNIEnv,
    _: JClass,
    id: i64,
) {
    guard(&mut env, |_| SESSIONS.remove(id))
}
#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_poetry_NativePoetry_select(
    mut env: JNIEnv,
    _: JClass,
    id: i64,
    key: JString,
    next: u8,
) -> jstring {
    guard(&mut env, |env| {
        let key = env.get_string(&key)?.into();
        let output = SESSIONS.with(id, |session| session.select(key, next != 0))?;
        Ok(env.new_string(output)?.into_raw())
    })
}
