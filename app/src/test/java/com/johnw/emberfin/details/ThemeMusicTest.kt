package com.johnw.emberfin.details

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.johnw.emberfin.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeMusicTest {
    @Test fun fades() {
        assertEquals(0f, ThemeFade.volume(0, 1_000, 0f, 0.3f), 1e-6f)
        assertEquals(0.15f, ThemeFade.volume(500, 1_000, 0f, 0.3f), 1e-6f)
        assertEquals(0.3f, ThemeFade.volume(5_000, 1_000, 0f, 0.3f), 1e-6f)
        assertEquals(0.1f, ThemeFade.volume(400, 800, 0.2f, 0f), 1e-6f)
        assertEquals(0f, ThemeFade.volume(0, 0, 0.3f, 0f), 1e-6f)
    }

    @Test fun settingIsOnByDefaultAndPerProfile() {
        val p = mutablePreferencesOf()
        assertTrue(AppSettings.read(p, "a").themeMusic)
        AppSettings.write(p, AppSettings.read(p, "a").copy(themeMusic = false), "a")
        assertFalse(AppSettings.read(p, "a").themeMusic)
        assertTrue(AppSettings.read(p, "b").themeMusic)
        assertTrue(AppSettings.Keys.THEME_MUSIC in AppSettings.Keys.PROFILE)
    }
}
