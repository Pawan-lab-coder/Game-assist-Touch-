package com.example.engine

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import kotlin.math.roundToInt

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
class SystemControlManager(private val context: Context) {

    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    fun canWriteSystemSettings(): Boolean = Settings.System.canWrite(context)

    fun getBrightnessPercent(): Int {
        val raw = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(128)
        return ((raw / 255f) * 100f).roundToInt().coerceIn(0, 100)
    }

    /**
     * Adjusts system screen brightness when WRITE_SETTINGS is granted.
     * Returns true if applied to Settings.System, false if permission is missing.
     */
    fun setBrightnessPercent(percent: Int): Boolean {
        val clamped = percent.coerceIn(1, 100)
        if (!canWriteSystemSettings()) return false
        return runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val value = ((clamped / 100f) * 255f).roundToInt().coerceIn(5, 255)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value
            )
        }.getOrDefault(false)
    }

    fun getMediaVolumePercent(): Int {
        val manager = audioManager ?: return 50
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((current.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    }

    fun setMediaVolumePercent(percent: Int): Boolean {
        val manager = audioManager ?: return false
        val clamped = percent.coerceIn(0, 100)
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = ((clamped / 100f) * max).roundToInt().coerceIn(0, max)
        return runCatching {
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            true
        }.getOrDefault(false)
    }
}
