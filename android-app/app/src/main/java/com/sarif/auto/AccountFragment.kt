package com.sarif.auto

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sarif.auto.databinding.DialogChangePasswordBinding
import com.sarif.auto.databinding.FragmentAccountBinding
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class AccountFragment : Fragment() {

    private var _binding: FragmentAccountBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAccountBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnLogout.setOnClickListener {
            (activity as? DashboardActivity)?.performLogout()
        }
        binding.btnCheckUpdate.setOnClickListener {
            (activity as? DashboardActivity)?.let { AppUpdateUi.check(it, manual = true) }
        }
        binding.btnChangePassword.setOnClickListener { showChangePasswordDialog() }
        binding.btnLicense.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), LicenseActivity::class.java))
        }
        bindLanguageButton()
        bindAccountInfo()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            bindAccountInfo()
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            bindAccountInfo()
        }
    }

    private fun bindAccountInfo() {
        val prefs = SecurePrefs(requireContext())
        val username = prefs.accountUsername
        binding.textAccountUsername.text = when {
            username.isNotEmpty() -> username
            prefs.registeredPhoneDigits.isNotEmpty() -> formatPhoneDigits(prefs.registeredPhoneDigits)
            else -> getString(R.string.value_not_available)
        }
        binding.textAccountPhone.text = formatPhoneDigits(prefs.registeredPhoneDigits)
        binding.textAccountExchange.text = prefs.accountExchangeNumber.ifEmpty {
            getString(R.string.value_not_available)
        }

        val licensed = prefs.isLicenseActivated
        binding.textAccountLicenseBadge.setText(
            if (licensed) R.string.value_license_active else R.string.value_license_inactive
        )
        binding.textAccountLicenseBadge.setBackgroundResource(
            if (licensed) R.drawable.bg_header_chip_ok else R.drawable.bg_header_chip_warn
        )
        binding.textAccountLicenseBadge.setTextColor(
            ContextCompat.getColor(
                requireContext(),
                if (licensed) R.color.sarif_success else R.color.sarif_orange
            )
        )

        binding.textLicenseStatus.setText(
            if (licensed) R.string.value_license_active
            else R.string.value_license_inactive
        )

        val at = prefs.licenseActivatedAtMs
        binding.textLicenseDate.text = if (at > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT)
                .format(Date(at))
        } else {
            getString(R.string.value_not_available)
        }

        val expiresAt = prefs.licenseExpiresAtMs
        binding.textLicenseExpires.text = if (expiresAt > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT)
                .format(Date(expiresAt))
        } else {
            getString(R.string.value_not_available)
        }

        val suffix = prefs.licenseKeyStoredSuffix
        binding.textLicenseKeyHint.text = if (suffix.isNotEmpty()) {
            getString(R.string.value_license_key_ends, suffix)
        } else {
            getString(R.string.value_license_key_unknown)
        }

        binding.textAppVersion.text = try {
            val ver = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requireContext().packageManager.getPackageInfo(
                    requireContext().packageName,
                    PackageManager.PackageInfoFlags.of(0)
                ).versionName
            } else {
                @Suppress("DEPRECATION")
                requireContext().packageManager.getPackageInfo(requireContext().packageName, 0).versionName
            }
            getString(R.string.account_app_version_line, ver ?: "—")
        } catch (_: Exception) {
            getString(R.string.account_app_version_line, "—")
        }
    }

    /** Current + new password; saved on the server first, then as the local sign-in password. */
    private fun showChangePasswordDialog() {
        val form = DialogChangePasswordBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.change_password_dialog_title)
            .setView(form.root)
            .setPositiveButton(R.string.btn_save_password, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            // Set here (not in the builder) so a validation error keeps the dialog open.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                submitPasswordChange(dialog, form)
            }
        }
        dialog.show()
    }

    private fun submitPasswordChange(dialog: AlertDialog, form: DialogChangePasswordBinding) {
        val current = form.inputCurrentPassword.text?.toString().orEmpty()
        val newPass = form.inputNewPassword.text?.toString().orEmpty()
        val confirm = form.inputConfirmNewPassword.text?.toString().orEmpty()
        val message = when {
            current.isEmpty() -> R.string.toast_auth_fill_fields
            newPass.length < 6 -> R.string.toast_password_too_short
            newPass != confirm -> R.string.toast_auth_password_mismatch
            newPass == current -> R.string.toast_password_new_same
            else -> null
        }
        if (message != null) {
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            return
        }
        val prefs = SecurePrefs(requireContext())
        val phone = prefs.registeredPhoneDigits
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                AuthApi.changePassword(BuildConfig.LICENSE_API_BASE_URL, phone, current, newPass)
                prefs.registerUser(phone, newPass)
                Toast.makeText(requireContext(), R.string.toast_password_changed, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } catch (e: Exception) {
                val detail = e.message?.trim().orEmpty()
                val text = if (detail == "Invalid credentials") {
                    getString(R.string.toast_password_current_wrong)
                } else {
                    getString(R.string.toast_password_change_failed, UserErrors.message(requireContext(), e))
                }
                Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
            } finally {
                save.isEnabled = true
            }
        }
    }

    /** Spacing for readability; digits are stored without a leading +. */
    private fun formatPhoneDigits(digits: String): String {
        if (digits.isEmpty()) return getString(R.string.value_not_available)
        val d = digits.filter { it.isDigit() }
        return "+${d.chunked(3).joinToString(" ")}"
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    /** English / Somali for the whole app (stored by AppCompat; survives restarts). */
    private fun bindLanguageButton() {
        val tags = listOf("en", "so")
        val names = listOf(getString(R.string.language_english), getString(R.string.language_somali))
        val current = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
            .toLanguageTags().substringBefore('-').ifEmpty { java.util.Locale.getDefault().language }
        val idx = tags.indexOf(current).coerceAtLeast(0)
        binding.btnLanguage.text = getString(R.string.language_button, names[idx])
        binding.btnLanguage.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.language_title)
                .setSingleChoiceItems(names.toTypedArray(), idx) { d, which ->
                    d.dismiss()
                    if (which != idx) {
                        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                            androidx.core.os.LocaleListCompat.forLanguageTags(tags[which])
                        )
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
