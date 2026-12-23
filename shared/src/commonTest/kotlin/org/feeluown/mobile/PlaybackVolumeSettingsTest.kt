package org.feeluown.mobile

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackVolumeSettingsTest {
    @Test
    fun playbackVolumeDefaultsToOne() {
        assertEquals(1.0, AppSettings().playbackVolume)
        assertEquals(1.0, PersistedSettingsV1().toAppSettings().playbackVolume)
    }

    @Test
    fun playbackVolumeRoundTripsThroughPersistence() {
        val persisted = AppSettings(playbackVolume = 0.35).toPersistedSettings()

        assertEquals(0.35, persisted.playbackVolume)
        assertEquals(0.35, persisted.toAppSettings().playbackVolume)
    }

    @Test
    fun invalidPlaybackVolumeFallsBackAndOutOfRangeValuesAreClamped() {
        assertEquals(1.0, PersistedSettingsV1(playbackVolume = Double.NaN).toAppSettings().playbackVolume)
        assertEquals(1.0, PersistedSettingsV1(playbackVolume = Double.POSITIVE_INFINITY).toAppSettings().playbackVolume)
        assertEquals(0.0, PersistedSettingsV1(playbackVolume = -1.0).toAppSettings().playbackVolume)
        assertEquals(1.0, PersistedSettingsV1(playbackVolume = 2.0).toAppSettings().playbackVolume)
        assertEquals(0.6, normalizePlaybackVolume(0.6))
    }

    @Test
    fun repositoryPersistsPlaybackVolumeAcrossRestart() = runTest {
        val store = RecordingSettingsStore()
        val repository = PersistentAppSettingsRepository(
            store = store,
            legacyLoader = null,
            scope = backgroundScope,
        )
        repository.awaitSettings()
        repository.update { it.copy(playbackVolume = 0.25) }

        val restored = PersistentAppSettingsRepository(
            store = store,
            legacyLoader = null,
            scope = backgroundScope,
        ).awaitSettings()

        assertEquals(0.25, restored.playbackVolume)
    }

    private class RecordingSettingsStore : SettingsSnapshotStore {
        private var snapshot: PersistedSettingsV1? = null

        override suspend fun read(): SettingsSnapshotReadResult =
            snapshot?.let(SettingsSnapshotReadResult::Loaded) ?: SettingsSnapshotReadResult.Missing

        override suspend fun write(snapshot: PersistedSettingsV1) {
            this.snapshot = snapshot
        }
    }
}
