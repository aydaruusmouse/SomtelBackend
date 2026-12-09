package com.sarif.auto

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity

/**
 * Sideloaded APKs on Android 13+ cannot enable accessibility until:
 * 1) User tries to toggle the service (gets "denied access" — required so Android
 *    exposes the "Allow restricted settings" menu item),
 * 2) User enables "Allow restricted settings" in App info (⋮ menu),
 * 3) User enables the service under Accessibility.
 *
 * There is no API to skip this for sideloaded apps — Play Store install avoids it.
 */
object AccessibilityPermissionHelper {

    private const val OP_ACCESS_RESTRICTED_SETTINGS = "android:access_restricted_settings"
    private const val PREFS = "accessibility_setup"
    private const val KEY_DENIAL_TRIGGERED = "denial_triggered"
    private const val KEY_WIZARD_AUTO_SHOWN = "wizard_auto_shown"

    /** Set when we sent the user to system Accessibility settings (step 1 or 3). */
    @Volatile
    private var pendingAccessibilityReturn = false

    /**
     * 0 idle, 1 trigger denial in Accessibility, 2 allow restricted in App info,
     * 3 enable service in Accessibility.
     */
    @Volatile
    var setupStep: Int = 0
        private set

    fun isServiceEnabled(context: Context): Boolean =
        UssdAccessibilityService.isEnabled(context)

    /**
     * Only Play Store (and similar trusted stores) skip Android 13+ restricted-settings.
     * Google Drive, Chrome, Files, adb, and OEM downloaders are all sideloaded.
     */
    private val TRUSTED_STORE_INSTALLERS = setOf(
        "com.android.vending", // Google Play
    )

    private fun installSourcePackages(context: Context): List<String> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val info = context.packageManager.getInstallSourceInfo(context.packageName)
                listOfNotNull(
                    info.installingPackageName,
                    info.initiatingPackageName,
                    info.originatingPackageName,
                ).distinct()
            } else {
                @Suppress("DEPRECATION")
                listOfNotNull(context.packageManager.getInstallerPackageName(context.packageName))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isSideloadedInstall(context: Context): Boolean {
        val sources = installSourcePackages(context)
        if (sources.isEmpty()) return true
        return sources.none { it in TRUSTED_STORE_INSTALLERS }
    }

    /** Human-readable install source for support / status UI (e.g. "Google Drive"). */
    fun installSourceLabel(context: Context): String {
        val pkg = installSourcePackages(context).firstOrNull().orEmpty()
        return when {
            pkg.isBlank() -> "direct / USB"
            pkg == "com.android.vending" -> "Google Play"
            pkg == "com.android.shell" -> "USB / adb"
            pkg.contains("docs", ignoreCase = true) -> "Google Drive"
            pkg.contains("chrome", ignoreCase = true) -> "Chrome"
            pkg.contains("packageinstaller", ignoreCase = true) -> "APK installer"
            else -> pkg
        }
    }

    /**
     * Returns null when the OS blocks apps from reading this op (common on Tecno / Android 15).
     */
    private fun restrictedSettingsOpMode(context: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return AppOpsManager.MODE_ALLOWED
        }
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return null
        return try {
            appOps.checkOpNoThrow(
                OP_ACCESS_RESTRICTED_SETTINGS,
                Process.myUid(),
                context.packageName,
            )
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun isRestrictedSettingsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        val mode = restrictedSettingsOpMode(context) ?: return false
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Android hides "Allow restricted settings" until the user tries to enable
     * accessibility and sees the denial dialog once.
     */
    fun needsTriggerDenialFirst(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (!isSideloadedInstall(context)) return false
        if (isServiceEnabled(context)) return false
        if (isRestrictedSettingsAllowed(context)) return false
        val mode = restrictedSettingsOpMode(context)
        if (mode == null) {
            return !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_DENIAL_TRIGGERED, false)
        }
        return mode != AppOpsManager.MODE_IGNORED
    }

    fun requiresRestrictedSettingsStep(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (isServiceEnabled(context)) return false
        if (!isSideloadedInstall(context)) return false
        return !isRestrictedSettingsAllowed(context)
    }

    /** Show the sideload wizard once when the user opens Configure (Drive / link installs). */
    fun shouldAutoPromptSetup(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (isServiceEnabled(context)) return false
        if (!isSideloadedInstall(context)) return false
        if (setupStep != 0) return false
        return !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIZARD_AUTO_SHOWN, false)
    }

    fun markAutoPromptShown(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIZARD_AUTO_SHOWN, true)
            .apply()
    }

    private fun markDenialTriggered(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DENIAL_TRIGGERED, true)
            .apply()
    }

    /** Call when the user already saw "App was denied access" in system settings. */
    fun acknowledgeDenialSeen(context: Context) {
        markDenialTriggered(context)
    }

    fun openAppDetails(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            },
        )
    }

    fun openAccessibilitySettings(context: Context) {
        pendingAccessibilityReturn = true
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetails(context)
        }
    }

    fun promptEnable(activity: FragmentActivity) {
        if (isServiceEnabled(activity)) {
            setupStep = 0
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !isSideloadedInstall(activity)) {
            setupStep = 3
            showEnableAccessibilityDialog(activity)
            return
        }
        when {
            isRestrictedSettingsAllowed(activity) -> {
                setupStep = 3
                showEnableAccessibilityDialog(activity)
            }
            needsTriggerDenialFirst(activity) -> {
                setupStep = 1
                showTriggerDenialDialog(activity)
            }
            else -> {
                setupStep = 2
                showRestrictedSettingsDialog(activity)
            }
        }
    }

    fun onHostResume(activity: FragmentActivity): Boolean {
        if (isServiceEnabled(activity)) {
            setupStep = 0
            pendingAccessibilityReturn = false
            return true
        }
        if (pendingAccessibilityReturn && requiresRestrictedSettingsStep(activity)) {
            pendingAccessibilityReturn = false
            markDenialTriggered(activity)
            if (setupStep == 0) {
                setupStep = 2
                showRestrictedSettingsDialog(activity)
                return false
            }
        }
        if (setupStep == 0) return false
        when (setupStep) {
            1 -> {
                markDenialTriggered(activity)
                setupStep = 2
                showRestrictedSettingsDialog(activity)
            }
            2 -> {
                val opReadable = restrictedSettingsOpMode(activity) != null
                if (isRestrictedSettingsAllowed(activity) || !opReadable) {
                    setupStep = 3
                    showEnableAccessibilityDialog(activity)
                } else {
                    showRestrictedSettingsDialog(activity)
                }
            }
        }
        return false
    }

    fun cancelSetup() {
        setupStep = 0
    }

    private fun showTriggerDenialDialog(activity: FragmentActivity) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_trigger_denial_title)
            .setMessage(R.string.dialog_trigger_denial_body)
            .setCancelable(false)
            .setPositiveButton(R.string.btn_open_accessibility_settings) { _, _ ->
                openAccessibilitySettings(activity)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                cancelSetup()
            }
            .show()
    }

    private fun showRestrictedSettingsDialog(activity: FragmentActivity) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_restricted_settings_title)
            .setMessage(R.string.dialog_restricted_settings_body)
            .setCancelable(false)
            .setPositiveButton(R.string.btn_open_app_settings) { _, _ ->
                openAppDetails(activity)
            }
            .setNeutralButton(R.string.btn_battery_unrestricted) { _, _ ->
                requestIgnoreBatteryOptimizations(activity)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                cancelSetup()
            }
            .show()
    }

    private fun showEnableAccessibilityDialog(activity: FragmentActivity) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_enable_accessibility_title)
            .setMessage(R.string.dialog_enable_accessibility_body)
            .setCancelable(false)
            .setPositiveButton(R.string.btn_open_accessibility_settings) { _, _ ->
                openAccessibilitySettings(activity)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                cancelSetup()
            }
            .show()
    }
}
