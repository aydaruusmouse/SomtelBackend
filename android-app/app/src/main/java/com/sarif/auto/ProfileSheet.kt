package com.sarif.auto

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sarif.auto.databinding.DialogChangePasswordBinding
import kotlinx.coroutines.launch

/** Profile pop-up from the top-right avatar: who is signed in, change password, log out. */
object ProfileSheet {

    fun initial(prefs: SecurePrefs): String {
        val name = prefs.accountUsername.trim()
        return if (name.isNotEmpty()) name.first().uppercase() else "👤"
    }

    /** Drop-down under the top-right avatar: My profile, Settings, Change password, Log out. */
    fun show(activity: DashboardActivity, anchor: android.view.View) {
        val popup = androidx.appcompat.widget.PopupMenu(activity, anchor, Gravity.END)
        popup.menu.add(0, 1, 0, "My profile")
        popup.menu.add(0, 2, 1, activity.getString(R.string.nav_settings))
        popup.menu.add(0, 3, 2, activity.getString(R.string.btn_change_password))
        popup.menu.add(0, 4, 3, activity.getString(R.string.btn_logout_account))
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> activity.openAccountTab()
                2 -> activity.openSettingsTab()
                3 -> showChangePassword(activity)
                4 -> MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.btn_logout_account)
                    .setMessage("Sending stops on this phone until you sign in again.")
                    .setPositiveButton(R.string.btn_logout_account) { _, _ -> activity.performLogout() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }
        popup.show()
    }

    /** Current + new password; saved on the server first, then as the local sign-in password. */
    private fun showChangePassword(activity: DashboardActivity) {
        val form = DialogChangePasswordBinding.inflate(activity.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.change_password_dialog_title)
            .setView(form.root)
            .setPositiveButton(R.string.btn_save_password, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit(activity, dialog, form) }
        }
        dialog.show()
    }

    private fun submit(activity: DashboardActivity, dialog: AlertDialog, form: DialogChangePasswordBinding) {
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
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            return
        }
        val prefs = SecurePrefs(activity)
        val phone = prefs.registeredPhoneDigits
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.isEnabled = false
        activity.lifecycleScope.launch {
            try {
                AuthApi.changePassword(BuildConfig.LICENSE_API_BASE_URL, phone, current, newPass)
                prefs.registerUser(phone, newPass)
                Toast.makeText(activity, R.string.toast_password_changed, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } catch (e: Exception) {
                val text = if (e.message?.trim() == "Invalid credentials") {
                    activity.getString(R.string.toast_password_current_wrong)
                } else {
                    activity.getString(R.string.toast_password_change_failed, UserErrors.message(activity, e))
                }
                Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
            } finally {
                save.isEnabled = true
            }
        }
    }
}
