use std::collections::VecDeque;
use std::ffi::{c_char, CStr};
use std::ptr;
use std::sync::{Arc, Condvar, Mutex};
use std::time::Duration;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(windows)]
mod windows;

pub const ACTION_PLAY: i32 = 1;
pub const ACTION_PAUSE: i32 = 2;
pub const ACTION_TOGGLE: i32 = 3;
pub const ACTION_STOP: i32 = 4;
pub const ACTION_NEXT: i32 = 5;
pub const ACTION_PREVIOUS: i32 = 6;
pub const ACTION_SEEK_TO: i32 = 7;
pub const ACTION_SEEK_BY: i32 = 8;
pub const ACTION_SET_VOLUME: i32 = 9;
pub const ACTION_SET_REPEAT: i32 = 10;
pub const ACTION_SET_SHUFFLE: i32 = 11;
pub const ACTION_RAISE: i32 = 12;
pub const ACTION_QUIT: i32 = 13;
pub const ACTION_OPEN_URI: i32 = 14;

pub const STATUS_STOPPED: i32 = 0;
pub const STATUS_PLAYING: i32 = 1;
pub const STATUS_PAUSED: i32 = 2;
pub const STATUS_LOADING: i32 = 3;

pub const REPEAT_OFF: i32 = 0;
pub const REPEAT_SINGLE: i32 = 1;
pub const REPEAT_QUEUE: i32 = 2;

#[derive(Debug, Clone)]
pub struct MediaEvent {
    pub action: i32,
    pub value: i64,
    pub text: Option<String>,
}

#[derive(Debug, Clone)]
pub struct StateUpdate {
    pub status: i32,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub volume: f64,
    pub has_track: bool,
    pub can_play: bool,
    pub can_pause: bool,
    pub can_next: bool,
    pub can_previous: bool,
    pub repeat_mode: i32,
    pub shuffle_enabled: bool,
    pub can_change_playback_mode: bool,
    pub queue_index: i64,
    pub queue_count: i64,
}

#[derive(Debug, Clone, Default)]
pub struct MetadataUpdate {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub artwork_url: String,
}

struct EventQueueInner {
    events: VecDeque<MediaEvent>,
    closed: bool,
}

pub struct EventQueue {
    inner: Mutex<EventQueueInner>,
    ready: Condvar,
}

impl EventQueue {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(EventQueueInner {
                events: VecDeque::new(),
                closed: false,
            }),
            ready: Condvar::new(),
        })
    }

    pub fn push(&self, action: i32, value: i64, text: Option<String>) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if guard.closed {
            return;
        }
        guard.events.push_back(MediaEvent {
            action,
            value,
            text,
        });
        self.ready.notify_one();
    }

    pub fn close(&self) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.closed = true;
        self.ready.notify_all();
    }

    pub fn wait(&self, timeout_ms: i32) -> WaitResult {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(event) = guard.events.pop_front() {
            return WaitResult::Event(event);
        }
        if guard.closed {
            return WaitResult::Closed;
        }
        if timeout_ms <= 0 {
            return WaitResult::Timeout;
        }
        let duration = Duration::from_millis(timeout_ms as u64);
        let (mut guard, _) = self
            .ready
            .wait_timeout_while(guard, duration, |state| {
                !state.closed && state.events.is_empty()
            })
            .unwrap_or_else(|e| e.into_inner());
        if let Some(event) = guard.events.pop_front() {
            WaitResult::Event(event)
        } else if guard.closed {
            WaitResult::Closed
        } else {
            WaitResult::Timeout
        }
    }
}

pub enum WaitResult {
    Event(MediaEvent),
    Timeout,
    Closed,
}

trait PlatformBackend: Send {
    fn update_state(&mut self, update: StateUpdate) -> Result<(), String>;
    fn update_metadata(&mut self, update: MetadataUpdate) -> Result<(), String>;
    fn clear_metadata(&mut self) -> Result<(), String>;
    fn shutdown(&mut self);
}

struct SessionHandle {
    events: Arc<EventQueue>,
    backend: Mutex<Box<dyn PlatformBackend>>,
}

fn create_backend(
    dbus_name: String,
    display_name: String,
    desktop_entry: String,
    events: Arc<EventQueue>,
) -> Result<Box<dyn PlatformBackend>, String> {
    #[cfg(target_os = "linux")]
    {
        return linux::LinuxBackend::new(dbus_name, display_name, desktop_entry, events)
            .map(|b| Box::new(b) as Box<dyn PlatformBackend>);
    }
    #[cfg(windows)]
    {
        let _ = (dbus_name, display_name, desktop_entry);
        return windows::WindowsBackend::new(events)
            .map(|b| Box::new(b) as Box<dyn PlatformBackend>);
    }
    #[cfg(target_os = "macos")]
    {
        let _ = (dbus_name, desktop_entry);
        return macos::MacOsBackend::new(display_name, events)
            .map(|b| Box::new(b) as Box<dyn PlatformBackend>);
    }
    #[cfg(not(any(target_os = "linux", windows, target_os = "macos")))]
    {
        let _ = (dbus_name, display_name, desktop_entry, events);
        Err("Unsupported desktop platform for system media controls".to_string())
    }
}

#[no_mangle]
pub unsafe extern "C" fn fuo_media_create(
    dbus_name: *const c_char,
    display_name: *const c_char,
    desktop_entry: *const c_char,
) -> i64 {
    let dbus_name = read_utf8(dbus_name);
    let display_name = read_utf8(display_name);
    let desktop_entry = read_utf8(desktop_entry);
    let events = EventQueue::new();
    match create_backend(dbus_name, display_name, desktop_entry, Arc::clone(&events)) {
        Ok(backend) => {
            let handle = Box::new(SessionHandle {
                events,
                backend: Mutex::new(backend),
            });
            Box::into_raw(handle) as usize as i64
        }
        Err(error) => {
            eprintln!("fuoevolve-system-media: failed to initialize backend: {error}");
            0
        }
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn fuo_media_update_state(
    handle: i64,
    status: i32,
    position_ms: i64,
    duration_ms: i64,
    volume: f64,
    has_track: i32,
    can_play: i32,
    can_pause: i32,
    can_next: i32,
    can_previous: i32,
    repeat_mode: i32,
    shuffle_enabled: i32,
    can_change_playback_mode: i32,
    queue_index: i64,
    queue_count: i64,
) -> i32 {
    let Some(session) = handle_ref(handle) else {
        return -1;
    };
    let update = StateUpdate {
        status,
        position_ms: position_ms.max(0),
        duration_ms: duration_ms.max(0),
        volume: if volume.is_finite() {
            volume.clamp(0.0, 1.0)
        } else {
            1.0
        },
        has_track: has_track != 0,
        can_play: can_play != 0,
        can_pause: can_pause != 0,
        can_next: can_next != 0,
        can_previous: can_previous != 0,
        repeat_mode,
        shuffle_enabled: shuffle_enabled != 0,
        can_change_playback_mode: can_change_playback_mode != 0,
        queue_index,
        queue_count,
    };
    let mut backend = session.backend.lock().unwrap_or_else(|e| e.into_inner());
    match backend.update_state(update) {
        Ok(()) => 0,
        Err(error) => {
            eprintln!("fuoevolve-system-media: update_state failed: {error}");
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn fuo_media_update_metadata(
    handle: i64,
    track_id: *const c_char,
    title: *const c_char,
    artist: *const c_char,
    album: *const c_char,
    artwork_url: *const c_char,
) -> i32 {
    let Some(session) = handle_ref(handle) else {
        return -1;
    };
    let update = MetadataUpdate {
        track_id: read_utf8(track_id),
        title: read_utf8(title),
        artist: read_utf8(artist),
        album: read_utf8(album),
        artwork_url: read_utf8(artwork_url),
    };
    let mut backend = session.backend.lock().unwrap_or_else(|e| e.into_inner());
    match backend.update_metadata(update) {
        Ok(()) => 0,
        Err(error) => {
            eprintln!("fuoevolve-system-media: update_metadata failed: {error}");
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn fuo_media_clear_metadata(handle: i64) -> i32 {
    let Some(session) = handle_ref(handle) else {
        return -1;
    };
    let mut backend = session.backend.lock().unwrap_or_else(|e| e.into_inner());
    match backend.clear_metadata() {
        Ok(()) => 0,
        Err(error) => {
            eprintln!("fuoevolve-system-media: clear_metadata failed: {error}");
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn fuo_media_wait_event(
    handle: i64,
    timeout_ms: i32,
    out_value: *mut i64,
    out_text: *mut c_char,
    out_text_cap: i64,
) -> i32 {
    let Some(session) = handle_ref(handle) else {
        return -1;
    };
    match session.events.wait(timeout_ms) {
        WaitResult::Event(event) => {
            if !out_value.is_null() {
                *out_value = event.value;
            }
            if !out_text.is_null() && out_text_cap > 0 {
                let text = event.text.as_deref().unwrap_or("");
                write_utf8(out_text, out_text_cap as usize, text);
            }
            event.action
        }
        WaitResult::Timeout => 0,
        WaitResult::Closed => -1,
    }
}

#[no_mangle]
pub unsafe extern "C" fn fuo_media_destroy(handle: i64) {
    if handle <= 0 {
        return;
    }
    let session = Box::from_raw(handle as usize as *mut SessionHandle);
    session.events.close();
    if let Ok(mut backend) = session.backend.lock() {
        backend.shutdown();
    };
}

unsafe fn handle_ref<'a>(handle: i64) -> Option<&'a SessionHandle> {
    if handle <= 0 {
        return None;
    }
    (handle as usize as *const SessionHandle).as_ref()
}

unsafe fn read_utf8(value: *const c_char) -> String {
    if value.is_null() {
        return String::new();
    }
    CStr::from_ptr(value).to_string_lossy().into_owned()
}

unsafe fn write_utf8(buffer: *mut c_char, capacity: usize, text: &str) {
    if buffer.is_null() || capacity == 0 {
        return;
    }
    let bytes = text.as_bytes();
    let max_len = capacity.saturating_sub(1);
    let mut len = bytes.len().min(max_len);
    while len > 0 && !text.is_char_boundary(len) {
        len -= 1;
    }
    ptr::copy_nonoverlapping(bytes.as_ptr(), buffer.cast::<u8>(), len);
    *buffer.add(len) = 0;
}
