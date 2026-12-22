package com.toanbb.opendroidcam.settings

import android.content.Context
import com.toanbb.opendroidcam.model.PersistedSettings

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("opendroidcam", Context.MODE_PRIVATE)

    fun loadCurrent(): PersistedSettings? = loadWithPrefix("cur_")

    fun saveCurrent(p: PersistedSettings) {
        saveWithPrefix("cur_", p)
    }

    fun clearCurrent() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("cur_") }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun savePreset(slot: Int, p: PersistedSettings) {
        if (slot !in 1..3) return
        saveWithPrefix("preset${slot}_", p)
    }

    fun loadPreset(slot: Int): PersistedSettings? {
        if (slot !in 1..3) return null
        return loadWithPrefix("preset${slot}_")
    }

    fun hasPreset(slot: Int): Boolean {
        if (slot !in 1..3) return false
        return prefs.contains("preset${slot}_cameraId")
    }

    fun presetFlags(): List<Boolean> = listOf(hasPreset(1), hasPreset(2), hasPreset(3))

    private fun saveWithPrefix(prefix: String, p: PersistedSettings) {
        val editor = prefs.edit()
        p.toMap().forEach { (k, v) ->
            editor.putString(prefix + k, v)
        }
        editor.apply()
    }

    private fun loadWithPrefix(prefix: String): PersistedSettings? {
        val map = mutableMapOf<String, String>()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith(prefix) && v is String) {
                map[k.removePrefix(prefix)] = v
            }
        }
        if (map.isEmpty()) return null
        return PersistedSettings.fromMap(map)
    }
}
