//! Thread-safe circular byte queue used between PTY readers and input/output streams.
//!
//! Replaces `ByteQueue.java` without signed 32-bit `lengthToWrite + offset` overflow
//! (`BUG-P2-03`). Uses a fixed-capacity ring buffer guarded by `Mutex` and `Condvar`.

use std::sync::{Condvar, Mutex};

struct QueueState {
    buffer: Vec<u8>,
    head: usize,
    stored_bytes: usize,
    open: bool,
}

/// Thread-safe bounded ring byte buffer supporting blocking or non-blocking reads.
///
/// ```
/// use debianterm_core::terminal::byte_queue::ByteQueue;
///
/// let q = ByteQueue::new(64);
/// assert!(q.write(b"hello"));
/// let mut out = [0u8; 16];
/// let n = q.read(&mut out, false);
/// assert_eq!(&out[..n], b"hello");
/// ```
pub struct ByteQueue {
    inner: Mutex<QueueState>,
    changed: Condvar,
}

impl ByteQueue {
    /// Allocates a circular queue with the requested capacity (`capacity >= 1`).
    pub fn new(capacity: usize) -> Self {
        Self {
            inner: Mutex::new(QueueState {
                buffer: vec![0u8; capacity.max(1)],
                head: 0,
                stored_bytes: 0,
                open: true,
            }),
            changed: Condvar::new(),
        }
    }

    /// Closes the queue, waking all blocked readers and writers.
    pub fn close(&self) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.open = false;
        self.changed.notify_all();
    }

    /// Reads up to `out.len()` bytes from the queue.
    ///
    /// Returns `0` when `block == false` and empty, or when closed with zero pending bytes.
    pub fn read(&self, out: &mut [u8], block: bool) -> usize {
        if out.is_empty() {
            return 0;
        }
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        while guard.stored_bytes == 0 && guard.open {
            if !block {
                return 0;
            }
            guard = self.changed.wait(guard).unwrap_or_else(|e| e.into_inner());
        }
        if guard.stored_bytes == 0 {
            return 0;
        }

        let cap = guard.buffer.len();
        let to_read = out.len().min(guard.stored_bytes);
        let mut total_read = 0usize;
        let was_full = guard.stored_bytes == cap;

        while total_read < to_read {
            let chunk = (cap - guard.head).min(to_read - total_read);
            let head = guard.head;
            out[total_read..total_read + chunk].copy_from_slice(&guard.buffer[head..head + chunk]);
            guard.head = (head + chunk) % cap;
            guard.stored_bytes -= chunk;
            total_read += chunk;
        }

        if was_full && total_read > 0 {
            self.changed.notify_all();
        }
        total_read
    }

    /// Attempts to write all bytes from `data` into the queue, blocking while full until open.
    ///
    /// Returns `false` if the queue is closed before writing begins or mid-write.
    pub fn write(&self, data: &[u8]) -> bool {
        if data.is_empty() {
            return true;
        }
        let mut offset = 0usize;
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        while offset < data.len() {
            while guard.stored_bytes == guard.buffer.len() && guard.open {
                guard = self.changed.wait(guard).unwrap_or_else(|e| e.into_inner());
            }
            if !guard.open {
                return false;
            }

            let cap = guard.buffer.len();
            let was_empty = guard.stored_bytes == 0;
            let free = cap - guard.stored_bytes;
            let chunk_total = free.min(data.len() - offset);
            let mut tail = (guard.head + guard.stored_bytes) % cap;
            let mut written_now = 0usize;

            while written_now < chunk_total {
                let linear = (cap - tail).min(chunk_total - written_now);
                guard.buffer[tail..tail + linear]
                    .copy_from_slice(&data[offset + written_now..offset + written_now + linear]);
                tail = (tail + linear) % cap;
                written_now += linear;
            }

            guard.stored_bytes += chunk_total;
            offset += chunk_total;
            if was_empty {
                self.changed.notify_all();
            }
        }
        true
    }
}
