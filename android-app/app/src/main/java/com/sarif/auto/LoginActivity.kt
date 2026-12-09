package com.sarif.auto

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.sarif.auto.databinding.ActivityLoginBinding
import kotlinx.coroutines.launch

/**
 * Sign-in with phone, password, and license key (all issued by your admin / Laravel).
 * On the first sign-in with a portal-issued password, the same screen then asks for the user's
 * own password; the session is only saved once that change succeeds.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var prefs: SecurePrefs

    /** Signed in, but the portal password must be replaced before the session is saved. */
    private class PendingPasswordChange(
        val phoneRaw: String,
        val oldPassword: String,
        val licenseKey: String,
        val result: AuthApi.LoginResult,
    )

    private var pendingChange: PendingPasswordChange? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = SecurePrefs(this)
        BalanceMonitorService.stopAutomation(this)

        binding.textLoginTitle.setText(R.string.login_title)
        binding.textLoginSubtitle.setText(R.string.login_subtitle_with_license)
        binding.btnAuthSubmit.setText(R.string.btn_login)
        binding.layoutConfirmPassword.visibility = View.GONE

        if (prefs.isUserRegistered) {
            binding.inputPhone.setText(prefs.registeredPhoneDigits)
            binding.layoutLoginSource.visibility = View.GONE
        } else {
            binding.layoutLoginSource.visibility = View.VISIBLE
        }

        binding.btnAuthSubmit.setOnClickListener { submit() }
        binding.radioLoginSource.setOnCheckedChangeListener { _, checkedId ->
            binding.layoutAgentMarkCode.visibility =
                if (checkedId == R.id.radioLoginAgent) View.VISIBLE else View.GONE
        }
    }

    private fun submit() {
        if (pendingChange != null) return submitNewPassword()
        val phoneRaw = binding.inputPhone.text?.toString().orEmpty()
        val pass = binding.inputPassword.text?.toString().orEmpty()
        val licenseKey = binding.inputLicenseKey.text?.toString().orEmpty().trim()
        if (phoneRaw.isBlank() || pass.isEmpty()) {
            Toast.makeText(this, R.string.toast_auth_fill_fields_license, Toast.LENGTH_SHORT).show()
            return
        }
        val phone = SecurePrefs.normalizePhoneDigits(phoneRaw)
        if (phone.length !in 8..15 || pass.length < 6) {
            Toast.makeText(this, R.string.toast_auth_weak, Toast.LENGTH_LONG).show()
            return
        }

        prefs.getOrCreateDeviceId()
        val showAgentOptions = !prefs.isUserRegistered
        val agentMarkCode = if (showAgentOptions && binding.radioLoginAgent.isChecked) {
            binding.inputAgentMarkCode.text?.toString().orEmpty().trim()
        } else {
            ""
        }
        binding.btnAuthSubmit.isEnabled = false
        lifecycleScope.launch {
            try {
                val result = AuthApi.login(
                    BuildConfig.LICENSE_API_BASE_URL,
                    phoneRaw,
                    pass,
                    licenseKey,
                    prefs.getOrCreateDeviceId(),
                    agentMarkCode.takeIf { it.isNotEmpty() },
                    prefs.peekLegacyDeviceId(),
                )
                if (result.mustChangePassword) {
                    showChangePassword(PendingPasswordChange(phoneRaw, pass, licenseKey, result))
                    return@launch
                }
                completeLogin(phoneRaw, pass, licenseKey, result)
            } catch (e: Exception) {
                // The server address stays in Logcat only — never in what the user sees.
                Log.e(TAG, "Login API failed (baseUrl=${BuildConfig.LICENSE_API_BASE_URL}) ${humanizeLoginError(e)}", e)
                val toastText = if (UserErrors.isNetwork(e)) {
                    getString(R.string.error_server_unreachable)
                } else {
                    getString(R.string.toast_login_failed_detail, UserErrors.message(this@LoginActivity, e))
                }
                Toast.makeText(this@LoginActivity, toastText, Toast.LENGTH_LONG).show()
            } finally {
                binding.btnAuthSubmit.isEnabled = true
            }
        }
    }

    /** Saves the session (with the password the user will use from now on) and moves on. */
    private suspend fun completeLogin(phoneRaw: String, pass: String, licenseKey: String, result: AuthApi.LoginResult) {
        if (!prefs.registerUser(phoneRaw, pass)) {
            Toast.makeText(this, R.string.toast_auth_weak, Toast.LENGTH_LONG).show()
            return
        }
        if (!prefs.setLicenseFromServerJwt(result.token, licenseKey, result.jwtPublicKeyPem)) {
            val reason = prefs.lastLicenseVerifyFailure?.let { verifyFailureLabel(it) }
                ?: getString(R.string.toast_license_invalid)
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            return
        }
        prefs.setAccountProfile(result.username, result.exchangeNumber)
        prefs.clearLegacyDeviceId()
        UsageSyncHelper.trySync(this, result.token)
        Toast.makeText(this, R.string.toast_auth_ok, Toast.LENGTH_SHORT).show()
        startActivity(
            Intent(this, PermissionsSetupActivity.nextScreen(this)).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        )
        finish()
    }

    private fun showChangePassword(pending: PendingPasswordChange) {
        pendingChange = pending
        binding.textLoginTitle.setText(R.string.change_password_title)
        binding.textLoginSubtitle.setText(R.string.change_password_subtitle)
        binding.layoutPhone.visibility = View.GONE
        binding.layoutLicenseKey.visibility = View.GONE
        binding.layoutLoginSource.visibility = View.GONE
        binding.layoutPassword.hint = getString(R.string.hint_new_password)
        binding.inputPassword.text = null
        binding.inputConfirmPassword.text = null
        binding.layoutConfirmPassword.visibility = View.VISIBLE
        binding.btnAuthSubmit.setText(R.string.btn_save_password)
        binding.inputPassword.requestFocus()
    }

    private fun submitNewPassword() {
        val pending = pendingChange ?: return
        val newPass = binding.inputPassword.text?.toString().orEmpty()
        val confirm = binding.inputConfirmPassword.text?.toString().orEmpty()
        when {
            newPass.length < 6 -> {
                Toast.makeText(this, R.string.toast_password_too_short, Toast.LENGTH_LONG).show()
                return
            }
            newPass != confirm -> {
                Toast.makeText(this, R.string.toast_auth_password_mismatch, Toast.LENGTH_SHORT).show()
                return
            }
            newPass == pending.oldPassword -> {
                Toast.makeText(this, R.string.toast_password_same_as_old, Toast.LENGTH_LONG).show()
                return
            }
        }
        binding.btnAuthSubmit.isEnabled = false
        lifecycleScope.launch {
            try {
                AuthApi.changePassword(
                    BuildConfig.LICENSE_API_BASE_URL,
                    pending.phoneRaw,
                    pending.oldPassword,
                    newPass,
                )
                Toast.makeText(this@LoginActivity, R.string.toast_password_changed, Toast.LENGTH_SHORT).show()
                completeLogin(pending.phoneRaw, newPass, pending.licenseKey, pending.result)
            } catch (e: Exception) {
                Log.e(TAG, "Change password failed", e)
                val detail = UserErrors.message(this@LoginActivity, e)
                Toast.makeText(
                    this@LoginActivity,
                    getString(R.string.toast_password_change_failed, detail),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                binding.btnAuthSubmit.isEnabled = true
            }
        }
    }

    /** OkHttp often wraps [ConnectException] / timeouts in [java.io.IOException]. */
    private fun networkFailureRoot(e: Throwable): Exception? {
        var t: Throwable? = e
        while (t != null) {
            when (t) {
                is java.net.ConnectException,
                is java.net.UnknownHostException,
                is java.net.SocketTimeoutException -> return t as Exception
            }
            t = t.cause
        }
        return null
    }

    private fun humanizeLoginError(e: Exception): String {
        val raw = e.message?.trim().orEmpty().ifEmpty { e.javaClass.simpleName }
        val extra = when (e) {
            is java.net.ConnectException ->
                " — Laravel: php artisan serve --host=0.0.0.0 --port=8001. " +
                    "USB phone: local.properties license.api.mode=adb_reverse then adb reverse tcp:8001 tcp:8001. " +
                    "Wi‑Fi phone: license.api.base.url=http://MAC_LAN_IP:8001 (not 192.168.x.1 router)."
            is java.net.UnknownHostException ->
                " — Check BuildConfig LICENSE_API_BASE_URL."
            is java.net.SocketTimeoutException ->
                " — Server not reachable. If base URL is 127.0.0.1, run: adb reverse tcp:8001 tcp:8001. " +
                    "Else set license.api.base.url to your Mac Wi‑Fi IP."
            else -> ""
        }
        return raw + extra
    }

    private fun verifyFailureLabel(result: LicenseJwtVerifier.Result): String =
        getString(
            R.string.toast_license_verify_failed,
            when (result) {
                LicenseJwtVerifier.Result.BadSignature -> "bad signature"
                LicenseJwtVerifier.Result.WrongDevice -> "wrong device"
                LicenseJwtVerifier.Result.Expired -> "expired"
                LicenseJwtVerifier.Result.InvalidClaims -> "issuer or phone mismatch"
                LicenseJwtVerifier.Result.ClockRollback -> "clock rollback"
                LicenseJwtVerifier.Result.MissingToken -> "missing token"
                LicenseJwtVerifier.Result.Ok -> "ok"
            },
        )

    companion object {
        private const val TAG = "SarifAuth"
    }
}
