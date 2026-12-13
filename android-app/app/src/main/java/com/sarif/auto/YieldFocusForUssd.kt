package com.sarif.auto

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * USSD focus: minimize Suge while carrier USSD runs so Accessibility can see the dialog.
 *
 * - USSD starts → [yield] / [yieldAndSettle] (`moveTaskToBack`)
 * - Session ends → stay in background; user opens the app when they want
 * - Monitor keeps running as a foreground service either way
 */
object YieldFocusForUssd {

    private const val TAG = "SarifAuto"
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var dashboardRef: WeakReference<Activity>? = null

    fun registerDashboard(activity: Activity) {
        dashboardRef = WeakReference(activity)
    }

    fun unregisterDashboard(activity: Activity) {
        if (dashboardRef?.get() === activity) {
            dashboardRef = null
        }
    }

    /**
     * Yield focus synchronously (blocks briefly if called off the main thread) so
     * [UssdExecutor.launchSystemUssdPopup] does not race ahead of [Activity.moveTaskToBack].
     */
    fun yield() {
        val act = dashboardRef?.get() ?: return
        if (act.isFinishing) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doYield(act)
            return
        }
        val latch = CountDownLatch(1)
        main.post {
            try {
                doYield(act)
            } finally {
                latch.countDown()
            }
        }
        try {
            // Slow OEMs need more than 500ms for moveTaskToBack to take effect.
            latch.await(900, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Same as [yield], then waits so the phone UI can become the focused window before
     * [Intent.ACTION_CALL] (avoids USSD opening behind Suge → empty AX / invalid MMI).
     */
    suspend fun yieldAndSettle(settleMs: Long = 220L) {
        // Our app is not on screen → nothing can cover the USSD dialog; dial without the wait.
        if (!isAppOnScreen()) {
            Log.d(TAG, "YieldFocusForUssd: app not on screen — no yield/settle")
            return
        }
        yield()
        delay(settleMs.coerceAtLeast(120L))
    }

    /** True only while one of our activities is visible (a foreground service alone is not). */
    fun isAppOnScreen(): Boolean = try {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    } catch (_: Exception) {
        true
    }

    private fun doYield(act: Activity) {
        if (act.isFinishing) return
        try {
            val moved = act.moveTaskToBack(true)
            Log.d(TAG, "YieldFocusForUssd: moveTaskToBack=$moved")
        } catch (e: Exception) {
            Log.w(TAG, "YieldFocusForUssd: moveTaskToBack failed", e)
        }
    }
}
