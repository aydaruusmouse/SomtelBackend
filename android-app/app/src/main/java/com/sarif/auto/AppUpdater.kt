package com.sarif.auto

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Self-update without the Play Store.
 *
 * The server publishes [BuildConfig.UPDATE_MANIFEST_URL] (Laravel: `public/updates/latest.json`):
 * ```
 * { "versionCode": 10, "versionName": "1.3.6", "url": "nasiye-1.3.6.apk",
 *   "sha256": "<hex>", "notes": "…", "mandatory": false }
 * ```
 * `url` may be absolute or relative to the manifest. The request carries the license token: a release
 * on "test clients only" is offered to test clients, everyone else gets versionCode 0 (up to date). The APK is only installed when its SHA-256
 * matches, its package is ours, its versionCode is newer and it is signed with **our** key.
 * Install waits until the monitor is idle — never in the middle of a transfer.
 */
object AppUpdater {

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val notes: String,
        val mandatory: Boolean,
    )

    private const val TAG = "SarifUpdate"
    private const val PREFS = "app_update"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_SKIPPED_VERSION = "skipped_version"
    /** Automatic checks at most this often; "Check for updates" always checks. */
    private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    /** Longest wait for a running transfer to finish before giving up on installing now. */
    private const val IDLE_WAIT_MAX_MS = 5 * 60 * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun shouldAutoCheck(context: Context): Boolean {
        val last = prefs(context).getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    /** User pressed "Later" on an optional update: don't nag about this version again. */
    fun skipVersion(context: Context, versionCode: Int) {
        prefs(context).edit().putInt(KEY_SKIPPED_VERSION, versionCode).apply()
    }

    fun isSkipped(context: Context, info: UpdateInfo): Boolean =
        !info.mandatory && prefs(context).getInt(KEY_SKIPPED_VERSION, 0) >= info.versionCode

    /** Newer version from the server, or null when up to date. Throws on network/format errors. */
    suspend fun fetchLatest(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        val manifestUrl = BuildConfig.UPDATE_MANIFEST_URL
        // License token = who is asking, so the portal can give a release to test clients first.
        val token = runCatching { SecurePrefs(context).licenseJwt }.getOrNull()?.trim().orEmpty()
        val req = Request.Builder()
            .url(manifestUrl)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }
            .build()
        val json = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            JSONObject(resp.body?.string().orEmpty())
        }
        prefs(context).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        val info = UpdateInfo(
            versionCode = json.getInt("versionCode"),
            versionName = json.optString("versionName").trim(),
            apkUrl = manifestUrl.toHttpUrl().resolve(json.getString("url").trim())?.toString()
                ?: throw IOException("Bad APK url"),
            sha256 = json.getString("sha256").trim().lowercase(),
            notes = json.optString("notes").trim(),
            mandatory = json.optBoolean("mandatory", false),
        )
        if (info.sha256.length != 64) throw IOException("Bad sha256 in update manifest")
        Log.i(TAG, "server versionCode=${info.versionCode} installed=${BuildConfig.VERSION_CODE}")
        info.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
    }

    /** Download to cache and verify hash, package, version and signing key. */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (percent: Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val apk = File(dir, "update-${info.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val req = Request.Builder().url(info.apkUrl).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download failed: HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Download failed: empty body")
            val total = body.contentLength()
            body.byteStream().use { input ->
                apk.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != lastPercent) {
                                lastPercent = p
                                withContext(Dispatchers.Main) { onProgress(p) }
                            }
                        }
                    }
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != info.sha256) {
            apk.delete()
            throw IOException("Downloaded file is damaged (checksum mismatch)")
        }
        verifyApk(context, apk, info)
        apk
    }

    private fun verifyApk(context: Context, apk: File, info: UpdateInfo) {
        val pm = context.packageManager
        val archive = archiveInfo(pm, apk.path)
            ?: throw IOException("Downloaded file is not a valid app")
        if (archive.packageName != context.packageName) {
            throw IOException("Update is for a different app (${archive.packageName})")
        }
        @Suppress("DEPRECATION")
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            archive.versionCode.toLong()
        }
        if (archiveCode != info.versionCode.toLong() || archiveCode <= BuildConfig.VERSION_CODE) {
            throw IOException("Update version mismatch ($archiveCode)")
        }
        val installed = signerDigests(installedInfo(pm, context.packageName))
        val incoming = signerDigests(archive)
        if (installed.isEmpty() || installed != incoming) {
            throw IOException("Update is not signed with the Duliye key — refused")
        }
    }

    /** True while a transfer / balance check / queued deposit / receipt wait is in progress. */
    fun isMonitorBusy(): Boolean = BalanceMonitorService.isBusyForUpdate()

    /** Waits (up to [IDLE_WAIT_MAX_MS]) until no transfer is running. False = still busy. */
    suspend fun awaitMonitorIdle(): Boolean {
        val deadline = System.currentTimeMillis() + IDLE_WAIT_MAX_MS
        while (isMonitorBusy()) {
            if (System.currentTimeMillis() > deadline) return false
            delay(2_000L)
        }
        return true
    }

    /** Android's "Install unknown apps" switch for this app (needed once). */
    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Hand the verified APK to PackageInstaller. On Android 12+ once this app installed itself,
     * updates go through without a system prompt; otherwise Android shows its Install screen
     * ([UpdateInstallReceiver] opens it). The app process is restarted by the install;
     * [BootReceiver] (MY_PACKAGE_REPLACED) restarts the monitor if it was running.
     */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply {
                setAppPackageName(context.packageName)
                setSize(apk.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = Intent(context, UpdateInstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, sessionId, status, flags)
            session.commit(pending.intentSender)
        }
        Log.i(TAG, "install session $sessionId committed")
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                path,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager, pkg: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                pkg,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        } ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }
}

/** PackageInstaller result: show Android's confirm screen when needed, report failures. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("SarifUpdate", "update installed")
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                Log.w("SarifUpdate", "install failed status=$status $msg")
                // Aborted = user pressed Cancel on Android's screen; nothing to report.
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.update_install_failed, msg.ifBlank { status.toString() }),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
