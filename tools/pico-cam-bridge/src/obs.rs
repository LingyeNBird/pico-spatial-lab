//! Reader for the OBS Virtual Camera shared-memory queue.
//!
//! OBS (shared/obs-shared-memory-queue) publishes NV12 frames in a page-file
//! mapping named `OBSVirtualCamVideo`: an 80-byte header followed by three
//! 32-byte-aligned slots, each a 32-byte frame header (u64 timestamp first)
//! plus the payload. The writer bumps `write_idx`, fills slot
//! `write_idx % 3`, then publishes `read_idx = write_idx` and `state = READY`.
//!
//! OBS treats an existing mapping as "virtual camera in use", so this reader
//! must drop its handle as soon as OBS stops, or OBS cannot start again.

use core::ffi::c_void;
use core::mem::{size_of, zeroed};
use core::sync::atomic::{AtomicU32, Ordering, fence};

use windows_sys::Win32::Foundation::{CloseHandle, HANDLE};
use windows_sys::Win32::System::Memory::{
    FILE_MAP_READ, MEMORY_BASIC_INFORMATION, MEMORY_MAPPED_VIEW_ADDRESS, MapViewOfFile, OpenFileMappingW, UnmapViewOfFile, VirtualQuery,
};

const QUEUE_NAME: &str = "OBSVirtualCamVideo";
const STATE_READY: u32 = 2;
const STATE_STOPPING: u32 = 3;
const HEADER_SIZE: usize = 80;
const FRAME_HEADER_SIZE: usize = 32;
const SLOTS: u32 = 3;

// Header field offsets (MSVC layout of `struct queue_header`).
const OFF_WRITE_IDX: usize = 0;
const OFF_READ_IDX: usize = 4;
const OFF_STATE: usize = 8;
const OFF_OFFSETS: usize = 12;
const OFF_CX: usize = 28;
const OFF_CY: usize = 32;
const OFF_INTERVAL: usize = 40;

pub struct ObsQueue {
    mapping: HANDLE,
    view: MEMORY_MAPPED_VIEW_ADDRESS,
    len: usize,
    last_seq: Option<u32>,
}

pub enum Read {
    /// A new frame was copied into the output buffer.
    Frame { width: u32, height: u32, interval_100ns: u64 },
    /// Nothing new since the last call (or OBS is still starting).
    NoNewFrame,
    /// OBS stopped its virtual camera; drop this reader.
    Stopped,
}

impl ObsQueue {
    /// Opens the queue if OBS's virtual camera is running.
    pub fn open() -> Option<Self> {
        let name: Vec<u16> = QUEUE_NAME.encode_utf16().chain(Some(0)).collect();
        // SAFETY: `name` is a NUL-terminated UTF-16 string.
        let mapping = unsafe { OpenFileMappingW(FILE_MAP_READ, 0, name.as_ptr()) };
        if mapping.is_null() {
            return None;
        }
        // SAFETY: `mapping` is a valid file-mapping handle; 0 maps the whole object.
        let view = unsafe { MapViewOfFile(mapping, FILE_MAP_READ, 0, 0, 0) };
        if view.Value.is_null() {
            // SAFETY: we own `mapping`.
            unsafe { CloseHandle(mapping) };
            return None;
        }
        // SAFETY: zeroed MEMORY_BASIC_INFORMATION is a valid out-buffer.
        let mut info: MEMORY_BASIC_INFORMATION = unsafe { zeroed() };
        // SAFETY: `view.Value` is the base of a live mapped view.
        let got = unsafe { VirtualQuery(view.Value as *const c_void, &mut info, size_of::<MEMORY_BASIC_INFORMATION>()) };
        let len = if got == 0 { 0 } else { info.RegionSize };
        let queue = Self { mapping, view, len, last_seq: None };
        if queue.len < HEADER_SIZE {
            return None; // Drop closes the handles.
        }
        Some(queue)
    }

    fn base(&self) -> *const u8 {
        self.view.Value as *const u8
    }

    fn atomic_u32(&self, offset: usize) -> u32 {
        // SAFETY: offset < HEADER_SIZE <= len; the view is page-aligned so every
        // header u32 is 4-byte aligned. OBS writes these fields concurrently.
        unsafe { AtomicU32::from_ptr(self.base().add(offset) as *mut u32).load(Ordering::Acquire) }
    }

    fn plain_u32(&self, offset: usize) -> u32 {
        // SAFETY: as above; these fields are stable while state == READY.
        unsafe { core::ptr::read_volatile(self.base().add(offset) as *const u32) }
    }

    fn plain_u64(&self, offset: usize) -> u64 {
        // SAFETY: offset 40 is 8-byte aligned within the header.
        unsafe { core::ptr::read_volatile(self.base().add(offset) as *const u64) }
    }

    /// Copies the newest published frame into `out` (resized to fit).
    pub fn read_latest(&mut self, out: &mut Vec<u8>) -> Read {
        match self.atomic_u32(OFF_STATE) {
            STATE_READY => {}
            STATE_STOPPING => return Read::Stopped,
            _ => return Read::NoNewFrame,
        }
        let seq = self.atomic_u32(OFF_READ_IDX);
        if self.last_seq == Some(seq) {
            return Read::NoNewFrame;
        }
        let (width, height) = (self.plain_u32(OFF_CX), self.plain_u32(OFF_CY));
        if width == 0 || height == 0 || width % 2 != 0 || height % 2 != 0 || width > 8192 || height > 8192 {
            return Read::NoNewFrame;
        }
        let frame_size = crate::convert::nv12_size(width, height);
        let slot = (seq % SLOTS) as usize;
        let offset = self.plain_u32(OFF_OFFSETS + slot * 4) as usize;
        let start = offset + FRAME_HEADER_SIZE;
        if start + frame_size > self.len {
            return Read::NoNewFrame;
        }
        out.resize(frame_size, 0);
        // SAFETY: bounds checked against the mapped region size above.
        unsafe { core::ptr::copy_nonoverlapping(self.base().add(start), out.as_mut_ptr(), frame_size) };
        fence(Ordering::Acquire);
        // The writer reaches our slot again only after three more frames; if
        // that happened during the copy, the frame may be torn — skip it.
        let write_idx = self.atomic_u32(OFF_WRITE_IDX);
        if write_idx.wrapping_sub(seq) >= SLOTS {
            return Read::NoNewFrame;
        }
        self.last_seq = Some(seq);
        Read::Frame {
            width,
            height,
            interval_100ns: self.plain_u64(OFF_INTERVAL),
        }
    }
}

impl Drop for ObsQueue {
    fn drop(&mut self) {
        // SAFETY: both were obtained in `open` and are released exactly once.
        unsafe {
            UnmapViewOfFile(self.view);
            CloseHandle(self.mapping);
        }
    }
}
