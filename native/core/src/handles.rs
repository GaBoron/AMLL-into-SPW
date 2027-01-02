use crate::Result;
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, RwLock};

/// IDs are never dereferenced as pointers. Closing removes the registration
/// immediately while a concurrent call holds its own strong reference.
pub struct Store<T> {
    next: AtomicI64,
    entries: RwLock<BTreeMap<i64, Arc<Mutex<T>>>>,
}

impl<T> Store<T> {
    pub const fn new() -> Self {
        Self {
            next: AtomicI64::new(1),
            entries: RwLock::new(BTreeMap::new()),
        }
    }
    pub fn insert(&self, value: T) -> Result<i64> {
        let id = self.next.fetch_add(1, Ordering::Relaxed);
        self.entries
            .write()
            .map_err(|_| "registry unavailable")?
            .insert(id, Arc::new(Mutex::new(value)));
        Ok(id)
    }
    pub fn with<R>(&self, id: i64, f: impl FnOnce(&mut T) -> Result<R>) -> Result<R> {
        let entry = self
            .entries
            .read()
            .map_err(|_| "registry unavailable")?
            .get(&id)
            .cloned()
            .ok_or("expired engine handle")?;
        let mut state = entry.lock().map_err(|_| "engine state unavailable")?;
        f(&mut *state)
    }
    pub fn remove(&self, id: i64) -> Result<()> {
        // Finalizers may wait for IO. Drop outside the registry lock.
        let entry = self
            .entries
            .write()
            .map_err(|_| "registry unavailable")?
            .remove(&id);
        drop(entry);
        Ok(())
    }
}
