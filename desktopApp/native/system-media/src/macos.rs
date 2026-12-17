use std::sync::Arc;
use std::time::Duration;

use objc2::runtime::AnyObject;
use objc2_foundation::{NSMutableDictionary, NSNumber, NSString};
use objc2_media_player::{
    MPNowPlayingInfoCenter, MPNowPlayingInfoPropertyPlaybackQueueCount,
    MPNowPlayingInfoPropertyPlaybackQueueIndex,
};
use playwire::{
    Capabilities, Event, MediaControls, PlaybackState, PlayerConfig, Repeat, Track,
};

use crate::{
    EventQueue, MetadataUpdate, PlatformBackend, StateUpdate, ACTION_NEXT, ACTION_PAUSE,
    ACTION_PLAY, ACTION_PREVIOUS, ACTION_SEEK_TO, ACTION_SET_REPEAT, ACTION_SET_SHUFFLE,
    ACTION_STOP, ACTION_TOGGLE, REPEAT_OFF, REPEAT_QUEUE, REPEAT_SINGLE, STATUS_PLAYING,
};

pub struct MacOsBackend {
    controls: MediaControls,
    last_state: Option<StateUpdate>,
    last_metadata: Option<MetadataUpdate>,
}

// MediaControls on macOS is accessed exclusively under the SessionHandle backend Mutex.
unsafe impl Send for MacOsBackend {}

impl MacOsBackend {
    pub fn new(display_name: String, events: Arc<EventQueue>) -> Result<Self, String> {
        let name = if display_name.is_empty() {
            "FuoEvolve".to_string()
        } else {
            display_name
        };
        let controls = MediaControls::new(PlayerConfig::new(name), move |event| {
            let (action, value) = match event {
                Event::Play => (ACTION_PLAY, 0),
                Event::Pause => (ACTION_PAUSE, 0),
                Event::PlayPause => (ACTION_TOGGLE, 0),
                Event::Stop => (ACTION_STOP, 0),
                Event::Next => (ACTION_NEXT, 0),
                Event::Previous => (ACTION_PREVIOUS, 0),
                Event::SeekTo(position) => (
                    ACTION_SEEK_TO,
                    position.as_millis().min(i64::MAX as u128) as i64,
                ),
                Event::SetShuffle(enabled) => (ACTION_SET_SHUFFLE, if enabled { 1 } else { 0 }),
                Event::SetRepeat(repeat) => (
                    ACTION_SET_REPEAT,
                    match repeat {
                        Repeat::Off => REPEAT_OFF,
                        Repeat::One => REPEAT_SINGLE,
                        Repeat::All => REPEAT_QUEUE,
                    } as i64,
                ),
                _ => return,
            };
            events.push(action, value, None);
        })
        .map_err(|e| e.to_string())?;

        Ok(Self {
            controls,
            last_state: None,
            last_metadata: None,
        })
    }

    fn publish(&mut self) -> Result<(), String> {
        let Some(state) = self.last_state.as_ref() else {
            return Ok(());
        };
        let duration = (state.duration_ms > 0).then(|| Duration::from_millis(state.duration_ms as u64));
        let repeat = match state.repeat_mode {
            REPEAT_SINGLE => Repeat::One,
            REPEAT_QUEUE => Repeat::All,
            _ => Repeat::Off,
        };
        let track = if state.has_track {
            self.last_metadata.as_ref().map(|meta| Track {
                id: meta.track_id.clone(),
                title: meta.title.clone(),
                artists: if meta.artist.is_empty() {
                    Vec::new()
                } else {
                    vec![meta.artist.clone()]
                },
                album: meta.album.clone(),
                artwork_url: meta.artwork_url.clone(),
                url: String::new(),
            })
        } else {
            None
        };

        let playback = PlaybackState {
            track,
            playing: state.status == STATUS_PLAYING,
            position: Duration::from_millis(state.position_ms.max(0) as u64),
            duration,
            volume: state.volume,
            repeat,
            shuffle: state.shuffle_enabled,
            capabilities: Capabilities {
                can_go_next: state.can_next,
                can_go_previous: state.can_previous,
                can_seek: state.has_track && state.duration_ms > 0,
            },
        };
        self.controls.set_state(&playback).map_err(|e| e.to_string())?;
        publish_queue_info(state.queue_index, state.queue_count);
        Ok(())
    }
}

impl PlatformBackend for MacOsBackend {
    fn update_state(&mut self, update: StateUpdate) -> Result<(), String> {
        self.last_state = Some(update);
        self.publish()
    }

    fn update_metadata(&mut self, update: MetadataUpdate) -> Result<(), String> {
        self.last_metadata = Some(update);
        self.publish()
    }

    fn clear_metadata(&mut self) -> Result<(), String> {
        self.last_metadata = None;
        self.controls
            .set_state(&PlaybackState::default())
            .map_err(|e| e.to_string())
    }

    fn shutdown(&mut self) {
        let _ = self.controls.set_state(&PlaybackState::default());
    }
}

fn publish_queue_info(queue_index: i64, queue_count: i64) {
    if queue_index < 0 || queue_count <= 0 || queue_index >= queue_count {
        return;
    }
    unsafe {
        let center = MPNowPlayingInfoCenter::defaultCenter();
        let Some(info) = center.nowPlayingInfo() else {
            return;
        };
        let mutable = NSMutableDictionary::<NSString, AnyObject>::dictionaryWithDictionary(&info);
        let index = NSNumber::new_i64(queue_index);
        let count = NSNumber::new_i64(queue_count);
        let index_object: &AnyObject = (&*index).as_ref();
        let count_object: &AnyObject = (&*count).as_ref();
        mutable.insert(MPNowPlayingInfoPropertyPlaybackQueueIndex, index_object);
        mutable.insert(MPNowPlayingInfoPropertyPlaybackQueueCount, count_object);
        center.setNowPlayingInfo(Some(&mutable));
    }
}
