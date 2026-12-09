package com.sarif.auto

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Dialogs around [AppUpdater]: offer → download → wait for idle monitor → install. */
object AppUpdateUi {

    private var running = false

    /**
     * [manual] = user tapped "Check for updates": always checks and reports "up to date"/errors.
     * Automatic checks are throttled, silent on errors, skip a version the user postponed, and
     * never interrupt a running transfer.
     */
    fun check(activity: AppCompatActivity, manual: Boolean) {
        if (running) return
        if (!manual && (!AppUpdater.shouldAutoCheck(activity) || AppUpdater.isMonitorBusy())) return
        running = true
        if (manual) Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch {
            try {
                val info = AppUpdater.fetchLatest(activity)
                when {
                    info == null -> if (manual) {
                        Toast.makeText(activity, R.string.update_up_to_date, Toast.LENGTH_SHORT).show()
                    }
                    !manual && AppUpdater.isSkipped(activity, info) -> Unit
                    !activity.isFinishing -> offer(activity, info)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.update_check_failed, UserErrors.message(activity, e)),
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                running = false
            }
        }
    }

    private fun offer(activity: AppCompatActivity, info: AppUpdater.UpdateInfo) {
        val body = if (info.notes.isNotBlank()) {
            activity.getString(R.string.update_available_body, info.notes)
        } else {
            activity.getString(R.string.update_available_body_no_notes)
        }
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_available_title, info.versionName))
            .setMessage(body)
            .setCancelable(!info.mandatory)
            .setPositiveButton(R.string.update_btn_install) { _, _ -> startUpdate(activity, info) }
        if (!info.mandatory) {
            builder.setNegativeButton(R.string.update_btn_later) { _, _ ->
                AppUpdater.skipVersion(activity, info.versionCode)
            }
        }
        builder.show()
    }

    private fun startUpdate(activity: AppCompatActivity, info: AppUpdater.UpdateInfo) {
        if (!AppUpdater.canInstall(activity)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_need_permission_title)
                .setMessage(R.string.update_need_permission_body)
                .setPositiveButton(R.string.update_btn_open_settings) { _, _ ->
                    AppUpdater.openInstallPermissionSettings(activity)
                }
                .setNegativeButton(R.string.update_btn_later, null)
                .show()
            return
        }
        val progress: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_available_title, info.versionName))
            .setMessage(activity.getString(R.string.update_downloading, 0))
            .setCancelable(false)
            .show()
        running = true
        activity.lifecycleScope.launch {
            try {
                val apk = AppUpdater.download(activity, info) { p ->
                    progress.setMessage(activity.getString(R.string.update_downloading, p))
                }
                if (AppUpdater.isMonitorBusy()) {
                    progress.setMessage(activity.getString(R.string.update_waiting_idle))
                    if (!AppUpdater.awaitMonitorIdle()) {
                        progress.dismiss()
                        Toast.makeText(activity, R.string.update_still_busy, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                }
                AppUpdater.install(activity, apk)
                progress.dismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progress.dismiss()
                Toast.makeText(
                    activity,
                    activity.getString(R.string.update_failed, UserErrors.message(activity, e)),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                running = false
            }
        }
    }
}
