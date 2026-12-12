use std::{collections::HashMap, hash::Hash};

struct Entry<T> {
    value: T,
    cost: usize,
    used: u64,
}

/// Bounded by both object count and payload. Refreshing an entry never allocates.
pub(crate) struct Cache<K, T> {
    entries: HashMap<K, Entry<T>>,
    clock: u64,
    cost: usize,
    capacity: usize,
    budget: usize,
}
impl<K: Eq + Hash + Clone, T: Clone> Cache<K, T> {
    pub(crate) fn new(capacity: usize, budget: usize) -> Self {
        Self {
            entries: HashMap::new(),
            clock: 0,
            cost: 0,
            capacity,
            budget,
        }
    }

    pub(crate) fn get(&mut self, key: &K) -> Option<T> {
        let entry = self.entries.get_mut(key)?;
        self.clock = self.clock.wrapping_add(1);
        entry.used = self.clock;
        Some(entry.value.clone())
    }

    pub(crate) fn insert(&mut self, key: K, value: T, cost: usize) {
        if let Some(old) = self.entries.remove(&key) {
            self.cost -= old.cost;
        }
        if cost > self.budget || self.capacity == 0 {
            return;
        }
        while self.entries.len() >= self.capacity || self.cost > self.budget - cost {
            let Some(victim) = self
                .entries
                .iter()
                .min_by_key(|(_, v)| v.used)
                .map(|(k, _)| k.clone())
            else {
                break;
            };
            if let Some(entry) = self.entries.remove(&victim) {
                self.cost -= entry.cost;
            }
        }
        self.clock = self.clock.wrapping_add(1);
        self.cost += cost;
        self.entries.insert(
            key,
            Entry {
                value,
                cost,
                used: self.clock,
            },
        );
    }
}
