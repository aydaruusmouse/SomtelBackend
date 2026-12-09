package com.sarif.auto

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.sarif.auto.databinding.ActivityPermissionsSetupBinding
import com.sarif.auto.databinding.ItemPermissionRowBinding

/**
 * First screen after login (and on launch while anything is missing): phone, SMS,
 * notifications, Android 13+ "restricted settings", the accessibility service and
 * battery optimisation — each with its status and an Allow button. Continue stays
 * disabled until every required row is allowed (battery is optional), but only until
 * setup is completed once after install — later launches never force this screen.
 */
class PermissionsSetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPermissionsSetupBinding

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPermissionsSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRow(binding.rowPhone, R.drawable.ic_perm_phone, "blue", R.color.sarif_action_blue_ink,
            R.string.perm_phone_title, R.string.perm_phone_desc) { requestRuntime(PHONE_PERMISSIONS) }
        setupRow(binding.rowSms, R.drawable.ic_perm_sms, "purple", R.color.sarif_action_violet_ink,
            R.string.perm_sms_title, R.string.perm_sms_desc) { requestRuntime(SMS_PERMISSIONS) }
        setupRow(binding.rowNotifications, R.drawable.ic_perm_bell, "orange", R.color.sarif_action_warm_ink,
            R.string.perm_notifications_title, R.string.perm_notifications_desc) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestRuntime(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
        // Restricted settings and the accessibility service share the system's multi-step
        // sideload flow (trigger denial → App info ⋮ → enable service).
        setupRow(binding.rowRestricted, R.drawable.ic_perm_lock, "orange", R.color.sarif_action_warm_ink,
            R.string.perm_restricted_title, R.string.perm_restricted_desc) {
            AccessibilityPermissionHelper.promptEnable(this)
        }
        setupRow(binding.rowAccessibility, R.drawable.ic_perm_accessibility, "blue", R.color.sarif_action_blue_ink,
            R.string.perm_accessibility_title, R.string.perm_accessibility_desc) {
            AccessibilityPermissionHelper.promptEnable(this)
        }
        setupRow(binding.rowBattery, R.drawable.ic_perm_battery, "purple", R.color.sarif_action_violet_ink,
            R.string.perm_battery_title, R.string.perm_battery_desc) {
            AccessibilityPermissionHelper.requestIgnoreBatteryOptimizations(this)
        }

        binding.btnContinue.setOnClickListener {
            if (allRequiredGranted(this)) {
                markSetupCompleted(this)
                openDashboard()
            } else {
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AccessibilityPermissionHelper.onHostResume(this)
        refresh()
    }

    private fun setupRow(
        row: ItemPermissionRowBinding,
        @DrawableRes icon: Int,
        tone: String,
        @ColorRes ink: Int,
        @StringRes title: Int,
        @StringRes description: Int,
        onAllow: () -> Unit,
    ) {
        row.icon.setImageResource(icon)
        row.icon.imageTintList = ContextCompat.getColorStateList(this, ink)
        row.iconBadge.setBackgroundResource(
            when (tone) {
                "purple" -> R.drawable.bg_action_icon_purple
                "orange" -> R.drawable.bg_action_icon_orange
                else -> R.drawable.bg_action_icon_blue
            }
        )
        row.title.setText(title)
        row.description.setText(description)
        row.buttonAllow.setOnClickListener { onAllow() }
    }

    private fun refresh() {
        val restrictedApplies = restrictedStepApplies(this)
        binding.rowNotifications.root.isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        binding.rowRestricted.root.isVisible = restrictedApplies

        val states = buildList {
            add(binding.rowPhone to granted(this@PermissionsSetupActivity, PHONE_PERMISSIONS))
            add(binding.rowSms to granted(this@PermissionsSetupActivity, SMS_PERMISSIONS))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(binding.rowNotifications to notificationsGranted(this@PermissionsSetupActivity))
            }
            if (restrictedApplies) {
                add(binding.rowRestricted to restrictedAllowed(this@PermissionsSetupActivity))
            }
            add(binding.rowAccessibility to UssdAccessibilityService.isEnabled(this@PermissionsSetupActivity))
            add(binding.rowBattery to batteryUnrestricted(this@PermissionsSetupActivity))
        }
        for ((row, ok) in states) {
            row.buttonAllow.isVisible = !ok
            row.textAllowed.isVisible = ok
        }
        // Accessibility can only be switched on after restricted settings are allowed.
        binding.rowAccessibility.buttonAllow.isEnabled =
            !restrictedApplies || restrictedAllowed(this)

        val done = states.count { it.second }
        binding.textProgress.text = getString(R.string.perm_progress, done, states.size)
        val required = allRequiredGranted(this)
        binding.btnContinue.isEnabled = required
        binding.textFooter.setText(if (required) R.string.perm_footer_later else R.string.perm_footer_missing)
    }

    /**
     * First tap shows the system dialog. If Android stops showing it (denied twice /
     * "Don't ask again", or blocked by restricted settings), send the user to App info.
     */
    private fun requestRuntime(permissions: Array<String>) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return refresh()
        val blocked = missing.all { perm ->
            prefs.getBoolean(KEY_ASKED_PREFIX + perm, false) &&
                !ActivityCompat.shouldShowRequestPermissionRationale(this, perm)
        }
        if (blocked) {
            Toast.makeText(this, R.string.perm_toast_open_settings, Toast.LENGTH_LONG).show()
            AccessibilityPermissionHelper.openAppDetails(this)
            return
        }
        prefs.edit().apply { missing.forEach { putBoolean(KEY_ASKED_PREFIX + it, true) } }.apply()
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun openDashboard() {
        startActivity(
            Intent(this, DashboardActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        )
        finish()
    }

    companion object {
        private const val PREFS = "permissions_setup"
        private const val KEY_ASKED_PREFIX = "asked_"
        private const val KEY_SETUP_COMPLETED = "setup_completed"

        private val PHONE_PERMISSIONS = arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CALL_PHONE,
        )
        private val SMS_PERMISSIONS = arrayOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
        )

        private fun granted(context: Context, permissions: Array<String>): Boolean =
            permissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }

        private fun notificationsGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                granted(context, arrayOf(Manifest.permission.POST_NOTIFICATIONS))

        private fun restrictedStepApplies(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                AccessibilityPermissionHelper.isSideloadedInstall(context)

        private fun restrictedAllowed(context: Context): Boolean =
            UssdAccessibilityService.isEnabled(context) ||
                AccessibilityPermissionHelper.isRestrictedSettingsAllowed(context)

        private fun batteryUnrestricted(context: Context): Boolean {
            val pm = context.getSystemService(PowerManager::class.java) ?: return true
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }

        /** Everything the monitor needs (battery is recommended, not required). */
        fun allRequiredGranted(context: Context): Boolean =
            granted(context, PHONE_PERMISSIONS) &&
                granted(context, SMS_PERMISSIONS) &&
                notificationsGranted(context) &&
                UssdAccessibilityService.isEnabled(context)

        private fun setupCompleted(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SETUP_COMPLETED, false)

        private fun markSetupCompleted(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_SETUP_COMPLETED, true).apply()
        }

        /**
         * Where to go after login / splash: this screen only until the first-install setup
         * is done; after that always the dashboard.
         */
        fun nextScreen(context: Context): Class<out AppCompatActivity> {
            if (setupCompleted(context)) return DashboardActivity::class.java
            if (allRequiredGranted(context)) {
                markSetupCompleted(context)
                return DashboardActivity::class.java
            }
            return PermissionsSetupActivity::class.java
        }
    }
}
