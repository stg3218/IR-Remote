package app.irremote

import android.content.SharedPreferences

/** Choices from the settings screen. Each is written to the phone as soon as it changes. */
class Settings(private val prefs: SharedPreferences) {
    var hugeButtons by Flag("huge_buttons", false)
    var vibrate by Flag("vibrate", true)
    var volumeKeys by Flag("volume_keys", true)
    var keepScreenOn by Flag("keep_screen_on", true)
    var autoSeconds: Int
        get() = prefs.getInt("auto_seconds", 3)
        set(v) { prefs.edit().putInt("auto_seconds", v).commit() }

    private class Flag(val key: String, val default: Boolean) {
        operator fun getValue(s: Settings, p: Any?) = s.prefs.getBoolean(key, default)
        operator fun setValue(s: Settings, p: Any?, v: Boolean) { s.prefs.edit().putBoolean(key, v).commit() }
    }
}
