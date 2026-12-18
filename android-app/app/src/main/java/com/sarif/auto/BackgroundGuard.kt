package com.sarif.auto

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity

/**
 * Phones like Infinix / Tecno / itel / Xiaomi / Oppo / Vivo stop or slow background apps, which
 * leaves USSD screens unread ("Screen did not open"). Before Play we check what Android lets us
 * check (battery optimization, background restriction) and ask once for the maker's auto-start.
 */
object BackgroundGuard {

    private const val PREFS = "background_guard"
    private const val KEY_AUTOSTART_OK = "autostart_confirmed"

    private val AGGRESSIVE = listOf(
        "infinix", "tecno", "itel", "transsion", "xiaomi", "redmi", "poco", "oppo", "realme",
        "vivo", "iqoo", "huawei", "honor", "oneplus", "meizu", "asus", "lenovo", "zte", "nokia",
    )

    private val maker: String get() = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()

    fun batteryOk(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun backgroundAllowed(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return true
        return !am.isBackgroundRestricted
    }

    fun needsAutostart(ctx: Context): Boolean =
        AGGRESSIVE.any { maker.contains(it) } &&
            !ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTOSTART_OK, false)

    private fun markAutostartOk(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTOSTART_OK, true).apply()

    /** True when everything is fine and Play can start now; otherwise shows the fix dialog. */
    fun checkBeforeStart(activity: FragmentActivity, startAnyway: () -> Unit): Boolean {
        val battery = batteryOk(activity)
        val background = backgroundAllowed(activity)
        val autostart = needsAutostart(activity)
        if (battery && background && !autostart) return true

        val lines = buildList {
            if (!battery) add(activity.getString(R.string.bg_guard_battery))
            if (!background) add(activity.getString(R.string.bg_guard_background))
            if (autostart) add(activity.getString(R.string.bg_guard_autostart))
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.bg_guard_title)
            .setMessage(activity.getString(R.string.bg_guard_message) + "\n\n" + lines.joinToString("\n") { "• $it" })
            .setPositiveButton(R.string.bg_guard_fix) { _, _ ->
                when {
                    !battery -> AccessibilityPermissionHelper.requestIgnoreBatteryOptimizations(activity)
                    !background -> AccessibilityPermissionHelper.openAppDetails(activity)
                    else -> {
                        markAutostartOk(activity)
                        openAutostart(activity)
                    }
                }
            }
            .setNegativeButton(R.string.bg_guard_start_anyway) { _, _ ->
                if (autostart) markAutostartOk(activity)
                startAnyway()
            }
            .show()
        return false
    }

    /** Maker's auto-start / app-launch screen; falls back to the app's info page. */
    fun openAutostart(ctx: Context) {
        val candidates = listOf(
            ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
            ComponentName("com.transsion.phonemaster", "com.cyin.himgr.applicationmanager.view.activities.AppManagerActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"),
        )
        for (c in candidates) {
            val i = Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (i.resolveActivity(ctx.packageManager) != null && runCatching { ctx.startActivity(i) }.isSuccess) return
        }
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
