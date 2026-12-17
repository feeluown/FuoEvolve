use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::Arc;
use std::thread::{self, JoinHandle};

use windows::core::{factory, w, HSTRING, PCWSTR, Result as WindowsResult};
use windows::Foundation::{TimeSpan, TypedEventHandler, Uri};
use windows::Media::{
    AutoRepeatModeChangeRequestedEventArgs, MediaPlaybackAutoRepeatMode, MediaPlaybackStatus,
    MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
    ShuffleEnabledChangeRequestedEventArgs, SystemMediaTransportControls,
    SystemMediaTransportControlsButton, SystemMediaTransportControlsButtonPressedEventArgs,
    SystemMediaTransportControlsTimelineProperties,
};
use windows::Storage::Streams::RandomAccessStreamReference;
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::WinRT::{
    ISystemMediaTransportControlsInterop, RoInitialize, RoUninitialize, RO_INIT_MULTITHREADED,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, PeekMessageW,
    RegisterClassExW, TranslateMessage, CW_USEDEFAULT, MSG, PM_REMOVE, WINDOW_EX_STYLE,
    WNDCLASSEXW, WS_OVERLAPPED,
};

use crate::{
    EventQueue, MetadataUpdate, PlatformBackend, StateUpdate, ACTION_NEXT, ACTION_PAUSE,
    ACTION_PLAY, ACTION_PREVIOUS, ACTION_SEEK_TO, ACTION_SET_REPEAT, ACTION_SET_SHUFFLE,
    ACTION_STOP, REPEAT_OFF, REPEAT_QUEUE, REPEAT_SINGLE, STATUS_LOADING, STATUS_PAUSED,
    STATUS_PLAYING, STATUS_STOPPED,
};

const TICKS_PER_MILLISECOND: i64 = 10_000;

enum Command {
    UpdateState(StateUpdate),
    UpdateMetadata(MetadataUpdate),
    ClearMetadata,
    Shutdown,
}

struct RoApartment;

impl RoApartment {
    fn initialize() -> WindowsResult<Self> {
        unsafe { RoInitialize(RO_INIT_MULTITHREADED)? };
        Ok(Self)
    }
}

impl Drop for RoApartment {
    fn drop(&mut self) {
        unsafe { RoUninitialize() };
    }
}

unsafe extern "system" fn hidden_window_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    DefWindowProcW(hwnd, msg, wparam, lparam)
}

struct HiddenSmtcWindow {
    hwnd: HWND,
}

impl HiddenSmtcWindow {
    fn create() -> WindowsResult<Self> {
        unsafe {
            let hinstance = GetModuleHandleW(PCWSTR::null())?;
            let class_name = w!("FuoEvolveSystemMediaHiddenWindow");
            let wc = WNDCLASSEXW {
                cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
                lpfnWndProc: Some(hidden_window_proc),
                hInstance: hinstance.into(),
                lpszClassName: class_name,
                ..Default::default()
            };
            let _ = RegisterClassExW(&wc);
            let hwnd = CreateWindowExW(
                WINDOW_EX_STYLE(0),
                class_name,
                w!("FuoEvolve"),
                WS_OVERLAPPED,
                CW_USEDEFAULT,
                CW_USEDEFAULT,
                0,
                0,
                None,
                None,
                Some(hinstance.into()),
                None,
            )?;
            Ok(Self { hwnd })
        }
    }

    fn pump_messages(&self) {
        unsafe {
            let mut msg = MSG::default();
            while PeekMessageW(&mut msg, Some(self.hwnd), 0, 0, PM_REMOVE).as_bool() {
                let _ = TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }
    }
}

impl Drop for HiddenSmtcWindow {
    fn drop(&mut self) {
        unsafe {
            let _ = DestroyWindow(self.hwnd);
        }
    }
}

struct SmtcWorker {
    controls: SystemMediaTransportControls,
    timeline: SystemMediaTransportControlsTimelineProperties,
    button_token: i64,
    position_token: i64,
    repeat_token: i64,
    shuffle_token: i64,
}

impl SmtcWorker {
    fn new(hwnd: HWND, events: Arc<EventQueue>) -> WindowsResult<Self> {
        let interop: ISystemMediaTransportControlsInterop =
            factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>()?;
        let controls: SystemMediaTransportControls = unsafe { interop.GetForWindow(hwnd)? };

        controls.SetIsEnabled(true)?;
        controls.SetIsPlayEnabled(false)?;
        controls.SetIsPauseEnabled(false)?;
        controls.SetIsStopEnabled(false)?;
        controls.SetIsNextEnabled(false)?;
        controls.SetIsPreviousEnabled(false)?;
        controls.SetPlaybackStatus(MediaPlaybackStatus::Stopped)?;
        controls.SetAutoRepeatMode(MediaPlaybackAutoRepeatMode::None)?;
        controls.SetShuffleEnabled(false)?;

        let button_events = Arc::clone(&events);
        let button_handler = TypedEventHandler::<
            SystemMediaTransportControls,
            SystemMediaTransportControlsButtonPressedEventArgs,
        >::new(move |_, args| {
            if let Some(args) = args.as_ref() {
                if let Ok(button) = args.Button() {
                    let action = if button == SystemMediaTransportControlsButton::Play {
                        Some(ACTION_PLAY)
                    } else if button == SystemMediaTransportControlsButton::Pause {
                        Some(ACTION_PAUSE)
                    } else if button == SystemMediaTransportControlsButton::Stop {
                        Some(ACTION_STOP)
                    } else if button == SystemMediaTransportControlsButton::Next {
                        Some(ACTION_NEXT)
                    } else if button == SystemMediaTransportControlsButton::Previous {
                        Some(ACTION_PREVIOUS)
                    } else {
                        None
                    };
                    if let Some(action) = action {
                        button_events.push(action, 0, None);
                    }
                }
            }
            Ok(())
        });
        let button_token = controls.ButtonPressed(&button_handler)?;

        let seek_events = Arc::clone(&events);
        let position_handler = TypedEventHandler::<
            SystemMediaTransportControls,
            PlaybackPositionChangeRequestedEventArgs,
        >::new(move |_, args| {
            if let Some(args) = args.as_ref() {
                if let Ok(position) = args.RequestedPlaybackPosition() {
                    seek_events.push(
                        ACTION_SEEK_TO,
                        position.Duration.saturating_div(TICKS_PER_MILLISECOND).max(0),
                        None,
                    );
                }
            }
            Ok(())
        });
        let position_token = controls.PlaybackPositionChangeRequested(&position_handler)?;

        let repeat_events = Arc::clone(&events);
        let repeat_handler = TypedEventHandler::<
            SystemMediaTransportControls,
            AutoRepeatModeChangeRequestedEventArgs,
        >::new(move |_, args| {
            if let Some(args) = args.as_ref() {
                if let Ok(mode) = args.RequestedAutoRepeatMode() {
                    let value = if mode == MediaPlaybackAutoRepeatMode::Track {
                        REPEAT_SINGLE
                    } else if mode == MediaPlaybackAutoRepeatMode::List {
                        REPEAT_QUEUE
                    } else {
                        REPEAT_OFF
                    };
                    repeat_events.push(ACTION_SET_REPEAT, value as i64, None);
                }
            }
            Ok(())
        });
        let repeat_token = controls.AutoRepeatModeChangeRequested(&repeat_handler)?;

        let shuffle_events = events;
        let shuffle_handler = TypedEventHandler::<
            SystemMediaTransportControls,
            ShuffleEnabledChangeRequestedEventArgs,
        >::new(move |_, args| {
            if let Some(args) = args.as_ref() {
                if let Ok(enabled) = args.RequestedShuffleEnabled() {
                    shuffle_events.push(ACTION_SET_SHUFFLE, if enabled { 1 } else { 0 }, None);
                }
            }
            Ok(())
        });
        let shuffle_token = controls.ShuffleEnabledChangeRequested(&shuffle_handler)?;

        let timeline = SystemMediaTransportControlsTimelineProperties::new()?;
        timeline.SetStartTime(time_span(0))?;
        timeline.SetMinSeekTime(time_span(0))?;
        timeline.SetPosition(time_span(0))?;
        timeline.SetEndTime(time_span(0))?;
        timeline.SetMaxSeekTime(time_span(0))?;

        Ok(Self {
            controls,
            timeline,
            button_token,
            position_token,
            repeat_token,
            shuffle_token,
        })
    }

    fn update_state(&self, update: StateUpdate) -> WindowsResult<()> {
        let status = match update.status {
            STATUS_PLAYING => MediaPlaybackStatus::Playing,
            STATUS_PAUSED => MediaPlaybackStatus::Paused,
            STATUS_LOADING => MediaPlaybackStatus::Changing,
            STATUS_STOPPED | _ => MediaPlaybackStatus::Stopped,
        };
        self.controls.SetPlaybackStatus(status)?;
        self.controls.SetIsPlayEnabled(update.can_play)?;
        self.controls.SetIsPauseEnabled(update.can_pause)?;
        self.controls.SetIsStopEnabled(update.has_track)?;
        self.controls.SetIsNextEnabled(update.can_next)?;
        self.controls.SetIsPreviousEnabled(update.can_previous)?;

        let _ = update.can_change_playback_mode;
        self.controls.SetAutoRepeatMode(match update.repeat_mode {
            REPEAT_SINGLE => MediaPlaybackAutoRepeatMode::Track,
            REPEAT_QUEUE => MediaPlaybackAutoRepeatMode::List,
            _ => MediaPlaybackAutoRepeatMode::None,
        })?;
        self.controls.SetShuffleEnabled(update.shuffle_enabled)?;

        let duration_ms = update.duration_ms.max(0);
        let position_ms = update
            .position_ms
            .clamp(0, duration_ms.max(update.position_ms.max(0)));
        let duration_ticks = duration_ms.saturating_mul(TICKS_PER_MILLISECOND);
        let position_ticks = position_ms.saturating_mul(TICKS_PER_MILLISECOND);

        self.timeline.SetStartTime(time_span(0))?;
        self.timeline.SetMinSeekTime(time_span(0))?;
        self.timeline.SetEndTime(time_span(duration_ticks))?;
        self.timeline.SetMaxSeekTime(time_span(duration_ticks))?;
        self.timeline.SetPosition(time_span(position_ticks))?;
        self.controls.UpdateTimelineProperties(&self.timeline)?;
        Ok(())
    }

    fn update_metadata(&self, update: MetadataUpdate) -> WindowsResult<()> {
        let updater = self.controls.DisplayUpdater()?;
        updater.SetType(MediaPlaybackType::Music)?;
        updater.SetAppMediaId(&HSTRING::from(update.track_id))?;
        let properties = updater.MusicProperties()?;
        properties.SetTitle(&HSTRING::from(update.title))?;
        properties.SetArtist(&HSTRING::from(update.artist))?;
        properties.SetAlbumTitle(&HSTRING::from(update.album))?;
        if !update.artwork_url.is_empty() {
            if let Ok(uri) = Uri::CreateUri(&HSTRING::from(update.artwork_url)) {
                if let Ok(thumbnail) = RandomAccessStreamReference::CreateFromUri(&uri) {
                    let _ = updater.SetThumbnail(&thumbnail);
                }
            }
        }
        updater.Update()?;
        Ok(())
    }

    fn clear_metadata(&self) -> WindowsResult<()> {
        let updater = self.controls.DisplayUpdater()?;
        updater.ClearAll()?;
        updater.Update()?;
        Ok(())
    }

    fn shutdown(&self) {
        let _ = self.controls.RemoveButtonPressed(self.button_token);
        let _ = self
            .controls
            .RemovePlaybackPositionChangeRequested(self.position_token);
        let _ = self
            .controls
            .RemoveAutoRepeatModeChangeRequested(self.repeat_token);
        let _ = self
            .controls
            .RemoveShuffleEnabledChangeRequested(self.shuffle_token);
        let _ = self.controls.SetPlaybackStatus(MediaPlaybackStatus::Stopped);
        let _ = self.controls.SetIsEnabled(false);
    }
}

fn time_span(ticks: i64) -> TimeSpan {
    TimeSpan { Duration: ticks }
}

fn worker_main(
    events: Arc<EventQueue>,
    commands: Receiver<Command>,
    ready: Sender<Result<(), String>>,
) {
    let _apartment = match RoApartment::initialize() {
        Ok(apartment) => apartment,
        Err(error) => {
            let _ = ready.send(Err(error.to_string()));
            return;
        }
    };
    let hidden_window = match HiddenSmtcWindow::create() {
        Ok(window) => window,
        Err(error) => {
            let _ = ready.send(Err(error.to_string()));
            return;
        }
    };
    let worker = match SmtcWorker::new(hidden_window.hwnd, events) {
        Ok(worker) => {
            let _ = ready.send(Ok(()));
            worker
        }
        Err(error) => {
            let _ = ready.send(Err(error.to_string()));
            return;
        }
    };

    loop {
        hidden_window.pump_messages();
        match commands.recv_timeout(std::time::Duration::from_millis(50)) {
            Ok(Command::UpdateState(update)) => {
                let _ = worker.update_state(update);
            }
            Ok(Command::UpdateMetadata(update)) => {
                let _ = worker.update_metadata(update);
            }
            Ok(Command::ClearMetadata) => {
                let _ = worker.clear_metadata();
            }
            Ok(Command::Shutdown) | Err(mpsc::RecvTimeoutError::Disconnected) => break,
            Err(mpsc::RecvTimeoutError::Timeout) => {}
        }
    }
    worker.shutdown();
}

pub struct WindowsBackend {
    commands: Sender<Command>,
    worker: Option<JoinHandle<()>>,
}

impl WindowsBackend {
    pub fn new(events: Arc<EventQueue>) -> Result<Self, String> {
        let (commands, receiver) = mpsc::channel();
        let (ready_tx, ready_rx) = mpsc::channel();
        let worker = thread::Builder::new()
            .name("fuoevolve-smtc".to_string())
            .spawn(move || worker_main(events, receiver, ready_tx))
            .map_err(|e| e.to_string())?;
        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                commands,
                worker: Some(worker),
            }),
            Ok(Err(error)) => {
                let _ = worker.join();
                Err(error)
            }
            Err(_) => {
                let _ = worker.join();
                Err("Windows SMTC worker terminated during startup".to_string())
            }
        }
    }
}

impl PlatformBackend for WindowsBackend {
    fn update_state(&mut self, update: StateUpdate) -> Result<(), String> {
        self.commands
            .send(Command::UpdateState(update))
            .map_err(|e| e.to_string())
    }

    fn update_metadata(&mut self, update: MetadataUpdate) -> Result<(), String> {
        self.commands
            .send(Command::UpdateMetadata(update))
            .map_err(|e| e.to_string())
    }

    fn clear_metadata(&mut self) -> Result<(), String> {
        self.commands
            .send(Command::ClearMetadata)
            .map_err(|e| e.to_string())
    }

    fn shutdown(&mut self) {
        let _ = self.commands.send(Command::Shutdown);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}
