package org.futo.voiceinput.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemovedEngineMigrationTest {
    @Test
    fun savedMoonshineChoiceBecomesTheDefault() = runBlocking {
        val saved = mutablePreferencesOf(SPEECH_BACKEND.key to "moonshine")
        assertTrue(RemovedEngineMigration.shouldMigrate(saved))
        val migrated = RemovedEngineMigration.migrate(saved)
        assertEquals(SpeechBackendType.Asr4all.id, migrated[SPEECH_BACKEND.key])
        assertFalse(RemovedEngineMigration.shouldMigrate(migrated))
    }

    @Test
    fun otherSavedChoicesAreKept() = runBlocking {
        assertFalse(RemovedEngineMigration.shouldMigrate(mutablePreferencesOf(SPEECH_BACKEND.key to "orukeet")))
        assertFalse(RemovedEngineMigration.shouldMigrate(mutablePreferencesOf()))
    }
}
