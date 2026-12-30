package com.example.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

// [BLOCK: PERMISSION_AND_BACKEND_MANAGER]
data class PermissionDiagnosticStatus(
    val overlayGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val accessibilityServiceBound: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuBinderAlive: Boolean = false,
    val shizukuAuthorized: Boolean = false,
    val writeSettingsGranted: Boolean = false,
    val modifyAudioReady: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val postNotificationsGranted: Boolean = true,
    val blockUntrustedTouchesMode: Int = -1 // -1 = N/A (< API 31), 0 = Allowed, 1 = Warn, 2 = Blocked
) {
    val canLaunchOverlay: Boolean get() = overlayGranted
    val hasTouchDispatcher: Boolean get() = shizukuAuthorized || accessibilityServiceBound
    val untrustedTouchesAllowed: Boolean get() = blockUntrustedTouchesMode <= 0
}

class PermissionManager(private val context: Context) {

    private val _status = MutableStateFlow(PermissionDiagnosticStatus())
    val status: StateFlow<PermissionDiagnosticStatus> = _status.asStateFlow()

    fun refresh(): PermissionDiagnosticStatus {
        val overlay = Settings.canDrawOverlays(context)
        val accBound = TouchAssistAccessibilityService.instance != null
        val accEnabledInSettings = isAccessibilityServiceEnabledInSettings()
        val shizukuInstalled = isPackageInstalled("moe.shizuku.privileged.api")
        val shizukuAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuAuthorized = if (shizukuAlive) {
            runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            false
        }
        val writeSettings = Settings.System.canWrite(context)
        val modifyAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.MODIFY_AUDIO_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryIgnored = powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        val postNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val blockUntrustedMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                Settings.Global.getInt(context.contentResolver, "block_untrusted_touches", 2)
            }.getOrDefault(2)
        } else {
            -1
        }

        val updated = PermissionDiagnosticStatus(
            overlayGranted = overlay,
            accessibilityEnabled = accEnabledInSettings,
            accessibilityServiceBound = accBound,
            shizukuInstalled = shizukuInstalled,
            shizukuBinderAlive = shizukuAlive,
            shizukuAuthorized = shizukuAuthorized,
            writeSettingsGranted = writeSettings,
            modifyAudioReady = modifyAudio,
            batteryOptimizationIgnored = batteryIgnored,
            postNotificationsGranted = postNotifications,
            blockUntrustedTouchesMode = blockUntrustedMode
        )
        _status.value = updated
        return updated
    }

    /**
     * GG Game Space parity: attempts to set `settings put global block_untrusted_touches 0`
     * via an authorized Shizuku binder shell so transparent overlay triggers don't block
     * simultaneous multi-touch gaming input on Android 12+.
     */
    fun allowUntrustedTouchesViaShizuku(): Boolean {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = alive && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return false

        val ok = runCatching {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val process = method.invoke(
                null,
                arrayOf("settings", "put", "global", "block_untrusted_touches", "0"),
                null,
                null
            ) as? Process ?: return@runCatching false
            process.waitFor() == 0
        }.getOrDefault(false)
        refresh()
        return ok
    }

    private fun isAccessibilityServiceEnabledInSettings(): Boolean {
        val expectedComponent = ComponentName(context, TouchAssistAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentString = splitter.next()
            val enabled = ComponentName.unflattenFromString(componentString)
            if (enabled == expectedComponent) return true
        }
        return false
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun buildOverlayPermissionIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildAccessibilitySettingsIntent(): Intent = Intent(
        Settings.ACTION_ACCESSIBILITY_SETTINGS
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildWriteSettingsIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_WRITE_SETTINGS,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @SuppressLint("BatteryLife")
    fun buildBatteryOptimizationIntent(): Intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildAudioSettingsIntent(): Intent = Intent(
        Settings.ACTION_SOUND_SETTINGS
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun requestShizukuPermission(requestCode: Int = 1001): Boolean {
        return runCatching {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(requestCode)
                }
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun openShizukuAppOrStoreIntent(): Intent {
        val launch = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        return launch ?: Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://shizuku.rikka.app/")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
