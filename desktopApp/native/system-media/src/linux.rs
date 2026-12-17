use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Instant;

use zbus::blocking::Connection;
use zbus::interface;
use zbus::object_server::SignalEmitter;
use zbus::zvariant::{ObjectPath, OwnedObjectPath, OwnedValue, Value};

use crate::{
    EventQueue, MetadataUpdate, PlatformBackend, StateUpdate, ACTION_NEXT, ACTION_OPEN_URI,
    ACTION_PAUSE, ACTION_PLAY, ACTION_PREVIOUS, ACTION_QUIT, ACTION_RAISE, ACTION_SEEK_BY,
    ACTION_SEEK_TO, ACTION_SET_REPEAT, ACTION_SET_SHUFFLE, ACTION_SET_VOLUME, ACTION_STOP,
    ACTION_TOGGLE, REPEAT_OFF, REPEAT_QUEUE, REPEAT_SINGLE, STATUS_PAUSED, STATUS_PLAYING,
};

const MPRIS_OBJECT_PATH: &str = "/org/mpris/MediaPlayer2";
const TRACK_PATH_PREFIX: &str = "/org/feeluown/mobile/track/";

#[derive(Debug, Clone)]
struct SharedMediaState {
    status: i32,
    position_ms: i64,
    position_updated_at: Instant,
    duration_ms: i64,
    volume: f64,
    has_track: bool,
    can_play: bool,
    can_pause: bool,
    can_next: bool,
    can_previous: bool,
    repeat_mode: i32,
    shuffle_enabled: bool,
    can_change_playback_mode: bool,
    metadata: MetadataUpdate,
}

impl Default for SharedMediaState {
    fn default() -> Self {
        Self {
            status: 0,
            position_ms: 0,
            position_updated_at: Instant::now(),
            duration_ms: 0,
            volume: 1.0,
            has_track: false,
            can_play: false,
            can_pause: false,
            can_next: false,
            can_previous: false,
            repeat_mode: REPEAT_QUEUE,
            shuffle_enabled: false,
            can_change_playback_mode: true,
            metadata: MetadataUpdate::default(),
        }
    }
}

impl SharedMediaState {
    fn playback_status_str(&self) -> &'static str {
        match self.status {
            STATUS_PLAYING => "Playing",
            STATUS_PAUSED => "Paused",
            _ => "Stopped",
        }
    }

    fn loop_status_str(&self) -> &'static str {
        match self.repeat_mode {
            REPEAT_SINGLE => "Track",
            REPEAT_QUEUE => "Playlist",
            _ => "None",
        }
    }

    fn current_position_us(&self) -> i64 {
        let base_ms = self.position_ms.max(0);
        let estimated_ms = if self.status == STATUS_PLAYING {
            let elapsed_ms = self.position_updated_at.elapsed().as_millis() as i64;
            let advanced = base_ms.saturating_add(elapsed_ms);
            if self.duration_ms > 0 {
                advanced.min(self.duration_ms)
            } else {
                advanced
            }
        } else {
            base_ms
        };
        estimated_ms.saturating_mul(1000)
    }

    fn track_object_path(&self) -> String {
        let raw = if self.metadata.track_id.is_empty() {
            "current"
        } else {
            self.metadata.track_id.as_str()
        };
        let mut sanitized = String::with_capacity(raw.len());
        for byte in raw.bytes() {
            if byte.is_ascii_alphanumeric() || byte == b'_' {
                sanitized.push(byte as char);
            } else {
                sanitized.push('_');
            }
        }
        if sanitized.is_empty() {
            sanitized.push_str("current");
        }
        format!("{TRACK_PATH_PREFIX}{sanitized}")
    }

    fn mpris_metadata(&self) -> HashMap<String, OwnedValue> {
        let mut map: HashMap<String, OwnedValue> = HashMap::new();
        if !self.has_track {
            return map;
        }
        let path_str = self.track_object_path();
        if let Ok(path) = OwnedObjectPath::try_from(path_str) {
            if let Ok(val) = OwnedValue::try_from(Value::from(path)) {
                map.insert("mpris:trackid".to_string(), val);
            }
        }
        if self.duration_ms > 0 {
            let length_us = self.duration_ms.saturating_mul(1000);
            map.insert("mpris:length".to_string(), OwnedValue::from(length_us));
        }
        if !self.metadata.title.is_empty() {
            if let Ok(val) = OwnedValue::try_from(Value::from(self.metadata.title.as_str())) {
                map.insert("xesam:title".to_string(), val);
            }
        }
        if !self.metadata.artist.is_empty() {
            let artists = vec![self.metadata.artist.clone()];
            if let Ok(val) = OwnedValue::try_from(Value::from(artists)) {
                map.insert("xesam:artist".to_string(), val);
            }
        }
        if !self.metadata.album.is_empty() {
            if let Ok(val) = OwnedValue::try_from(Value::from(self.metadata.album.as_str())) {
                map.insert("xesam:album".to_string(), val);
            }
        }
        if !self.metadata.artwork_url.is_empty() {
            if let Ok(val) = OwnedValue::try_from(Value::from(self.metadata.artwork_url.as_str()))
            {
                map.insert("mpris:artUrl".to_string(), val);
            }
        }
        map
    }
}

struct RootInterface {
    identity: String,
    desktop_entry: String,
    events: Arc<EventQueue>,
}

#[interface(name = "org.mpris.MediaPlayer2")]
impl RootInterface {
    fn raise(&self) {
        self.events.push(ACTION_RAISE, 0, None);
    }

    fn quit(&self) {
        self.events.push(ACTION_QUIT, 0, None);
    }

    #[zbus(property)]
    fn can_quit(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_raise(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn has_track_list(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn identity(&self) -> String {
        self.identity.clone()
    }

    #[zbus(property)]
    fn desktop_entry(&self) -> String {
        self.desktop_entry.clone()
    }

    #[zbus(property)]
    fn supported_uri_schemes(&self) -> Vec<String> {
        vec!["fuo".to_string(), "http".to_string(), "https".to_string()]
    }

    #[zbus(property)]
    fn supported_mime_types(&self) -> Vec<String> {
        Vec::new()
    }
}

struct PlayerInterface {
    state: Arc<Mutex<SharedMediaState>>,
    events: Arc<EventQueue>,
}

#[interface(name = "org.mpris.MediaPlayer2.Player")]
impl PlayerInterface {
    fn next(&self) {
        self.events.push(ACTION_NEXT, 0, None);
    }

    fn previous(&self) {
        self.events.push(ACTION_PREVIOUS, 0, None);
    }

    fn pause(&self) {
        self.events.push(ACTION_PAUSE, 0, None);
    }

    fn play_pause(&self) {
        self.events.push(ACTION_TOGGLE, 0, None);
    }

    fn stop(&self) {
        self.events.push(ACTION_STOP, 0, None);
    }

    fn play(&self) {
        self.events.push(ACTION_PLAY, 0, None);
    }

    fn seek(&self, offset_us: i64) {
        self.events.push(ACTION_SEEK_BY, offset_us / 1000, None);
    }

    fn set_position(&self, track_id: ObjectPath<'_>, position_us: i64) {
        let current_path = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if !guard.has_track {
                return;
            }
            guard.track_object_path()
        };
        if track_id.as_str() != current_path {
            return;
        }
        self.events
            .push(ACTION_SEEK_TO, (position_us / 1000).max(0), None);
    }

    fn open_uri(&self, uri: String) {
        if !uri.is_empty() {
            self.events.push(ACTION_OPEN_URI, 0, Some(uri));
        }
    }

    #[zbus(signal)]
    async fn seeked(emitter: &SignalEmitter<'_>, position: i64) -> zbus::Result<()>;

    #[zbus(property)]
    fn playback_status(&self) -> String {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.playback_status_str().to_string()
    }

    #[zbus(property)]
    fn loop_status(&self) -> String {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.loop_status_str().to_string()
    }

    #[zbus(property)]
    fn set_loop_status(&self, value: String) -> zbus::fdo::Result<()> {
        let can_change = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.can_change_playback_mode
        };
        if !can_change {
            return Ok(());
        }
        let mode = match value.as_str() {
            "None" => Some(REPEAT_OFF),
            "Track" => Some(REPEAT_SINGLE),
            "Playlist" => Some(REPEAT_QUEUE),
            _ => None,
        };
        if let Some(mode) = mode {
            self.events.push(ACTION_SET_REPEAT, mode as i64, None);
        }
        Ok(())
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn set_rate(&self, _value: f64) -> zbus::fdo::Result<()> {
        Ok(())
    }

    #[zbus(property)]
    fn shuffle(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.shuffle_enabled
    }

    #[zbus(property)]
    fn set_shuffle(&self, value: bool) -> zbus::fdo::Result<()> {
        let can_change = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.can_change_playback_mode
        };
        if !can_change {
            return Ok(());
        }
        self.events
            .push(ACTION_SET_SHUFFLE, if value { 1 } else { 0 }, None);
        Ok(())
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, OwnedValue> {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.mpris_metadata()
    }

    #[zbus(property)]
    fn volume(&self) -> f64 {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.volume
    }

    #[zbus(property)]
    fn set_volume(&self, value: f64) -> zbus::fdo::Result<()> {
        if value.is_finite() {
            let clamped = value.clamp(0.0, 1.0);
            self.events
                .push(ACTION_SET_VOLUME, clamped.to_bits() as i64, None);
        }
        Ok(())
    }

    #[zbus(property)]
    fn position(&self) -> i64 {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.current_position_us()
    }

    #[zbus(property)]
    fn minimum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn maximum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn can_go_next(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.can_next
    }

    #[zbus(property)]
    fn can_go_previous(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.can_previous
    }

    #[zbus(property)]
    fn can_play(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.can_play
    }

    #[zbus(property)]
    fn can_pause(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.can_pause
    }

    #[zbus(property)]
    fn can_seek(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.has_track && guard.duration_ms > 0
    }

    #[zbus(property)]
    fn can_control(&self) -> bool {
        true
    }
}

pub struct LinuxBackend {
    connection: Option<Connection>,
    state: Arc<Mutex<SharedMediaState>>,
}

impl LinuxBackend {
    pub fn new(
        dbus_name: String,
        display_name: String,
        desktop_entry: String,
        events: Arc<EventQueue>,
    ) -> Result<Self, String> {
        let bus_name = if dbus_name.is_empty() {
            "org.mpris.MediaPlayer2.FuoEvolve".to_string()
        } else {
            dbus_name
        };
        let identity = if display_name.is_empty() {
            "FuoEvolve".to_string()
        } else {
            display_name
        };
        let desktop_entry = if desktop_entry.is_empty() {
            "fuoevolve".to_string()
        } else {
            desktop_entry
        };

        let state = Arc::new(Mutex::new(SharedMediaState::default()));
        let root_iface = RootInterface {
            identity,
            desktop_entry,
            events: Arc::clone(&events),
        };
        let player_iface = PlayerInterface {
            state: Arc::clone(&state),
            events,
        };

        let connection = Connection::session().map_err(|e| e.to_string())?;
        connection
            .object_server()
            .at(MPRIS_OBJECT_PATH, root_iface)
            .map_err(|e| e.to_string())?;
        connection
            .object_server()
            .at(MPRIS_OBJECT_PATH, player_iface)
            .map_err(|e| e.to_string())?;

        if connection.request_name(bus_name.as_str()).is_err() {
            let fallback = format!("{bus_name}.instance{}", std::process::id());
            connection
                .request_name(fallback.as_str())
                .map_err(|e| e.to_string())?;
        }

        Ok(Self {
            connection: Some(connection),
            state,
        })
    }

    fn emit_player_changes(
        &self,
        status_changed: bool,
        loop_changed: bool,
        shuffle_changed: bool,
        metadata_changed: bool,
        volume_changed: bool,
        can_next_changed: bool,
        can_previous_changed: bool,
        can_play_changed: bool,
        can_pause_changed: bool,
        can_seek_changed: bool,
        seeked_us: Option<i64>,
    ) {
        let Some(connection) = self.connection.as_ref() else {
            return;
        };
        let Ok(iface_ref) = connection
            .object_server()
            .interface::<_, PlayerInterface>(MPRIS_OBJECT_PATH)
        else {
            return;
        };
        let emitter = iface_ref.signal_emitter();
        let iface = iface_ref.get();
        zbus::block_on(async {
            if status_changed {
                let _ = iface.playback_status_changed(emitter).await;
            }
            if loop_changed {
                let _ = iface.loop_status_changed(emitter).await;
            }
            if shuffle_changed {
                let _ = iface.shuffle_changed(emitter).await;
            }
            if metadata_changed {
                let _ = iface.metadata_changed(emitter).await;
            }
            if volume_changed {
                let _ = iface.volume_changed(emitter).await;
            }
            if can_next_changed {
                let _ = iface.can_go_next_changed(emitter).await;
            }
            if can_previous_changed {
                let _ = iface.can_go_previous_changed(emitter).await;
            }
            if can_play_changed {
                let _ = iface.can_play_changed(emitter).await;
            }
            if can_pause_changed {
                let _ = iface.can_pause_changed(emitter).await;
            }
            if can_seek_changed {
                let _ = iface.can_seek_changed(emitter).await;
            }
            if let Some(pos_us) = seeked_us {
                let _ = PlayerInterface::seeked(emitter, pos_us).await;
            }
        });
    }
}

impl PlatformBackend for LinuxBackend {
    fn update_state(&mut self, update: StateUpdate) -> Result<(), String> {
        let (
            status_changed,
            loop_changed,
            shuffle_changed,
            metadata_changed,
            volume_changed,
            can_next_changed,
            can_previous_changed,
            can_play_changed,
            can_pause_changed,
            can_seek_changed,
            seeked_us,
        ) = {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let prev_status = guard.playback_status_str();
            let prev_loop = guard.loop_status_str();
            let prev_shuffle = guard.shuffle_enabled;
            let prev_has_track = guard.has_track;
            let prev_duration = guard.duration_ms;
            let prev_volume = guard.volume;
            let prev_can_next = guard.can_next;
            let prev_can_previous = guard.can_previous;
            let prev_can_play = guard.can_play;
            let prev_can_pause = guard.can_pause;
            let prev_can_seek = guard.has_track && guard.duration_ms > 0;
            let prev_estimated_ms = guard.current_position_us() / 1000;

            guard.status = update.status;
            guard.position_ms = update.position_ms;
            guard.position_updated_at = Instant::now();
            guard.duration_ms = update.duration_ms;
            guard.volume = update.volume;
            guard.has_track = update.has_track;
            guard.can_play = update.can_play;
            guard.can_pause = update.can_pause;
            guard.can_next = update.can_next;
            guard.can_previous = update.can_previous;
            guard.repeat_mode = update.repeat_mode;
            guard.shuffle_enabled = update.shuffle_enabled;
            guard.can_change_playback_mode = update.can_change_playback_mode;

            let new_can_seek = guard.has_track && guard.duration_ms > 0;
            let position_jump = (update.position_ms - prev_estimated_ms).abs() >= 1500;
            let seeked = if guard.has_track && prev_has_track && position_jump {
                Some(update.position_ms.saturating_mul(1000))
            } else {
                None
            };

            (
                guard.playback_status_str() != prev_status,
                guard.loop_status_str() != prev_loop,
                guard.shuffle_enabled != prev_shuffle,
                guard.has_track != prev_has_track || guard.duration_ms != prev_duration,
                (guard.volume - prev_volume).abs() > 0.0001,
                guard.can_next != prev_can_next,
                guard.can_previous != prev_can_previous,
                guard.can_play != prev_can_play,
                guard.can_pause != prev_can_pause,
                new_can_seek != prev_can_seek,
                seeked,
            )
        };

        self.emit_player_changes(
            status_changed,
            loop_changed,
            shuffle_changed,
            metadata_changed,
            volume_changed,
            can_next_changed,
            can_previous_changed,
            can_play_changed,
            can_pause_changed,
            can_seek_changed,
            seeked_us,
        );
        Ok(())
    }

    fn update_metadata(&mut self, update: MetadataUpdate) -> Result<(), String> {
        {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.has_track = true;
            guard.metadata = update;
        }
        self.emit_player_changes(
            false, false, false, true, false, false, false, false, false, false, None,
        );
        Ok(())
    }

    fn clear_metadata(&mut self) -> Result<(), String> {
        let had_track = {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let prev = guard.has_track;
            guard.has_track = false;
            guard.metadata = MetadataUpdate::default();
            prev
        };
        if had_track {
            self.emit_player_changes(
                false, false, false, true, false, false, false, false, false, true, None,
            );
        }
        Ok(())
    }

    fn shutdown(&mut self) {
        self.connection.take();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{WaitResult, STATUS_STOPPED};

    #[test]
    fn loop_status_and_playback_status_mapping() {
        let mut state = SharedMediaState::default();
        assert_eq!(state.playback_status_str(), "Stopped");
        assert_eq!(state.loop_status_str(), "Playlist");

        state.status = STATUS_PLAYING;
        state.repeat_mode = REPEAT_SINGLE;
        assert_eq!(state.playback_status_str(), "Playing");
        assert_eq!(state.loop_status_str(), "Track");

        state.status = STATUS_PAUSED;
        state.repeat_mode = REPEAT_OFF;
        assert_eq!(state.playback_status_str(), "Paused");
        assert_eq!(state.loop_status_str(), "None");
    }

    #[test]
    fn mpris_live_dbus_roundtrip_repeat_and_shuffle() {
        if std::env::var("DBUS_SESSION_BUS_ADDRESS").is_err() {
            return;
        }
        let bus_name = format!("org.mpris.MediaPlayer2.FuoEvolveTest{}", std::process::id());
        let events = EventQueue::new();
        let mut backend = LinuxBackend::new(
            bus_name.clone(),
            "FuoEvolve Test".to_string(),
            "fuoevolve".to_string(),
            Arc::clone(&events),
        )
        .expect("connect to session bus");

        backend
            .update_state(StateUpdate {
                status: STATUS_PLAYING,
                position_ms: 12_000,
                duration_ms: 180_000,
                volume: 0.8,
                has_track: true,
                can_play: true,
                can_pause: true,
                can_next: true,
                can_previous: true,
                repeat_mode: REPEAT_SINGLE,
                shuffle_enabled: true,
                can_change_playback_mode: true,
                queue_index: 0,
                queue_count: 3,
            })
            .expect("update state");

        let client = Connection::session().expect("client session bus");
        let proxy = zbus::blocking::Proxy::new(
            &client,
            bus_name.as_str(),
            MPRIS_OBJECT_PATH,
            "org.mpris.MediaPlayer2.Player",
        )
        .expect("create proxy");

        let loop_status: String = proxy.get_property("LoopStatus").expect("get LoopStatus");
        let shuffle: bool = proxy.get_property("Shuffle").expect("get Shuffle");
        assert_eq!(loop_status, "Track");
        assert!(shuffle);

        proxy
            .set_property("LoopStatus", "None")
            .expect("set LoopStatus");
        proxy.set_property("Shuffle", false).expect("set Shuffle");

        match events.wait(1000) {
            WaitResult::Event(ev) => {
                assert_eq!(ev.action, ACTION_SET_REPEAT);
                assert_eq!(ev.value, REPEAT_OFF as i64);
            }
            other => panic!("expected SetRepeat event, got {:?}", std::mem::discriminant(&other)),
        }
        match events.wait(1000) {
            WaitResult::Event(ev) => {
                assert_eq!(ev.action, ACTION_SET_SHUFFLE);
                assert_eq!(ev.value, 0);
            }
            other => panic!("expected SetShuffle event, got {:?}", std::mem::discriminant(&other)),
        }

        backend
            .update_state(StateUpdate {
                status: STATUS_STOPPED,
                position_ms: 0,
                duration_ms: 0,
                volume: 1.0,
                has_track: false,
                can_play: false,
                can_pause: false,
                can_next: false,
                can_previous: false,
                repeat_mode: REPEAT_OFF,
                shuffle_enabled: false,
                can_change_playback_mode: false,
                queue_index: -1,
                queue_count: 0,
            })
            .expect("clear state");
        backend.shutdown();
    }
}
