use super::{directory, install, EXECUTABLE};
use std::{fs, io::Write, path::PathBuf};

#[test]
#[ignore = "provide an isolated AMLL_COVER_FIXTURE_DIR for cache IO"]
fn cache_collision_never_replaces_unknown_bytes() {
    let fixture =
        PathBuf::from(std::env::var_os("AMLL_COVER_FIXTURE_DIR").expect("missing fixture root"));
    let base = fixture.join(format!("cache-{:016x}", fastrand::u64(..)));
    fs::create_dir(&base).unwrap();
    let target = directory(&base, b"sample").unwrap().join(EXECUTABLE);
    fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&target)
        .unwrap()
        .write_all(b"secret")
        .unwrap();
    assert!(install(&base, b"sample").is_err());
    assert_eq!(fs::read(target).unwrap(), b"secret");
    let current = install(&base, b"updated").unwrap();
    assert_eq!(install(&base, b"updated").unwrap(), current);
    assert_eq!(fs::read(current).unwrap(), b"updated");
}
