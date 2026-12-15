package com.jpnepub.reader.ui
import android.content.res.Configuration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class AppThemeTest {
    @Test fun onlySystemFollowsTheDeviceNightMode() {
        val light = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        val dark = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertFalse(AppTheme.resolve(ThemeMode.LIGHT, dark))
        assertTrue(AppTheme.resolve(ThemeMode.DARK, light))
        assertFalse(AppTheme.resolve(ThemeMode.SYSTEM, light))
        assertTrue(AppTheme.resolve(ThemeMode.SYSTEM, dark))
    }
}
