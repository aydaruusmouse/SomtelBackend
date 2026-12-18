package com.sarif.auto

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sarif.auto.databinding.ActivityDashboardBinding
import kotlinx.coroutines.launch

class DashboardActivity : AppCompatActivity() {

    private companion object {
        private const val TAG = "SarifAuto"
        private const val TAG_HOME = "dash_home"
        private const val TAG_LOG = "dash_log"
        private const val TAG_SETTINGS = "dash_settings"
        private const val TAG_ACCOUNT = "dash_account"
    }

    private lateinit var binding: ActivityDashboardBinding
    private lateinit var prefs: SecurePrefs

    private lateinit var homeFragment: DashboardHomeFragment
    private lateinit var logFragment: UssdLogFragment
    private lateinit var settingsFragment: SettingsFormFragment
    private lateinit var accountFragment: AccountFragment

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val allOk = granted.values.all { it }
        if (!allOk) {
            val smsDenied = SecurePrefs(this).smsTriggerEnabled &&
                (
                    granted[Manifest.permission.RECEIVE_SMS] == false ||
                        granted[Manifest.permission.READ_SMS] == false
                    )
            Toast.makeText(
                this,
                if (smsDenied) R.string.toast_sms_permission_needed else R.string.toast_permissions,
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(this, R.string.toast_permissions_ok, Toast.LENGTH_SHORT).show()
            if (!BalanceMonitorService.isServiceRunning) {
                startMonitorFromUi()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (!requireAuth()) return

        YieldFocusForUssd.registerDashboard(this)
        prefs = SecurePrefs(this)

        setSupportActionBar(binding.toolbar)

        if (savedInstanceState == null) {
            homeFragment = DashboardHomeFragment()
            logFragment = UssdLogFragment()
            settingsFragment = SettingsFormFragment()
            accountFragment = AccountFragment()
            supportFragmentManager.commit {
                add(R.id.fragmentContainer, homeFragment, TAG_HOME)
                add(R.id.fragmentContainer, logFragment, TAG_LOG)
                add(R.id.fragmentContainer, settingsFragment, TAG_SETTINGS)
                add(R.id.fragmentContainer, accountFragment, TAG_ACCOUNT)
                hide(logFragment)
                hide(settingsFragment)
                hide(accountFragment)
            }
        } else {
            homeFragment = supportFragmentManager.findFragmentByTag(TAG_HOME) as DashboardHomeFragment
            logFragment = supportFragmentManager.findFragmentByTag(TAG_LOG) as UssdLogFragment
            settingsFragment = supportFragmentManager.findFragmentByTag(TAG_SETTINGS) as SettingsFormFragment
            accountFragment = supportFragmentManager.findFragmentByTag(TAG_ACCOUNT) as AccountFragment
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    showTab(Tab.HOME)
                    true
                }
                R.id.nav_activity -> {
                    showTab(Tab.LOG)
                    true
                }
                R.id.nav_settings -> {
                    showTab(Tab.SETTINGS)
                    true
                }
                R.id.nav_account -> {
                    showTab(Tab.ACCOUNT)
                    true
                }
                else -> false
            }
        }
        if (savedInstanceState == null) {
            binding.bottomNav.selectedItemId = R.id.nav_home
        } else {
            when (binding.bottomNav.selectedItemId) {
                R.id.nav_activity -> showTab(Tab.LOG)
                R.id.nav_settings -> showTab(Tab.SETTINGS)
                R.id.nav_account -> showTab(Tab.ACCOUNT)
                else -> showTab(Tab.HOME)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    com.sarif.auto.domain.UssdStateObserver.balanceUpdates.collect { v ->
                        if (::homeFragment.isInitialized) {
                            homeFragment.setBalanceLabel(
                                DashboardHomeFragment.formatLastBalanceDisplay(v)
                            )
                        }
                    }
                }
                launch {
                    com.sarif.auto.domain.UssdStateObserver.transferStatsChanged.collect {
                        if (::homeFragment.isInitialized) {
                            homeFragment.refreshMeta()
                        }
                    }
                }
                launch {
                    com.sarif.auto.domain.UssdStateObserver.ussdBusy.collect {
                        refreshMonitorUi()
                    }
                }
                launch {
                    com.sarif.auto.domain.UssdStateObserver.backoffActive.collect { active ->
                        if (active) {
                            if (BalanceMonitorService.isServiceRunning) {
                                Log.d(TAG, "rate limit backoff (no toast — avoid stealing focus from USSD)")
                            } else {
                                Toast.makeText(
                                    this@DashboardActivity,
                                    R.string.toast_rate_limit_backoff,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
                launch {
                    com.sarif.auto.domain.UssdStateObserver.activityChanged.collect {
                        if (::logFragment.isInitialized) {
                            logFragment.refreshList()
                        }
                    }
                }
            }
        }
    }

    private enum class Tab { HOME, LOG, SETTINGS, ACCOUNT }

    fun openSettingsTab() {
        binding.bottomNav.selectedItemId = R.id.nav_settings
    }

    fun openAccountTab() {
        binding.bottomNav.selectedItemId = R.id.nav_account
    }

    fun openActivityTab() {
        binding.bottomNav.selectedItemId = R.id.nav_activity
    }

    /** Called after Configuration save so Home Mode (SMS / AUTO) refreshes immediately. */
    fun refreshHomeAfterSettingsChange() {
        if (::homeFragment.isInitialized) {
            homeFragment.refreshMeta()
        }
        refreshMonitorUi()
    }

    private fun showTab(tab: Tab) {
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            hide(homeFragment)
            hide(logFragment)
            hide(settingsFragment)
            hide(accountFragment)
            when (tab) {
                Tab.HOME -> {
                    show(homeFragment)
                    binding.toolbar.visibility = android.view.View.GONE
                }
                Tab.LOG -> {
                    show(logFragment)
                    binding.toolbar.visibility = android.view.View.GONE
                    logFragment.refreshList()
                }
                Tab.SETTINGS -> {
                    show(settingsFragment)
                    binding.toolbar.visibility = android.view.View.GONE
                }
                Tab.ACCOUNT -> {
                    show(accountFragment)
                    binding.toolbar.visibility = android.view.View.GONE
                }
            }
        }
        listOf(logFragment, settingsFragment, accountFragment).forEach { HeaderChrome.refresh(it.view) }
    }

    fun performLogout() {
        val p = SecurePrefs(this)
        val jwt = p.licenseJwt
        lifecycleScope.launch {
            UsageSyncHelper.trySync(this@DashboardActivity, jwt)
            p.logout()
            BalanceMonitorService.stopAutomation(this@DashboardActivity)
            Toast.makeText(this@DashboardActivity, R.string.toast_logged_out, Toast.LENGTH_SHORT).show()
            startActivity(
                Intent(this@DashboardActivity, LoginActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            )
            finish()
        }
    }

    fun performToggleMonitor() {
        if (BalanceMonitorService.isServiceRunning) {
            BalanceMonitorService.stopAutomation(this)
            Toast.makeText(this, R.string.toast_stopped, Toast.LENGTH_SHORT).show()
            // Flag is cleared synchronously in stop(); refresh icons/status immediately.
            refreshMonitorUi()
            if (::homeFragment.isInitialized) {
                homeFragment.setMonitorRunning(false)
            }
            return
        }
        startMonitorFromUi()
    }

    fun openAccessibilitySettings() {
        AccessibilityPermissionHelper.promptEnable(this)
    }

    /** True when accessibility USSD mode is on but the system service is not enabled. */
    fun needsAccessibilitySetup(): Boolean {
        val p = SecurePrefs(this)
        return p.useAccessibilityUssdPin && !UssdAccessibilityService.isEnabled(this)
    }

    private fun requireAuth(): Boolean {
        val p = SecurePrefs(this)
        if (!p.isAccountSignedIn) {
            BalanceMonitorService.stopAutomation(this)
            startActivity(Intent(this, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
            return false
        }
        return true
    }

    private fun startMonitorFromUi(skipBackgroundCheck: Boolean = false) {
        if (!hasRequiredPermissions()) {
            requestNeededPermissions()
            return
        }
        prefs = SecurePrefs(this)
        prefs.ensureBuiltinUssdScripts()
        prefs.ensureCleanSendScriptV3()
        prefs.ensureStableUssdTimingsV3()
        if (!prefs.mayRunAutomation) {
            Toast.makeText(this, R.string.toast_license_ended_renew, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, LicenseActivity::class.java))
            return
        }
        if (prefs.pin.isBlank()) {
            Toast.makeText(this, R.string.toast_need_pin, Toast.LENGTH_SHORT).show()
            return
        }
        prefs.activeTransferProblem?.let { problem ->
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            return
        }
        if (prefs.useAccessibilityUssdPin && !UssdAccessibilityService.isEnabled(this)) {
            AccessibilityPermissionHelper.promptEnable(this)
            return
        }
        if (prefs.smsTriggerEnabled) {
            val balanceSteps = PlaceholderUssd.expandBalanceStepsWithAutoPin(
                prefs.activeBalanceSteps,
                prefs.pin,
                prefs.recipientMsisdn
            )
            if (balanceSteps.isEmpty()) {
                Toast.makeText(this, R.string.toast_no_ussd_steps, Toast.LENGTH_LONG).show()
                return
            }
            val sendSteps = PlaceholderUssd.expandSendStepsWithAutoPin(
                prefs.activeSendMoneySteps,
                prefs.pin,
                prefs.activeRecipient,
                java.math.BigDecimal("1"),
                prefs.activeTransferPin2
            )
            if (sendSteps.isEmpty()) {
                Toast.makeText(this, R.string.toast_no_ussd_steps, Toast.LENGTH_LONG).show()
                return
            }
        } else {
            val balanceSteps = PlaceholderUssd.expandBalanceStepsWithAutoPin(
                prefs.activeBalanceSteps,
                prefs.pin,
                prefs.recipientMsisdn
            )
            if (balanceSteps.isEmpty()) {
                Toast.makeText(this, R.string.toast_no_ussd_steps, Toast.LENGTH_LONG).show()
                return
            }
        }
        // Infinix/Tecno/Xiaomi/Oppo…: battery saver, background limits and auto-start stop USSD reading.
        if (!skipBackgroundCheck &&
            !BackgroundGuard.checkBeforeStart(this) { startMonitorFromUi(skipBackgroundCheck = true) }
        ) return
        try {
            BalanceMonitorService.start(this)
            prefs.monitorShouldRun = true
        } catch (e: Exception) {
            val fgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            if (fgsBlocked) {
                Toast.makeText(this, R.string.toast_fgs_blocked, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.toast_service_failed, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        if (!shouldSuppressUssdToasts()) {
            Toast.makeText(
                this,
                if (prefs.smsTriggerEnabled) R.string.toast_sms_listening else R.string.toast_started,
                Toast.LENGTH_LONG
            ).show()
        }
        refreshMonitorUi()
        if (::homeFragment.isInitialized) {
            homeFragment.refreshMeta()
        }
    }

    private fun refreshMonitorUi() {
        val running = BalanceMonitorService.isServiceRunning
        if (::homeFragment.isInitialized) {
            homeFragment.setMonitorRunning(running)
        }
    }

    private fun loadBalanceLabelOnHome() {
        prefs = SecurePrefs(this)
        val lastBal = prefs.lastParsedBalancePlain
        if (::homeFragment.isInitialized) {
            if (lastBal.isNotBlank()) {
                homeFragment.setBalanceLabel(
                    DashboardHomeFragment.formatLastBalanceDisplay(lastBal)
                )
            } else {
                homeFragment.setBalanceLabel(getString(R.string.dashboard_balance_amount_placeholder))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!requireAuth()) return
        val p = SecurePrefs(this)
        if (p.mayRunAutomation) {
            val jwt = p.licenseJwt
            if (!jwt.isNullOrBlank()) {
                lifecycleScope.launch { UsageSyncHelper.trySync(this@DashboardActivity, jwt) }
                DeviceHeartbeat.sendOnce(this)
            }
        }
        refreshMonitorUi()
        loadBalanceLabelOnHome()
        if (::homeFragment.isInitialized) {
            homeFragment.refreshMeta()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!requireAuth()) return
        YieldFocusForUssd.registerDashboard(this)
        if (!BalanceMonitorService.isServiceRunning &&
            AccessibilityPermissionHelper.onHostResume(this)
        ) {
            Toast.makeText(this, R.string.toast_accessibility_enabled, Toast.LENGTH_SHORT).show()
        }
        if (::settingsFragment.isInitialized && settingsFragment.isVisible) {
            settingsFragment.refreshAccessibilityStatus()
        }
        AppUpdateUi.check(this, manual = false)
        LicenseRefresher.maybeRefresh(this)
    }

    override fun onDestroy() {
        YieldFocusForUssd.unregisterDashboard(this)
        super.onDestroy()
    }

    private fun shouldSuppressUssdToasts(): Boolean =
        BalanceMonitorService.isServiceRunning

    private fun hasRequiredPermissions(): Boolean {
        val need = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (SecurePrefs(this).smsTriggerEnabled) {
            need.add(Manifest.permission.RECEIVE_SMS)
            need.add(Manifest.permission.READ_SMS)
        }
        return need.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestNeededPermissions() {
        val need = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (SecurePrefs(this).smsTriggerEnabled) {
            need.add(Manifest.permission.RECEIVE_SMS)
            need.add(Manifest.permission.READ_SMS)
        }
        permissionLauncher.launch(need.toTypedArray())
    }
}
