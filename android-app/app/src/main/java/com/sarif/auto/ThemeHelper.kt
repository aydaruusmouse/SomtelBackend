package com.sarif.auto

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

object ThemeHelper {

    fun isDarkMode(context: Context): Boolean {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return night == Configuration.UI_MODE_NIGHT_YES
    }

    fun applyFromPrefs(context: Context) {
        val dark = SecurePrefs(context.applicationContext).useDarkTheme
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES
            else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    fun toggleDarkLight(context: Context) {
        val prefs = SecurePrefs(context.applicationContext)
        prefs.useDarkTheme = !prefs.useDarkTheme
        applyFromPrefs(context)
    }
}

class SarifApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeHelper.applyFromPrefs(this)
        DailySummary.schedule(this)
        LicenseExpiryReminder.check(this)
        LicenseExpiryReminder.schedule(this)
    }
}
